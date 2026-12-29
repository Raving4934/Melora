#define _GNU_SOURCE
#include "dsd_packer.h"
#include "uac_core.h"

#include <android/log.h>
#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <time.h>
#include <unistd.h>

#ifndef USBDEVFS_GET_SPEED
#define USBDEVFS_GET_SPEED _IO('U', 31)
#endif

#define LOG_TAG "MeloraUsbAudio"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

enum {
    REQ_TYPE_CLASS_IF_OUT = 0x21,
    REQ_TYPE_CLASS_IF_IN = 0xA1,
    REQ_TYPE_CLASS_EP_OUT = 0x22,
    REQ_TYPE_CLASS_EP_IN = 0xA2,

    UAC2_CUR = 0x01,
    UAC2_RANGE = 0x02,

    UAC1_SET_CUR = 0x01,
    UAC1_GET_CUR = 0x81,
    UAC1_GET_MIN = 0x82,
    UAC1_GET_MAX = 0x83,
    UAC1_GET_RES = 0x84,

    CS_SAM_FREQ = 0x01,
    CX_CLOCK_SELECTOR = 0x01,
    FU_MUTE = 0x01,
    FU_VOLUME = 0x02,
    EP_SAM_FREQ = 0x01,

    OUT_URB_COUNT = 8,
    FB_URB_COUNT = 2,
    MAX_PKTS_PER_URB = 16,
    MIN_RING_BYTES = 65536,
    MAX_RING_BYTES = 2097152,
    HEADER_INTS = 5,
    ALT_ENTRY_INTS = 17 + UAC_MAX_DISCRETE_RATES,
    OUT_PROGRESS_TIMEOUT_MS = 300,
    FEATURE_CTRL_TIMEOUT_MS = 500,
    // 异常关流最多发 12 笔控制请求，超时预算共 300ms。
    FAULT_RESTORE_CTRL_TIMEOUT_MS = 25,
    UNITY_GAIN_Q15 = 32768,
};

static int64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000LL + ts.tv_nsec / 1000000LL;
}

static uint32_t read_u32_le(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static int16_t read_i16_le(const uint8_t *p) {
    return (int16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

static void write_u16_le(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFFu);
    p[1] = (uint8_t)((v >> 8) & 0xFFu);
}

static void write_u32_le(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFFu);
    p[1] = (uint8_t)((v >> 8) & 0xFFu);
    p[2] = (uint8_t)((v >> 16) & 0xFFu);
    p[3] = (uint8_t)((v >> 24) & 0xFFu);
}

static int usbfs_ioctl(int fd, unsigned long op, void *arg) {
    int rc;
    do {
        rc = ioctl(fd, op, arg);
    } while (rc < 0 && errno == EINTR);
    return rc;
}

static int usb_ctrl(int fd, uint8_t req_type, uint8_t req, uint16_t val, uint16_t idx, void *data, uint16_t len, uint32_t timeout_ms) {
    struct usbdevfs_ctrltransfer ct = {
        .bRequestType = req_type, .bRequest = req, .wValue = val, .wIndex = idx,
        .wLength = len, .timeout = timeout_ms, .data = data,
    };
    return usbfs_ioctl(fd, USBDEVFS_CONTROL, &ct);
}

static uint16_t entity_index(int ac_iface, int entity) {
    return (uint16_t)(((uint32_t)entity << 8) | ((uint32_t)ac_iface & 0xffu));
}

static int read_clock_pin(int fd, uint16_t index) {
    uint8_t pin = 0;
    return usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC2_CUR, CX_CLOCK_SELECTOR << 8, index, &pin, 1, 1000) == 1 ? pin : 0;
}

static bool clock_selected(int fd, uint16_t selector_index, uint32_t pins) {
    if (!selector_index) return true;
    int pin = read_clock_pin(fd, selector_index);
    return pin > 0 && pin <= UAC_MAX_SELECTOR_INPUTS && (pins & (1u << (pin - 1)));
}

static uint32_t read_sample_rate(int fd, int uac_version, uint16_t index) {
    const bool uac2 = uac_version == 2;
    const uint16_t bytes = uac2 ? 4 : 3;
    uint8_t rb[4] = {0};
    return usb_ctrl(fd, uac2 ? REQ_TYPE_CLASS_IF_IN : REQ_TYPE_CLASS_EP_IN, uac2 ? UAC2_CUR : UAC1_GET_CUR,
        (uac2 ? CS_SAM_FREQ : EP_SAM_FREQ) << 8, index, rb, bytes, 1000) == bytes ? read_u32_le(rb) : 0;
}

static int usb_set_interface(int fd, uint32_t iface, uint32_t alt) {
    struct usbdevfs_setinterface si = { .interface = iface, .altsetting = alt };
    return usbfs_ioctl(fd, USBDEVFS_SETINTERFACE, &si);
}

static int get_bus_speed(int fd) {
    int rc = ioctl(fd, USBDEVFS_GET_SPEED);
    return rc < 0 ? -errno : rc;
}

static bool is_hs_speed(int speed, int uac_version) {
    return speed > 0 ? speed >= 3 : uac_version == 2;
}

static int cmp_u32(const void *a, const void *b) {
    uint32_t x = *(const uint32_t *)a;
    uint32_t y = *(const uint32_t *)b;
    return (x > y) - (x < y);
}

typedef enum {
    IO_PLAY,
    IO_DRAIN,
    IO_CANCEL,
} UsbIoRequest;

typedef struct {
    struct usbdevfs_urb *urb;
    uint8_t *buf;
    size_t buf_cap;
    int pkts;
    uint32_t frames_sent;
    bool in_flight;
} UrbSlot;

typedef struct {
    pthread_mutex_t state_lock;
    int fd;
    int as_iface;
    int alt_setting;
    uint8_t ep_addr;
    int ep_mps;
    uint8_t fb_ep_addr;
    int fb_mps;
    int subslot_size;
    int frame_bytes;
    int sample_rate;
    uint32_t readback_rate;
    int uac_version;
    uint16_t rate_index;
    uint16_t selector_index;
    uint32_t selector_pins;
    bool is_hs;
    int pkts_per_urb;
    bool use_fb;

    UacPacer pacer;
    UacRing ring;
    DsdOutputMode dsd_mode;
    DsdPacker dsd_packer;
    uint8_t *dsd_read_buf;
    size_t dsd_read_cap;
    uint32_t dsd_preroll_frames;
    _Atomic bool dsd_eos;
    _Atomic uint64_t dsd_bytes_written;
    UrbSlot out_slots[OUT_URB_COUNT];
    UrbSlot fb_slots[FB_URB_COUNT];

    enum { ALT_IDLE, ALT_STREAMING, ALT_UNCONFIRMED } alt_state;
    bool running;
    pthread_t io_thread;
    _Atomic UsbIoRequest io_request;
    _Atomic bool aborted;

    _Atomic uint64_t frames_written;
    _Atomic uint64_t frames_played;
    _Atomic uint64_t urb_completed;
    _Atomic uint64_t urb_errors;
    _Atomic uint64_t pkt_errors;
    _Atomic int last_errno;
    _Atomic int32_t sw_gain_q15;
} UsbAudioStream;

