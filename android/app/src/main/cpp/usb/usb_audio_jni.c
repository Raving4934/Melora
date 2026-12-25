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
    FU_MUTE = 0x01,
    FU_VOLUME = 0x02,
    EP_SAM_FREQ = 0x01,

    OUT_URB_COUNT = 8,
    FB_URB_COUNT = 2,
    MAX_PKTS_PER_URB = 16,
    MIN_RING_BYTES = 65536,
    MAX_RING_BYTES = 2097152,
    ALT_ENTRY_INTS = 13,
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

static int usb_ctrl(int fd, uint8_t req_type, uint8_t req, uint16_t val, uint16_t idx, void *data, uint16_t len, uint32_t timeout_ms) {
    struct usbdevfs_ctrltransfer ct;
    memset(&ct, 0, sizeof(ct));
    ct.bRequestType = req_type;
    ct.bRequest = req;
    ct.wValue = val;
    ct.wIndex = idx;
    ct.wLength = len;
    ct.timeout = timeout_ms;
    ct.data = data;
    int rc;
    do {
        rc = ioctl(fd, USBDEVFS_CONTROL, &ct);
    } while (rc < 0 && errno == EINTR);
    return rc;
}

static int usb_set_interface(int fd, uint32_t iface, uint32_t alt) {
    struct usbdevfs_setinterface si;
    si.interface = iface;
    si.altsetting = alt;
    int rc;
    do {
        rc = ioctl(fd, USBDEVFS_SETINTERFACE, &si);
    } while (rc < 0 && errno == EINTR);
    return rc;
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

static bool is_disconnect_errno(int err) {
    return err == ENODEV || err == ESHUTDOWN || err == EPROTO || err == EBADF;
}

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
    int uac_version;
    int ac_iface;
    int as_iface;
    int alt_setting;
    int clock_id;
    uint8_t ep_addr;
    int ep_mps;
    int ep_interval;
    uint8_t fb_ep_addr;
    int fb_mps;
    int channels;
    int subslot_size;
    int frame_bytes;
    int sample_rate;
    uint32_t readback_rate;
    bool is_hs;
    uint32_t pkts_per_sec;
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
    _Atomic bool dsd_mute_silence;
    _Atomic uint64_t dsd_bytes_written;
    UrbSlot out_slots[OUT_URB_COUNT];
    UrbSlot fb_slots[FB_URB_COUNT];

    bool running;
    pthread_t io_thread;
    _Atomic bool stop_flag;

    _Atomic uint64_t frames_written;
    _Atomic uint64_t frames_played;
    _Atomic uint64_t urb_completed;
    _Atomic uint64_t urb_errors;
    _Atomic uint64_t pkt_errors;
    _Atomic int last_errno;
    _Atomic bool disconnected;
    _Atomic int32_t sw_gain_q15;
} UsbAudioStream;

static UrbSlot alloc_urb_slot(int pkts, size_t buf_cap) {
    UrbSlot s;
    memset(&s, 0, sizeof(s));
    s.pkts = pkts;
    s.buf_cap = buf_cap;
    s.urb = (struct usbdevfs_urb *)calloc(
        1, sizeof(struct usbdevfs_urb) + (size_t)pkts * sizeof(struct usbdevfs_iso_packet_desc));
    s.buf = (uint8_t *)calloc(1, buf_cap);
    return s;
}

