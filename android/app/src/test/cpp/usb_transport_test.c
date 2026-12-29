/* Linux host test. All usbfs requests are handled by the simulator below. */
#define _GNU_SOURCE
#include <assert.h>
#include <stdarg.h>
#include <stdio.h>

#include <poll.h>
#include <sys/ioctl.h>
#include <sys/resource.h>

static int usb_ioctl(int fd, unsigned long request, ...);
static int usb_poll(struct pollfd *fds, nfds_t count, int timeout);
#define ioctl usb_ioctl
#define poll usb_poll
#define setpriority(...) ((void)0)
#include "usb_audio_jni.c"
#undef ioctl
#undef poll

typedef enum {
    RUN,
    CLOCK_MISMATCH,
    FIXED_CLOCK,
    CLOCK_UNKNOWN,
    HOLD_UNTIL_PAUSED,
    HOLD_AFTER_DSD_CARRY,
    INTERRUPTED,
    START_FAIL,
    ALT_FAIL,
    ALT_TIMEOUT,
    OUT_RESUBMIT_FAIL,
    OUT_PACKET_FAIL,
    OUT_SHORT,
    FLUSH_CLEARS_QUEUE,
    FLUSH_RESTART_FAIL,
    PULL_DEVICE,
    FEEDBACK_ONLY,
    REAP_LOST,
} Scenario;

static struct {
    Scenario scenario;
    UsbAudioStream *stream;
    struct usbdevfs_urb *queue[OUT_URB_COUNT + FB_URB_COUNT];
    int queued;
    int rate;
    int submits;
    int alt_starts;
    int active_alt;
    int clock_reads;
    int active_clock_reads;
    int selector_pin;
    int rate_on_alt;
    bool endpoint_rate_control;
    int endpoint_rate_requests;
    int cancels;
    bool interrupted;
    bool verify_pcm;
    bool verify_gain;
    bool verify_dsd_silence;
    int expected_gain_divisor;
    uint64_t gain_samples_checked;
    uint64_t silence_frames_checked;
    unsigned int feature_writes;
    uint32_t feature_timeout_budget_ms;
    int16_t physical_volume[3];
    unsigned int muted_channels;
    bool no_hardware_gain;
    unsigned int unreadable_volume;
    bool ignore_volume_writes;
    int failing_feature_channel;
    bool no_volume_subranges;
    bool equal_volume_limits;
    int16_t volume_step;
    uint64_t bytes;
    _Atomic bool carry_seen;
} usb;

static uint8_t sample_byte(uint64_t i) {
    return (uint8_t)((i * 137u + 19u) ^ (i >> 8u) ^ (i >> 15u));
}

static int simulate_feature_request(struct usbdevfs_ctrltransfer *ctl) {
    const int selector = ctl->wValue >> 8;
    const int channel = ctl->wValue & 0xff;
    assert(channel <= 2 && (selector == FU_VOLUME || selector == FU_MUTE));
    usb.feature_timeout_budget_ms += ctl->timeout;
    if (usb.scenario == PULL_DEVICE) {
        errno = ENODEV;
        return -1;
    }
    if (selector == FU_VOLUME && (usb.no_hardware_gain ||
        (ctl->bRequestType == REQ_TYPE_CLASS_IF_IN && (usb.unreadable_volume & (1u << channel))))) {
        errno = EPIPE;
        return -1;
    }
    uint8_t *buf = ctl->data;
    if (ctl->bRequestType == REQ_TYPE_CLASS_IF_OUT) {
        assert(ctl->bRequest == UAC2_CUR);
        if (selector == FU_VOLUME) assert(ctl->wLength == 2);
        else assert(ctl->wLength == 1 && buf[0] <= 1);
        usb.feature_writes |= 1u << channel;
        if (channel == usb.failing_feature_channel) {
            errno = EPIPE;
            return -1;
        }
        if (selector == FU_VOLUME) {
            if (!usb.ignore_volume_writes) usb.physical_volume[channel] = read_i16_le(buf);
        } else if (buf[0]) usb.muted_channels |= 1u << channel;
        else usb.muted_channels &= ~(1u << channel);
        return ctl->wLength;
    }
    assert(ctl->bRequestType == REQ_TYPE_CLASS_IF_IN);
    if (selector == FU_MUTE) {
        assert(ctl->wLength == 1);
        *buf = (uint8_t)((usb.muted_channels >> channel) & 1u);
        return 1;
    }
    const int16_t min = -74 * 256;
    const int16_t max = usb.equal_volume_limits ? min : 0;
    if (ctl->bRequest == UAC2_RANGE) {
        assert(ctl->wLength == 8);
        write_u16_le(buf, usb.no_volume_subranges ? 0 : 1);
        write_u16_le(buf + 2, (uint16_t)min);
        write_u16_le(buf + 4, (uint16_t)max);
        write_u16_le(buf + 6, (uint16_t)usb.volume_step);
        return 8;
    }
    assert(ctl->wLength == 2);
    const int16_t val = ctl->bRequest == UAC1_GET_MIN ? min :
        ctl->bRequest == UAC1_GET_MAX ? max :
        ctl->bRequest == UAC1_GET_RES ? usb.volume_step : usb.physical_volume[channel];
    write_u16_le(buf, (uint16_t)val);
    return 2;
}

static int32_t gain_sample(uint64_t index, int subslot) {
    const int32_t maximum = (int32_t)((INT64_C(1) << (subslot * 8 - 1)) - 1);
    const int32_t pattern[] = {-maximum - 1, -3, -1, 0, 1, 3, maximum};
    return pattern[index % (sizeof(pattern) / sizeof(pattern[0]))];
}

static void verify_submitted_gain(const UrbSlot *slot) {
    const int subslot = usb.stream->subslot_size;
    const size_t samples = (size_t)slot->frames_sent * usb.stream->frame_bytes / subslot;
    for (size_t i = 0; i < samples; i++) {
        int32_t expected = gain_sample(usb.gain_samples_checked++, subslot);
        if (usb.expected_gain_divisor == 0) expected = 0;
        if (usb.expected_gain_divisor == 2) expected = expected / 2 - (expected < 0 && expected % 2 != 0);
        for (int byte = 0; byte < subslot; byte++) {
            assert(slot->buf[i * subslot + byte] == (uint8_t)((uint32_t)expected >> (byte * 8)));
        }
    }
}

