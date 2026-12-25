#include "uac_core.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

enum {
    DT_DEVICE = 0x01,
    DT_CONFIG = 0x02,
    DT_INTERFACE = 0x04,
    DT_ENDPOINT = 0x05,
    DT_CS_INTERFACE = 0x24,
    DT_CS_ENDPOINT = 0x25,

    USB_CLASS_AUDIO = 0x01,
    AUDIO_SUBCLASS_CONTROL = 0x01,
    AUDIO_SUBCLASS_STREAMING = 0x02,

    AC_INPUT_TERMINAL = 0x02,
    AC_OUTPUT_TERMINAL = 0x03,
    AC_FEATURE_UNIT = 0x06,
    AC_CLOCK_SOURCE = 0x0A,
    AC_CLOCK_SELECTOR = 0x0B,

    AS_GENERAL = 0x01,
    AS_FORMAT_TYPE = 0x02,

    EP_GENERAL = 0x01,

    TERM_USB_STREAMING = 0x0101,
};

static uint16_t read_le16(const uint8_t *p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static uint32_t read_le24(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16);
}

static uint32_t read_le32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static const UacTerminal *find_terminal(const UacDeviceInfo *info, uint8_t id) {
    for (uint8_t i = 0; i < info->num_terminals; i++) {
        if (info->terminals[i].terminal_id == id) return &info->terminals[i];
    }
    return NULL;
}

const UacFeatureUnit *uac_find_feature(const UacDeviceInfo *info, uint8_t id) {
    for (uint8_t i = 0; i < info->num_features; i++) {
        if (info->features[i].unit_id == id) return &info->features[i];
    }
    return NULL;
}

static const UacClockSource *find_clock(const UacDeviceInfo *info, uint8_t id) {
    for (uint8_t i = 0; i < info->num_clocks; i++) {
        if (info->clocks[i].clock_id == id) return &info->clocks[i];
    }
    return NULL;
}

static int resolve_clock_id(const UacDeviceInfo *info, uint8_t start_id) {
    if (start_id == 0) return -1;
    if (find_clock(info, start_id) != NULL) return start_id;
    for (uint8_t i = 0; i < info->num_selectors; i++) {
        if (info->selectors[i].clock_id == start_id && info->selectors[i].num_inputs > 0) {
            uint8_t first = info->selectors[i].source_ids[0];
            if (find_clock(info, first) != NULL) return first;
        }
    }
    return -1;
}

static bool chain_reaches(const UacDeviceInfo *info, uint8_t start_id, uint8_t target_id) {
    uint8_t cur = start_id;
    for (int depth = 0; depth < 12 && cur != 0; depth++) {
        if (cur == target_id) return true;
        const UacFeatureUnit *fu = uac_find_feature(info, cur);
        if (fu) { cur = fu->source_id; continue; }
        const UacTerminal *t = find_terminal(info, cur);
        if (t && t->is_output) { cur = t->source_id; continue; }
        break;
    }
    return false;
}

static int find_feature_for_terminal(const UacDeviceInfo *info, uint8_t term_id) {
    for (uint8_t i = 0; i < info->num_terminals; i++) {
        const UacTerminal *ot = &info->terminals[i];
        if (!ot->is_output || ot->terminal_type == TERM_USB_STREAMING) continue;
        uint8_t cur = ot->source_id;
        for (int depth = 0; depth < 12 && cur != 0; depth++) {
            const UacFeatureUnit *fu = uac_find_feature(info, cur);
            if (fu) {
                if (chain_reaches(info, fu->source_id, term_id)) return fu->unit_id;
                cur = fu->source_id;
                continue;
            }
            break;
        }
    }
    return -1;
}