static void free_urb_slot(UrbSlot *s) {
    free(s->urb);
    free(s->buf);
    memset(s, 0, sizeof(*s));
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

        if (atomic_load_explicit(&st->dsd_mute_silence, memory_order_acquire)) {
            dsd_packer_emit_silence(&st->dsd_packer, rem_frames, s->buf, total_bytes);
            s->frames_sent = 0;
        } else {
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

static void discard_and_reap(UsbAudioStream *st) {
    for (int i = 0; i < OUT_URB_COUNT; i++) {
        if (st->out_slots[i].in_flight) ioctl(st->fd, USBDEVFS_DISCARDURB, st->out_slots[i].urb);
    }
    if (st->use_fb) {
        for (int i = 0; i < FB_URB_COUNT; i++) {
            if (st->fb_slots[i].in_flight) ioctl(st->fd, USBDEVFS_DISCARDURB, st->fb_slots[i].urb);
        }
    }
    int64_t end = now_ms() + 300;
    while (now_ms() < end) {
        bool any = false;
        for (int i = 0; i < OUT_URB_COUNT; i++) if (st->out_slots[i].in_flight) any = true;
        if (st->use_fb) {
            for (int i = 0; i < FB_URB_COUNT; i++) if (st->fb_slots[i].in_flight) any = true;
        }
        if (!any) break;
        struct usbdevfs_urb *reaped = NULL;
        int rc = ioctl(st->fd, USBDEVFS_REAPURBNDELAY, &reaped);
        if (rc == 0 && reaped) {
            ((UrbSlot *)reaped->usercontext)->in_flight = false;
            continue;
        }
        if (rc < 0 && errno != EAGAIN) break;
        usleep(5000);
    }
    for (int i = 0; i < OUT_URB_COUNT; i++) st->out_slots[i].in_flight = false;
    if (st->use_fb) {
        for (int i = 0; i < FB_URB_COUNT; i++) st->fb_slots[i].in_flight = false;
    }
}

static void *io_thread_main(void *arg) {
    UsbAudioStream *st = (UsbAudioStream *)arg;
    setpriority(PRIO_PROCESS, 0, -19);

    for (int i = 0; i < OUT_URB_COUNT; i++) {
        fill_out_urb(st, &st->out_slots[i]);
        if (ioctl(st->fd, USBDEVFS_SUBMITURB, st->out_slots[i].urb) < 0) {
            int err = errno;
            LOGW("Initial SUBMITURB failed errno=%d", err);
            atomic_store(&st->last_errno, err);
            atomic_fetch_add(&st->urb_errors, 1);
            if (is_disconnect_errno(err)) atomic_store(&st->disconnected, true);
            break;
        }
        st->out_slots[i].in_flight = true;
    }
    if (st->use_fb && !atomic_load(&st->disconnected)) {
        for (int i = 0; i < FB_URB_COUNT; i++) {
            fill_fb_urb(st, &st->fb_slots[i]);
            if (ioctl(st->fd, USBDEVFS_SUBMITURB, st->fb_slots[i].urb) == 0) {
                st->fb_slots[i].in_flight = true;
            }
        }
    }

    while (!atomic_load_explicit(&st->stop_flag, memory_order_acquire) &&
           !atomic_load_explicit(&st->disconnected, memory_order_acquire)) {
        struct pollfd pfd = { .fd = st->fd, .events = POLLOUT, .revents = 0 };
        int prc = poll(&pfd, 1, 50);
        if (prc < 0) {
            if (errno == EINTR) continue;
            int err = errno;
            atomic_store(&st->last_errno, err);
            if (is_disconnect_errno(err)) atomic_store(&st->disconnected, true);
            break;
        }
        if (pfd.revents & (POLLERR | POLLHUP | POLLNVAL)) {
            atomic_store(&st->last_errno, ENODEV);
            atomic_store(&st->disconnected, true);
            break;
        }

        while (1) {
            struct usbdevfs_urb *reaped = NULL;
            int rrc = ioctl(st->fd, USBDEVFS_REAPURBNDELAY, &reaped);
            if (rrc < 0) {
                if (errno == EAGAIN) break;
                int err = errno;
                LOGW("REAPURBNDELAY failed errno=%d", err);
                atomic_store(&st->last_errno, err);
                if (is_disconnect_errno(err)) atomic_store(&st->disconnected, true);
                break;
            }
            if (!reaped) break;
            UrbSlot *slot = (UrbSlot *)reaped->usercontext;
            slot->in_flight = false;

            bool is_fb = st->use_fb && reaped->endpoint == st->fb_ep_addr;
            if (is_fb) {
                if (reaped->status == 0 && reaped->iso_frame_desc[0].status == 0 &&
                    reaped->iso_frame_desc[0].actual_length >= 3) {
                    uac_pacer_update_feedback(
                        &st->pacer, slot->buf, reaped->iso_frame_desc[0].actual_length, st->is_hs);
                }
                if (!atomic_load_explicit(&st->stop_flag, memory_order_acquire) &&
                    !atomic_load_explicit(&st->disconnected, memory_order_acquire)) {
                    fill_fb_urb(st, slot);
                    if (ioctl(st->fd, USBDEVFS_SUBMITURB, slot->urb) == 0) slot->in_flight = true;
                }
            } else {
                atomic_fetch_add(&st->urb_completed, 1);
                bool any_err = false;
                if (reaped->status != 0) {
                    atomic_fetch_add(&st->urb_errors, 1);
                    any_err = true;
                    if (is_disconnect_errno(-reaped->status)) atomic_store(&st->disconnected, true);
                }
                for (int p = 0; p < reaped->number_of_packets; p++) {
                    if (reaped->iso_frame_desc[p].status != 0) {
                        atomic_fetch_add(&st->pkt_errors, 1);
                        any_err = true;
                    }
                }
                if (!any_err) {
                    atomic_fetch_add(&st->frames_played, slot->frames_sent);
                }
                if (!atomic_load_explicit(&st->stop_flag, memory_order_acquire) &&
                    !atomic_load_explicit(&st->disconnected, memory_order_acquire)) {
                    fill_out_urb(st, slot);
                    if (ioctl(st->fd, USBDEVFS_SUBMITURB, slot->urb) < 0) {
                        int err = errno;
                        LOGW("Resubmit SUBMITURB failed errno=%d", err);
                        atomic_store(&st->last_errno, err);
                        atomic_fetch_add(&st->urb_errors, 1);
                        if (is_disconnect_errno(err)) atomic_store(&st->disconnected, true);
                        break;
                    }
                    slot->in_flight = true;
                }
            }
        }
    }

    discard_and_reap(st);
    return NULL;
}

static void stop_locked(UsbAudioStream *st) {
    if (!st->running) return;
    if (st->dsd_mode != DSD_OUT_PCM_FALLBACK && !atomic_load(&st->disconnected)) {
        atomic_store_explicit(&st->dsd_mute_silence, true, memory_order_release);
        usleep(25000);
    }
    atomic_store_explicit(&st->stop_flag, true, memory_order_release);
    pthread_join(st->io_thread, NULL);
    st->running = false;
    if (!atomic_load(&st->disconnected)) {
        usb_set_interface(st->fd, (uint32_t)st->as_iface, 0);
    }
}

static bool parse_from_java(JNIEnv *env, jbyteArray raw_desc, UacDeviceInfo *out) {
    if (!raw_desc) return false;
    jsize len = (*env)->GetArrayLength(env, raw_desc);
    if (len < 2) return false;
    jbyte *bytes = (*env)->GetByteArrayElements(env, raw_desc, NULL);
    if (!bytes) return false;
    int rc = uac_parse_descriptors((const uint8_t *)bytes, (size_t)len, out);
    (*env)->ReleaseByteArrayElements(env, raw_desc, bytes, JNI_ABORT);
    return rc == 0;
}

JNIEXPORT jintArray JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeParseHeader(
    JNIEnv *env, jobject thiz, jbyteArray raw_desc) {
    (void)thiz;
    UacDeviceInfo info;
    if (!parse_from_java(env, raw_desc, &info)) return NULL;
    int master_flags = 0;
    int ch1_flags = 0;
    if (info.resolved_feature_id >= 0) {
        const UacFeatureUnit *fu = uac_find_feature(&info, (uint8_t)info.resolved_feature_id);
        if (fu) {
            master_flags = (fu->has_master_mute ? 1 : 0) | (fu->has_master_volume ? 2 : 0);
            ch1_flags = (fu->has_ch1_mute ? 1 : 0) | (fu->has_ch1_volume ? 2 : 0);
        }
    }
    jint vals[10] = {
        info.uac_version,
        info.vendor_id,
        info.product_id,
        info.ac_iface,
        info.as_out_iface,
        info.resolved_clock_id,
        info.resolved_feature_id,
        info.num_alts,
        master_flags,
        ch1_flags,
    };
    jintArray arr = (*env)->NewIntArray(env, 10);
    if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 10, vals);
    return arr;
}

JNIEXPORT jintArray JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeParseAlts(
    JNIEnv *env, jobject thiz, jbyteArray raw_desc) {
    (void)thiz;
    UacDeviceInfo info;
    if (!parse_from_java(env, raw_desc, &info)) return NULL;
    jsize total = (jsize)(info.num_alts * ALT_ENTRY_INTS);
    jintArray arr = (*env)->NewIntArray(env, total);
    if (!arr || total == 0) return arr;
    jint *tmp = (jint *)calloc((size_t)total, sizeof(jint));
    if (!tmp) return NULL;
    for (uint8_t i = 0; i < info.num_alts; i++) {
        const UacAltSetting *a = &info.alts[i];
        jint *e = tmp + (size_t)i * ALT_ENTRY_INTS;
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
    }
    (*env)->SetIntArrayRegion(env, arr, 0, total, tmp);
    free(tmp);
    return arr;
}

JNIEXPORT jintArray JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeParseAltRates(
    JNIEnv *env, jobject thiz, jbyteArray raw_desc, jint alt_index) {
    (void)thiz;
    UacDeviceInfo info;
    if (!parse_from_java(env, raw_desc, &info) || alt_index < 0 || alt_index >= info.num_alts) {
        return (*env)->NewIntArray(env, 0);
    }
    const UacAltSetting *a = &info.alts[alt_index];
    if (a->has_continuous_rate) {
        static const uint32_t std_rates[] = {
            8000, 11025, 16000, 22050, 32000, 44100, 48000, 64000,
            88200, 96000, 176400, 192000, 352800, 384000, 705600, 768000
        };
        jint matched[16];
        jsize n = 0;
        for (size_t i = 0; i < sizeof(std_rates) / sizeof(std_rates[0]); i++) {
            if (std_rates[i] >= a->rate_min && std_rates[i] <= a->rate_max) matched[n++] = (jint)std_rates[i];
        }
        jintArray arr = (*env)->NewIntArray(env, n);
        if (arr && n > 0) (*env)->SetIntArrayRegion(env, arr, 0, n, matched);
        return arr;
    }
    jintArray arr = (*env)->NewIntArray(env, a->num_rates);
    if (arr && a->num_rates > 0) {
        jint tmp[UAC_MAX_DISCRETE_RATES];
        for (uint8_t i = 0; i < a->num_rates; i++) tmp[i] = (jint)a->rates[i];
        (*env)->SetIntArrayRegion(env, arr, 0, a->num_rates, tmp);
    }
    return arr;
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
    uint16_t wIndex = (uint16_t)(((uint32_t)clock_id << 8) | ((uint32_t)ac_iface & 0xFFu));
    if (usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC2_RANGE, wValue, wIndex, hdr, 2, 1000) < 2) {
        return (*env)->NewIntArray(env, 0);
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

    static const uint32_t std_rates[] = {
        8000, 11025, 16000, 22050, 32000, 44100, 48000, 64000,
        88200, 96000, 176400, 192000, 352800, 384000, 705600, 768000
    };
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

JNIEXPORT jintArray JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeQueryVolume(
    JNIEnv *env, jobject thiz, jint fd, jint uac_version, jint ac_iface, jint feature_id) {
    (void)thiz;
    jint vals[7] = {0};
    if (feature_id < 0) {
        jintArray arr = (*env)->NewIntArray(env, 7);
        if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 7, vals);
        return arr;
    }
    uint16_t wIndex = (uint16_t)(((uint32_t)feature_id << 8) | ((uint32_t)ac_iface & 0xFFu));
    /* Try master ch=0 first (even if descriptor omits bit), fallback to ch=1. */
    for (int ch = 0; ch <= 1; ch++) {
        uint8_t cbuf[2] = {0};
        int cur_rc = usb_ctrl(
            fd, REQ_TYPE_CLASS_IF_IN, uac_version == 2 ? UAC2_CUR : UAC1_GET_CUR,
            (uint16_t)((FU_VOLUME << 8) | ch), wIndex, cbuf, 2, 500);
        if (cur_rc < 2) continue;
        int16_t vmin = 0, vmax = 0, vres = 0;
        bool rng_ok = false;
        if (uac_version == 2) {
            uint8_t rbuf[8] = {0};
            if (usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC2_RANGE, (uint16_t)((FU_VOLUME << 8) | ch), wIndex, rbuf, 8, 500) >= 8) {
                vmin = read_i16_le(rbuf + 2);
                vmax = read_i16_le(rbuf + 4);
                vres = read_i16_le(rbuf + 6);
                rng_ok = true;
            }
        } else {
            uint8_t b[2] = {0};
            int r1 = usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC1_GET_MIN, (uint16_t)((FU_VOLUME << 8) | ch), wIndex, b, 2, 500);
            if (r1 >= 2) vmin = read_i16_le(b);
            int r2 = usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC1_GET_MAX, (uint16_t)((FU_VOLUME << 8) | ch), wIndex, b, 2, 500);
            if (r2 >= 2) vmax = read_i16_le(b);
            int r3 = usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC1_GET_RES, (uint16_t)((FU_VOLUME << 8) | ch), wIndex, b, 2, 500);
            if (r3 >= 2) vres = read_i16_le(b);
            rng_ok = r1 >= 2 && r2 >= 2 && r3 >= 2;
        }
        if (!rng_ok || vmax < vmin) continue;
        uint8_t mute = 0;
        int mrc = usb_ctrl(
            fd, REQ_TYPE_CLASS_IF_IN, uac_version == 2 ? UAC2_CUR : UAC1_GET_CUR,
            (uint16_t)((FU_MUTE << 8) | 0), wIndex, &mute, 1, 500);
        if (mrc < 1 && ch != 0) {
            mrc = usb_ctrl(
                fd, REQ_TYPE_CLASS_IF_IN, uac_version == 2 ? UAC2_CUR : UAC1_GET_CUR,
                (uint16_t)((FU_MUTE << 8) | ch), wIndex, &mute, 1, 500);
        }
        vals[0] = 1;
        vals[1] = ch;
        vals[2] = read_i16_le(cbuf);
        vals[3] = vmin;
        vals[4] = vmax;
        vals[5] = vres > 0 ? vres : 128;
        vals[6] = (mrc >= 1 && mute != 0) ? 1 : 0;
        break;
    }
    jintArray arr = (*env)->NewIntArray(env, 7);
    if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 7, vals);
    return arr;
}

