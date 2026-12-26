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
    CLOCK_UNKNOWN,
    HOLD_UNTIL_PAUSED,
    HOLD_AFTER_DSD_CARRY,
    INTERRUPTED,
    START_FAIL,
    ALT_FAIL,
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
    int cancels;
    bool interrupted;
    bool verify_pcm;
    uint64_t bytes;
    _Atomic bool carry_seen;
} usb;

static uint8_t sample_byte(uint64_t i) {
    return (uint8_t)((i * 137u + 19u) ^ (i >> 8u) ^ (i >> 15u));
}

static int usb_ioctl(int fd, unsigned long request, ...) {
    assert(fd == 999);
    if (request == USBDEVFS_GET_SPEED) return 3;
    va_list args;
    va_start(args, request);
    void *data = va_arg(args, void *);
    va_end(args);

    switch (request) {
        case USBDEVFS_SETINTERFACE:
            if (((struct usbdevfs_setinterface *)data)->altsetting == 0) return 0;
            usb.alt_starts++;
            if (usb.scenario == ALT_FAIL || (usb.scenario == FLUSH_RESTART_FAIL && usb.alt_starts == 2)) {
                errno = EINVAL;
                return -1;
            }
            return 0;
        case USBDEVFS_CONTROL: {
            struct usbdevfs_ctrltransfer *ctl = data;
            assert(ctl->wLength == 4);
            if (ctl->bRequestType & 0x80u) {
                if (usb.scenario == CLOCK_UNKNOWN) return 0;
                write_u32_le(ctl->data, usb.scenario == CLOCK_MISMATCH ? 44100u : (uint32_t)usb.rate);
            }
            else usb.rate = (int)read_u32_le(ctl->data);
            return ctl->wLength;
        }
        case USBDEVFS_SUBMITURB:
            if (usb.scenario == INTERRUPTED && !usb.interrupted) {
                usb.interrupted = true;
                errno = EINTR;
                return -1;
            }
            if ((usb.scenario == START_FAIL && usb.submits == 3) ||
                (usb.scenario == OUT_RESUBMIT_FAIL && usb.submits == OUT_URB_COUNT)) {
                errno = ENOSPC;
                return -1;
            }
            assert(usb.queued < OUT_URB_COUNT + FB_URB_COUNT);
            usb.queue[usb.queued++] = data;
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
                    (usb.scenario == FLUSH_CLEARS_QUEUE && usb.alt_starts == 1) ||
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

static const struct JNINativeInterface_ jni = {
    .GetDirectBufferAddress = get_direct_data,
    .GetDirectBufferCapacity = get_direct_capacity,
    .GetArrayLength = get_array_length,
    .SetLongArrayRegion = set_long_array,
};
static JNIEnv env = &jni;

#define USB_NATIVE(name) Java_com_leyu_melora_playback_usb_NativeUsbAudio_##name

static jlong open_stream(Scenario scenario, int rate, int subslot, DsdOutputMode dsd) {
    memset(&usb, 0, sizeof(usb));
    atomic_init(&usb.carry_seen, false);
    usb.scenario = scenario;
    const jlong handle = USB_NATIVE(nativeOpenStream)(
        NULL, NULL, 999, 2, 0, 1, 1, 9, 1, 512, 1,
        scenario == FEEDBACK_ONLY ? 0x81 : 0, 4, 2, subslot, rate, MIN_RING_BYTES, dsd);
    if (!handle) {
        assert(scenario == CLOCK_MISMATCH || (scenario == CLOCK_UNKNOWN && dsd != DSD_OUT_PCM_FALLBACK));
        return 0;
    }
    usb.stream = (UsbAudioStream *)(intptr_t)handle;
    return handle;
}

static int write_stream(jlong handle, Buffer *input, int offset) {
    return USB_NATIVE(nativeWrite)(&env, NULL, handle, (jobject)input, offset, (jint)input->length - offset);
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
    assert(usb.queued == 0 && usb.bytes == input.length);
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
    assert(usb.stream->dsd_packer.carry_frames == 1 && usb.queued == 0);
    USB_NATIVE(nativeSignalEndOfStream)(NULL, NULL, handle);
    usb.scenario = RUN;
    assert(USB_NATIVE(nativeStartStream)(NULL, NULL, handle));
    wait_for_playout(2049);
    assert(atomic_load(&usb.stream->frames_written) == 2049);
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
    assert(USB_NATIVE(nativeCloseStream)(NULL, NULL, handle, JNI_FALSE));
    assert(usb.queued == 0 && usb.bytes == sizeof(data));
    puts("USB flush: restarted and played only the post-seek samples");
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
    printf("%s: errno=%d, writes rejected, URB cleanup verified\n", case_name, expected_error);
}

int main(void) {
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
    transport_failure("Flush restart failure", FLUSH_RESTART_FAIL, EINVAL, false);
    transport_failure("Device removed", PULL_DEVICE, ENODEV, false);
    transport_failure("No OUT completions with feedback", FEEDBACK_ONLY, ETIMEDOUT, false);
    transport_failure("Pause drain deadline", FEEDBACK_ONLY, ETIMEDOUT, true);
    transport_failure("Unreaped URBs", REAP_LOST, EIO, false);
    return 0;
}
