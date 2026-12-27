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

mod tempo;
use tempo::Tempo;

// 播放线程独占处理器。从 flush 到最后一块输出或 reset，调用方持有唯一句柄。
#[no_mangle]
extern "C" fn tempo_create(
    rate: i32,
    channels: i32,
    speed: f32,
    pitch: f32,
    output: i32,
    float: u8,
) -> *mut Tempo {
    if rate < 400
        || channels <= 0
        || output <= 0
        || !(speed / pitch).is_finite()
        || speed / pitch <= 0.0
        || !(rate as f32 / output as f32 * pitch).is_finite()
        || pitch <= 0.0
    {
        return std::ptr::null_mut();
    }
    Box::into_raw(Box::new(Tempo::new(
        rate as usize,
        channels as usize,
        speed,
        pitch,
        output as usize,
        float != 0,
    )))
}

// 空输入标记 EOS。一次回传待处理和可读字节数，查询时钟与 isEnded 无需再次跨 JNI。
#[no_mangle]
unsafe extern "C" fn tempo_queue(state: &mut Tempo, input: *const u8, size: usize) -> i64 {
    if input.is_null() {
        state.end();
    } else {
        state.queue(std::slice::from_raw_parts(input, size));
    }
    ((state.pending_bytes() as i64) << 32) | state.output_bytes() as i64
}

#[no_mangle]
unsafe extern "C" fn tempo_read(state: &mut Tempo, output: *mut u8, size: usize) -> usize {
    state.read(std::slice::from_raw_parts_mut(output, size))
}

#[no_mangle]
extern "C" fn tempo_flush(state: &mut Tempo) {
    state.flush();
}

#[no_mangle]
unsafe extern "C" fn tempo_release(state: *mut Tempo) {
    drop(Box::from_raw(state));
}
