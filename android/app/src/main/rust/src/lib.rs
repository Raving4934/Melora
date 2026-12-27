mod pcm;

// JNI 校验直接缓冲区边界。输出缓冲区由处理器独占，输入可从任意字节偏移开始。
#[no_mangle]
unsafe extern "C" fn pack_pcm(
    input: *const u8,
    size: usize,
    output: *mut u8,
    capacity: usize,
    width: i32,
) -> usize {
    let input = std::slice::from_raw_parts(input, size);
    let output = std::slice::from_raw_parts_mut(output, capacity);
    pcm::pack(input, output, width)
}
