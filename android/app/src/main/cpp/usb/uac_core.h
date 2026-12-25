#ifndef MELORA_UAC_CORE_H
#define MELORA_UAC_CORE_H

#include <stdatomic.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum {
    UAC_MAX_CLOCKS = 8,
    UAC_MAX_SELECTORS = 4,
    UAC_MAX_TERMINALS = 16,
    UAC_MAX_FEATURES = 16,
    UAC_MAX_ALT_SETTINGS = 24,
    UAC_MAX_DISCRETE_RATES = 16,
    UAC_MAX_SELECTOR_INPUTS = 8,
};

enum UacSyncType {
    UAC_SYNC_NONE = 0,
    UAC_SYNC_ASYNC = 1,
    UAC_SYNC_ADAPTIVE = 2,
    UAC_SYNC_SYNC = 3,
};

enum UacFormatFlags {
    UAC_FMT_PCM = 1u << 0,
    UAC_FMT_FLOAT = 1u << 1,
    UAC_FMT_RAW_DATA = 1u << 2,
};

enum UacPcmEncoding {
    UAC_PCM_S16_LE = 1,
    UAC_PCM_S24_3LE = 2,
    UAC_PCM_S32_LE = 3,
    UAC_PCM_FLOAT32 = 4,
};

typedef struct {
    uint8_t clock_id;
    uint8_t attributes;
    uint8_t controls;
    uint8_t assoc_terminal;
    bool freq_readable;
    bool freq_writable;
} UacClockSource;

typedef struct {
    uint8_t clock_id;
    uint8_t num_inputs;
    uint8_t source_ids[UAC_MAX_SELECTOR_INPUTS];
} UacClockSelector;

typedef struct {
    bool is_output;
    uint8_t terminal_id;
    uint16_t terminal_type;
    uint8_t assoc_terminal;
    uint8_t source_id;
    uint8_t clock_source_id;
    uint8_t channels;
} UacTerminal;

typedef struct {
    uint8_t unit_id;
    uint8_t source_id;
    uint8_t control_size;
    uint8_t num_channels;
    bool has_master_mute;
    bool has_master_volume;
    bool has_ch1_mute;
    bool has_ch1_volume;
} UacFeatureUnit;

typedef struct {
    uint8_t iface_num;
    uint8_t alt_setting;
    uint8_t uac_version;
    uint8_t terminal_link;
    uint8_t format_type;
    uint32_t format_flags;
    uint32_t raw_format_tag;
    uint8_t channels;
    uint8_t subslot_size;
    uint8_t bit_resolution;

    uint8_t ep_addr;
    uint8_t ep_sync_type;
    uint16_t ep_max_packet_size;
    uint8_t ep_interval;
    bool ep_freq_control;

    uint8_t fb_ep_addr;
    uint16_t fb_max_packet_size;
    uint8_t fb_interval;

    bool has_continuous_rate;
    uint32_t rate_min;
    uint32_t rate_max;
    uint8_t num_rates;
    uint32_t rates[UAC_MAX_DISCRETE_RATES];
} UacAltSetting;

typedef struct {
    uint16_t vendor_id;
    uint16_t product_id;
    uint8_t config_value;
    uint8_t uac_version;
    int ac_iface;
    int as_out_iface;

    uint8_t num_clocks;
    UacClockSource clocks[UAC_MAX_CLOCKS];
    uint8_t num_selectors;
    UacClockSelector selectors[UAC_MAX_SELECTORS];
    uint8_t num_terminals;
    UacTerminal terminals[UAC_MAX_TERMINALS];
    uint8_t num_features;
    UacFeatureUnit features[UAC_MAX_FEATURES];
    uint8_t num_alts;
    UacAltSetting alts[UAC_MAX_ALT_SETTINGS];

    int resolved_clock_id;
    int resolved_feature_id;
} UacDeviceInfo;

int uac_parse_descriptors(const uint8_t *desc, size_t len, UacDeviceInfo *out);
const UacFeatureUnit *uac_find_feature(const UacDeviceInfo *info, uint8_t id);

/* Exact isochronous packet-size check (no spurious +1 for rates divisible by pps). */
bool uac_alt_supports_rate(const UacAltSetting *alt, uint32_t sample_rate, bool is_high_speed);

/* Selects best PCM alt setting: exact depth -> lossless widening -> highest <= preferred. */
int uac_select_pcm_alt(
    const UacDeviceInfo *info,
    const uint32_t *clock_rates,
    size_t num_rates,
    uint32_t sample_rate,
    uint8_t preferred_bits,
    uint8_t channels,
    bool is_high_speed);

/* Packs interleaved PCM samples into USB wire layout (dst_subslot 2/3/4, dst_bits 16/24/32).
 * Returns bytes written, or 0 on unsupported format combination. */
size_t uac_pack_pcm_samples(
    int src_encoding,
    const uint8_t *src,
    size_t frames,
    uint8_t channels,
    uint8_t dst_subslot,
    uint8_t dst_bits,
    uint8_t *dst);

/* Exact packet frame pacer for Sync/Adaptive (Bresenham) and Async (Q16.16 feedback). */
typedef struct {
    uint32_t sample_rate;
    uint32_t packets_per_sec;
    uint32_t max_frames_per_pkt;

    uint32_t base_frames;
    uint32_t rem_num;
    uint32_t rem_acc;

    bool use_feedback;
    uint32_t fb_q16;
    uint32_t fb_min_q16;
    uint32_t fb_max_q16;
    uint32_t fb_acc_q16;
} UacPacer;

void uac_pacer_init(UacPacer *pacer, uint32_t sample_rate, uint32_t packets_per_sec, uint32_t max_frames_per_pkt);
uint32_t uac_pacer_next_frames(UacPacer *pacer);
bool uac_pacer_update_feedback(UacPacer *pacer, const uint8_t *buf, size_t len, bool is_high_speed);

/* Lock-free SPSC ring buffer (power-of-two capacity). */
typedef struct {
    uint8_t *data;
    size_t capacity;
    size_t mask;
    _Atomic size_t read_pos;
    _Atomic size_t write_pos;
    _Atomic uint64_t underruns;
} UacRing;

int uac_ring_init(UacRing *ring, size_t capacity_pow2);
void uac_ring_destroy(UacRing *ring);
void uac_ring_reset(UacRing *ring);
size_t uac_ring_available(const UacRing *ring);
size_t uac_ring_free_space(const UacRing *ring);
size_t uac_ring_write(UacRing *ring, const uint8_t *src, size_t len);
size_t uac_ring_read(UacRing *ring, uint8_t *dst, size_t len);

#ifdef __cplusplus
}
#endif

#endif
