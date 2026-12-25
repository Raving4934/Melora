#include "dsd_packer.h"

#include <string.h>

static bool is_valid_dsd_rate(uint32_t rate) {
    /* Standard 44.1 kHz and 48 kHz DSD multiples: 64x, 128x, 256x, 512x, 1024x. */
    static const uint32_t bases[] = { 44100u, 48000u };
    for (size_t i = 0; i < 2; i++) {
        uint32_t base = bases[i];
        for (uint32_t mult = 64u; mult <= 1024u; mult <<= 1) {
            if (rate == base * mult) return true;
        }
    }
    return false;
}

static bool rate_supported(const UacAltSetting *alt, const uint32_t *clock_rates, size_t num_clock_rates, uint32_t target) {
    if (alt->uac_version == 2) {
        if (!clock_rates || num_clock_rates == 0) return false;
        for (size_t i = 0; i < num_clock_rates; i++) {
            if (clock_rates[i] == target) return true;
        }
        return false;
    }
    if (alt->has_continuous_rate) {
        return target >= alt->rate_min && target <= alt->rate_max;
    }
    for (uint8_t i = 0; i < alt->num_rates; i++) {
        if (alt->rates[i] == target) return true;
    }
    return false;
}

static bool packet_size_fits(const UacAltSetting *alt, uint32_t usb_rate, uint8_t channels, bool is_high_speed) {
    uint32_t intv = (alt->ep_interval > 0 && alt->ep_interval <= 4) ? (uint32_t)alt->ep_interval : 1u;
    uint32_t pps = (is_high_speed ? 8000u : 1000u) >> (intv - 1u);
    if (pps == 0) return false;
    /* Exact ceiling without false +1 for integer multiples of pps (e.g. 384000 / 8000 = 48). */
    uint32_t peak_frames = usb_rate / pps + (usb_rate % pps != 0u ? 1u : 0u);
    uint64_t peak_bytes = (uint64_t)peak_frames * (uint64_t)channels * (uint64_t)alt->subslot_size;
    return peak_bytes <= alt->ep_max_packet_size;
}

static DsdModeDecision blocked(DsdBlockReason reason) {
    DsdModeDecision d;
    d.mode = DSD_OUT_PCM_FALLBACK;
    d.reason = reason;
    d.alt_index = -1;
    d.usb_sample_rate = 0;
    d.subslot_size = 0;
    return d;
}

DsdModeDecision dsd_select_output_mode(
    const DsdSourceSpec *src,
    const DsdPlaybackState *state,
    const UacDeviceInfo *dac,
    const uint32_t *clock_rates,
    size_t num_clock_rates,
    bool is_high_speed) {
    if (!src || !state || !dac) return blocked(DSD_BLOCK_NO_DAC_SUPPORT);
    if (!state->exclusive_usb_active) return blocked(DSD_BLOCK_NOT_EXCLUSIVE_USB);
    if (state->dsp_or_eq_active) return blocked(DSD_BLOCK_DSP_ACTIVE);
    if (!state->speed_is_unity) return blocked(DSD_BLOCK_SPEED_NOT_UNITY);
    if (!state->sw_volume_is_unity) return blocked(DSD_BLOCK_SW_VOLUME);
    if (src->channels != 2) return blocked(DSD_BLOCK_UNSUPPORTED_CHANNELS);
    if (!is_valid_dsd_rate(src->dsd_bit_rate)) return blocked(DSD_BLOCK_INVALID_RATE);

    /* 1. Prefer Native DSD (UAC2 RAW_DATA, 32-bit subslot, half bandwidth of DoP). */
    if (state->allow_native_dsd) {
        uint32_t native_rate = src->dsd_bit_rate / 32u;
        for (uint8_t i = 0; i < dac->num_alts; i++) {
            const UacAltSetting *alt = &dac->alts[i];
            if ((alt->format_flags & UAC_FMT_RAW_DATA) == 0) continue;
            if (alt->channels != 2 || alt->subslot_size != 4) continue;
            if (!rate_supported(alt, clock_rates, num_clock_rates, native_rate)) continue;
            if (!packet_size_fits(alt, native_rate, 2, is_high_speed)) continue;
            DsdModeDecision d = {
                .mode = state->prefer_u32_le ? DSD_OUT_NATIVE_U32_LE : DSD_OUT_NATIVE_U32_BE,
                .reason = DSD_OK,
                .alt_index = i,
                .usb_sample_rate = native_rate,
                .subslot_size = 4,
            };
            return d;
        }
    }

    /* 2. Fallback to DoP v1.1 (PCM >= 24-bit, rate = dsd_bit_rate / 16). */
    uint32_t dop_rate = src->dsd_bit_rate / 16u;
    int best_s24 = -1;
    int best_s32 = -1;
    for (uint8_t i = 0; i < dac->num_alts; i++) {
        const UacAltSetting *alt = &dac->alts[i];
        if ((alt->format_flags & UAC_FMT_PCM) == 0) continue;
        if (alt->channels != 2 || alt->bit_resolution < 24) continue;
        if (alt->subslot_size != 3 && alt->subslot_size != 4) continue;
        if (!rate_supported(alt, clock_rates, num_clock_rates, dop_rate)) continue;
        if (!packet_size_fits(alt, dop_rate, 2, is_high_speed)) continue;
        if (alt->subslot_size == 3 && best_s24 < 0) best_s24 = i;
        if (alt->subslot_size == 4 && best_s32 < 0) best_s32 = i;
    }
    if (best_s24 >= 0) {
        DsdModeDecision d = {
            .mode = DSD_OUT_DOP_S24_3LE,
            .reason = DSD_OK,
            .alt_index = best_s24,
            .usb_sample_rate = dop_rate,
            .subslot_size = 3,
        };
        return d;
    }
    if (best_s32 >= 0) {
        DsdModeDecision d = {
            .mode = DSD_OUT_DOP_S32_LE,
            .reason = DSD_OK,
            .alt_index = best_s32,
            .usb_sample_rate = dop_rate,
            .subslot_size = 4,
        };
        return d;
    }

    return blocked(DSD_BLOCK_NO_DAC_SUPPORT);
}

const char *dsd_mode_name(DsdOutputMode mode) {
    switch (mode) {
        case DSD_OUT_DOP_S24_3LE: return "DoP_S24_3LE";
        case DSD_OUT_DOP_S32_LE: return "DoP_S32_LE";
        case DSD_OUT_NATIVE_U32_BE: return "Native_U32_BE";
        case DSD_OUT_NATIVE_U32_LE: return "Native_U32_LE";
        default: return "PCM_FALLBACK";
    }
}

const char *dsd_reason_name(DsdBlockReason reason) {
    switch (reason) {
        case DSD_OK: return "OK";
        case DSD_BLOCK_NOT_EXCLUSIVE_USB: return "NOT_EXCLUSIVE_USB";
        case DSD_BLOCK_DSP_ACTIVE: return "DSP_ACTIVE";
        case DSD_BLOCK_SPEED_NOT_UNITY: return "SPEED_NOT_UNITY";
        case DSD_BLOCK_SW_VOLUME: return "SW_VOLUME";
        case DSD_BLOCK_UNSUPPORTED_CHANNELS: return "UNSUPPORTED_CHANNELS";
        case DSD_BLOCK_INVALID_RATE: return "INVALID_RATE";
        case DSD_BLOCK_NO_DAC_SUPPORT: return "NO_DAC_SUPPORT";
        default: return "UNKNOWN";
    }
}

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
