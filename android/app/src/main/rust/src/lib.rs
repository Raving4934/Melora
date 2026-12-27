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

mod resample;
mod tempo;
use resample::Resampler;
use tempo::Tempo;

enum Processor {
    Tempo(Tempo),
    Rate(Resampler),
}

// 播放线程独占处理器。从 flush 到最后一块输出或 reset，调用方持有唯一句柄。
#[no_mangle]
extern "C" fn tempo_create(
    rate: i32,
    channels: i32,
    speed: f32,
    pitch: f32,
    output: i32,
    float: u8,
) -> *mut Processor {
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
    Box::into_raw(Box::new(Processor::Tempo(Tempo::new(
        rate as usize,
        channels as usize,
        speed,
        pitch,
        output as usize,
        float != 0,
    ))))
}

#[no_mangle]
extern "C" fn resampler_create(
    step: i32,
    phases: i32,
    channels: i32,
    symmetric: u8,
) -> *mut Processor {
    if step <= 0 || phases <= 0 || channels <= 0 {
        return std::ptr::null_mut();
    }
    Box::into_raw(Box::new(Processor::Rate(Resampler::new(
        step as usize,
        phases as usize,
        channels as usize,
        symmetric != 0,
    ))))
}

// 空输入标记 EOS。高 32 位仅供倍速时钟计算，低 32 位是本次可读字节数。
#[no_mangle]
unsafe extern "C" fn dsp_queue(
    state: &mut Processor,
    input: *const u8,
    size: usize,
    integer_width: i32,
) -> i64 {
    let input = (!input.is_null()).then(|| std::slice::from_raw_parts(input, size));
    match state {
        Processor::Rate(rate) => rate.queue(input, integer_width),
        Processor::Tempo(tempo) => {
            match input {
                Some(data) => tempo.queue(data),
                None => tempo.end(),
            }
            ((tempo.pending_bytes() as i64) << 32) | tempo.output_bytes() as i64
        }
    }
}

#[no_mangle]
unsafe extern "C" fn dsp_read(state: &mut Processor, output: *mut u8, size: usize) -> usize {
    let buffer = std::slice::from_raw_parts_mut(output, size);
    match state {
        Processor::Rate(rate) => rate.read(buffer),
        Processor::Tempo(tempo) => tempo.read(buffer),
    }
}

#[no_mangle]
extern "C" fn dsp_flush(state: &mut Processor) {
    match state {
        Processor::Rate(rate) => rate.flush(),
        Processor::Tempo(tempo) => tempo.flush(),
    }
}

#[no_mangle]
unsafe extern "C" fn dsp_release(state: *mut Processor) {
    drop(Box::from_raw(state));
}