JNIEXPORT jboolean JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeSetVolume(
    JNIEnv *env, jobject thiz, jint fd, jint uac_version, jint ac_iface, jint feature_id,
    jint channel, jint vol_q8, jboolean stereo) {
    (void)env;
    (void)thiz;
    if (feature_id < 0) return JNI_FALSE;
    uint16_t wIndex = (uint16_t)(((uint32_t)feature_id << 8) | ((uint32_t)ac_iface & 0xFFu));
    uint8_t buf[2];
    write_u16_le(buf, (uint16_t)(int16_t)vol_q8);
    uint8_t req = uac_version == 2 ? UAC2_CUR : UAC1_SET_CUR;
    int rc = usb_ctrl(fd, REQ_TYPE_CLASS_IF_OUT, req, (uint16_t)((FU_VOLUME << 8) | (channel & 0xFF)), wIndex, buf, 2, 500);
    if (rc >= 2 && channel == 1 && stereo) {
        usb_ctrl(fd, REQ_TYPE_CLASS_IF_OUT, req, (uint16_t)((FU_VOLUME << 8) | 2), wIndex, buf, 2, 500);
    }
    return rc >= 2 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeSetMute(
    JNIEnv *env, jobject thiz, jint fd, jint uac_version, jint ac_iface, jint feature_id,
    jint channel, jboolean muted, jboolean stereo) {
    (void)env;
    (void)thiz;
    if (feature_id < 0) return JNI_FALSE;
    uint16_t wIndex = (uint16_t)(((uint32_t)feature_id << 8) | ((uint32_t)ac_iface & 0xFFu));
    uint8_t val = muted ? 1 : 0;
    uint8_t req = uac_version == 2 ? UAC2_CUR : UAC1_SET_CUR;
    int rc = usb_ctrl(fd, REQ_TYPE_CLASS_IF_OUT, req, (uint16_t)((FU_MUTE << 8) | (channel & 0xFF)), wIndex, &val, 1, 500);
    if (rc >= 1 && channel == 1 && stereo) {
        usb_ctrl(fd, REQ_TYPE_CLASS_IF_OUT, req, (uint16_t)((FU_MUTE << 8) | 2), wIndex, &val, 1, 500);
    }
    return rc >= 1 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeRebindKernelDriver(
    JNIEnv *env, jobject thiz, jint fd, jint iface) {
    (void)env;
    (void)thiz;
    struct usbdevfs_ioctl cmd = {
        .ifno = iface,
        .ioctl_code = USBDEVFS_CONNECT,
        .data = NULL,
    };
    int rc = ioctl(fd, USBDEVFS_IOCTL, &cmd);
    return rc < 0 ? -errno : 0;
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
    jint alt_setting, jint clock_id, jint ep_addr, jint ep_mps, jint ep_interval,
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

    if (usb_set_interface(fd, (uint32_t)as_iface, 0) < 0) {
        LOGW("SET_INTERFACE(0) failed errno=%d", errno);
        return 0;
    }

    uint32_t rb_rate = 0;
    if (uac_version == 2 && clock_id >= 0) {
        uint8_t rate_buf[4];
        write_u32_le(rate_buf, (uint32_t)sample_rate);
        uint16_t wValue = (uint16_t)(CS_SAM_FREQ << 8);
        uint16_t wIndex = (uint16_t)(((uint32_t)clock_id << 8) | ((uint32_t)ac_iface & 0xFFu));
        if (usb_ctrl(fd, REQ_TYPE_CLASS_IF_OUT, UAC2_CUR, wValue, wIndex, rate_buf, 4, 1000) < 4) {
            LOGW("UAC2 SET_CUR rate=%d failed errno=%d", sample_rate, errno);
            return 0;
        }
        uint8_t rb[4] = {0};
        if (usb_ctrl(fd, REQ_TYPE_CLASS_IF_IN, UAC2_CUR, wValue, wIndex, rb, 4, 1000) >= 4) {
            rb_rate = read_u32_le(rb);
        }
    } else {
        uint8_t rate_buf[3] = {
            (uint8_t)(sample_rate & 0xFF),
            (uint8_t)((sample_rate >> 8) & 0xFF),
            (uint8_t)((sample_rate >> 16) & 0xFF),
        };
        if (usb_ctrl(fd, REQ_TYPE_CLASS_EP_OUT, UAC1_SET_CUR, (uint16_t)(EP_SAM_FREQ << 8),
                     (uint16_t)(ep_addr & 0xFF), rate_buf, 3, 1000) < 3) {
            LOGW("UAC1 SET_CUR rate=%d failed errno=%d", sample_rate, errno);
            return 0;
        }
        uint8_t rb[3] = {0};
        if (usb_ctrl(fd, REQ_TYPE_CLASS_EP_IN, UAC1_GET_CUR, (uint16_t)(EP_SAM_FREQ << 8),
                     (uint16_t)(ep_addr & 0xFF), rb, 3, 1000) >= 3) {
            rb_rate = (uint32_t)rb[0] | ((uint32_t)rb[1] << 8) | ((uint32_t)rb[2] << 16);
        }
    }

    UsbAudioStream *st = (UsbAudioStream *)calloc(1, sizeof(*st));
    if (!st) return 0;
    pthread_mutex_init(&st->state_lock, NULL);
    st->fd = fd;
    st->uac_version = uac_version;
    st->ac_iface = ac_iface;
    st->as_iface = as_iface;
    st->alt_setting = alt_setting;
    st->clock_id = clock_id;
    st->ep_addr = (uint8_t)ep_addr;
    st->ep_mps = ep_mps;
    st->ep_interval = ep_interval;
    st->fb_ep_addr = (uint8_t)fb_ep_addr;
    st->fb_mps = fb_mps;
    st->channels = channels;
    st->subslot_size = subslot_size;
    st->frame_bytes = frame_bytes;
    st->sample_rate = sample_rate;
    st->readback_rate = rb_rate;
    st->is_hs = is_hs;
    st->pkts_per_sec = pps;
    st->pkts_per_urb = is_hs ? MAX_PKTS_PER_URB : 4;
    st->use_fb = fb_ep_addr != 0 && fb_mps >= 3 && fb_mps <= 64;
    st->dsd_mode = dsd_mode;
    atomic_store_explicit(&st->sw_gain_q15, 32768, memory_order_relaxed);

    uac_pacer_init(&st->pacer, (uint32_t)sample_rate, pps, (uint32_t)(ep_mps / frame_bytes));
    size_t ring_cap = round_up_pow2_clamped(ring_bytes);
    if (uac_ring_init(&st->ring, ring_cap) != 0) {
        pthread_mutex_destroy(&st->state_lock);
        free(st);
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
            uac_ring_destroy(&st->ring);
            pthread_mutex_destroy(&st->state_lock);
            free(st);
            return 0;
        }
        st->dsd_preroll_frames = (uint32_t)(sample_rate / 40);
    }
    for (int i = 0; i < OUT_URB_COUNT; i++) st->out_slots[i] = alloc_urb_slot(st->pkts_per_urb, urb_cap);
    if (st->use_fb) {
        for (int i = 0; i < FB_URB_COUNT; i++) st->fb_slots[i] = alloc_urb_slot(1, (size_t)fb_mps);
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
    if (atomic_load(&st->disconnected)) {
        pthread_mutex_unlock(&st->state_lock);
        return JNI_FALSE;
    }
    if (st->running) {
        pthread_mutex_unlock(&st->state_lock);
        return JNI_TRUE;
    }
    if (usb_set_interface(st->fd, (uint32_t)st->as_iface, (uint32_t)st->alt_setting) < 0) {
        LOGW("SET_INTERFACE(alt=%d) failed errno=%d", st->alt_setting, errno);
        atomic_store(&st->last_errno, errno);
        pthread_mutex_unlock(&st->state_lock);
        return JNI_FALSE;
    }
    usleep(30000);
    if (st->dsd_mode != DSD_OUT_PCM_FALLBACK) {
        atomic_store_explicit(&st->dsd_mute_silence, false, memory_order_release);
        atomic_store_explicit(&st->dsd_eos, false, memory_order_release);
        dsd_packer_reset(&st->dsd_packer);
        st->dsd_preroll_frames = (uint32_t)(st->sample_rate / 40);
    }
    atomic_store_explicit(&st->stop_flag, false, memory_order_release);
    if (pthread_create(&st->io_thread, NULL, io_thread_main, st) != 0) {
        LOGW("pthread_create io_thread failed errno=%d", errno);
        usb_set_interface(st->fd, (uint32_t)st->as_iface, 0);
        pthread_mutex_unlock(&st->state_lock);
        return JNI_FALSE;
    }
    st->running = true;
    pthread_mutex_unlock(&st->state_lock);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativePauseStream(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st) return;
    pthread_mutex_lock(&st->state_lock);
    stop_locked(st);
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
    if (clamped > 32768) clamped = 32768;
    atomic_store_explicit(&st->sw_gain_q15, clamped, memory_order_release);
}

static size_t write_pcm_with_gain(UsbAudioStream *st, const uint8_t *src, size_t aligned) {
    int32_t gain = atomic_load_explicit(&st->sw_gain_q15, memory_order_acquire);
    if (gain >= 32768) {
        return uac_ring_write(&st->ring, src, aligned);
    }
    uint8_t tmp[4096];
    size_t sub = (size_t)st->subslot_size;
    size_t avail = uac_ring_free_space(&st->ring);
    size_t target = aligned < avail ? aligned : avail;
    target = (target / (size_t)st->frame_bytes) * (size_t)st->frame_bytes;
    if (target == 0) return 0;

    size_t done = 0;
    while (done < target) {
        size_t chunk = target - done;
        if (chunk > sizeof(tmp)) chunk = sizeof(tmp);
        chunk = (chunk / (size_t)st->frame_bytes) * (size_t)st->frame_bytes;
        if (chunk == 0) break;
        if (gain <= 0) {
            memset(tmp, 0, chunk);
        } else if (sub == 2) {
            for (size_t off = 0; off < chunk; off += 2) {
                int16_t s = read_i16_le(src + done + off);
                int32_t scaled = (int32_t)(((int64_t)s * gain) >> 15);
                if (scaled > 32767) scaled = 32767;
                if (scaled < -32768) scaled = -32768;
                write_u16_le(tmp + off, (uint16_t)(int16_t)scaled);
            }
        } else if (sub == 3) {
            for (size_t off = 0; off < chunk; off += 3) {
                const uint8_t *p = src + done + off;
                int32_t s = (int32_t)(((uint32_t)p[0]) | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16));
                if (s & 0x800000) s |= (int32_t)0xFF000000;
                int32_t scaled = (int32_t)(((int64_t)s * gain) >> 15);
                if (scaled > 8388607) scaled = 8388607;
                if (scaled < -8388608) scaled = -8388608;
                tmp[off] = (uint8_t)(scaled & 0xFF);
                tmp[off + 1] = (uint8_t)((scaled >> 8) & 0xFF);
                tmp[off + 2] = (uint8_t)((scaled >> 16) & 0xFF);
            }
        } else if (sub == 4) {
            for (size_t off = 0; off < chunk; off += 4) {
                int32_t s = (int32_t)read_u32_le(src + done + off);
                int64_t scaled = ((int64_t)s * gain) >> 15;
                if (scaled > INT32_MAX) scaled = INT32_MAX;
                if (scaled < INT32_MIN) scaled = INT32_MIN;
                write_u32_le(tmp + off, (uint32_t)(int32_t)scaled);
            }
        } else {
            memcpy(tmp, src + done, chunk);
        }
        size_t w = uac_ring_write(&st->ring, tmp, chunk);
        done += w;
        if (w < chunk) break;
    }
    return done;
}

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeWrite(
    JNIEnv *env, jobject thiz, jlong handle, jobject buffer, jint offset, jint length) {
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st || !buffer || offset < 0 || length < 0) return -1;
    if (atomic_load_explicit(&st->disconnected, memory_order_acquire)) return -1;
    if (length == 0) return 0;

    jint align = st->dsd_mode != DSD_OUT_PCM_FALLBACK ? 2 : st->frame_bytes;
    jint aligned = (length / align) * align;
    if (aligned == 0) return 0;
    size_t free_bytes = uac_ring_free_space(&st->ring);
    size_t max_write = (free_bytes / (size_t)align) * (size_t)align;
    if (max_write == 0) return 0;
    if ((size_t)aligned > max_write) aligned = (jint)max_write;

    uint8_t *direct = (uint8_t *)(*env)->GetDirectBufferAddress(env, buffer);
    size_t wrote = 0;
    if (direct) {
        jlong cap = (*env)->GetDirectBufferCapacity(env, buffer);
        if (cap < 0 || (jlong)offset + aligned > cap) return -1;
        const uint8_t *ptr = direct + offset;
        wrote = st->dsd_mode != DSD_OUT_PCM_FALLBACK
            ? uac_ring_write(&st->ring, ptr, (size_t)aligned)
            : write_pcm_with_gain(st, ptr, (size_t)aligned);
    } else {
        jclass cls = (*env)->GetObjectClass(env, buffer);
        jmethodID has_arr = (*env)->GetMethodID(env, cls, "hasArray", "()Z");
        jmethodID get_arr = (*env)->GetMethodID(env, cls, "array", "()[B");
        jmethodID arr_off = (*env)->GetMethodID(env, cls, "arrayOffset", "()I");
        if (!has_arr || !get_arr || !arr_off || !(*env)->CallBooleanMethod(env, buffer, has_arr)) {
            (*env)->DeleteLocalRef(env, cls);
            return -1;
        }
        jbyteArray arr = (jbyteArray)(*env)->CallObjectMethod(env, buffer, get_arr);
        jint base = (*env)->CallIntMethod(env, buffer, arr_off);
        (*env)->DeleteLocalRef(env, cls);
        if (!arr) return -1;
        jsize arr_len = (*env)->GetArrayLength(env, arr);
        if (base + offset < 0 || base + offset + aligned > arr_len) {
            (*env)->DeleteLocalRef(env, arr);
            return -1;
        }
        jbyte *ptr = (*env)->GetByteArrayElements(env, arr, NULL);
        if (ptr) {
            const uint8_t *src = (const uint8_t *)(ptr + base + offset);
            wrote = st->dsd_mode != DSD_OUT_PCM_FALLBACK
                ? uac_ring_write(&st->ring, src, (size_t)aligned)
                : write_pcm_with_gain(st, src, (size_t)aligned);
            (*env)->ReleaseByteArrayElements(env, arr, ptr, JNI_ABORT);
        }
        (*env)->DeleteLocalRef(env, arr);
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
    atomic_store_explicit(&st->dsd_eos, true, memory_order_release);
}

JNIEXPORT jintArray JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeSelectDsdMode(
    JNIEnv *env, jobject thiz, jbyteArray raw_desc, jintArray clock_rates_arr, jboolean is_high_speed,
    jint dsd_bit_rate, jint channels, jboolean exclusive_usb_active, jboolean dsp_active,
    jboolean speed_is_unity, jboolean sw_volume_is_unity, jboolean allow_native_dsd, jboolean prefer_u32_le) {
    (void)thiz;
    UacDeviceInfo info;
    if (!parse_from_java(env, raw_desc, &info)) return NULL;
    uint32_t *clock_rates = NULL;
    size_t num_rates = 0;
    if (clock_rates_arr) {
        jsize n = (*env)->GetArrayLength(env, clock_rates_arr);
        if (n > 0) {
            jint *elems = (*env)->GetIntArrayElements(env, clock_rates_arr, NULL);
            if (elems) {
                clock_rates = (uint32_t *)malloc((size_t)n * sizeof(uint32_t));
                if (clock_rates) {
                    for (jsize i = 0; i < n; i++) clock_rates[i] = (uint32_t)elems[i];
                    num_rates = (size_t)n;
                }
                (*env)->ReleaseIntArrayElements(env, clock_rates_arr, elems, JNI_ABORT);
            }
        }
    }
    DsdSourceSpec src = {
        .dsd_bit_rate = dsd_bit_rate > 0 ? (uint32_t)dsd_bit_rate : 0u,
        .channels = (channels > 0 && channels <= 255) ? (uint8_t)channels : 0u,
    };
    DsdPlaybackState state = {
        .exclusive_usb_active = exclusive_usb_active == JNI_TRUE,
        .dsp_or_eq_active = dsp_active == JNI_TRUE,
        .speed_is_unity = speed_is_unity == JNI_TRUE,
        .sw_volume_is_unity = sw_volume_is_unity == JNI_TRUE,
        .allow_native_dsd = allow_native_dsd == JNI_TRUE,
        .prefer_u32_le = prefer_u32_le == JNI_TRUE,
    };
    DsdModeDecision d = dsd_select_output_mode(&src, &state, &info, clock_rates, num_rates, is_high_speed == JNI_TRUE);
    free(clock_rates);
    jint out[5] = { (jint)d.mode, (jint)d.reason, d.alt_index, (jint)d.usb_sample_rate, d.subslot_size };
    jintArray arr = (*env)->NewIntArray(env, 5);
    if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 5, out);
    return arr;
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeFlush(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st) return;
    pthread_mutex_lock(&st->state_lock);
    bool was_running = st->running;
    stop_locked(st);
    uac_ring_reset(&st->ring);
    if (st->dsd_mode != DSD_OUT_PCM_FALLBACK) {
        dsd_packer_reset(&st->dsd_packer);
        atomic_store_explicit(&st->dsd_eos, false, memory_order_release);
        atomic_store_explicit(&st->dsd_mute_silence, false, memory_order_release);
        st->dsd_preroll_frames = (uint32_t)(st->sample_rate / 40);
        atomic_store(&st->dsd_bytes_written, 0);
    }
    atomic_store(&st->frames_written, 0);
    atomic_store(&st->frames_played, 0);
    if (was_running && !atomic_load(&st->disconnected)) {
        if (usb_set_interface(st->fd, (uint32_t)st->as_iface, (uint32_t)st->alt_setting) == 0) {
            usleep(10000);
            atomic_store_explicit(&st->stop_flag, false, memory_order_release);
            if (pthread_create(&st->io_thread, NULL, io_thread_main, st) == 0) {
                st->running = true;
            }
        }
    }
    pthread_mutex_unlock(&st->state_lock);
}