static bool allocate_slots(UrbSlot *slots, int count, int packets, size_t capacity) {
    for (int i = 0; i < count; i++) {
        UrbSlot *slot = &slots[i];
        slot->pkts = packets;
        slot->buf_cap = capacity;
        slot->urb = calloc(1, sizeof(*slot->urb) + (size_t)packets * sizeof(struct usbdevfs_iso_packet_desc));
        slot->buf = calloc(1, capacity);
        if (!slot->urb || !slot->buf) return false;
    }
    return true;
}

static void free_stream(UsbAudioStream *st) {
    for (int i = 0; i < OUT_URB_COUNT; i++) {
        free(st->out_slots[i].urb);
        free(st->out_slots[i].buf);
    }
    for (int i = 0; i < FB_URB_COUNT; i++) {
        free(st->fb_slots[i].urb);
        free(st->fb_slots[i].buf);
    }
    free(st->dsd_read_buf);
    uac_ring_destroy(&st->ring);
    pthread_mutex_destroy(&st->state_lock);
    free(st);
}

static void fill_out_urb(UsbAudioStream *st, UrbSlot *s) {
    memset(s->urb, 0, sizeof(struct usbdevfs_urb) + (size_t)s->pkts * sizeof(struct usbdevfs_iso_packet_desc));
    uint32_t total_frames = 0;
    size_t total_bytes = 0;
    for (int i = 0; i < s->pkts; i++) {
        uint32_t frames = uac_pacer_next_frames(&st->pacer);
        size_t len = (size_t)frames * (size_t)st->frame_bytes;
        if (len > (size_t)st->ep_mps) len = (size_t)st->ep_mps;
        if (total_bytes + len > s->buf_cap) {
            len = ((s->buf_cap - total_bytes) / (size_t)st->frame_bytes) * (size_t)st->frame_bytes;
        }
        s->urb->iso_frame_desc[i].length = (unsigned int)len;
        total_bytes += len;
        total_frames += (uint32_t)(len / (size_t)st->frame_bytes);
    }

    if (st->dsd_mode == DSD_OUT_PCM_FALLBACK) {
        size_t read_len = (total_bytes / (size_t)st->frame_bytes) * (size_t)st->frame_bytes;
        size_t got = uac_ring_read(&st->ring, s->buf, read_len);
        if (got < total_bytes) memset(s->buf + got, 0, total_bytes - got);
        s->frames_sent = (uint32_t)(got / (size_t)st->frame_bytes);
    } else {
        /* DSD streams MUST NEVER receive 0x00 fill (full-scale negative DC). */
        size_t out_fb = dsd_packer_frame_bytes(st->dsd_mode);
        size_t in_per_out = dsd_packer_input_frames_per_out(st->dsd_mode);
        size_t rem_frames = total_frames;
        size_t written = 0;
        uint32_t audio_frames = 0;

        if (st->dsd_preroll_frames > 0) {
            size_t pre = rem_frames < st->dsd_preroll_frames ? rem_frames : st->dsd_preroll_frames;
            written += dsd_packer_emit_silence(&st->dsd_packer, pre, s->buf + written, total_bytes - written);
            st->dsd_preroll_frames -= (uint32_t)pre;
            rem_frames -= pre;
        }
        while (rem_frames > 0 && st->dsd_read_buf != NULL && out_fb > 0 && in_per_out > 0) {
            size_t need_in_frames = rem_frames * in_per_out;
            if (st->dsd_packer.carry_frames >= need_in_frames) {
                need_in_frames = 0;
            } else {
                need_in_frames -= st->dsd_packer.carry_frames;
            }
            size_t need_in_bytes = need_in_frames * 2u;
            if (need_in_bytes > st->dsd_read_cap) need_in_bytes = st->dsd_read_cap;
            need_in_bytes &= ~(size_t)1u;
            size_t got = need_in_bytes > 0 ? uac_ring_read(&st->ring, st->dsd_read_buf, need_in_bytes) : 0;
            if (got == 0) {
                if (atomic_load_explicit(&st->dsd_eos, memory_order_acquire) && st->dsd_packer.carry_frames > 0) {
                    size_t flushed = dsd_packer_flush(&st->dsd_packer, s->buf + written, rem_frames * out_fb);
                    if (flushed > 0) {
                        size_t nf = flushed / out_fb;
                        written += flushed;
                        audio_frames += (uint32_t)nf;
                        rem_frames -= nf;
                    }
                }
                break;
            }
            size_t consumed = 0;
            size_t packed = dsd_packer_pack(
                &st->dsd_packer, st->dsd_read_buf, got, &consumed, s->buf + written, rem_frames * out_fb);
            if (packed == 0) break;
            size_t nf = packed / out_fb;
            written += packed;
            audio_frames += (uint32_t)nf;
            rem_frames -= nf;
        }
        if (rem_frames > 0) {
            dsd_packer_emit_silence(&st->dsd_packer, rem_frames, s->buf + written, total_bytes - written);
        }
        s->frames_sent = audio_frames;
    }

    s->urb->type = USBDEVFS_URB_TYPE_ISO;
    s->urb->endpoint = st->ep_addr;
    s->urb->flags = USBDEVFS_URB_ISO_ASAP;
    s->urb->buffer = s->buf;
    s->urb->buffer_length = (int)total_bytes;
    s->urb->number_of_packets = s->pkts;
    s->urb->usercontext = s;
}

static void fill_fb_urb(UsbAudioStream *st, UrbSlot *s) {
    memset(s->urb, 0, sizeof(struct usbdevfs_urb) + (size_t)s->pkts * sizeof(struct usbdevfs_iso_packet_desc));
    s->urb->iso_frame_desc[0].length = (unsigned int)st->fb_mps;
    s->urb->type = USBDEVFS_URB_TYPE_ISO;
    s->urb->endpoint = st->fb_ep_addr;
    s->urb->flags = USBDEVFS_URB_ISO_ASAP;
    s->urb->buffer = s->buf;
    s->urb->buffer_length = st->fb_mps;
    s->urb->number_of_packets = 1;
    s->urb->usercontext = s;
}

