#ifndef MELORA_DSD_PACKER_H
#define MELORA_DSD_PACKER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "uac_core.h"

#ifdef __cplusplus
extern "C" {
#endif

enum {
    DSD_SILENCE_BYTE = 0x69,
    DSD_DOP_MARKER_0 = 0x05,
    DSD_DOP_MARKER_1 = 0xFA,
};

typedef enum {
    DSD_OUT_PCM_FALLBACK = 0,
    DSD_OUT_DOP_S24_3LE = 1,
    DSD_OUT_DOP_S32_LE = 2,
    DSD_OUT_NATIVE_U32_BE = 3,
    DSD_OUT_NATIVE_U32_LE = 4,
} DsdOutputMode;

typedef enum {
    DSD_OK = 0,
    DSD_BLOCK_NOT_EXCLUSIVE_USB = 1,
    DSD_BLOCK_DSP_ACTIVE = 2,
    DSD_BLOCK_SPEED_NOT_UNITY = 3,
    DSD_BLOCK_SW_VOLUME = 4,
    DSD_BLOCK_UNSUPPORTED_CHANNELS = 5,
    DSD_BLOCK_INVALID_RATE = 6,
    DSD_BLOCK_NO_DAC_SUPPORT = 7,
} DsdBlockReason;

typedef struct {
    uint32_t dsd_bit_rate; /* e.g. 2822400 (DSD64), 5644800 (DSD128) */
    uint8_t channels;
} DsdSourceSpec;

typedef struct {
    bool exclusive_usb_active;
    bool dsp_or_eq_active;
    bool speed_is_unity;
    bool sw_volume_is_unity;
    bool allow_native_dsd;
    bool prefer_u32_le;
} DsdPlaybackState;

typedef struct {
    DsdOutputMode mode;
    DsdBlockReason reason;
    int alt_index;
    uint32_t usb_sample_rate;
    uint8_t subslot_size;
} DsdModeDecision;

DsdModeDecision dsd_select_output_mode(
    const DsdSourceSpec *src,
    const DsdPlaybackState *state,
    const UacDeviceInfo *dac,
    const uint32_t *clock_rates,
    size_t num_clock_rates,
    bool is_high_speed);

const char *dsd_mode_name(DsdOutputMode mode);
const char *dsd_reason_name(DsdBlockReason reason);

/* Streaming stereo MSB-first DSD -> DoP / Native DSD packer. */
typedef struct {
    DsdOutputMode mode;
    uint8_t marker_phase; /* 0 -> 0x05, 1 -> 0xFA */
    uint8_t carry[8];     /* up to 4 stereo DSD byte frames (2 bytes/frame) */
    uint8_t carry_frames; /* 0..3 */
} DsdPacker;

void dsd_packer_init(DsdPacker *p, DsdOutputMode mode);
void dsd_packer_reset(DsdPacker *p);

/* Output bytes per stereo packet frame (6 for DoP S24_3LE, 8 otherwise). */
size_t dsd_packer_frame_bytes(DsdOutputMode mode);
/* Input DSD byte-frames consumed per output frame (2 for DoP, 4 for Native U32). */
size_t dsd_packer_input_frames_per_out(DsdOutputMode mode);

/* Packs interleaved stereo MSB-first DSD bytes (L0,R0,L1,R1,...).
 * Returns bytes written to dst, updating *in_bytes_consumed if non-null. */
size_t dsd_packer_pack(
    DsdPacker *p,
    const uint8_t *src,
    size_t src_bytes,
    size_t *in_bytes_consumed,
    uint8_t *dst,
    size_t dst_cap);

/* Emits out_frames of DSD silence (0x69) while keeping DoP marker phase continuous. */
size_t dsd_packer_emit_silence(DsdPacker *p, size_t out_frames, uint8_t *dst, size_t dst_cap);

/* Pads any partial carry bytes with 0x69 and emits one final output frame if needed. */
size_t dsd_packer_flush(DsdPacker *p, uint8_t *dst, size_t dst_cap);

#ifdef __cplusplus
}
#endif

#endif