static void verify_submitted_dsd_silence(const UrbSlot *slot) {
    const DsdOutputMode mode = usb.stream->dsd_mode;
    const size_t subslot = (size_t)usb.stream->subslot_size;
    const bool dop = mode == DSD_OUT_DOP_S24_3LE || mode == DSD_OUT_DOP_S32_LE;
    const size_t len = (size_t)slot->urb->buffer_length;
    assert(len % (2 * subslot) == 0);
    for (size_t frame = 0; frame < len; frame += 2 * subslot) {
        const uint8_t marker = (usb.silence_frames_checked++ % 2) ? 0xfa : 0x05;
        for (size_t channel = 0; channel < 2; channel++) {
            for (size_t i = 0; i < subslot; i++) {
                const uint8_t expected = dop && i == subslot - 1 ? marker :
                    mode == DSD_OUT_DOP_S32_LE && i == 0 ? 0 : DSD_SILENCE_BYTE;
                assert(slot->buf[frame + channel * subslot + i] == expected);
            }
        }
    }
}

static int usb_ioctl(int fd, unsigned long request, ...) {
    assert(fd == 999);
    if (request == USBDEVFS_GET_SPEED) return 3;
    va_list args;
    va_start(args, request);
    void *data = va_arg(args, void *);
    va_end(args);

    switch (request) {
        case USBDEVFS_SETINTERFACE: {
            const int alt = ((struct usbdevfs_setinterface *)data)->altsetting;
            if ((alt && usb.scenario == ALT_FAIL) || usb.scenario == ALT_TIMEOUT) {
                errno = usb.scenario == ALT_FAIL ? EINVAL : ETIMEDOUT;
                return -1;
            }
            usb.active_alt = alt;
            if (!usb.active_alt) return 0;
            if (usb.rate_on_alt) usb.rate = usb.rate_on_alt;
            usb.alt_starts++;
            return 0;
        }
        case USBDEVFS_CONTROL: {
            struct usbdevfs_ctrltransfer *ctl = data;
            if (ctl->bRequestType == REQ_TYPE_CLASS_EP_OUT || ctl->bRequestType == REQ_TYPE_CLASS_EP_IN) {
                usb.endpoint_rate_requests++;
                if (!usb.endpoint_rate_control) {
                    errno = EPIPE;
                    return -1;
                }
                assert(ctl->wLength == 3 && ctl->wValue == EP_SAM_FREQ << 8);
                uint8_t *rate = ctl->data;
                if (ctl->bRequestType == REQ_TYPE_CLASS_EP_OUT) {
                    usb.rate = rate[0] | (rate[1] << 8) | (rate[2] << 16);
                } else {
                    rate[0] = (uint8_t)usb.rate;
                    rate[1] = (uint8_t)(usb.rate >> 8);
                    rate[2] = (uint8_t)(usb.rate >> 16);
                }
                return 3;
            }
            if ((ctl->wIndex >> 8) == 2) return simulate_feature_request(ctl);
            if ((ctl->wIndex >> 8) == 50) {
                assert(ctl->wLength == 1 && ctl->bRequest == UAC2_CUR && ctl->wValue == 0x100);
                *(uint8_t *)ctl->data = (uint8_t)usb.selector_pin;
                return 1;
            }
            assert(ctl->wLength == 4);
            if (usb.scenario == FIXED_CLOCK) {
                if (!(ctl->bRequestType & 0x80u)) return -1;
                write_u32_le(ctl->data, 48000);
                return 4;
            }
            if (ctl->bRequestType & 0x80u) {
                usb.clock_reads++;
                if (usb.active_alt) usb.active_clock_reads++;
                if (usb.scenario == CLOCK_UNKNOWN) return 0;
                write_u32_le(ctl->data, usb.scenario == CLOCK_MISMATCH ? 44100u : (uint32_t)usb.rate);
            }
            else usb.rate = (int)read_u32_le(ctl->data);
            return ctl->wLength;
        }
        case USBDEVFS_SUBMITURB:
            assert(usb.active_alt);
            if (usb.scenario == INTERRUPTED && !usb.interrupted) {
                usb.interrupted = true;
                errno = EINTR;
                return -1;
            }
            if ((usb.scenario == FLUSH_RESTART_FAIL && usb.cancels) ||
                (usb.scenario == START_FAIL && usb.submits == 3) ||
                (usb.scenario == OUT_RESUBMIT_FAIL && usb.submits == OUT_URB_COUNT)) {
                errno = ENOSPC;
                return -1;
            }
            assert(usb.queued < OUT_URB_COUNT + FB_URB_COUNT);
            struct usbdevfs_urb *submitted = data;
            if ((submitted->endpoint & 0x80u) == 0) {
                if (usb.verify_gain) verify_submitted_gain(submitted->usercontext);
                if (usb.verify_dsd_silence) verify_submitted_dsd_silence(submitted->usercontext);
            }
            usb.queue[usb.queued++] = submitted;
            usb.submits++;
            if (usb.scenario == HOLD_AFTER_DSD_CARRY && usb.stream->dsd_packer.carry_frames > 0)
                atomic_store(&usb.carry_seen, true);
            return 0;
        case USBDEVFS_DISCARDURB:
            ((struct usbdevfs_urb *)data)->status = -ENOENT;
            usb.cancels++;
            return 0;
        case USBDEVFS_REAPURBNDELAY: {
            if (usb.scenario == REAP_LOST) {
                errno = EIO;
                return -1;
            }
            for (int i = 0; i < usb.queued; i++) {
                struct usbdevfs_urb *urb = usb.queue[i];
                const bool feedback = (urb->endpoint & 0x80u) != 0;
                const bool canceled = urb->status == -ENOENT;
                const bool held = (usb.scenario == HOLD_UNTIL_PAUSED ||
                    usb.scenario == FLUSH_RESTART_FAIL ||
                    (usb.scenario == FLUSH_CLEARS_QUEUE && !usb.cancels) ||
                    (usb.scenario == HOLD_AFTER_DSD_CARRY && atomic_load(&usb.carry_seen))) &&
                    atomic_load(&usb.stream->io_request) != IO_DRAIN;
                if (!canceled && (held || usb.scenario == PULL_DEVICE ||
                    (usb.scenario == FEEDBACK_ONLY && !feedback))) continue;
                usb.queued--;
                memmove(usb.queue + i, usb.queue + i + 1, (size_t)(usb.queued - i) * sizeof(urb));
                *(struct usbdevfs_urb **)data = urb;
                if (canceled) return 0;
                for (int j = 0; j < urb->number_of_packets; j++) {
                    urb->iso_frame_desc[j].actual_length = urb->iso_frame_desc[j].length;
                }
                if (feedback) {
                    write_u32_le(urb->buffer, (uint32_t)(((uint64_t)usb.rate << 16u) / 8000u));
                } else if (usb.scenario == OUT_PACKET_FAIL) {
                    urb->iso_frame_desc[0].status = (unsigned int)-EXDEV;
                } else if (usb.scenario == OUT_SHORT) {
                    urb->iso_frame_desc[0].actual_length--;
                } else if (usb.verify_pcm) {
                    UrbSlot *slot = urb->usercontext;
                    const size_t bytes = (size_t)slot->frames_sent * usb.stream->frame_bytes;
                    for (size_t j = 0; j < bytes; j++) assert(slot->buf[j] == sample_byte(usb.bytes + j));
                    usb.bytes += bytes;
                }
                return 0;
            }
            errno = EAGAIN;
            return -1;
        }
        default:
            assert(!"Unexpected USB request");
            return -1;
    }
}

