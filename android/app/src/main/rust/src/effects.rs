const CHUNK: usize = 512;
const MAX_CHANNELS: usize = 8;
const MAX_FILTERS: usize = 9;
const FEEDBACK: f64 = 0.82;
const DELAYS: [f64; 6] = [0.0297, 0.0371, 0.0411, 0.0437, 0.0050, 0.0017];

pub struct Effects {
    pub channels: usize,
    current: Bank,
    next: Bank,
    room: Room,
    samples: Vec<f32>,
    fading: Vec<f32>,
    filtered: [f64; CHUNK * 2],
    fade_length: usize,
    fade_position: Option<usize>,
    queued: Bank,
    pending: bool,
}

impl Effects {
    pub fn new(rate: usize, channels: usize, peak_release: f64, damping: f64) -> Self {
        Self {
            channels,
            current: Bank::new(rate, peak_release),
            next: Bank::new(rate, peak_release),
            room: Room::new(rate, channels, damping),
            samples: vec![0.0; CHUNK * channels],
            fading: vec![0.0; CHUNK * channels],
            filtered: [0.0; CHUNK * 2],
            fade_length: ((rate as f64 * 0.050) as usize).max(2),
            fade_position: None,
            queued: Bank::new(rate, peak_release),
            pending: false,
        }
    }

    // 切换只覆盖待播音色。再次选择正在淡入的音色时，取消排队并保留淡化进度。
    pub fn configure(&mut self, concert: bool, coefficients: &[f64], reset: bool) {
        self.pending = !reset && !coefficients.is_empty();
        if reset {
            self.current.configure(concert, coefficients);
            self.fade_position = None;
            if concert {
                self.room.clear();
            }
        } else if self.pending {
            self.queued.configure(concert, coefficients);
        }
    }

    pub fn process(&mut self, input: &[u8], output: &mut [u8], width: i32) -> i32 {
        match width {
            2 => self.process_width::<2>(input, output),
            3 => self.process_width::<3>(input, output),
            4 => self.process_width::<4>(input, output),
            0 => self.process_width::<0>(input, output),
            -1 => self.process_width::<-1>(input, output),
            _ => unreachable!("invalid PCM encoding"),
        }
        if self.pending {
            2
        } else {
            i32::from(self.fade_position.is_some())
        }
    }

    fn process_width<const WIDTH: i32>(&mut self, input: &[u8], output: &mut [u8]) {
        let sample_bytes = pcm_bytes::<WIDTH>();
        let frame_bytes = sample_bytes * self.channels;
        let mut cursor = 0;
        let mut written = 0;
        while cursor < input.len() {
            if self.fade_position.is_none() && self.pending {
                std::mem::swap(&mut self.next, &mut self.queued);
                self.pending = false;
                if self.next.concert && !self.current.concert {
                    self.room.clear();
                }
                self.fade_position = Some(0);
            }
            if self.fade_position.is_none() && !self.current.active {
                break;
            }

            let capacity = self
                .fade_position
                .map_or(CHUNK, |position| CHUNK.min(self.fade_length - position));
            let frames = ((input.len() - cursor) / frame_bytes).min(capacity);
            let samples = frames * self.channels;
            let bytes = frames * frame_bytes;
            for (dst, src) in self.samples[..samples]
                .iter_mut()
                .zip(input[cursor..cursor + bytes].chunks_exact(sample_bytes))
            {
                *dst = decode::<WIDTH>(src);
            }

            let (modified_start, modified_end) = self.run_chunk(frames);
            if WIDTH <= 0 {
                // 浮点输出包含淡化首尾两帧。
                write_samples::<WIDTH>(
                    &self.samples[..samples],
                    &mut output[cursor..cursor + bytes],
                );
                written = cursor + bytes;
            } else if modified_start < modified_end {
                let start = cursor + modified_start * frame_bytes;
                let end = cursor + modified_end * frame_bytes;
                // 相邻转场之间完全直通的帧也保留原字节。
                output[written..start].copy_from_slice(&input[written..start]);
                write_samples::<WIDTH>(
                    &self.samples[modified_start * self.channels..modified_end * self.channels],
                    &mut output[start..end],
                );
                written = end;
            }
            cursor += bytes;
        }
        if WIDTH == -1 && written != 0 {
            // 转场结束后，同块剩余的浮点原声也须变为小端。
            for (src, dst) in input[written..]
                .chunks_exact(4)
                .zip(output[written..].chunks_exact_mut(4))
            {
                dst.copy_from_slice(&[src[3], src[2], src[1], src[0]]);
            }
        } else {
            output[written..].copy_from_slice(&input[written..]);
        }
    }