static bool fail_stream(UsbAudioStream *st, int error, const char *operation) {
    int success = 0;
    if (atomic_compare_exchange_strong(&st->last_errno, &success, error)) {
        LOGW("%s failed errno=%d", operation, error);
    }
    return false;
}

static void scale_pcm(uint8_t *buf, size_t len, int subslot, int32_t gain) {
    if (gain == 0) {
        memset(buf, 0, len);
        return;
    }
    // The gain is in [0, 1). A signed sample scaled in int64_t always fits
    // back into its original container. Keep the original Q15 rounding.
    switch (subslot) {
        case 2:
            for (size_t i = 0; i < len; i += 2) {
                int32_t sample = read_i16_le(buf + i);
                write_u16_le(buf + i, (uint16_t)(((int64_t)sample * gain) >> 15));
            }
            break;
        case 3:
            for (size_t i = 0; i < len; i += 3) {
                int32_t sample = (int32_t)buf[i] | ((int32_t)buf[i + 1] << 8) | ((int32_t)buf[i + 2] << 16);
                sample = (sample ^ 0x800000) - 0x800000;
                uint32_t scaled = (uint32_t)(((int64_t)sample * gain) >> 15);
                buf[i] = (uint8_t)scaled;
                buf[i + 1] = (uint8_t)(scaled >> 8);
                buf[i + 2] = (uint8_t)(scaled >> 16);
            }
            break;
        case 4:
            for (size_t i = 0; i < len; i += 4) {
                int32_t sample = (int32_t)read_u32_le(buf + i);
                write_u32_le(buf + i, (uint32_t)(((int64_t)sample * gain) >> 15));
            }
            break;
    }
}

static bool submit_next(UsbAudioStream *st, UrbSlot *slot, bool feedback) {
    if (feedback) {
        fill_fb_urb(st, slot);
    } else {
        const uint8_t marker = st->dsd_packer.marker_phase;
        fill_out_urb(st, slot);
        const int32_t gain = atomic_load_explicit(&st->sw_gain_q15, memory_order_acquire);
        if (gain != UNITY_GAIN_Q15) {
            if (st->dsd_mode == DSD_OUT_PCM_FALLBACK) {
                scale_pcm(slot->buf, (size_t)slot->frames_sent * st->frame_bytes, st->subslot_size, gain);
            } else {
                // Keep timing and DoP marker phase. Mute the entire transfer as
                // well as any partial raw frame left for the next transfer.
                DsdPacker silence = {.mode = st->dsd_mode, .marker_phase = marker};
                size_t length = (size_t)slot->urb->buffer_length;
                dsd_packer_emit_silence(&silence, length / st->frame_bytes, slot->buf, length);
                memset(st->dsd_packer.carry, DSD_SILENCE_BYTE, (size_t)st->dsd_packer.carry_frames * 2u);
            }
        }
    }
    // A layout change can invalidate a filled packet, even during initial priming.
    if (atomic_load(&st->aborted)) return false;
    if (usbfs_ioctl(st->fd, USBDEVFS_SUBMITURB, slot->urb) < 0) {
        const int error = errno;
        atomic_fetch_add(&st->urb_errors, 1);
        return fail_stream(st, error, "SUBMITURB");
    }
    slot->in_flight = true;
    return true;
}

static int cancel_slots(UsbAudioStream *st, UrbSlot *slots, int count) {
    int pending = 0;
    for (int i = 0; i < count; i++) {
        if (!slots[i].in_flight) continue;
        pending++;
        if (usbfs_ioctl(st->fd, USBDEVFS_DISCARDURB, slots[i].urb) < 0 && errno != EINVAL) {
            fail_stream(st, errno, "DISCARDURB");
        }
    }
    return pending;
}

static bool select_alt(UsbAudioStream *st, bool streaming) {
    if (usb_set_interface(st->fd, st->as_iface, streaming ? st->alt_setting : 0) < 0) {
        if (!streaming || errno == ETIMEDOUT) st->alt_state = ALT_UNCONFIRMED;
        return fail_stream(st, errno, streaming ? "SET_INTERFACE(alt)" : "SET_INTERFACE(0)");
    }
    st->alt_state = streaming ? ALT_STREAMING : ALT_IDLE;
    return true;
}

static void end_transfers(UsbAudioStream *st) {
    // DISCARDURB waits for cancellation. EINVAL means the completion may
    // already be queued. Always reap those completions before reusing the fd.
    int pending = cancel_slots(st, st->out_slots, OUT_URB_COUNT);
    pending += cancel_slots(st, st->fb_slots, FB_URB_COUNT);
    while (pending-- > 0) {
        struct usbdevfs_urb *completed = NULL;
        if (usbfs_ioctl(st->fd, USBDEVFS_REAPURBNDELAY, &completed) < 0) {
            fail_stream(st, errno, "REAP canceled URB");
            break;
        }
        ((UrbSlot *)completed->usercontext)->in_flight = false;
    }
    // 同一 PCM 流暂停和定位只回收传输，避免 DAC 在连续切换接口时超时。
    // IO 线程退出后，控制线程通过 pthread_join 接管接口状态。
    if (st->dsd_mode != DSD_OUT_PCM_FALLBACK || atomic_load(&st->last_errno) || atomic_load(&st->aborted)) {
        select_alt(st, false);
    }
}

static bool complete_out_urb(UsbAudioStream *st, UrbSlot *slot) {
    const struct usbdevfs_urb *urb = slot->urb;
    int error = -urb->status;
    atomic_fetch_add(&st->urb_completed, 1);
    if (error) atomic_fetch_add(&st->urb_errors, 1);
    for (int i = 0; i < urb->number_of_packets; i++) {
        const struct usbdevfs_iso_packet_desc *packet = &urb->iso_frame_desc[i];
        if (packet->status || packet->actual_length != packet->length) {
            atomic_fetch_add(&st->pkt_errors, 1);
            if (!error) error = packet->status ? -(int)packet->status : EIO;
        }
    }
    if (error) return fail_stream(st, error, "USB audio OUT");
    atomic_fetch_add(&st->frames_played, slot->frames_sent);
    return true;
}

