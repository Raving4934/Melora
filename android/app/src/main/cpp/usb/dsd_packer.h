#ifndef MELORA_DSD_PACKER_H
#define MELORA_DSD_PACKER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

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