static int usb_poll(struct pollfd *fds, nfds_t count, int timeout) {
    assert(count == 1 && timeout > 0);
    usleep(1000);
    fds[0].revents = usb.scenario == PULL_DEVICE ? POLLHUP : 0;
    return fds[0].revents ? 1 : 0;
}

typedef struct {
    uint8_t *data;
    size_t length;
} Buffer;

static void *get_direct_data(JNIEnv *env, jobject obj) {
    (void)env;
    return ((Buffer *)obj)->data;
}

static jlong get_direct_capacity(JNIEnv *env, jobject obj) {
    (void)env;
    return (jlong)((Buffer *)obj)->length;
}

static jsize get_array_length(JNIEnv *env, jarray array) {
    (void)env;
    (void)array;
    return 10;
}

static void set_long_array(JNIEnv *env, jlongArray array, jsize start, jsize length, const jlong *values) {
    (void)env;
    assert(start == 0 && length == 10);
    memcpy((void *)array, values, (size_t)length * sizeof(*values));
}

static jint volume_stats[8];

static jintArray new_int_array(JNIEnv *env, jsize length) {
    (void)env;
    assert(length == 8);
    return (jintArray)volume_stats;
}

static void set_int_array(JNIEnv *env, jintArray array, jsize start, jsize length, const jint *values) {
    (void)env;
    assert(start == 0 && length == 8);
    memcpy((void *)array, values, (size_t)length * sizeof(*values));
}

static uint8_t recovered[MIN_RING_BYTES];
static jsize recovered_size;

static jbyteArray new_byte_array(JNIEnv *env, jsize length) {
    (void)env;
    assert(length > 0 && (size_t)length <= sizeof(recovered));
    recovered_size = length;
    return (jbyteArray)recovered;
}

static void set_bytes(JNIEnv *env, jbyteArray array, jsize start, jsize length, const jbyte *values) {
    (void)env;
    assert(start >= 0 && length > 0 && start + length <= recovered_size);
    memcpy((uint8_t *)array + start, values, (size_t)length);
}

static const struct JNINativeInterface_ jni = {
    .NewByteArray = new_byte_array,
    .SetByteArrayRegion = set_bytes,
    .GetDirectBufferAddress = get_direct_data,
    .GetDirectBufferCapacity = get_direct_capacity,
    .GetArrayLength = get_array_length,
    .SetLongArrayRegion = set_long_array,
    .NewIntArray = new_int_array,
    .SetIntArrayRegion = set_int_array,
};
static JNIEnv env = &jni;

#define USB_NATIVE(name) Java_com_leyu_melora_playback_usb_NativeUsbAudio_##name

static jlong open_stream(Scenario scenario, int rate, int subslot, DsdOutputMode dsd) {
    memset(&usb, 0, sizeof(usb));
    atomic_init(&usb.carry_seen, false);
    usb.scenario = scenario;
    const jlong handle = USB_NATIVE(nativeOpenStream)(
        NULL, NULL, 999, 2, 0, 1, 1, 9, 0, 0, 1, 512, 1, 0,
        scenario == FEEDBACK_ONLY ? 0x81 : 0, 4, 2, subslot, rate, MIN_RING_BYTES, dsd);
    if (!handle) {
        assert(scenario == CLOCK_MISMATCH || scenario == FIXED_CLOCK || (scenario == CLOCK_UNKNOWN && dsd != DSD_OUT_PCM_FALLBACK));
        return 0;
    }
    usb.stream = (UsbAudioStream *)(intptr_t)handle;
    return handle;
}

static int write_stream(jlong handle, Buffer *input, int offset) {
    return USB_NATIVE(nativeWrite)(&env, NULL, handle, (jobject)input, NULL, offset, (jint)input->length - offset);
}

static void wait_for_playout(uint64_t frames) {
    const int64_t deadline = now_ms() + 3000;
    while (atomic_load(&usb.stream->frames_played) < frames &&
        atomic_load(&usb.stream->last_errno) == 0 && now_ms() < deadline) usleep(1000);
    assert(atomic_load(&usb.stream->last_errno) == 0);
    assert(atomic_load(&usb.stream->frames_played) == frames);
}

static void pcm_pause_and_wrap(int rate, int subslot) {
    jlong handle = open_stream(HOLD_UNTIL_PAUSED, rate, subslot, DSD_OUT_PCM_FALLBACK);
    usb.verify_pcm = true;
    const uint64_t frames = 2u * MIN_RING_BYTES / usb.stream->frame_bytes + 257u;
    Buffer input = { .length = (size_t)frames * usb.stream->frame_bytes };
    input.data = malloc(input.length);
    assert(input.data);
    for (size_t i = 0; i < input.length; i++) input.data[i] = sample_byte(i);

    int offset = write_stream(handle, &input, 0);
    assert(offset > 0 && (size_t)offset < input.length);
    assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    USB_NATIVE(nativePauseStream)(NULL, NULL, handle);
    uint64_t paused_at = atomic_load(&usb.stream->frames_played);
    assert(paused_at > 0 && paused_at < frames && usb.cancels == 0 && usb.queued == 0);
    assert(usb.active_alt && usb.alt_starts == 1);

    usb.scenario = RUN;
    assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    const int64_t deadline = now_ms() + 3000;
    while ((size_t)offset < input.length && now_ms() < deadline) {
        const int written = write_stream(handle, &input, offset);
        assert(written >= 0 && written % usb.stream->frame_bytes == 0);
        if (!written) usleep(1000);
        offset += written;
    }
    assert((size_t)offset == input.length);
    USB_NATIVE(nativeSignalEndOfStream)(NULL, NULL, handle);
    wait_for_playout(frames);
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    assert(!usb.active_alt && usb.alt_starts == 1 && usb.queued == 0 && usb.bytes == input.length);
    free(input.data);
    printf("PCM %d/%d: paused at %llu frames, played all %llu frames byte-exact\n",
        rate, subslot * 8, (unsigned long long)paused_at, (unsigned long long)frames);
}