static void *io_thread_main(void *arg) {
    UsbAudioStream *st = (UsbAudioStream *)arg;
    setpriority(PRIO_PROCESS, 0, -19);
    int out_pending = OUT_URB_COUNT;
    int64_t deadline = now_ms() + OUT_PROGRESS_TIMEOUT_MS;
    int64_t drain_deadline = 0;

    while (out_pending > 0) {
        UsbIoRequest request = atomic_load(&st->io_request);
        if (request == IO_CANCEL || atomic_load(&st->aborted)) break;
        const int64_t now = now_ms();
        if (request == IO_DRAIN && !drain_deadline) drain_deadline = now + OUT_PROGRESS_TIMEOUT_MS;
        const int64_t until = drain_deadline ? drain_deadline : deadline;
        if (now >= until) {
            fail_stream(st, ETIMEDOUT, "USB audio OUT progress");
            break;
        }

        struct usbdevfs_urb *completed = NULL;
        if (usbfs_ioctl(st->fd, USBDEVFS_REAPURBNDELAY, &completed) < 0) {
            if (errno != EAGAIN) {
                fail_stream(st, errno, "REAPURBNDELAY");
                break;
            }
            // Check for stop requests even when the device stops completing URBs.
            const int timeout = (int)(until - now);
            struct pollfd pfd = { .fd = st->fd, .events = POLLOUT, .revents = 0 };
            const int rc = poll(&pfd, 1, timeout < 50 ? timeout : 50);
            if (rc < 0 && errno != EINTR) {
                fail_stream(st, errno, "USB poll");
                break;
            }
            if (rc > 0 && (pfd.revents & (POLLERR | POLLHUP | POLLNVAL))) {
                fail_stream(st, ENODEV, "USB poll");
                break;
            }
            continue;
        }

        UrbSlot *slot = completed->usercontext;
        slot->in_flight = false;
        const bool feedback = (completed->endpoint & 0x80u) != 0;
        if (!feedback) {
            out_pending--;
            if (!complete_out_urb(st, slot)) break;
            deadline = now_ms() + OUT_PROGRESS_TIMEOUT_MS;
        } else if (completed->status == 0 && completed->iso_frame_desc[0].status == 0 &&
            completed->iso_frame_desc[0].actual_length >= 3) {
            uac_pacer_update_feedback(
                &st->pacer, slot->buf, completed->iso_frame_desc[0].actual_length, st->is_hs);
        }
        if (atomic_load(&st->io_request) == IO_PLAY) {
            if (!submit_next(st, slot, feedback)) break;
            if (!feedback) out_pending++;
        }
    }

    end_transfers(st);
    return NULL;
}

static bool start_locked(UsbAudioStream *st, useconds_t settle_time) {
    if (atomic_load(&st->last_errno) || atomic_load(&st->aborted)) return false;
    if (st->running) return true;
    if (st->alt_state == ALT_IDLE) {
        if (!select_alt(st, true)) return false;
        usleep(settle_time);
    }
    // 即使复用接口，启动前仍须确认时钟源和直通载波。
    bool ready = !atomic_load(&st->aborted);
    if (ready && !clock_selected(st->fd, st->selector_index, st->selector_pins)) {
        ready = fail_stream(st, EIO, "USB clock source changed");
    }
    if (ready && st->dsd_mode != DSD_OUT_PCM_FALLBACK &&
        read_sample_rate(st->fd, st->uac_version, st->rate_index) != (uint32_t)st->sample_rate) {
        ready = fail_stream(st, EIO, "USB DSD carrier rate unconfirmed");
    }
    uac_pacer_init(&st->pacer, (uint32_t)st->sample_rate, st->pacer.packets_per_sec,
        (uint32_t)(st->ep_mps / st->frame_bytes));
    // DoP needs fresh lock time when the endpoint restarts. Keep its pending
    // raw data and EOS across a pause, including an incomplete last frame.
    if (st->dsd_mode != DSD_OUT_PCM_FALLBACK) st->dsd_preroll_frames = (uint32_t)(st->sample_rate / 40);
    for (int i = 0; i < OUT_URB_COUNT && ready; i++) ready = submit_next(st, &st->out_slots[i], false);
    for (int i = 0; st->use_fb && i < FB_URB_COUNT && ready; i++) ready = submit_next(st, &st->fb_slots[i], true);
    if (ready) {
        atomic_store(&st->io_request, IO_PLAY);
        const int error = pthread_create(&st->io_thread, NULL, io_thread_main, st);
        if (error == 0) {
            st->running = true;
            return true;
        }
        fail_stream(st, error, "pthread_create");
    }
    end_transfers(st);
    return false;
}

static void stop_locked(UsbAudioStream *st, UsbIoRequest request) {
    if (!st->running) return;
    atomic_store(&st->io_request, request);
    pthread_join(st->io_thread, NULL);
    st->running = false;
}

static const uint32_t std_rates[] = {
    8000, 11025, 16000, 22050, 32000, 44100, 48000, 64000,
    88200, 96000, 176400, 192000, 352800, 384000, 705600, 768000
};

// One descriptor pass, including the rate list (UAC1) or selector pins (UAC2).
JNIEXPORT jintArray JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeParseDescriptor(
    JNIEnv *env, jobject thiz, jbyteArray raw_desc) {
    (void)thiz;
    if (!raw_desc) return NULL;
    jsize len = (*env)->GetArrayLength(env, raw_desc);
    jbyte *bytes = (*env)->GetByteArrayElements(env, raw_desc, NULL);
    if (!bytes) return NULL;
    UacDeviceInfo info;
    int rc = uac_parse_descriptors((const uint8_t *)bytes, (size_t)len, &info);
    (*env)->ReleaseByteArrayElements(env, raw_desc, bytes, JNI_ABORT);
    if (rc != 0) return NULL;

    _Static_assert(UAC_MAX_SELECTOR_INPUTS <= UAC_MAX_DISCRETE_RATES, "selector table");
    _Static_assert(sizeof(std_rates) / sizeof(*std_rates) <= UAC_MAX_DISCRETE_RATES, "rate table");
    jint values[HEADER_INTS + UAC_MAX_ALT_SETTINGS * ALT_ENTRY_INTS] = {
        info.uac_version, info.vendor_id, info.product_id, info.ac_iface, info.resolved_feature_id,
    };
    for (uint8_t i = 0; i < info.num_alts; i++) {
        const UacAltSetting *a = &info.alts[i];
        jint *e = values + HEADER_INTS + (size_t)i * ALT_ENTRY_INTS;
        e[0] = a->iface_num;
        e[1] = a->alt_setting;
        e[2] = a->uac_version;
        e[3] = (jint)a->format_flags;
        e[4] = a->channels;
        e[5] = a->subslot_size;
        e[6] = a->bit_resolution;
        e[7] = a->ep_addr;
        e[8] = a->ep_sync_type;
        e[9] = a->ep_max_packet_size;
        e[10] = a->ep_interval;
        e[11] = a->fb_ep_addr;
        e[12] = a->fb_max_packet_size;
        e[13] = a->clock_id;
        e[ALT_ENTRY_INTS - 1] = a->uac_version == 1 && a->ep_freq_control;
        if (a->selector_index >= 0) {
            const UacClockSelector *selector = &info.selectors[a->selector_index];
            e[14] = selector->clock_id;
            e[15] = selector->num_inputs;
            for (int k = 0; k < selector->num_inputs; k++) e[16 + k] = selector->source_ids[k];
        } else if (a->has_continuous_rate) {
            for (size_t k = 0; k < sizeof(std_rates) / sizeof(*std_rates); k++) {
                const uint32_t r = std_rates[k];
                if (r >= a->rate_min && r <= a->rate_max) e[16 + e[15]++] = (jint)r;
            }
        } else {
            e[15] = a->num_rates;
            for (int k = 0; k < a->num_rates; k++) e[16 + k] = (jint)a->rates[k];
        }
    }
    const jsize total = HEADER_INTS + info.num_alts * ALT_ENTRY_INTS;
    jintArray arr = (*env)->NewIntArray(env, total);
    if (arr) (*env)->SetIntArrayRegion(env, arr, 0, total, values);
    return arr;
}

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeClockPin(
    JNIEnv *env, jobject thiz, jint fd, jint ac_iface, jint selector_id) {
    (void)env;
    (void)thiz;
    return read_clock_pin(fd, entity_index(ac_iface, selector_id));
}

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeGetBusSpeed(
    JNIEnv *env, jobject thiz, jint fd) {
    (void)env;
    (void)thiz;
    return get_bus_speed(fd);
}