static void parse_ac_cs(const uint8_t *p, uint8_t len, uint8_t uac_ver, UacDeviceInfo *info) {
    if (len < 3) return;
    const uint8_t subtype = p[2];
    if (subtype == AC_CLOCK_SOURCE && uac_ver == 2 && len >= 8) {
        if (info->num_clocks < UAC_MAX_CLOCKS) {
            UacClockSource *cs = &info->clocks[info->num_clocks++];
            cs->clock_id = p[3];
            cs->attributes = p[4];
            cs->controls = p[5];
            cs->assoc_terminal = p[6];
            uint8_t sam = cs->controls & 0x03u;
            cs->freq_readable = sam >= 1;
            cs->freq_writable = sam == 3;
        }
    } else if (subtype == AC_CLOCK_SELECTOR && uac_ver == 2 && len >= 7) {
        if (info->num_selectors < UAC_MAX_SELECTORS) {
            UacClockSelector *sel = &info->selectors[info->num_selectors++];
            sel->clock_id = p[3];
            uint8_t n = p[4];
            if (5 + n > len) n = (uint8_t)(len - 5);
            if (n > UAC_MAX_SELECTOR_INPUTS) n = UAC_MAX_SELECTOR_INPUTS;
            sel->num_inputs = n;
            for (uint8_t i = 0; i < n; i++) sel->source_ids[i] = p[5 + i];
        }
    } else if (subtype == AC_INPUT_TERMINAL) {
        if (uac_ver == 2 && len >= 17 && info->num_terminals < UAC_MAX_TERMINALS) {
            UacTerminal *t = &info->terminals[info->num_terminals++];
            t->is_output = false;
            t->terminal_id = p[3];
            t->terminal_type = read_le16(p + 4);
            t->assoc_terminal = p[6];
            t->clock_source_id = p[7];
            t->channels = p[8];
        } else if (uac_ver == 1 && len >= 12 && info->num_terminals < UAC_MAX_TERMINALS) {
            UacTerminal *t = &info->terminals[info->num_terminals++];
            t->is_output = false;
            t->terminal_id = p[3];
            t->terminal_type = read_le16(p + 4);
            t->assoc_terminal = p[6];
            t->channels = p[7];
        }
    } else if (subtype == AC_OUTPUT_TERMINAL) {
        if (uac_ver == 2 && len >= 12 && info->num_terminals < UAC_MAX_TERMINALS) {
            UacTerminal *t = &info->terminals[info->num_terminals++];
            t->is_output = true;
            t->terminal_id = p[3];
            t->terminal_type = read_le16(p + 4);
            t->assoc_terminal = p[6];
            t->source_id = p[7];
            t->clock_source_id = p[8];
        } else if (uac_ver == 1 && len >= 9 && info->num_terminals < UAC_MAX_TERMINALS) {
            UacTerminal *t = &info->terminals[info->num_terminals++];
            t->is_output = true;
            t->terminal_id = p[3];
            t->terminal_type = read_le16(p + 4);
            t->assoc_terminal = p[6];
            t->source_id = p[7];
        }
    } else if (subtype == AC_FEATURE_UNIT && info->num_features < UAC_MAX_FEATURES) {
        UacFeatureUnit *fu = &info->features[info->num_features++];
        fu->unit_id = p[3];
        fu->source_id = p[4];
        if (uac_ver == 2 && len >= 10) {
            fu->control_size = 4;
            size_t avail = len - 6;
            size_t nch = avail / 4;
            fu->num_channels = (uint8_t)nch;
            if (nch >= 1) {
                uint32_t m = read_le32(p + 5);
                fu->has_master_mute = (m & 0x03u) != 0;
                fu->has_master_volume = ((m >> 2) & 0x03u) != 0;
            }
            if (nch >= 2) {
                uint32_t c1 = read_le32(p + 9);
                fu->has_ch1_mute = (c1 & 0x03u) != 0;
                fu->has_ch1_volume = ((c1 >> 2) & 0x03u) != 0;
            }
        } else if (uac_ver == 1 && len >= 8) {
            uint8_t cs = p[5];
            fu->control_size = cs;
            if (cs > 0 && len > 7) {
                size_t avail = len - 7;
                size_t nch = avail / cs;
                fu->num_channels = (uint8_t)nch;
                if (nch >= 1) {
                    uint32_t m = p[6];
                    fu->has_master_mute = (m & 0x01u) != 0;
                    fu->has_master_volume = (m & 0x02u) != 0;
                }
                if (nch >= 2) {
                    uint32_t c1 = p[6 + cs];
                    fu->has_ch1_mute = (c1 & 0x01u) != 0;
                    fu->has_ch1_volume = (c1 & 0x02u) != 0;
                }
            }
        }
    }
}