static void dsd_pause_and_eos(void) {
    jlong handle = open_stream(HOLD_AFTER_DSD_CARRY, 192000, 3, DSD_OUT_DOP_S24_3LE);
    uint8_t data[4097 * 2];
    memset(data, 0x69, sizeof(data));
    Buffer input = { .data = data, .length = sizeof(data) };
    assert(write_stream(handle, &input, 0) == (int)sizeof(data));
    assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));

    const int64_t deadline = now_ms() + 3000;
    while (!atomic_load(&usb.carry_seen) && now_ms() < deadline) usleep(1000);
    assert(atomic_load(&usb.carry_seen));
    USB_NATIVE(nativePauseStream)(NULL, NULL, handle);
    assert(!usb.active_alt && usb.stream->dsd_packer.carry_frames == 1 && usb.queued == 0);
    USB_NATIVE(nativeSignalEndOfStream)(NULL, NULL, handle);
    usb.scenario = RUN;
    assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    wait_for_playout(2049);
    assert(usb.alt_starts == 2 && atomic_load(&usb.stream->frames_written) == 2049);
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    puts("DoP: retained the partial frame on pause, resumed and completed padded EOS");
}

static void flush_restarts_with_empty_queue(void) {
    const jlong handle = open_stream(FLUSH_CLEARS_QUEUE, 48000, 2, DSD_OUT_PCM_FALLBACK);
    usb.verify_pcm = true;
    uint8_t data[4096];
    memset(data, 0xab, sizeof(data));
    Buffer input = { .data = data, .length = sizeof(data) };
    assert(write_stream(handle, &input, 0) == (int)sizeof(data));
    assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    USB_NATIVE(nativeFlush)(NULL, NULL, handle);
    assert(atomic_load(&usb.stream->frames_written) == 0);
    for (size_t i = 0; i < sizeof(data); i++) data[i] = sample_byte(i);
    assert(write_stream(handle, &input, 0) == (int)sizeof(data));
    wait_for_playout(sizeof(data) / 4u);
    USB_NATIVE(nativePauseStream)(NULL, NULL, handle);
    USB_NATIVE(nativeFlush)(NULL, NULL, handle);
    assert(usb.active_alt && usb.alt_starts == 1 && usb.queued == 0);
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    assert(!usb.active_alt && usb.bytes == sizeof(data));
    puts("USB flush: retained PCM interface, played only post-seek samples, released on paused close");
}

static void restore_after_failed_close(void) {
    const int queued = usb.queued;
    usb.failing_feature_channel = -1;
    usb.physical_volume[1] = -3 * 256;
    usb.physical_volume[2] = -40 * 256;
    usb.feature_timeout_budget_ms = 0;
    assert(!USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, 2, 0, 2, 1, -36 * 256, -36 * 256, 7, JNI_TRUE));
    // Even when mute is confirmed, an unconfirmed stop cannot raise either channel.
    assert(usb.muted_channels == 7);
    assert(usb.physical_volume[1] == -36 * 256 && usb.physical_volume[2] == -40 * 256);
    assert(usb.feature_timeout_budget_ms > 0 && usb.feature_timeout_budget_ms <= 300);
    assert(usb.queued == queued);
}

static void interface_timeout(bool on_close) {
    const jlong handle = open_stream(HOLD_UNTIL_PAUSED, 48000, 2, DSD_OUT_PCM_FALLBACK);
    if (on_close) {
        assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
        USB_NATIVE(nativePauseStream)(NULL, NULL, handle);
    }
    usb.scenario = ALT_TIMEOUT;
    if (!on_close) assert(!USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    assert(!USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    assert(atomic_load(&usb.stream->last_errno) == ETIMEDOUT && !usb.queued);
    assert(!USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    restore_after_failed_close();
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_TRUE));
    printf("PCM %s timeout: connection closed before release\n", on_close ? "paused close" : "start");
}

static void transport_failure(const char *case_name, Scenario scenario, int expected_error, bool pause) {
    jlong handle = open_stream(scenario, 48000, 2, DSD_OUT_PCM_FALLBACK);
    uint8_t data[4] = {0};
    Buffer input = { .data = data, .length = sizeof(data) };
    const bool started = USB_NATIVE(nativeStartStream)(NULL, NULL, handle) == JNI_TRUE;
    assert(started == (scenario != START_FAIL && scenario != ALT_FAIL));
    if (scenario == FLUSH_RESTART_FAIL) USB_NATIVE(nativeFlush)(NULL, NULL, handle);
    if (pause) {
        const int64_t started_at = now_ms();
        USB_NATIVE(nativePauseStream)(NULL, NULL, handle);
        assert(now_ms() - started_at < 1000);
    }
    const int64_t deadline = now_ms() + 3000;
    while (atomic_load(&usb.stream->last_errno) == 0 && now_ms() < deadline) usleep(1000);
    jlong stats[10];
    assert(USB_NATIVE(nativeGetStats)(&env, NULL, handle, (jlongArray)stats));
    assert(stats[7] == expected_error);
    assert(write_stream(handle, &input, 0) == -1);
    assert(!USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    const bool closed = USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE) == JNI_TRUE;
    if (scenario == REAP_LOST) {
        assert(!closed && usb.queued > 0);
        restore_after_failed_close();
        // Simulate the kernel still holding the addresses. These objects must
        // remain valid until the owner closes the connection.
        for (int i = 0; i < usb.queued; i++) {
            assert(usb.queue[i]->buffer != NULL);
            assert(((UrbSlot *)usb.queue[i]->usercontext)->in_flight);
        }
        usb.queued = 0;
        assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_TRUE));
    } else {
        assert(closed && usb.queued == 0);
    }
    assert(!usb.active_alt);
    printf("%s: errno=%d, writes rejected, URB cleanup verified\n", case_name, expected_error);
}