JNIEXPORT jintArray JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeQueryClockRates(
    JNIEnv *env, jobject thiz, jint fd, jint ac_iface, jint clock_id) {
    (void)thiz;
    uint8_t hdr[2] = {0};
    uint16_t wValue = (uint16_t)(CS_SAM_FREQ << 8);
    uint16_t wIndex = entity_index(ac_iface, clock_id);
    if (usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC2_RANGE, wValue, wIndex, hdr, 2, 1000) < 2) {
        // A fixed source may only implement GET_CUR.
        const jint rate = (jint)read_sample_rate(fd, 2, wIndex);
        jintArray current = (*env)->NewIntArray(env, rate > 0 ? 1 : 0);
        if (current && rate > 0) (*env)->SetIntArrayRegion(env, current, 0, 1, &rate);
        return current;
    }
    uint16_t n = (uint16_t)hdr[0] | ((uint16_t)hdr[1] << 8);
    if (n == 0 || n > 64) return (*env)->NewIntArray(env, 0);
    uint16_t total = (uint16_t)(2 + 12 * n);
    uint8_t *buf = (uint8_t *)calloc(1, total);
    if (!buf) return (*env)->NewIntArray(env, 0);
    if (usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC2_RANGE, wValue, wIndex, buf, total, 1000) < (int)total) {
        free(buf);
        return (*env)->NewIntArray(env, 0);
    }

    uint32_t found[64];
    size_t nf = 0;
    for (uint16_t i = 0; i < n; i++) {
        uint32_t dmin = read_u32_le(buf + 2 + i * 12);
        uint32_t dmax = read_u32_le(buf + 2 + i * 12 + 4);
        uint32_t dres = read_u32_le(buf + 2 + i * 12 + 8);
        if (dmin == dmax || dres == 0) {
            bool dup = false;
            for (size_t j = 0; j < nf; j++) if (found[j] == dmin) { dup = true; break; }
            if (!dup && nf < 64) found[nf++] = dmin;
        } else {
            for (size_t s = 0; s < sizeof(std_rates) / sizeof(std_rates[0]); s++) {
                uint32_t r = std_rates[s];
                if (r >= dmin && r <= dmax && ((r - dmin) % dres) == 0) {
                    bool dup = false;
                    for (size_t j = 0; j < nf; j++) if (found[j] == r) { dup = true; break; }
                    if (!dup && nf < 64) found[nf++] = r;
                }
            }
        }
    }
    free(buf);
    qsort(found, nf, sizeof(uint32_t), cmp_u32);
    jintArray out = (*env)->NewIntArray(env, (jsize)nf);
    if (out && nf > 0) {
        jint tmp[64];
        for (size_t i = 0; i < nf; i++) tmp[i] = (jint)found[i];
        (*env)->SetIntArrayRegion(env, out, 0, (jsize)nf, tmp);
    }
    return out;
}

static bool query_volume_range(int fd, int uac_version, uint16_t index, uint16_t value, int16_t range[3]) {
    if (uac_version == 2) {
        uint8_t buf[8];
        if (usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC2_RANGE, value, index, buf, sizeof(buf), 500) != sizeof(buf) ||
            (buf[0] == 0 && buf[1] == 0)) return false;
        for (int i = 0; i < 3; i++) range[i] = read_i16_le(buf + 2 * (i + 1));
    } else {
        const uint8_t requests[] = { UAC1_GET_MIN, UAC1_GET_MAX, UAC1_GET_RES };
        for (int i = 0; i < 3; i++) {
            uint8_t buf[2];
            if (usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, requests[i], value, index, buf, sizeof(buf), 500) != sizeof(buf))
                return false;
            range[i] = read_i16_le(buf);
        }
    }
    const int span = range[1] - range[0];
    return span > 0 && range[2] >= 0 && range[2] <= span;
}

// Feature Unit 当前值：静音是单字节，音量是有符号的 1/256 dB。
static bool read_feature(int fd, int version, uint16_t index, int selector, int ch, int *value, uint32_t timeout_ms) {
    const uint8_t request = version == 2 ? UAC2_CUR : UAC1_GET_CUR;
    const uint16_t size = selector == FU_MUTE ? 1 : 2;
    uint8_t data[2];
    if (usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, request, (selector << 8) | ch, index, data, size, timeout_ms) != size)
        return false;
    *value = size == 1 ? data[0] : read_i16_le(data);
    return true;
}

static bool write_feature(int fd, int version, uint16_t index, int selector, int ch, int value, uint32_t timeout_ms) {
    const uint8_t request = version == 2 ? UAC2_CUR : UAC1_SET_CUR;
    const uint16_t size = selector == FU_MUTE ? 1 : 2;
    uint8_t data[2];
    write_u16_le(data, (uint16_t)value);
    return usb_ctrl(fd, REQ_TYPE_CLASS_IF_OUT, request, (selector << 8) | ch, index, data, size, timeout_ms) == size;
}