    fn run_chunk(&mut self, frames: usize) -> (usize, usize) {
        let channels = self.channels;
        let samples = &mut self.samples[..frames * channels];
        let Some(position) = self.fade_position else {
            self.current.filter(samples, channels, &mut self.filtered);
            self.current.finish(samples, channels, &mut self.room);
            return (0, frames);
        };

        let fading = &mut self.fading[..samples.len()];
        fading.copy_from_slice(samples);
        self.current.filter(samples, channels, &mut self.filtered);
        self.next.filter(fading, channels, &mut self.filtered);
        let keep_room = self.current.concert && self.next.concert;
        if !keep_room {
            self.current.finish(samples, channels, &mut self.room);
            self.next.finish(fading, channels, &mut self.room);
        }

        let denominator = (self.fade_length - 1) as f64;
        for (index, (frame, other)) in samples
            .chunks_exact_mut(channels)
            .zip(fading.chunks_exact(channels))
            .enumerate()
        {
            // 同源信号等幅淡化，避免中点增益突起。
            let t = (position + index) as f64 / denominator;
            let mix = t * t * (3.0 - 2.0 * t);
            for (sample, &target) in frame.iter_mut().zip(other) {
                *sample = (*sample as f64 * (1.0 - mix) + target as f64 * mix) as f32;
            }
        }
        if keep_room {
            self.current.finish(samples, channels, &mut self.room);
        }

        let completed = position + frames == self.fade_length;
        // 淡化首尾若完全是原声，保留该帧的整数字节。
        let modified = if self.current.active || self.next.active {
            (
                usize::from(position == 0 && !self.current.active),
                frames - usize::from(completed && !self.next.active),
            )
        } else {
            (0, 0)
        };
        if completed {
            if keep_room {
                self.next.peak_gain = self.current.peak_gain;
                self.next.peak_hold = self.current.peak_hold;
            }
            std::mem::swap(&mut self.current, &mut self.next);
            self.fade_position = None;
        } else {
            self.fade_position = Some(position + frames);
        }
        modified
    }
}

struct Bank {
    active: bool,
    concert: bool,
    gain: f64,
    filters: Vec<Biquad>,
    peak_release: f64,
    peak_hold_frames: usize,
    peak_gain: f64,
    peak_hold: usize,
}

impl Bank {
    fn new(rate: usize, peak_release: f64) -> Self {
        Self {
            active: false,
            concert: false,
            gain: 1.0,
            filters: Vec::with_capacity(MAX_FILTERS),
            peak_release,
            peak_hold_frames: (rate as f64 * 0.015) as usize,
            peak_gain: 1.0,
            peak_hold: 0,
        }
    }

    fn configure(&mut self, concert: bool, values: &[f64]) {
        self.concert = concert;
        self.gain = values[0];
        self.peak_gain = 1.0;
        self.peak_hold = 0;
        self.filters.clear();
        for &coefficients in values[1..].as_chunks::<5>().0 {
            self.filters.push(Biquad {
                coefficients,
                ..Biquad::default()
            });
        }
        self.active = concert || !self.filters.is_empty() || self.gain != 1.0;
    }

    fn filter(&mut self, samples: &mut [f32], channels: usize, buffer: &mut [f64]) {
        if self.filters.is_empty() && self.gain == 1.0 {
            samples
                .iter_mut()
                .for_each(|sample| *sample = clean(*sample));
        } else if channels % 2 == 0 {
            self.filter_group::<2>(samples, channels, buffer);
        } else {
            self.filter_group::<1>(samples, channels, buffer);
        }
    }

    // 同一声道内存在前后帧依赖。相邻声道并行计算，保持每个样本的运算次序。
    fn filter_group<const N: usize>(
        &mut self,
        samples: &mut [f32],
        channels: usize,
        buffer: &mut [f64],
    ) {
        let scratch = &mut buffer.as_chunks_mut::<N>().0[..samples.len() / channels];
        for channel in (0..channels).step_by(N) {
            for (slot, frame) in scratch.iter_mut().zip(samples.chunks_exact(channels)) {
                for c in 0..N {
                    slot[c] = clean(frame[channel + c]) as f64 * self.gain;
                }
            }
            for filter in &mut self.filters {
                filter.process(scratch, channel);
            }
            for (frame, slot) in samples.chunks_exact_mut(channels).zip(&*scratch) {
                for c in 0..N {
                    frame[channel + c] = slot[c] as f32;
                }
            }
        }
    }