static void hardware_volume_requires_both_channels(void) {
    for (int ch = 1; ch <= 2; ch++) {
        memset(&usb, 0, sizeof(usb));
        usb.failing_feature_channel = ch;
        usb.physical_volume[1] = usb.physical_volume[2] = -8192;
        assert(!USB_NATIVE(nativeSetVolume)(NULL, NULL, 999, 2, 0, 2, 1, -4096, -8192));
        assert(usb.feature_writes == (ch == 1 ? 2u : 6u));
        assert(usb.physical_volume[1] == -8192 && usb.physical_volume[2] == -8192);
    }
    usb.failing_feature_channel = -1;
    usb.feature_writes = 0;
    assert(USB_NATIVE(nativeClearMutedChannels)(NULL, NULL, 999, 2, 0, 2, 1) == 0);
    assert(usb.feature_writes == 1);
    usb.feature_writes = 0;
    assert(USB_NATIVE(nativeSetVolume)(NULL, NULL, 999, 2, 0, 2, 1, -4096, -8192));
    assert(usb.feature_writes == 6);
    assert(usb.physical_volume[1] == -4096 && usb.physical_volume[2] == -4096);
    puts("USB hardware volume: both channels required, partial change rolled back");
}

static void hardware_volume_range(void) {
    memset(&usb, 0, sizeof(usb));
    usb.physical_volume[0] = -4096;
    usb.volume_step = 128;
    assert(USB_NATIVE(nativeQueryVolume)(&env, NULL, 999, 2, 0, 2) == (jintArray)volume_stats);
    assert(volume_stats[0] == 1 && volume_stats[1] == 0 && volume_stats[6] == 0);
    usb.muted_channels = 1;
    USB_NATIVE(nativeQueryVolume)(&env, NULL, 999, 2, 0, 2);
    assert(volume_stats[6] == 1);
    usb.muted_channels = 0;
    assert(volume_stats[2] == -4096 && volume_stats[3] == -74 * 256 && volume_stats[4] == 0 && volume_stats[5] == 128);
    usb.no_volume_subranges = true;
    USB_NATIVE(nativeQueryVolume)(&env, NULL, 999, 2, 0, 2);
    assert(volume_stats[0] == 0);
    usb.no_volume_subranges = false;
    usb.equal_volume_limits = true;
    USB_NATIVE(nativeQueryVolume)(&env, NULL, 999, 2, 0, 2);
    assert(volume_stats[0] == 0);
    usb.equal_volume_limits = false;
    usb.volume_step = -1;
    USB_NATIVE(nativeQueryVolume)(&env, NULL, 999, 1, 0, 2);
    assert(volume_stats[0] == 0);
    usb.volume_step = 128;
    USB_NATIVE(nativeQueryVolume)(&env, NULL, 999, 1, 0, 2);
    assert(volume_stats[0] == 1);
    usb.unreadable_volume = 1u | 4u;
    USB_NATIVE(nativeQueryVolume)(&env, NULL, 999, 2, 0, 2);
    assert(!volume_stats[0] && "never overwrite a stereo channel without its original value");
    puts("USB volume probe: UAC1 and UAC2 reject missing or invalid ranges");
}

static void buffered_pcm_gain_changes(int subslot) {
    const jlong handle = open_stream(HOLD_UNTIL_PAUSED, 48000, subslot, DSD_OUT_PCM_FALLBACK);
    usb.verify_gain = true;
    const uint64_t frames = 4099;
    Buffer input = { .length = (size_t)frames * subslot * 2u };
    input.data = malloc(input.length);
    assert(input.data);
    for (uint64_t i = 0; i < frames * 2; i++) {
        const uint32_t value = (uint32_t)gain_sample(i, subslot);
        for (int byte = 0; byte < subslot; byte++) input.data[i * subslot + byte] = (uint8_t)(value >> (byte * 8));
    }
    assert(write_stream(handle, &input, 0) == (int)input.length);
    const int divisors[] = {0, 2, 1};
    const int gains[] = {0, 16384, 32768};
    for (int i = 0; i < 3; i++) {
        usb.expected_gain_divisor = divisors[i];
        USB_NATIVE(nativeSetSoftwareGain)(NULL, NULL, handle, gains[i]);
        if (i == 2) usb.scenario = RUN;
        assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
        if (i != 2) {
            USB_NATIVE(nativePauseStream)(NULL, NULL, handle);
            assert(usb.gain_samples_checked > 0 && usb.gain_samples_checked < frames * 2);
        }
    }
    wait_for_playout(frames);
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    assert(usb.gain_samples_checked == frames * 2);
    free(input.data);
    printf("PCM %d bit: mute, half gain and unity applied to previously queued samples\n", subslot * 8);
}

static void buffered_dsd_mute(DsdOutputMode mode, int subslot) {
    const jlong handle = open_stream(HOLD_AFTER_DSD_CARRY, 192000, subslot, mode);
    usb.verify_dsd_silence = true;
    uint8_t data[4097 * 2];
    memset(data, 0xa5, sizeof(data));
    Buffer input = { .data = data, .length = sizeof(data) };
    assert(write_stream(handle, &input, 0) == (int)sizeof(data));
    USB_NATIVE(nativeSetSoftwareGain)(NULL, NULL, handle, 16384);
    assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    const int64_t deadline = now_ms() + 3000;
    while (!atomic_load(&usb.carry_seen) && now_ms() < deadline) usleep(1000);
    assert(atomic_load(&usb.carry_seen));
    USB_NATIVE(nativePauseStream)(NULL, NULL, handle);
    assert(usb.stream->dsd_packer.carry_frames == 1 && usb.queued == 0);
    assert(usb.stream->dsd_packer.carry[0] == DSD_SILENCE_BYTE);
    assert(usb.stream->dsd_packer.carry[1] == DSD_SILENCE_BYTE);

    USB_NATIVE(nativeSignalEndOfStream)(NULL, NULL, handle);
    USB_NATIVE(nativeSetSoftwareGain)(NULL, NULL, handle, UNITY_GAIN_Q15);
    usb.scenario = RUN;
    assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    const size_t group = dsd_packer_input_frames_per_out(mode);
    const size_t expected = (4097 + group - 1) / group;
    wait_for_playout(expected);
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    assert(usb.silence_frames_checked >= expected);
    printf("DSD mode %d: valid silence and %zu completed frames across mute, unmute and EOS\n", mode, expected);
}