JNIEXPORT jintArray JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeQueryVolume(
    JNIEnv *env, jobject thiz, jint fd, jint uac_version, jint ac_iface, jint feature_id) {
    (void)thiz;
    jint vals[8] = {0};
    if (feature_id >= 0) {
        const uint16_t index = entity_index(ac_iface, feature_id);
        // 优先主音量。独立声道必须都能读回，避免接管后无法恢复原来的左右平衡。
        for (int ch = 0; ch <= 1; ch++) {
            int left, right;
            int16_t range[3];
            if (!read_feature(fd, uac_version, index, FU_VOLUME, ch, &left, FEATURE_CTRL_TIMEOUT_MS) ||
                !query_volume_range(fd, uac_version, index, (FU_VOLUME << 8) | ch, range)) continue;
            if (ch && !read_feature(fd, uac_version, index, FU_VOLUME, 2, &right, FEATURE_CTRL_TIMEOUT_MS)) continue;
            vals[0] = 1;
            vals[1] = ch;
            vals[2] = left;
            vals[3] = range[0];
            vals[4] = range[1];
            vals[5] = range[2] > 0 ? range[2] : 128;
            vals[7] = ch ? right : left;
            break;
        }
        for (int ch = 0; ch <= 2; ch++) {
            int mute;
            if (read_feature(fd, uac_version, index, FU_MUTE, ch, &mute, FEATURE_CTRL_TIMEOUT_MS) && mute)
                vals[6] |= 1 << ch;
        }
    }
    jintArray arr = (*env)->NewIntArray(env, 8);
    if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 8, vals);
    return arr;
}

JNIEXPORT jboolean JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeSetVolume(
    JNIEnv *env, jobject thiz, jint fd, jint uac_version, jint ac_iface, jint feature_id,
    jint channel, jint vol_q8, jint previous_q8) {
    (void)env;
    (void)thiz;
    if (feature_id < 0 || channel < 0 || channel > 1 || vol_q8 < INT16_MIN || vol_q8 > INT16_MAX) return JNI_FALSE;
    const uint16_t index = entity_index(ac_iface, feature_id);
    if (!write_feature(fd, uac_version, index, FU_VOLUME, channel, vol_q8, FEATURE_CTRL_TIMEOUT_MS)) return JNI_FALSE;
    if (!channel || write_feature(fd, uac_version, index, FU_VOLUME, 2, vol_q8, FEATURE_CTRL_TIMEOUT_MS)) return JNI_TRUE;
    // Right channel refused the change. Restore confirmed left-channel gain.
    write_feature(fd, uac_version, index, FU_VOLUME, 1, previous_q8, FEATURE_CTRL_TIMEOUT_MS);
    return JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeClearMutedChannels(
    JNIEnv *env, jobject thiz, jint fd, jint uac_version, jint ac_iface, jint feature_id, jint muted_channels) {
    (void)env;
    (void)thiz;
    if (feature_id < 0) return muted_channels;
    const uint16_t index = entity_index(ac_iface, feature_id);
    for (int ch = 0; ch <= 2; ch++) {
        const int mask = 1 << ch;
        if ((muted_channels & mask) && write_feature(fd, uac_version, index, FU_MUTE, ch, 0, FEATURE_CTRL_TIMEOUT_MS))
            muted_channels &= ~mask;
    }
    return muted_channels;
}

static bool restore_feature(int fd, int version, uint16_t index, int selector, int ch, int original,
    uint32_t timeout_ms, bool attenuation_only) {
    int actual;
    if (attenuation_only) {
        if (!read_feature(fd, version, index, selector, ch, &actual, timeout_ms) || original > actual) return false;
        if (actual == original) return true;
    }
    // 写入超时也可能已生效，或只读静音从未解除，以实际读回为准。
    write_feature(fd, version, index, selector, ch, original, timeout_ms);
    return read_feature(fd, version, index, selector, ch, &actual, timeout_ms) && actual == original;
}

JNIEXPORT jboolean JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeRestoreVolume(
    JNIEnv *env, jobject thiz, jint fd, jint version, jint ac_iface, jint feature_id,
    jint channel, jint left, jint right, jint muted_channels, jboolean attenuation_only) {
    (void)env;
    (void)thiz;
    if (fd < 0 || feature_id < 0 || channel < -1 || channel > 1) return JNI_FALSE;
    const uint16_t index = entity_index(ac_iface, feature_id);
    const uint32_t timeout_ms = attenuation_only ? FAULT_RESTORE_CTRL_TIMEOUT_MS : FEATURE_CTRL_TIMEOUT_MS;
    bool ok = true;
    for (int ch = 0; ch <= 2; ch++) {
        if (muted_channels & (1 << ch)) ok &= restore_feature(fd, version, index, FU_MUTE, ch, 1, timeout_ms, false);
    }
    if (channel >= 0) {
        // 未确认停流或静音时，仍允许恢复能安全降低的增益。
        const bool limit_gain = attenuation_only || !ok;
        ok &= restore_feature(fd, version, index, FU_VOLUME, channel, left, timeout_ms, limit_gain);
        if (channel) ok &= restore_feature(fd, version, index, FU_VOLUME, 2, right, timeout_ms, limit_gain);
    }
    return ok;
}

static size_t round_up_pow2_clamped(int requested) {
    size_t cap = (size_t)(requested > 0 ? requested : MIN_RING_BYTES);
    if (cap < MIN_RING_BYTES) cap = MIN_RING_BYTES;
    if (cap > MAX_RING_BYTES) cap = MAX_RING_BYTES;
    size_t p = MIN_RING_BYTES;
    while (p < cap && p < MAX_RING_BYTES) p <<= 1;
    return p;
}

JNIEXPORT jlong JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeOpenStream(
    JNIEnv *env, jobject thiz, jint fd, jint uac_version, jint ac_iface, jint as_iface,
    jint alt_setting, jint clock_id, jint selector_id, jint selector_pins,
    jint ep_addr, jint ep_mps, jint ep_interval, jint fixed_endpoint_rate,
    jint fb_ep_addr, jint fb_mps, jint channels, jint subslot_size, jint sample_rate,
    jint ring_bytes, jint dsd_mode_code) {
    (void)env;
    (void)thiz;
    DsdOutputMode dsd_mode = (DsdOutputMode)dsd_mode_code;
    if (dsd_mode != DSD_OUT_PCM_FALLBACK) {
        if (dsd_mode < DSD_OUT_DOP_S24_3LE || dsd_mode > DSD_OUT_NATIVE_U32_LE) return 0;
        size_t expected_fb = dsd_packer_frame_bytes(dsd_mode);
        if (channels != 2 || expected_fb == 0 || subslot_size != (int)(expected_fb / 2u)) return 0;
    }
    int frame_bytes = channels * subslot_size;
    if (fd < 0 || frame_bytes <= 0 || ep_mps < frame_bytes || sample_rate <= 0) return 0;

    int speed = get_bus_speed(fd);
    bool is_hs = is_hs_speed(speed, uac_version);
    uint32_t intv = (ep_interval > 0 && ep_interval <= 4) ? (uint32_t)ep_interval : 1u;
    uint32_t pps = (is_hs ? 8000u : 1000u) >> (intv - 1u);
    if (pps == 0) return 0;

    const bool uac2 = uac_version == 2;
    if (uac2 && (clock_id <= 0 || ac_iface < 0)) return 0;
    if (fixed_endpoint_rate && (uac2 || fixed_endpoint_rate != sample_rate || dsd_mode != DSD_OUT_PCM_FALLBACK)) {
        return 0;
    }
    const uint16_t rate_index = uac2 ? entity_index(ac_iface, clock_id) : (uint16_t)(ep_addr & 0xffu);
    const uint16_t selector_index = selector_id > 0 ? entity_index(ac_iface, selector_id) : 0;
    if (!clock_selected(fd, selector_index, (uint32_t)selector_pins)) return 0;

    if (usb_set_interface(fd, (uint32_t)as_iface, 0) < 0) {
        LOGW("SET_INTERFACE(0) failed errno=%d", errno);
        return 0;
    }

    // A UAC1 endpoint without frequency control can use its one advertised rate.
    // It supplies no clock readback for the signal display or direct DSD.
    uint32_t rb_rate = 0;
    if (!fixed_endpoint_rate) {
        uint8_t rate_buf[4];
        write_u32_le(rate_buf, (uint32_t)sample_rate);
        const uint16_t rate_bytes = uac2 ? 4 : 3;
        const bool set = usb_ctrl(fd, uac2 ? REQ_TYPE_CLASS_IF_OUT : REQ_TYPE_CLASS_EP_OUT,
            uac2 ? UAC2_CUR : UAC1_SET_CUR, (uac2 ? CS_SAM_FREQ : EP_SAM_FREQ) << 8,
            rate_index, rate_buf, rate_bytes, 1000) == rate_bytes;
        rb_rate = read_sample_rate(fd, uac_version, rate_index);
        if (!set && !rb_rate) return 0;
    }

    // PCM 设备可能只支持设置时钟。直接传输 DSD 时必须确认载波。
    if (rb_rate != (uint32_t)sample_rate && (rb_rate || dsd_mode != DSD_OUT_PCM_FALLBACK)) {
        LOGW("Clock mismatch requested=%d readback=%u", sample_rate, rb_rate);
        return 0;
    }

    UsbAudioStream *st = (UsbAudioStream *)calloc(1, sizeof(*st));
    if (!st) return 0;
    if (pthread_mutex_init(&st->state_lock, NULL) != 0) {
        free(st);
        return 0;
    }
    st->fd = fd;
    st->as_iface = as_iface;
    st->alt_setting = alt_setting;
    st->ep_addr = (uint8_t)ep_addr;
    st->ep_mps = ep_mps;
    st->fb_ep_addr = (uint8_t)fb_ep_addr;
    st->fb_mps = fb_mps;
    st->subslot_size = subslot_size;
    st->frame_bytes = frame_bytes;
    st->sample_rate = sample_rate;
    st->readback_rate = rb_rate;
    st->uac_version = uac_version;
    st->rate_index = rate_index;
    st->selector_index = selector_index;
    st->selector_pins = (uint32_t)selector_pins;
    st->is_hs = is_hs;
    st->pkts_per_urb = is_hs ? MAX_PKTS_PER_URB : 4;
    st->use_fb = fb_ep_addr != 0 && fb_mps >= 3 && fb_mps <= 64;
    st->dsd_mode = dsd_mode;
    atomic_store_explicit(&st->sw_gain_q15, UNITY_GAIN_Q15, memory_order_relaxed);

    uac_pacer_init(&st->pacer, (uint32_t)sample_rate, pps, (uint32_t)(ep_mps / frame_bytes));
    size_t ring_cap = round_up_pow2_clamped(ring_bytes);
    if (uac_ring_init(&st->ring, ring_cap) != 0) {
        free_stream(st);
        return 0;
    }

    size_t urb_cap = (size_t)st->pkts_per_urb * (size_t)ep_mps;
    if (dsd_mode != DSD_OUT_PCM_FALLBACK) {
        dsd_packer_init(&st->dsd_packer, dsd_mode);
        size_t out_fb = dsd_packer_frame_bytes(dsd_mode);
        size_t in_per_out = dsd_packer_input_frames_per_out(dsd_mode);
        st->dsd_read_cap = (urb_cap / out_fb) * in_per_out * 2u + 64u;
        st->dsd_read_buf = (uint8_t *)calloc(1, st->dsd_read_cap);
        if (!st->dsd_read_buf) {
            free_stream(st);
            return 0;
        }
    }
    if (!allocate_slots(st->out_slots, OUT_URB_COUNT, st->pkts_per_urb, urb_cap) ||
        (st->use_fb && !allocate_slots(st->fb_slots, FB_URB_COUNT, 1, (size_t)fb_mps))) {
        free_stream(st);
        return 0;
    }
    return (jlong)(intptr_t)st;
}

JNIEXPORT jboolean JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeStartStream(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st) return JNI_FALSE;
    pthread_mutex_lock(&st->state_lock);
    const bool started = start_locked(st, 30000);
    pthread_mutex_unlock(&st->state_lock);
    return started ? JNI_TRUE : JNI_FALSE;
}