JNIEXPORT jboolean JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeGetStats(
    JNIEnv *env, jobject thiz, jlong handle, jlongArray out) {
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st || !out || (*env)->GetArrayLength(env, out) < 11) return JNI_FALSE;
    size_t unit_bytes = st->dsd_mode != DSD_OUT_PCM_FALLBACK
        ? dsd_packer_input_frames_per_out(st->dsd_mode) * 2u
        : (size_t)st->frame_bytes;
    jlong vals[11] = {
        (jlong)atomic_load(&st->frames_written),
        (jlong)atomic_load(&st->frames_played),
        (jlong)atomic_load(&st->urb_completed),
        (jlong)atomic_load(&st->urb_errors),
        (jlong)atomic_load(&st->pkt_errors),
        (jlong)atomic_load(&st->ring.underruns),
        (jlong)st->readback_rate,
        (jlong)atomic_load(&st->last_errno),
        atomic_load(&st->disconnected) ? 1L : 0L,
        (jlong)(unit_bytes > 0 ? st->ring.capacity / unit_bytes : 0),
        (jlong)(unit_bytes > 0 ? uac_ring_available(&st->ring) / unit_bytes : 0),
    };
    (*env)->SetLongArrayRegion(env, out, 0, 11, vals);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_usb_NativeUsbAudio_nativeCloseStream(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    UsbAudioStream *st = (UsbAudioStream *)(intptr_t)handle;
    if (!st) return;
    pthread_mutex_lock(&st->state_lock);
    stop_locked(st);
    pthread_mutex_unlock(&st->state_lock);

    for (int i = 0; i < OUT_URB_COUNT; i++) free_urb_slot(&st->out_slots[i]);
    if (st->use_fb) {
        for (int i = 0; i < FB_URB_COUNT; i++) free_urb_slot(&st->fb_slots[i]);
    }
    free(st->dsd_read_buf);
    uac_ring_destroy(&st->ring);
    pthread_mutex_destroy(&st->state_lock);
    free(st);
}
