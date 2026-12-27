//! Android 单独的批处理对照。不与应用默认构建链接。
pub mod effects;
pub mod library;
pub mod pcm;
pub mod resample;
pub mod tempo;

// 唯一 JNI 入口的内部 C ABI。两个 direct buffer 由隔离评测端独占，均从偏移 0 开始。
#[cfg(target_os = "android")]
#[no_mangle]
unsafe extern "C" fn melora_probe(
    op: i32,
    rate: usize,
    src: *const u8,
    len: usize,
    dst: *mut u8,
    cap: usize,
) -> i32 {
    if len == 0
        || len > 32 << 20
        || cap < len
        || cap > 64 << 20
        || src.is_null()
        || dst.is_null()
        || (src as usize).abs_diff(dst as usize)
            < if (src as usize) < dst as usize {
                len
            } else {
                cap
            }
    {
        return -1;
    }
    // SAFETY: JNI 仅同步持有独立的、已初始化的 direct ByteBuffer，按实际容量传入。
    if op == 5 {
        return library::run(
            std::slice::from_raw_parts(src, len),
            std::slice::from_raw_parts_mut(dst, cap),
        ) as i32;
    }
    if !matches!(rate, 44100 | 96000 | 192000 | 384000)
        || !len.is_multiple_of(8)
        || !src.cast::<f32>().is_aligned()
        || !dst.cast::<f32>().is_aligned()
    {
        return -1;
    }
    let input = std::slice::from_raw_parts(src.cast::<f32>(), len / 4);
    if matches!(op, 16 | 24 | 32) {
        return pcm::pack(input, std::slice::from_raw_parts_mut(dst, cap), op as usize) as i32;
    }
    let output = std::slice::from_raw_parts_mut(dst.cast::<f32>(), cap / 4);
    let samples = match op {
        2 => effects::run(input, output, rate),
        3 => resample::run(input, output, rate),
        4 => tempo::run(input, output, rate),
        _ => return -1,
    };
    (samples * 4) as i32
}