// Never take state_lock here. A start or drain may be blocked while the
// owner revokes a carrier. The normal close path still joins and reaps.
JNIEXPORT void JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeAbortStream(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (st) atomic_store(&st->aborted, true);
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativePauseStream(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st) return;
    pthread_mutex_lock(&st->state_lock);
    stop_locked(st, IO_DRAIN);
    pthread_mutex_unlock(&st->state_lock);
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeSetSoftwareGain(
    JNIEnv *env, jobject thiz, jlong handle, jint gain_q15) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st) return;
    int32_t clamped = gain_q15;
    if (clamped < 0) clamped = 0;
    if (clamped > UNITY_GAIN_Q15) clamped = UNITY_GAIN_Q15;
    atomic_store_explicit(&st->sw_gain_q15, clamped, memory_order_release);
}

// The packer consumes raw bytes before the USB transfer completes. Keep that
// part of the ring reserved until the endpoint acknowledges its carrier frames.
static size_t pending_dsd_bytes(const UsbAudioStream *st) {
    const uint64_t played = atomic_load(&st->frames_played) * dsd_packer_input_frames_per_out(st->dsd_mode) * 2u;
    const uint64_t written = atomic_load(&st->dsd_bytes_written);
    return written > played ? (size_t)(written - played) : 0; // EOS can pad a partial frame.
}