static void revoked_dsd(DsdOutputMode mode, int subslot) {
    uint8_t data[4097 * 2];
    memset(data, 0xa5, sizeof(data));
    Buffer input = { .data = data, .length = sizeof(data) };
    for (int playing = 0; playing <= 1; ++playing) {
        const jlong handle = open_stream(HOLD_AFTER_DSD_CARRY, 192000, subslot, mode);
        assert(write_stream(handle, &input, 0) == (int)sizeof(data));
        if (playing) assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
        USB_NATIVE(nativeAbortStream)(NULL, NULL, handle);
        USB_NATIVE(nativeAbortStream)(NULL, NULL, handle);
        USB_NATIVE(nativePauseStream)(NULL, NULL, handle);
        USB_NATIVE(nativeSignalEndOfStream)(NULL, NULL, handle);
        assert(usb.queued == 0 && (playing || usb.submits == 0));
        assert(write_stream(handle, &input, 0) < 0);
        assert(!USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
        assert(!atomic_load(&usb.stream->last_errno));
        assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    }
    printf("DSD mode %d: revoke before start and during playback sealed writes and reaped all requests\n", mode);
}

// Only completed packets may be overwritten. Preserve the partially packed frame
// as well as the unread ring suffix across a wrap and a direct layout change.
static void recover_dsd_tail(DsdOutputMode mode, int subslot) {
    const jlong handle = open_stream(RUN, 192000, subslot, mode);
    uint8_t data[MIN_RING_BYTES * 2];
    for (size_t i = 0; i < sizeof(data); i++) data[i] = sample_byte(i);
    Buffer input = { .data = data, .length = sizeof(data) };
    assert(write_stream(handle, &input, 0) == MIN_RING_BYTES);
    const size_t ack = MIN_RING_BYTES / 2;
    assert(uac_ring_read(&usb.stream->ring, recovered, ack + 10) == ack + 10);
    assert(write_stream(handle, &input, MIN_RING_BYTES) == 0);
    atomic_store(&usb.stream->frames_played, ack / (2 * dsd_packer_input_frames_per_out(mode)));
    assert(write_stream(handle, &input, MIN_RING_BYTES) == (int)ack);
    USB_NATIVE(nativeAbortStream)(NULL, NULL, handle);
    assert(USB_NATIVE(nativeTakePendingDsd)(&env, NULL, handle) == (jbyteArray)recovered);
    assert(recovered_size == MIN_RING_BYTES && memcmp(recovered, data + ack, MIN_RING_BYTES) == 0);
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    printf("DSD mode %d: recovered %d pending raw bytes across wrap without replay\n", mode, recovered_size);
}

static void separate_terminal_clocks(void) {
    const uint8_t raw[] = {
        9, 4, 0, 0, 0, 1, 1, 0x20, 0,
        8, 0x24, 10, 41, 3, 3, 0, 0,
        8, 0x24, 10, 42, 3, 3, 0, 0,
        9, 0x24, 11, 50, 2, 41, 42, 1, 0,
        17, 0x24, 2, 1, 1, 1, 0, 41, 2, 3, 0, 0, 0, 0, 0, 0, 0,
        17, 0x24, 2, 2, 1, 1, 0, 42, 2, 3, 0, 0, 0, 0, 0, 0, 0,
        17, 0x24, 2, 3, 1, 1, 0, 50, 2, 3, 0, 0, 0, 0, 0, 0, 0,
        10, 0x24, 6, 9, 1, 15, 0, 0, 0, 0,
        12, 0x24, 3, 4, 1, 3, 0, 9, 41, 0, 0, 0,
        9, 4, 1, 1, 1, 1, 2, 0x20, 0,
        16, 0x24, 1, 1, 0, 1, 1, 0, 0, 0, 2, 3, 0, 0, 0, 0,
        7, 5, 1, 5, 0, 2, 1,
        9, 4, 2, 1, 1, 1, 2, 0x20, 0,
        16, 0x24, 1, 2, 0, 1, 0, 0, 0, 128, 2, 3, 0, 0, 0, 0,
        7, 5, 2, 5, 0, 2, 1,
        9, 4, 2, 2, 1, 1, 2, 0x20, 0,
        16, 0x24, 1, 3, 0, 1, 1, 0, 0, 0, 2, 3, 0, 0, 0, 0,
        7, 5, 2, 5, 0, 2, 1,
    };
    UacDeviceInfo info;
    assert(uac_parse_descriptors(raw, sizeof(raw), &info) == 0 && info.num_alts == 3);
    assert(info.alts[0].clock_id == 41 && info.alts[1].clock_id == 42);
    assert(info.resolved_feature_id == -1);
    assert(info.alts[2].clock_id == -1 && info.alts[2].selector_index == 0);
    usb.selector_pin = 2;
    assert(USB_NATIVE(nativeClockPin)(NULL, NULL, 999, 0, 50) == 2);
    assert(!open_stream(FIXED_CLOCK, 44100, 2, DSD_OUT_PCM_FALLBACK));
    const jlong fixed = open_stream(FIXED_CLOCK, 48000, 2, DSD_OUT_PCM_FALLBACK);
    assert(fixed && usb.stream->readback_rate == 48000);
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, fixed, JNI_FALSE));
    puts("USB clocks: per-terminal sources, selector pin, isolated volume and fixed-rate readback verified");
}

static void direct_clock_rechecked_on_restart(void) {
    enum { UNCHANGED, RATE_CHANGED, PIN_CHANGED, READ_FAILED, FLUSH_RATE_CHANGED, START_RATE_CHANGED };
    for (int scenario = UNCHANGED; scenario <= START_RATE_CHANGED; scenario++) {
        memset(&usb, 0, sizeof(usb));
        usb.scenario = HOLD_UNTIL_PAUSED;
        usb.selector_pin = 2;
        const jlong handle = USB_NATIVE(nativeOpenStream)(
            NULL, NULL, 999, 2, 0, 1, 1, 9, 50, 1u << 1u, 1, 512, 1, 0,
            0, 0, 2, 3, 176400, MIN_RING_BYTES, DSD_OUT_DOP_S24_3LE);
        assert(handle && usb.clock_reads == 1 && usb.active_clock_reads == 0);
        usb.stream = (UsbAudioStream *)(intptr_t)handle;

        if (scenario == START_RATE_CHANGED) usb.rate_on_alt = 192000;
        const bool started = USB_NATIVE(nativeStartStream)(NULL, NULL, handle);
        assert(usb.active_clock_reads == 1);
        if (scenario == START_RATE_CHANGED) {
            assert(!started && usb.submits == 0);
        } else {
            assert(started);
            if (scenario != FLUSH_RATE_CHANGED) USB_NATIVE(nativePauseStream)(NULL, NULL, handle);
            const int sent = usb.submits;
            if (scenario == RATE_CHANGED) usb.rate = 192000;
            if (scenario == PIN_CHANGED) usb.selector_pin = 1;
            if (scenario == READ_FAILED) usb.scenario = CLOCK_UNKNOWN;
            if (scenario == FLUSH_RATE_CHANGED) {
                usb.rate_on_alt = 192000;
                USB_NATIVE(nativeFlush)(NULL, NULL, handle);
            } else {
                assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle) == (scenario == UNCHANGED));
            }
            assert(usb.active_clock_reads == (scenario == PIN_CHANGED ? 1 : 2));
            if (scenario != UNCHANGED) assert(usb.submits == sent);
        }
        if (scenario != UNCHANGED) {
            assert(atomic_load(&usb.stream->last_errno) == EIO && !usb.active_alt && !usb.queued);
        }
        assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    }
    puts("USB direct clock: checked active alt on first start, resume and flush; invalid carrier never submitted");
}

