// 跟随 PcmPipeline，16 位按 Media3 缩放截断，宽整数在半格处远离 0。
pub fn pack(input: &[u8], output: &mut [u8], width: i32) -> usize {
    match width {
        2 => encode::<2>(input, output),
        3 => encode::<3>(input, output),
        4 => encode::<4>(input, output),
        _ => 0,
    }
}

// 位宽只在批次入口选择一次，让各个样本使用固定写入步长。
fn encode<const WIDTH: usize>(input: &[u8], output: &mut [u8]) -> usize {
    let (input, extra) = input.as_chunks::<4>();
    let (frames, _) = output.as_chunks_mut::<WIDTH>();
    if !extra.is_empty() || input.len() > frames.len() {
        return 0;
    }
    // 乘二的整数次幂只改变指数。宽整数先按半格远离零舍入，再饱和到目标范围。
    let scale = 1i64 << (8 * WIDTH - 1);
    for (&sample, dst) in input.iter().zip(frames) {
        let sample = f32::from_le_bytes(sample);
        let value = if WIDTH == 2 {
            (sample.clamp(-1.0, 1.0) * i16::MAX as f32) as i32
        } else if sample.is_finite() {
            let rounded = (sample * scale as f32).round() as i32;
            rounded.clamp(-scale as i32, (scale - 1) as i32)
        } else {
            0
        };
        dst.copy_from_slice(&value.to_le_bytes()[..WIDTH]);
    }
    input.len() * WIDTH
}

#[test]
fn endpoints_clipping_and_half_steps() {
    for bits in [16, 24, 32] {
        let width = bits / 8;
        let half = 0.5 / (1u32 << (bits - 1)) as f32;
        let samples = [-2.0, -half, half, 1.0, f32::NAN, f32::INFINITY];
        let input: Vec<_> = samples.into_iter().flat_map(f32::to_le_bytes).collect();
        let mut bytes = [0x55; 24];
        assert_eq!(pack(&input, &mut bytes, width as i32), 6 * width);
        let min = -1i64 << (bits - 1);
        let values = if bits == 16 {
            [-32767, 0, 0, 32767, 0, 32767]
        } else {
            [min, -1, 1, !min, 0, 0]
        };
        for (chunk, value) in bytes.chunks_exact(width).zip(values) {
            assert_eq!(chunk, &value.to_le_bytes()[..width]);
        }
        assert_eq!(pack(&input, &mut bytes[..6 * width - 1], width as i32), 0);
    }
}