JNIEXPORT jbyteArray JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeTakePendingDsd(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st || st->dsd_mode == DSD_OUT_PCM_FALLBACK) return NULL;
    // Serialized with writes and close by UsbAudioStream. Finish only in-flight
    // requests, or join the already aborted thread after a layout change.
    pthread_mutex_lock(&st->state_lock);
    stop_locked(st, IO_DRAIN);
    atomic_store(&st->aborted, true);
    pthread_mutex_unlock(&st->state_lock);
    const size_t bytes = pending_dsd_bytes(st);
    if (!bytes || atomic_load(&st->last_errno)) return NULL;
    const size_t start = (atomic_load(&st->ring.write_pos) - bytes) & st->ring.mask;
    const size_t first = bytes < st->ring.capacity - start ? bytes : st->ring.capacity - start;
    jbyteArray tail = (*env)->NewByteArray(env, (jsize)bytes);
    if (!tail) return NULL;
    (*env)->SetByteArrayRegion(env, tail, 0, (jsize)first, (const jbyte *)st->ring.data + start);
    if (first < bytes) {
        (*env)->SetByteArrayRegion(env, tail, (jsize)first, (jsize)(bytes - first), (const jbyte *)st->ring.data);
    }
    return tail;
}

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeWrite(
    JNIEnv *env, jobject thiz, jlong handle, jobject buffer, jbyteArray array, jint offset, jint length) {
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st || !buffer || offset < 0 || length < 0) return -1;
    if (atomic_load(&st->last_errno) || atomic_load(&st->aborted)) return -1;
    if (length == 0) return 0;

    jint align = st->dsd_mode != DSD_OUT_PCM_FALLBACK ? 2 : st->frame_bytes;
    jint aligned = (length / align) * align;
    if (aligned == 0) return 0;
    size_t free_bytes = st->dsd_mode == DSD_OUT_PCM_FALLBACK
        ? uac_ring_free_space(&st->ring) : st->ring.capacity - pending_dsd_bytes(st);
    size_t max_write = (free_bytes / (size_t)align) * (size_t)align;
    if (max_write == 0) return 0;
    if ((size_t)aligned > max_write) aligned = (jint)max_write;

    size_t wrote;
    if (array) {
        if ((jlong)offset + aligned > (*env)->GetArrayLength(env, array)) return -1;
        jbyte *ptr = (*env)->GetByteArrayElements(env, array, NULL);
        if (!ptr) return -1;
        wrote = uac_ring_write(&st->ring, (const uint8_t *)ptr + offset, (size_t)aligned);
        (*env)->ReleaseByteArrayElements(env, array, ptr, JNI_ABORT);
    } else {
        uint8_t *direct = (*env)->GetDirectBufferAddress(env, buffer);
        if (!direct || (jlong)offset + aligned > (*env)->GetDirectBufferCapacity(env, buffer)) return -1;
        wrote = uac_ring_write(&st->ring, direct + offset, (size_t)aligned);
    }
    if (wrote > 0) {
        if (st->dsd_mode != DSD_OUT_PCM_FALLBACK) {
            size_t in_bytes_per_out = dsd_packer_input_frames_per_out(st->dsd_mode) * 2u;
            uint64_t total_dsd = atomic_fetch_add(&st->dsd_bytes_written, (uint64_t)wrote) + (uint64_t)wrote;
            atomic_store(&st->frames_written, in_bytes_per_out > 0 ? total_dsd / in_bytes_per_out : 0);
        } else {
            atomic_fetch_add(&st->frames_written, (uint64_t)(wrote / (size_t)st->frame_bytes));
        }
    }
    return (jint)wrote;
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeSignalEndOfStream(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st) return;
    if (st->dsd_mode != DSD_OUT_PCM_FALLBACK) {
        const size_t raw_frame_bytes = dsd_packer_input_frames_per_out(st->dsd_mode) * 2u;
        const uint64_t bytes = atomic_load(&st->dsd_bytes_written);
        atomic_store(&st->frames_written, bytes / raw_frame_bytes + (bytes % raw_frame_bytes != 0));
        atomic_store_explicit(&st->dsd_eos, true, memory_order_release);
    }
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeFlush(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st) return;
    pthread_mutex_lock(&st->state_lock);
    const bool was_running = st->running;
    stop_locked(st, IO_CANCEL);
    uac_ring_reset(&st->ring);
    if (st->dsd_mode != DSD_OUT_PCM_FALLBACK) {
        dsd_packer_reset(&st->dsd_packer);
        atomic_store(&st->dsd_eos, false);
        atomic_store(&st->dsd_bytes_written, 0);
    }
    atomic_store(&st->frames_written, 0);
    atomic_store(&st->frames_played, 0);
    if (was_running) start_locked(st, 10000);
    pthread_mutex_unlock(&st->state_lock);
}

JNIEXPORT jboolean JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeGetStats(
    JNIEnv *env, jobject thiz, jlong handle, jlongArray out) {
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st || !out || (*env)->GetArrayLength(env, out) < 10) return JNI_FALSE;
    size_t unit_bytes = st->dsd_mode != DSD_OUT_PCM_FALLBACK
        ? dsd_packer_input_frames_per_out(st->dsd_mode) * 2u
        : (size_t)st->frame_bytes;
    const int error = atomic_load(&st->last_errno);
    jlong vals[10] = {
        (jlong)atomic_load(&st->frames_written),
        (jlong)atomic_load(&st->frames_played),
        (jlong)atomic_load(&st->urb_completed),
        (jlong)atomic_load(&st->urb_errors),
        (jlong)atomic_load(&st->pkt_errors),
        (jlong)atomic_load(&st->ring.underruns),
        (jlong)st->readback_rate,
        error,
        (jlong)(unit_bytes > 0 ? st->ring.capacity / unit_bytes : 0),
        (jlong)(unit_bytes > 0 ? uac_ring_available(&st->ring) / unit_bytes : 0),
    };
    (*env)->SetLongArrayRegion(env, out, 0, 10, vals);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeCloseStream(
    JNIEnv *env, jobject thiz, jlong handle, jboolean connection_closed) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st) return JNI_TRUE;
    pthread_mutex_lock(&st->state_lock);
    stop_locked(st, IO_CANCEL);
    pthread_mutex_unlock(&st->state_lock);

    if (!connection_closed) {
        // IO 线程已退出。若之前归零失败，不重复设置备用接口。
        if (st->alt_state == ALT_UNCONFIRMED) return JNI_FALSE;
        if (st->alt_state == ALT_STREAMING && !select_alt(st, false)) return JNI_FALSE;
        // 内核仍持有缓冲区时，先关闭连接再释放内存。
        for (int i = 0; i < OUT_URB_COUNT; i++) if (st->out_slots[i].in_flight) return JNI_FALSE;
        for (int i = 0; i < FB_URB_COUNT; i++) if (st->fb_slots[i].in_flight) return JNI_FALSE;
    }
    free_stream(st);
    return JNI_TRUE;
}