int uac_parse_descriptors(const uint8_t *desc, size_t len, UacDeviceInfo *out) {
    if (!desc || !out || len < 2) return -1;
    memset(out, 0, sizeof(*out));
    out->ac_iface = -1;
    out->as_out_iface = -1;
    out->resolved_clock_id = -1;
    out->resolved_feature_id = -1;

    uint8_t cur_class = 0, cur_subclass = 0, cur_proto = 0;
    uint8_t cur_iface = 0, cur_alt = 0;
    uint8_t cur_uac = 0;
    uint8_t last_ep_addr = 0;
    UacAltSetting active_alt;
    memset(&active_alt, 0, sizeof(active_alt));
    bool in_as = false;
    bool active_alt_has_data = false;

    #define COMMIT_ALT() do { \
        if (in_as && active_alt_has_data && active_alt.ep_addr != 0 && (active_alt.ep_addr & 0x80u) == 0) { \
            if (out->num_alts < UAC_MAX_ALT_SETTINGS) { \
                out->alts[out->num_alts++] = active_alt; \
                if (out->as_out_iface < 0) out->as_out_iface = active_alt.iface_num; \
            } \
        } \
        active_alt_has_data = false; \
    } while (0)

    size_t pos = 0;
    while (pos + 2 <= len) {
        uint8_t dlen = desc[pos];
        uint8_t dtype = desc[pos + 1];
        if (dlen < 2 || pos + dlen > len) break;
        const uint8_t *p = desc + pos;

        if (dtype == DT_DEVICE && dlen >= 18) {
            out->vendor_id = read_le16(p + 8);
            out->product_id = read_le16(p + 10);
        } else if (dtype == DT_CONFIG && dlen >= 9) {
            if (out->config_value == 0) out->config_value = p[5];
        } else if (dtype == DT_INTERFACE && dlen >= 9) {
            COMMIT_ALT();
            cur_iface = p[2];
            cur_alt = p[3];
            cur_class = p[5];
            cur_subclass = p[6];
            cur_proto = p[7];
            last_ep_addr = 0;
            in_as = false;
            if (cur_class == USB_CLASS_AUDIO) {
                cur_uac = (cur_proto == 0x20) ? 2 : 1;
                if (out->uac_version == 0) out->uac_version = cur_uac;
                if (cur_subclass == AUDIO_SUBCLASS_CONTROL && out->ac_iface < 0) {
                    out->ac_iface = cur_iface;
                } else if (cur_subclass == AUDIO_SUBCLASS_STREAMING && cur_alt > 0) {
                    memset(&active_alt, 0, sizeof(active_alt));
                    active_alt.iface_num = cur_iface;
                    active_alt.alt_setting = cur_alt;
                    active_alt.uac_version = cur_uac;
                    in_as = true;
                }
            }
        } else if (dtype == DT_CS_INTERFACE && cur_class == USB_CLASS_AUDIO) {
            if (cur_subclass == AUDIO_SUBCLASS_CONTROL) {
                parse_ac_cs(p, dlen, cur_uac, out);
            } else if (cur_subclass == AUDIO_SUBCLASS_STREAMING && in_as && dlen >= 3) {
                uint8_t subtype = p[2];
                if (subtype == AS_GENERAL) {
                    active_alt_has_data = true;
                    if (cur_uac == 2 && dlen >= 16) {
                        active_alt.terminal_link = p[3];
                        active_alt.format_type = p[5];
                        uint32_t bm = read_le32(p + 6);
                        active_alt.raw_format_tag = bm;
                        if (bm & (1u << 0)) active_alt.format_flags |= UAC_FMT_PCM;
                        if (bm & (1u << 3)) active_alt.format_flags |= UAC_FMT_FLOAT;
                        if (bm & (1u << 31)) active_alt.format_flags |= UAC_FMT_RAW_DATA;
                        active_alt.channels = p[10];
                    } else if (cur_uac == 1 && dlen >= 7) {
                        active_alt.terminal_link = p[3];
                        uint16_t tag = read_le16(p + 5);
                        active_alt.raw_format_tag = tag;
                        if (tag == 0x0001u) active_alt.format_flags |= UAC_FMT_PCM;
                        if (tag == 0x0003u) active_alt.format_flags |= UAC_FMT_FLOAT;
                    }
                } else if (subtype == AS_FORMAT_TYPE && dlen >= 6) {
                    active_alt.format_type = p[3];
                    if (active_alt.format_type == 1) {
                        if (cur_uac == 2) {
                            active_alt.subslot_size = p[4];
                            active_alt.bit_resolution = p[5];
                        } else if (cur_uac == 1 && dlen >= 8) {
                            active_alt.channels = p[4];
                            active_alt.subslot_size = p[5];
                            active_alt.bit_resolution = p[6];
                            uint8_t n = p[7];
                            if (n == 0 && dlen >= 14) {
                                active_alt.has_continuous_rate = true;
                                active_alt.rate_min = read_le24(p + 8);
                                active_alt.rate_max = read_le24(p + 11);
                            } else if (n > 0) {
                                for (uint8_t i = 0; i < n && 8 + (size_t)i * 3 + 3 <= dlen; i++) {
                                    if (active_alt.num_rates < UAC_MAX_DISCRETE_RATES) {
                                        active_alt.rates[active_alt.num_rates++] = read_le24(p + 8 + i * 3);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if (dtype == DT_ENDPOINT && in_as && dlen >= 7) {
            uint8_t addr = p[2];
            uint8_t attr = p[3];
            uint16_t raw_mps = read_le16(p + 4);
            uint16_t mps = (uint16_t)((raw_mps & 0x07FFu) * (1u + ((raw_mps >> 11) & 0x03u)));
            uint8_t interval = p[6];
            last_ep_addr = addr;
            if ((attr & 0x03u) == 0x01u) {
                if ((addr & 0x80u) == 0) {
                    active_alt.ep_addr = addr;
                    active_alt.ep_sync_type = (attr >> 2) & 0x03u;
                    active_alt.ep_max_packet_size = mps;
                    active_alt.ep_interval = interval > 0 ? interval : 1;
                    active_alt_has_data = true;
                } else {
                    uint8_t usage = (attr >> 4) & 0x03u;
                    if (usage == 0x01u || active_alt.fb_ep_addr == 0) {
                        active_alt.fb_ep_addr = addr;
                        active_alt.fb_max_packet_size = mps;
                        active_alt.fb_interval = interval > 0 ? interval : 1;
                    }
                }
            }
        } else if (dtype == DT_CS_ENDPOINT && in_as && dlen >= 4 && p[2] == EP_GENERAL) {
            if (last_ep_addr == active_alt.ep_addr && active_alt.ep_addr != 0) {
                active_alt.ep_freq_control = (p[3] & 0x01u) != 0;
            }
        }

        pos += dlen;
    }
    COMMIT_ALT();
    #undef COMMIT_ALT

    if (out->num_alts > 0) {
        uint8_t term_link = out->alts[0].terminal_link;
        if (out->uac_version == 2) {
            const UacTerminal *in_term = find_terminal(out, term_link);
            if (in_term && !in_term->is_output) {
                out->resolved_clock_id = resolve_clock_id(out, in_term->clock_source_id);
            }
            if (out->resolved_clock_id < 0 && out->num_clocks > 0) {
                out->resolved_clock_id = out->clocks[0].clock_id;
            }
        }
        out->resolved_feature_id = find_feature_for_terminal(out, term_link);
        if (out->resolved_feature_id < 0 && out->num_features > 0) {
            out->resolved_feature_id = out->features[0].unit_id;
        }
    }

    return out->num_alts > 0 ? 0 : -1;
}

bool uac_alt_supports_rate(const UacAltSetting *alt, uint32_t sample_rate, bool is_high_speed) {
    if (!alt || sample_rate == 0 || alt->channels == 0 || alt->subslot_size == 0) return false;
    uint32_t intv = (alt->ep_interval > 0 && alt->ep_interval <= 4) ? (uint32_t)alt->ep_interval : 1u;
    uint32_t pps = (is_high_speed ? 8000u : 1000u) >> (intv - 1u);
    if (pps == 0) return false;
    uint32_t peak_frames = sample_rate / pps + (sample_rate % pps != 0u ? 1u : 0u);
    uint64_t peak_bytes = (uint64_t)peak_frames * (uint64_t)alt->channels * (uint64_t)alt->subslot_size;
    return peak_bytes <= alt->ep_max_packet_size;
}

static bool alt_declares_rate(const UacAltSetting *alt, const uint32_t *clock_rates, size_t num_rates, uint32_t rate) {
    if (alt->uac_version == 2) {
        if (!clock_rates || num_rates == 0) return false;
        for (size_t i = 0; i < num_rates; i++) {
            if (clock_rates[i] == rate) return true;
        }
        return false;
    }
    if (alt->has_continuous_rate) {
        return rate >= alt->rate_min && rate <= alt->rate_max;
    }
    for (uint8_t i = 0; i < alt->num_rates; i++) {
        if (alt->rates[i] == rate) return true;
    }
    return false;
}

int uac_select_pcm_alt(
    const UacDeviceInfo *info,
    const uint32_t *clock_rates,
    size_t num_rates,
    uint32_t sample_rate,
    uint8_t preferred_bits,
    uint8_t channels,
    bool is_high_speed) {
    if (!info || sample_rate == 0 || channels == 0) return -1;
    int exact = -1;
    int widen = -1;
    uint8_t widen_bits = 0xFF;
    int fallback = -1;
    uint8_t fallback_bits = 0;

    for (uint8_t i = 0; i < info->num_alts; i++) {
        const UacAltSetting *alt = &info->alts[i];
        if ((alt->format_flags & UAC_FMT_PCM) == 0) continue;
        if (alt->channels != channels) continue;
        if (alt->subslot_size < 2 || alt->subslot_size > 4) continue;
        if (!alt_declares_rate(alt, clock_rates, num_rates, sample_rate)) continue;
        if (!uac_alt_supports_rate(alt, sample_rate, is_high_speed)) continue;

        uint8_t bits = alt->bit_resolution;
        if (bits == preferred_bits) {
            if (exact < 0 || alt->subslot_size < info->alts[exact].subslot_size) exact = (int)i;
        } else if (bits > preferred_bits) {
            if (bits < widen_bits) { widen_bits = bits; widen = (int)i; }
        } else if (bits > fallback_bits) {
            fallback_bits = bits;
            fallback = (int)i;
        }
    }
    if (exact >= 0) return exact;
    if (widen >= 0) return widen;
    return fallback;
}

static int32_t read_src_sample_q31(int src_encoding, const uint8_t *p) {
    switch (src_encoding) {
        case UAC_PCM_S16_LE: {
            int16_t v = (int16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
            return (int32_t)((uint32_t)v << 16);
        }
        case UAC_PCM_S24_3LE: {
            uint32_t u = (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16);
            return (int32_t)(u << 8);
        }
        case UAC_PCM_S32_LE:
            return (int32_t)read_le32(p);
        case UAC_PCM_FLOAT32: {
            float f;
            memcpy(&f, p, sizeof(f));
            if (!(f == f)) f = 0.0f; /* NaN guard */
            if (f >= 1.0f) return INT32_MAX;
            if (f <= -1.0f) return INT32_MIN;
            double scaled = (double)f * 2147483648.0;
            if (scaled >= 2147483647.0) return INT32_MAX;
            if (scaled <= -2147483648.0) return INT32_MIN;
            return (int32_t)llround(scaled);
        }
        default:
            return 0;
    }
}

size_t uac_pack_pcm_samples(
    int src_encoding,
    const uint8_t *src,
    size_t frames,
    uint8_t channels,
    uint8_t dst_subslot,
    uint8_t dst_bits,
    uint8_t *dst) {
    if (!src || !dst || frames == 0 || channels == 0) return 0;
    size_t src_step;
    switch (src_encoding) {
        case UAC_PCM_S16_LE: src_step = 2; break;
        case UAC_PCM_S24_3LE: src_step = 3; break;
        case UAC_PCM_S32_LE:
        case UAC_PCM_FLOAT32: src_step = 4; break;
        default: return 0;
    }
    if (dst_subslot != 2 && dst_subslot != 3 && dst_subslot != 4) return 0;

    size_t total = frames * (size_t)channels;
    for (size_t i = 0; i < total; i++) {
        uint32_t u = (uint32_t)read_src_sample_q31(src_encoding, src + i * src_step);
        uint8_t *out = dst + i * dst_subslot;
        if (dst_subslot == 2) {
            uint16_t s16 = (uint16_t)(u >> 16);
            out[0] = (uint8_t)(s16 & 0xFFu);
            out[1] = (uint8_t)((s16 >> 8) & 0xFFu);
        } else if (dst_subslot == 3) {
            uint32_t s24 = u >> 8;
            out[0] = (uint8_t)(s24 & 0xFFu);
            out[1] = (uint8_t)((s24 >> 8) & 0xFFu);
            out[2] = (uint8_t)((s24 >> 16) & 0xFFu);
        } else {
            if (dst_bits <= 24) u &= 0xFFFFFF00u; /* left-aligned 24-in-32 */
            out[0] = (uint8_t)(u & 0xFFu);
            out[1] = (uint8_t)((u >> 8) & 0xFFu);
            out[2] = (uint8_t)((u >> 16) & 0xFFu);
            out[3] = (uint8_t)((u >> 24) & 0xFFu);
        }
    }
    return total * dst_subslot;
}

void uac_pacer_init(UacPacer *pacer, uint32_t sample_rate, uint32_t packets_per_sec, uint32_t max_frames_per_pkt) {
    memset(pacer, 0, sizeof(*pacer));
    if (packets_per_sec == 0) packets_per_sec = 8000;
    if (max_frames_per_pkt == 0) max_frames_per_pkt = 1;
    pacer->sample_rate = sample_rate;
    pacer->packets_per_sec = packets_per_sec;
    pacer->max_frames_per_pkt = max_frames_per_pkt;
    pacer->base_frames = sample_rate / packets_per_sec;
    pacer->rem_num = sample_rate % packets_per_sec;
    pacer->rem_acc = 0;

    uint64_t nominal_q16 = ((uint64_t)sample_rate << 16) / packets_per_sec;
    pacer->fb_q16 = (uint32_t)nominal_q16;
    pacer->fb_min_q16 = (uint32_t)((nominal_q16 * 9u) / 10u);
    pacer->fb_max_q16 = (uint32_t)((nominal_q16 * 11u) / 10u);
    pacer->fb_acc_q16 = 0;
}

uint32_t uac_pacer_next_frames(UacPacer *pacer) {
    uint32_t frames;
    if (pacer->use_feedback) {
        uint64_t total = (uint64_t)pacer->fb_acc_q16 + pacer->fb_q16;
        frames = (uint32_t)(total >> 16);
        pacer->fb_acc_q16 = (uint32_t)(total & 0xFFFFu);
    } else {
        frames = pacer->base_frames;
        uint32_t acc = pacer->rem_acc + pacer->rem_num;
        if (acc >= pacer->packets_per_sec) {
            acc -= pacer->packets_per_sec;
            frames++;
        }
        pacer->rem_acc = acc;
    }
    if (frames < 1) frames = 1;
    if (frames > pacer->max_frames_per_pkt) frames = pacer->max_frames_per_pkt;
    return frames;
}

bool uac_pacer_update_feedback(UacPacer *pacer, const uint8_t *buf, size_t len, bool is_high_speed) {
    if (!pacer || !buf) return false;
    uint32_t q16;
    if (is_high_speed && len >= 4) {
        q16 = read_le32(buf);
    } else if (!is_high_speed && len >= 3) {
        q16 = read_le24(buf) << 2;
    } else {
        return false;
    }
    if (q16 == 0) return false;
    if (q16 < pacer->fb_min_q16) q16 = pacer->fb_min_q16;
    if (q16 > pacer->fb_max_q16) q16 = pacer->fb_max_q16;
    pacer->fb_q16 = q16;
    pacer->use_feedback = true;
    return true;
}

int uac_ring_init(UacRing *ring, size_t capacity_pow2) {
    if (!ring || capacity_pow2 < 2 || (capacity_pow2 & (capacity_pow2 - 1)) != 0) return -1;
    uint8_t *mem = (uint8_t *)malloc(capacity_pow2);
    if (!mem) return -1;
    ring->data = mem;
    ring->capacity = capacity_pow2;
    ring->mask = capacity_pow2 - 1;
    atomic_init(&ring->read_pos, 0);
    atomic_init(&ring->write_pos, 0);
    atomic_init(&ring->underruns, 0);
    return 0;
}

void uac_ring_destroy(UacRing *ring) {
    if (!ring) return;
    free(ring->data);
    ring->data = NULL;
    ring->capacity = 0;
    ring->mask = 0;
}

void uac_ring_reset(UacRing *ring) {
    atomic_store_explicit(&ring->read_pos, 0, memory_order_relaxed);
    atomic_store_explicit(&ring->write_pos, 0, memory_order_relaxed);
    atomic_store_explicit(&ring->underruns, 0, memory_order_relaxed);
}

size_t uac_ring_available(const UacRing *ring) {
    size_t w = atomic_load_explicit(&ring->write_pos, memory_order_acquire);
    size_t r = atomic_load_explicit(&ring->read_pos, memory_order_relaxed);
    return w - r;
}

size_t uac_ring_free_space(const UacRing *ring) {
    size_t w = atomic_load_explicit(&ring->write_pos, memory_order_relaxed);
    size_t r = atomic_load_explicit(&ring->read_pos, memory_order_acquire);
    return ring->capacity - (w - r);
}

size_t uac_ring_write(UacRing *ring, const uint8_t *src, size_t len) {
    size_t w = atomic_load_explicit(&ring->write_pos, memory_order_relaxed);
    size_t r = atomic_load_explicit(&ring->read_pos, memory_order_acquire);
    size_t avail = ring->capacity - (w - r);
    if (len > avail) len = avail;
    if (len == 0) return 0;

    size_t idx = w & ring->mask;
    size_t first = ring->capacity - idx;
    if (first > len) first = len;
    memcpy(ring->data + idx, src, first);
    if (len > first) memcpy(ring->data, src + first, len - first);

    atomic_store_explicit(&ring->write_pos, w + len, memory_order_release);
    return len;
}

size_t uac_ring_read(UacRing *ring, uint8_t *dst, size_t len) {
    size_t r = atomic_load_explicit(&ring->read_pos, memory_order_relaxed);
    size_t w = atomic_load_explicit(&ring->write_pos, memory_order_acquire);
    size_t avail = w - r;
    size_t got = len <= avail ? len : avail;
    if (got > 0) {
        size_t idx = r & ring->mask;
        size_t first = ring->capacity - idx;
        if (first > got) first = got;
        memcpy(dst, ring->data + idx, first);
        if (got > first) memcpy(dst + first, ring->data, got - first);
        atomic_store_explicit(&ring->read_pos, r + got, memory_order_release);
    }
    if (got < len) {
        atomic_fetch_add_explicit(&ring->underruns, 1, memory_order_relaxed);
    }
    return got;
}