static void fixed_uac1_endpoint(void) {
    uint8_t raw[] = {
        9, 4, 0, 0, 0, 1, 1, 0, 0,
        9, 4, 1, 1, 1, 1, 2, 0, 0,
        7, 0x24, 1, 1, 0, 1, 0,
        11, 0x24, 2, 1, 2, 2, 16, 1, 0x80, 0xbb, 0x00,
        7, 5, 1, 0x0d, 192, 0, 1,
        7, 0x25, 1, 0, 0, 0, 0,
    };
    for (int control = 0; control <= 1; control++) {
        memset(&usb, 0, sizeof(usb));
        usb.scenario = HOLD_UNTIL_PAUSED;
        usb.endpoint_rate_control = control;
        usb.rate = control ? 44100 : 48000;
        raw[46] = (uint8_t)control;
        UacDeviceInfo parsed;
        assert(uac_parse_descriptors(raw, sizeof(raw), &parsed) == 0);
        const UacAltSetting *alt = &parsed.alts[0];
        assert(parsed.num_alts == 1 && alt->ep_freq_control == (bool)control &&
            alt->num_rates == 1 && alt->rates[0] == 48000);
        const int fixed = alt->ep_freq_control ? 0 : (int)alt->rates[0];
        if (!control) {
            assert(!USB_NATIVE(nativeOpenStream)(NULL, NULL, 999, 1, 0, 1, 1, 0, 0, 0, 1, 192, 1, fixed,
                0, 0, 2, 2, 44100, MIN_RING_BYTES, DSD_OUT_PCM_FALLBACK));
            assert(!USB_NATIVE(nativeOpenStream)(NULL, NULL, 999, 1, 0, 1, 1, 0, 0, 0, 1, 192, 1, fixed,
                0, 0, 2, 3, 48000, MIN_RING_BYTES, DSD_OUT_DOP_S24_3LE));
        }
        const jlong handle = USB_NATIVE(nativeOpenStream)(
            NULL, NULL, 999, 1, 0, 1, 1, 0, 0, 0, 1, 192, 1, fixed,
            0, 0, 2, 2, 48000, MIN_RING_BYTES, DSD_OUT_PCM_FALLBACK);
        assert(handle);
        usb.stream = (UsbAudioStream *)(intptr_t)handle;
        assert(usb.stream->readback_rate == (control ? 48000u : 0u));
        assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
        assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
        assert(usb.rate == 48000 && usb.endpoint_rate_requests == 2 * control && !usb.queued);
    }
    puts("UAC1 fixed PCM: played advertised 48 kHz with zero clock requests; controllable endpoint set and verified");
}

static void hardware_volume_handoff(void) {
    for (int version = 1; version <= 2; version++) {
        for (int ch = 0; ch <= 1; ch++) {
            memset(&usb, 0, sizeof(usb));
            usb.failing_feature_channel = -1;
            usb.volume_step = 128;
            usb.unreadable_volume = ch ? 1 : 0;
            usb.physical_volume[ch] = -1024;
            usb.physical_volume[2] = -2304;
            usb.muted_channels = 5;
            USB_NATIVE(nativeQueryVolume)(&env, NULL, 999, version, 0, 2);
            assert(volume_stats[0] && volume_stats[1] == ch && volume_stats[2] == -1024);
            assert(volume_stats[7] == (ch ? -2304 : -1024));
            assert(USB_NATIVE(nativeSetVolume)(NULL, NULL, 999, version, 0, 2, ch, -7680, volume_stats[2]));
            assert(!USB_NATIVE(nativeClearMutedChannels)(NULL, NULL, 999, version, 0, 2, volume_stats[6]));
            assert(!usb.muted_channels && usb.physical_volume[ch] == -7680);
            assert(USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, version, 0, 2,
                ch, volume_stats[2], volume_stats[7], volume_stats[6], JNI_FALSE));
            assert(usb.muted_channels == 5 && usb.physical_volume[ch] == -1024 && usb.physical_volume[2] == -2304);
        }

        // The original gain was lower. A failed mute write must not leave the exclusive gain in place.
        usb.unreadable_volume = 0;
        usb.muted_channels = 0;
        usb.failing_feature_channel = 2;
        usb.physical_volume[0] = -3 * 256;
        assert(!USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, version, 0, 2, 0, -36 * 256, 0, 4, JNI_FALSE));
        assert(usb.physical_volume[0] == -36 * 256 && usb.muted_channels == 0);

        // Attenuate the right channel even when the left requires a gain increase.
        usb.failing_feature_channel = 0;
        usb.physical_volume[1] = -40 * 256;
        usb.physical_volume[2] = -3 * 256;
        assert(!USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, version, 0, 2, 1, -36 * 256, -36 * 256, 1, JNI_FALSE));
        assert(usb.physical_volume[1] == -40 * 256 && usb.physical_volume[2] == -36 * 256);

        // An unreadable channel may be quieter than the snapshot. Only the readable channel can be restored.
        usb.unreadable_volume = 4;
        usb.physical_volume[1] = usb.physical_volume[2] = -3 * 256;
        assert(!USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, version, 0, 2, 1, -36 * 256, -36 * 256, 1, JNI_FALSE));
        assert(usb.physical_volume[1] == -36 * 256 && usb.physical_volume[2] == -3 * 256);
    }
    usb.unreadable_volume = 0;
    usb.failing_feature_channel = -1;
    // 写请求成功但实际增益未变时读回必须报错。
    usb.ignore_volume_writes = true;
    assert(!USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, 2, 0, 2, 1, -256, -512, 0, JNI_FALSE));
    usb.ignore_volume_writes = false;
    usb.failing_feature_channel = 2;
    // 交还与播放中的成对调节不同，不能因右声道拒绝而撤销左声道恢复。
    assert(!USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, 2, 0, 2, 1, -256, -512, 0, JNI_FALSE));
    assert(usb.physical_volume[1] == -256 && usb.physical_volume[2] == -3 * 256);
    // 右声道拒绝解除静音且仍是静音时，不应阻止恢复独立的主音量。
    usb.muted_channels = 4;
    usb.physical_volume[0] = -7680;
    assert(USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, 2, 0, 2, 0, -1024, -1024, 4, JNI_FALSE));
    assert(usb.physical_volume[0] == -1024 && usb.muted_channels == 4);

    // Both channels can be restored within the fault path's full request budget.
    usb.failing_feature_channel = -1;
    usb.feature_timeout_budget_ms = 0;
    assert(USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, 2, 0, 2, 1, -36 * 256, -36 * 256, 7, JNI_TRUE));
    assert(usb.physical_volume[1] == -36 * 256 && usb.physical_volume[2] == -36 * 256 && usb.muted_channels == 7);
    assert(usb.feature_timeout_budget_ms > 0 && usb.feature_timeout_budget_ms <= 300);

    usb.scenario = PULL_DEVICE;
    usb.feature_timeout_budget_ms = 0;
    usb.feature_writes = 0;
    assert(!USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, 2, 0, 2, 1, -36 * 256, -36 * 256, 7, JNI_TRUE));
    assert(usb.feature_writes == 0 && usb.feature_timeout_budget_ms > 0 && usb.feature_timeout_budget_ms <= 300);
    puts("USB handoff: UAC1/2 master, stereo balance, safe attenuation, failed readback and disconnect verified");
}

