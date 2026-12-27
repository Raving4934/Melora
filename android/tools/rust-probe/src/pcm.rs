// 和 FloatToWidePcmProcessor 一致，宽整数在半格处远离 0，16 位沿用 roundToInt 规则。
pub fn pack(input: &[f32], output: &mut [u8], bits: usize) -> usize {
    let width = bits / 8;
    if !matches!(bits, 16 | 24 | 32) || input.len() > output.len() / width {
        return 0;
    }
    let scale = (1u32 << (bits - 1)) as f64;
    for (&sample, dst) in input.iter().zip(output.chunks_exact_mut(width)) {
        let scaled = if sample.is_finite() {
            sample as f64 * scale
        } else {
            0.0
        };
        let rounded = if bits == 16 {
            (scaled + 0.5).floor()
        } else {
            scaled.round()
        };
        let value = rounded.clamp(-scale, scale - 1.0) as i32;
        dst.copy_from_slice(&value.to_le_bytes()[..width]);
    }
    input.len() * width
}

#[test]
fn endpoints_clipping_and_half_steps() {
    for bits in [16, 24, 32] {
        let width = bits / 8;
        let half = 0.5 / (1u32 << (bits - 1)) as f32;
        let samples = [-2.0, -half, half, 1.0, f32::NAN, f32::INFINITY];
        let mut bytes = [0x55; 24];
        assert_eq!(pack(&samples, &mut bytes, bits), 6 * width);
        let min = -1i64 << (bits - 1);
        let values = [min, if bits == 16 { 0 } else { -1 }, 1, !min, 0, 0];
        for (chunk, value) in bytes.chunks_exact(width).zip(values) {
            assert_eq!(chunk, &value.to_le_bytes()[..width]);
        }
        assert_eq!(pack(&samples, &mut bytes[..6 * width - 1], bits), 0);
    }
}
