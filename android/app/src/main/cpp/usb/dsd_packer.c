#include "dsd_packer.h"

#include <string.h>

void dsd_packer_init(DsdPacker *p, DsdOutputMode mode) {
    memset(p, 0, sizeof(*p));
    p->mode = mode;
}

void dsd_packer_reset(DsdPacker *p) {
    p->marker_phase = 0;
    p->carry_frames = 0;
    memset(p->carry, 0, sizeof(p->carry));
}

size_t dsd_packer_frame_bytes(DsdOutputMode mode) {
    switch (mode) {
        case DSD_OUT_DOP_S24_3LE: return 6;
        case DSD_OUT_DOP_S32_LE:
        case DSD_OUT_NATIVE_U32_BE:
        case DSD_OUT_NATIVE_U32_LE:
            return 8;
        default:
            return 0;
    }
}

size_t dsd_packer_input_frames_per_out(DsdOutputMode mode) {
    switch (mode) {
        case DSD_OUT_DOP_S24_3LE:
        case DSD_OUT_DOP_S32_LE:
            return 2;
        case DSD_OUT_NATIVE_U32_BE:
        case DSD_OUT_NATIVE_U32_LE:
            return 4;
        default:
            return 0;
    }
}

static void emit_one_frame(DsdPacker *p, const uint8_t *in, uint8_t *dst) {
    switch (p->mode) {
        case DSD_OUT_DOP_S24_3LE: {
            uint8_t m = p->marker_phase ? DSD_DOP_MARKER_1 : DSD_DOP_MARKER_0;
            p->marker_phase ^= 1u;
            /* in = [L0, R0, L1, R1], L0/R0 are older bytes (MSB payload). */
            dst[0] = in[2];
            dst[1] = in[0];
            dst[2] = m;
            dst[3] = in[3];
            dst[4] = in[1];
            dst[5] = m;
            break;
        }
        case DSD_OUT_DOP_S32_LE: {
            uint8_t m = p->marker_phase ? DSD_DOP_MARKER_1 : DSD_DOP_MARKER_0;
            p->marker_phase ^= 1u;
            dst[0] = 0x00;
            dst[1] = in[2];
            dst[2] = in[0];
            dst[3] = m;
            dst[4] = 0x00;
            dst[5] = in[3];
            dst[6] = in[1];
            dst[7] = m;
            break;
        }
        case DSD_OUT_NATIVE_U32_BE: {
            /* in = [L0, R0, L1, R1, L2, R2, L3, R3] */
            dst[0] = in[0];
            dst[1] = in[2];
            dst[2] = in[4];
            dst[3] = in[6];
            dst[4] = in[1];
            dst[5] = in[3];
            dst[6] = in[5];
            dst[7] = in[7];
            break;
        }
        case DSD_OUT_NATIVE_U32_LE: {
            dst[0] = in[6];
            dst[1] = in[4];
            dst[2] = in[2];
            dst[3] = in[0];
            dst[4] = in[7];
            dst[5] = in[5];
            dst[6] = in[3];
            dst[7] = in[1];
            break;
        }
        default:
            break;
    }
}

size_t dsd_packer_pack(
    DsdPacker *p,
    const uint8_t *src,
    size_t src_bytes,
    size_t *in_bytes_consumed,
    uint8_t *dst,
    size_t dst_cap) {
    size_t out_fb = dsd_packer_frame_bytes(p->mode);
    size_t need_frames = dsd_packer_input_frames_per_out(p->mode);
    if (out_fb == 0 || need_frames == 0) {
        if (in_bytes_consumed) *in_bytes_consumed = 0;
        return 0;
    }
    size_t src_frames = src_bytes / 2u;
    size_t consumed_frames = 0;
    size_t written = 0;

    /* Complete partial carry frame if possible. */
    if (p->carry_frames > 0 && written + out_fb <= dst_cap) {
        size_t take = need_frames - p->carry_frames;
        if (take > src_frames) take = src_frames;
        memcpy(p->carry + (size_t)p->carry_frames * 2u, src, take * 2u);
        p->carry_frames = (uint8_t)(p->carry_frames + take);
        consumed_frames += take;
        if (p->carry_frames == need_frames) {
            emit_one_frame(p, p->carry, dst + written);
            written += out_fb;
            p->carry_frames = 0;
        }
    }

    while (consumed_frames + need_frames <= src_frames && written + out_fb <= dst_cap) {
        emit_one_frame(p, src + consumed_frames * 2u, dst + written);
        consumed_frames += need_frames;
        written += out_fb;
    }

    /* Stash remaining stereo byte frames if output buffer was not the limiting factor. */
    if (p->carry_frames == 0 && consumed_frames < src_frames && (src_frames - consumed_frames) < need_frames) {
        size_t rem = src_frames - consumed_frames;
        memcpy(p->carry, src + consumed_frames * 2u, rem * 2u);
        p->carry_frames = (uint8_t)rem;
        consumed_frames += rem;
    }

    if (in_bytes_consumed) *in_bytes_consumed = consumed_frames * 2u;
    return written;
}

size_t dsd_packer_emit_silence(DsdPacker *p, size_t out_frames, uint8_t *dst, size_t dst_cap) {
    size_t out_fb = dsd_packer_frame_bytes(p->mode);
    if (out_fb == 0) return 0;
    uint8_t sil[8];
    memset(sil, DSD_SILENCE_BYTE, sizeof(sil));
    size_t written = 0;
    for (size_t i = 0; i < out_frames && written + out_fb <= dst_cap; i++) {
        emit_one_frame(p, sil, dst + written);
        written += out_fb;
    }
    return written;
}

size_t dsd_packer_flush(DsdPacker *p, uint8_t *dst, size_t dst_cap) {
    if (p->carry_frames == 0) return 0;
    size_t out_fb = dsd_packer_frame_bytes(p->mode);
    size_t need_bytes = dsd_packer_input_frames_per_out(p->mode) * 2u;
    if (out_fb == 0 || dst_cap < out_fb) return 0;
    size_t have_bytes = (size_t)p->carry_frames * 2u;
    if (have_bytes < need_bytes) {
        memset(p->carry + have_bytes, DSD_SILENCE_BYTE, need_bytes - have_bytes);
    }
    emit_one_frame(p, p->carry, dst);
    p->carry_frames = 0;
    return out_fb;
}