static void mute_only_feature_unit(void) {
    memset(&usb, 0, sizeof(usb));
    usb.no_hardware_gain = true;
    usb.muted_channels = 1u | 4u;
    usb.failing_feature_channel = 2;
    USB_NATIVE(nativeQueryVolume)(&env, NULL, 999, 2, 0, 2);
    assert(!volume_stats[0] && volume_stats[6] == 5);
    const jint remaining = USB_NATIVE(nativeClearMutedChannels)(NULL, NULL, 999, 2, 0, 2, volume_stats[6]);
    assert(remaining == 4 && usb.muted_channels == 4 && usb.feature_writes == 5);
    usb.failing_feature_channel = -1;
    usb.feature_writes = 0;
    assert(USB_NATIVE(nativeClearMutedChannels)(NULL, NULL, 999, 2, 0, 2, remaining) == 0);
    assert(usb.muted_channels == 0 && usb.feature_writes == 4);
    usb.feature_writes = 0;
    assert(USB_NATIVE(nativeRestoreVolume)(NULL, NULL, 999, 2, 0, 2, -1, 0, 0, volume_stats[6], JNI_FALSE));
    assert(usb.muted_channels == 5 && usb.feature_writes == 5);
    puts("USB mute-only: found muted master and right channel; retry touched only the remaining channel");
}

int main(void) {
    separate_terminal_clocks();
    direct_clock_rechecked_on_restart();
    fixed_uac1_endpoint();
    assert(!open_stream(CLOCK_MISMATCH, 48000, 2, DSD_OUT_PCM_FALLBACK));
    assert(!open_stream(CLOCK_UNKNOWN, 192000, 3, DSD_OUT_DOP_S24_3LE));
    const jlong unknown = open_stream(CLOCK_UNKNOWN, 48000, 2, DSD_OUT_PCM_FALLBACK);
    assert(unknown && !usb.stream->readback_rate);
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, unknown, JNI_FALSE));
    puts("USB clock: rejected mismatch and unconfirmed DoP, kept unknown PCM unconfirmed");
    pcm_pause_and_wrap(44100, 2);
    pcm_pause_and_wrap(96000, 3);
    pcm_pause_and_wrap(384000, 4);
    dsd_pause_and_eos();
    flush_restarts_with_empty_queue();
    interface_timeout(false);
    interface_timeout(true);

    const jlong interrupted = open_stream(INTERRUPTED, 48000, 2, DSD_OUT_PCM_FALLBACK);
    assert(USB_NATIVE(nativeStartStream)(NULL, NULL, interrupted));
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, interrupted, JNI_FALSE));
    assert(usb.interrupted && usb.queued == 0);
    puts("USB submit EINTR: retried successfully");
    transport_failure("Initial submit failure", START_FAIL, ENOSPC, false);
    transport_failure("Interface start failure", ALT_FAIL, EINVAL, false);
    transport_failure("OUT resubmit failure", OUT_RESUBMIT_FAIL, ENOSPC, false);
    transport_failure("OUT packet failure", OUT_PACKET_FAIL, EXDEV, false);
    transport_failure("Short OUT packet", OUT_SHORT, EIO, false);
    transport_failure("Flush restart failure", FLUSH_RESTART_FAIL, ENOSPC, false);
    transport_failure("Device removed", PULL_DEVICE, ENODEV, false);
    transport_failure("No OUT completions with feedback", FEEDBACK_ONLY, ETIMEDOUT, false);
    transport_failure("Pause drain deadline", FEEDBACK_ONLY, ETIMEDOUT, true);
    transport_failure("Unreaped URBs", REAP_LOST, EIO, false);
    hardware_volume_requires_both_channels();
    hardware_volume_range();
    hardware_volume_handoff();
    mute_only_feature_unit();
    buffered_pcm_gain_changes(2);
    buffered_pcm_gain_changes(3);
    buffered_pcm_gain_changes(4);
    buffered_dsd_mute(DSD_OUT_DOP_S24_3LE, 3);
    buffered_dsd_mute(DSD_OUT_DOP_S32_LE, 4);
    buffered_dsd_mute(DSD_OUT_NATIVE_U32_BE, 4);
    buffered_dsd_mute(DSD_OUT_NATIVE_U32_LE, 4);
    recover_dsd_tail(DSD_OUT_DOP_S24_3LE, 3);
    recover_dsd_tail(DSD_OUT_NATIVE_U32_BE, 4);
    revoked_dsd(DSD_OUT_DOP_S24_3LE, 3);
    revoked_dsd(DSD_OUT_DOP_S32_LE, 4);
    revoked_dsd(DSD_OUT_NATIVE_U32_BE, 4);
    revoked_dsd(DSD_OUT_NATIVE_U32_LE, 4);
    return 0;
}