    fn finish(&mut self, samples: &mut [f32], channels: usize, room: &mut Room) {
        if self.concert {
            room.process(samples, channels);
        }
        if !self.active {
            return;
        }
        for frame in samples.chunks_exact_mut(channels) {
            let mut peak: f64 = 0.0;
            for sample in &mut *frame {
                if sample.is_finite() {
                    peak = peak.max((*sample as f64).abs());
                } else {
                    *sample = 0.0;
                }
            }
            let required = if peak > 0.98 { 0.98 / peak } else { 1.0 };
            if required <= self.peak_gain {
                self.peak_gain = required;
                self.peak_hold = self.peak_hold_frames;
            } else if self.peak_hold != 0 {
                self.peak_hold -= 1;
            } else {
                self.peak_gain += (1.0 - self.peak_gain) * self.peak_release;
            }
            if self.peak_gain != 1.0 {
                for sample in frame {
                    *sample = (*sample as f64 * self.peak_gain) as f32;
                }
            }
        }
    }
}

#[derive(Clone, Copy, Default)]
struct Biquad {
    coefficients: [f64; 5],
    first: [f64; MAX_CHANNELS],
    second: [f64; MAX_CHANNELS],
}

impl Biquad {
    fn process<const N: usize>(&mut self, buffer: &mut [[f64; N]], channel: usize) {
        let [b0, b1, b2, a1, a2] = self.coefficients;
        let mut first = *self.first[channel..].first_chunk::<N>().unwrap();
        let mut second = *self.second[channel..].first_chunk::<N>().unwrap();
        for frame in buffer {
            for i in 0..N {
                let input = frame[i];
                let output = b0 * input + first[i];
                first[i] = b1 * input - a1 * output + second[i];
                second[i] = b2 * input - a2 * output;
                frame[i] = output;
            }
        }
        for i in 0..N {
            self.first[channel + i] = if first[i].abs() < 1e-24 {
                0.0
            } else {
                first[i]
            };
            self.second[channel + i] = if second[i].abs() < 1e-24 {
                0.0
            } else {
                second[i]
            };
        }
    }
}

fn clean(raw: f32) -> f32 {
    if raw.is_finite() {
        raw.clamp(-1.0, 1.0)
    } else {
        0.0
    }
}

struct Delay {
    samples: Vec<f32>,
    position: usize,
    damped: f64,
}

impl Delay {
    fn read_and_write(&mut self, update: impl FnOnce(f64, &mut f64) -> f64) -> f64 {
        let previous = self.samples[self.position] as f64;
        self.samples[self.position] = update(previous, &mut self.damped) as f32;
        self.position += 1;
        if self.position == self.samples.len() {
            self.position = 0;
        }
        previous
    }
}

struct Room {
    lines: Vec<[Delay; 6]>,
    wet: [f64; CHUNK],
    damping: f64,
    comb_gain: f64,
}

impl Room {
    fn new(rate: usize, channels: usize, damping: f64) -> Self {
        let lines = (0..channels)
            .map(|channel| {
                DELAYS.map(|delay| Delay {
                    samples: vec![
                        0.0;
                        (((delay + (channel % 2) as f64 * 0.0007) * rate as f64) as usize)
                            .max(1)
                    ],
                    position: 0,
                    damped: 0.0,
                })
            })
            .collect();
        Self {
            lines,
            wet: [0.0; CHUNK],
            damping,
            comb_gain: (1.0 - FEEDBACK * FEEDBACK).sqrt() / 2.0,
        }
    }

    fn clear(&mut self) {
        for delay in self.lines.iter_mut().flatten() {
            delay.samples.fill(0.0);
            delay.position = 0;
            delay.damped = 0.0;
        }
    }

    fn process(&mut self, samples: &mut [f32], channels: usize) {
        let wet = &mut self.wet[..samples.len() / channels];
        let damping = self.damping;
        for (channel, lines) in self.lines.iter_mut().enumerate() {
            wet.fill(0.0);
            for line in &mut lines[..4] {
                for (frame, sum) in samples.chunks_exact(channels).zip(&mut *wet) {
                    let delayed = line.read_and_write(|previous, damped| {
                        *damped += damping * (previous - *damped);
                        frame[channel] as f64 + FEEDBACK * *damped
                    });
                    *sum += delayed * self.comb_gain;
                }
            }
            for line in &mut lines[4..] {
                for sum in &mut *wet {
                    let mut value = 0.0;
                    line.read_and_write(|previous, _| {
                        value = previous - 0.5 * *sum;
                        *sum + 0.5 * value
                    });
                    *sum = value;
                }
            }
            for (frame, &value) in samples.chunks_exact_mut(channels).zip(&*wet) {
                frame[channel] = (frame[channel] + value as f32 * 0.45) * 0.9119215;
            }
        }
    }
}

const fn pcm_bytes<const WIDTH: i32>() -> usize {
    if WIDTH <= 0 {
        4
    } else {
        WIDTH as usize
    }
}

#[inline]
fn decode<const WIDTH: i32>(bytes: &[u8]) -> f32 {
    match WIDTH {
        2 => i16::from_le_bytes([bytes[0], bytes[1]]) as f32 / 32768.0,
        3 => (i32::from_le_bytes([0, bytes[0], bytes[1], bytes[2]]) >> 8) as f32 / 8388608.0,
        4 => i32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]) as f32 / 2147483648.0,
        0 => f32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]),
        -1 => f32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]),
        _ => unreachable!(),
    }
}

#[inline]
fn encode<const WIDTH: i32>(sample: f32, output: &mut [u8]) {
    if WIDTH <= 0 {
        output.copy_from_slice(&sample.to_le_bytes());
    } else {
        let scale = 1_i64 << (8 * WIDTH - 1);
        let sample = if sample.is_finite() {
            sample as f64
        } else {
            0.0
        };
        // 与 roundToInt 一致，恰好半格时向正无穷舍入。
        let rounded = (sample * scale as f64 + 0.5).floor() as i32;
        let value = if WIDTH == 4 {
            rounded
        } else {
            rounded.clamp(-scale as i32, (scale - 1) as i32)
        };
        output.copy_from_slice(&value.to_le_bytes()[..WIDTH as usize]);
    }
}

fn write_samples<const WIDTH: i32>(samples: &[f32], output: &mut [u8]) {
    for (&sample, bytes) in samples
        .iter()
        .zip(output.chunks_exact_mut(pcm_bytes::<WIDTH>()))
    {
        encode::<WIDTH>(sample, bytes);
    }
}

#[test]
fn integer_effects_round_negative_half_steps_towards_positive_infinity() {
    fn check<const WIDTH: i32>() {
        let scale = 1_i64 << (WIDTH * 8 - 1);
        let half = 0.5 / scale as f32;
        for (sample, expected) in [(-1.0, -scale), (-half, 0), (half, 1), (1.0, scale - 1)] {
            let mut bytes = [0; 4];
            let dst = &mut bytes[..WIDTH as usize];
            encode::<WIDTH>(sample, dst);
            assert_eq!(dst, &expected.to_le_bytes()[..WIDTH as usize]);
            assert_eq!(decode::<WIDTH>(dst), expected as f32 / scale as f32);
        }
    }
    check::<2>();
    check::<3>();
    check::<4>();
}

#[test]
fn adjacent_fades_keep_the_same_unmodified_pcm32_frames_across_blocks() {
    let rate = 48_000;
    let first_block = 1_024;
    let after_off = 2_400 - first_block;
    let sample = 0x6000_0021_i32.to_le_bytes();
    let input = sample.repeat(after_off + 2_400 + 64);
    let render = |chunk_frames: usize| {
        let mut effects = Effects::new(rate, 1, 0.00017, 0.4);
        effects.configure(false, &[0.8], true);
        effects.configure(false, &[1.0], false);
        let mut first = vec![0; first_block * 4];
        assert_eq!(effects.process(&input[..first.len()], &mut first, 4), 1);
        effects.configure(false, &[0.9], false);
        let mut output = vec![0; input.len()];
        let mut phase = 2;
        for (source, sink) in input
            .chunks(chunk_frames * 4)
            .zip(output.chunks_mut(chunk_frames * 4))
        {
            phase = effects.process(source, sink, 4);
        }
        assert_eq!(phase, 0);
        output
    };
    let whole = render(input.len() / 4);
    assert_eq!(
        &whole[(after_off - 1) * 4..(after_off + 1) * 4],
        &sample.repeat(2)
    );
    assert_eq!(whole, render(after_off));
}

#[test]
fn paired_filters_match_independent_channels_across_blocks() {
    let mut stereo = Biquad {
        coefficients: [0.625, 0.3, -0.125, -0.25, 0.0625],
        ..Biquad::default()
    };
    let mut mono = [stereo; 2];
    for n in [1, 511, 512, 17] {
        let mut frames: Vec<_> = (0..n)
            .map(|i| [i as f64 / 31.0, -(i as f64) / 19.0])
            .collect();
        let input = frames.clone();
        stereo.process(&mut frames, 6);
        for ch in 0..2 {
            let mut lane: Vec<_> = input.iter().map(|frame| [frame[ch]]).collect();
            mono[ch].process(&mut lane, 0);
            for (frame, sample) in frames.iter().zip(lane) {
                assert_eq!(frame[ch].to_bits(), sample[0].to_bits());
            }
        }
    }
}
