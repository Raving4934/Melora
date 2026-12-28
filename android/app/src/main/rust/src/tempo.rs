// 流式 AMDF 时域拉伸。Media3 Sonic 的许可见 THIRD_PARTY_NOTICES.md。
const MIN_PITCH_HZ: usize = 65;
const MAX_PITCH_HZ: usize = 400;
const AMDF_HZ: usize = 4_000;
const EXACT_SKIP_LIMIT: usize = 12;

pub(crate) struct Tempo(Samples);

enum Samples {
    Short(Stream<i16>),
    Float(Stream<f32>),
}

macro_rules! dispatch {
    ($samples:expr, $stream:ident => $operation:expr) => {
        match $samples {
            Samples::Short($stream) => $operation,
            Samples::Float($stream) => $operation,
        }
    };
}

impl Tempo {
    pub fn new(
        rate: usize,
        channels: usize,
        speed: f32,
        pitch: f32,
        out_rate: usize,
        float: bool,
    ) -> Self {
        if float {
            Self(Samples::Float(Stream::new(
                rate, channels, speed, pitch, out_rate,
            )))
        } else {
            Self(Samples::Short(Stream::new(
                rate, channels, speed, pitch, out_rate,
            )))
        }
    }

    pub fn queue(&mut self, input: &[u8]) {
        dispatch!(&mut self.0, stream => stream.queue(input));
    }

    pub fn end(&mut self) {
        dispatch!(&mut self.0, stream => stream.end());
    }

    pub fn flush(&mut self) {
        dispatch!(&mut self.0, stream => stream.flush());
    }

    pub fn pending_bytes(&self) -> usize {
        dispatch!(&self.0, stream => stream.pending_bytes())
    }

    pub fn output_bytes(&self) -> usize {
        dispatch!(&self.0, stream => stream.output_bytes())
    }

    pub fn read(&mut self, output: &mut [u8]) -> usize {
        dispatch!(&mut self.0, stream => stream.read(output))
    }
}

trait Pcm: Copy + Default + PartialEq {
    const BYTES: usize;
    const INTEGER: bool;

    fn decode(bytes: &[u8]) -> Self;
    fn encode(self, bytes: &mut [u8]);
    fn mean<const STEP: usize>(samples: &[Self], inverse: f32, exact: bool) -> Self;
    fn distance(left: Self, right: Self) -> f64;
    fn frame_distance(left: &[Self], right: &[Self]) -> f64;
    fn blend(left: Self, right: Self, left_weight: u64, right_weight: u64) -> Self;
}

impl Pcm for i16 {
    const BYTES: usize = 2;
    const INTEGER: bool = true;

    fn decode(bytes: &[u8]) -> Self {
        Self::from_le_bytes([bytes[0], bytes[1]])
    }

    fn encode(self, bytes: &mut [u8]) {
        bytes.copy_from_slice(&self.to_le_bytes());
    }

    fn mean<const STEP: usize>(samples: &[Self], _: f32, _: bool) -> Self {
        let sum: i32 = samples
            .iter()
            .step_by(STEP)
            .map(|&sample| sample as i32)
            .sum();
        (sum / (samples.len() / STEP) as i32) as Self
    }

    fn distance(left: Self, right: Self) -> f64 {
        (left as i32 - right as i32).abs() as f64
    }

    fn frame_distance(left: &[Self], right: &[Self]) -> f64 {
        let sum = |frame: &[Self]| frame.iter().map(|&sample| sample as i32).sum::<i32>();
        (sum(left) - sum(right)).abs() as f64
    }

    fn blend(left: Self, right: Self, left_weight: u64, right_weight: u64) -> Self {
        let (left_weight, right_weight) = (left_weight as i64, right_weight as i64);
        ((left as i64 * left_weight + right as i64 * right_weight) / (left_weight + right_weight))
            as Self
    }
}

impl Pcm for f32 {
    const BYTES: usize = 4;
    const INTEGER: bool = false;

    fn decode(bytes: &[u8]) -> Self {
        Self::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]])
    }

    fn encode(self, bytes: &mut [u8]) {
        bytes.copy_from_slice(&self.to_le_bytes());
    }

    fn mean<const STEP: usize>(samples: &[Self], inverse: f32, exact: bool) -> Self {
        if exact {
            let sum = samples
                .iter()
                .step_by(STEP)
                .fold(0.0_f64, |sum, &sample| sum + sample as f64);
            (sum / (samples.len() / STEP) as f64) as Self
        } else {
            samples
                .iter()
                .step_by(STEP)
                .fold(0.0_f32, |sum, &sample| sum + sample)
                * inverse
        }
    }

    fn distance(left: Self, right: Self) -> f64 {
        (left - right).abs() as f64
    }

    fn frame_distance(left: &[Self], right: &[Self]) -> f64 {
        match (left, right) {
            ([a], [b]) => (a - b).abs() as f64,
            ([a, b], [c, d]) => ((a + b) - (c + d)).abs() as f64,
            _ => {
                let sum = |frame: &[Self]| {
                    frame
                        .iter()
                        .fold(0.0_f64, |sum, &sample| sum + sample as f64)
                };
                (sum(left) - sum(right)).abs()
            }
        }
    }

    fn blend(left: Self, right: Self, left_weight: u64, right_weight: u64) -> Self {
        (left * left_weight as f32 + right * right_weight as f32)
            / (left_weight + right_weight) as f32
    }
}

#[derive(Clone, Copy, Default)]
struct PitchScore {
    period: usize,
    min_diff: f64,
    max_diff: f64,
}

struct PitchSearch<T> {
    min: usize,
    max: usize,
    skip: usize,
    base_skip: usize,
    coarse_factor: usize,
    mid_step: usize,
    base: Vec<T>,
    mid: Vec<T>,
    coarse: Vec<T>,
    previous: PitchScore,
}

impl<T: Pcm> PitchSearch<T> {
    fn new(rate: usize) -> Self {
        let max = rate / MIN_PITCH_HZ;
        let skip = (rate / AMDF_HZ).max(1);
        let base_skip = skip.div_ceil(EXACT_SKIP_LIMIT).max(2);
        let coarse_factor = (skip / base_skip).max(1);
        let mid_step = if coarse_factor >= 6 { 3 } else { 1 };
        let mut base_len = 2 * max;
        let (mid_len, coarse_len) = if skip > EXACT_SKIP_LIMIT {
            base_len /= base_skip;
            (
                if mid_step > 1 { base_len / mid_step } else { 0 },
                base_len / coarse_factor,
            )
        } else {
            (0, 0)
        };
        Self {
            min: rate / MAX_PITCH_HZ,
            max,
            skip,
            base_skip,
            coarse_factor,
            mid_step,
            base: vec![T::default(); base_len],
            mid: vec![T::default(); mid_len],
            coarse: vec![T::default(); coarse_len],
            previous: PitchScore::default(),
        }
    }

    fn find(&mut self, input: &[T], channels: usize) -> (usize, bool) {
        let mut score = self.search::<1>(input, channels);
        // 左右相消会让单声道周期搜索失去信息。用左声道重算，淡化仍保留双声道。
        let use_left = channels == 2 && score.max_diff == 0.0 && has_signal(input);
        if use_left {
            score = self.search::<2>(input, channels);
        }
        if score.period == 0 {
            score.period = self.min;
        }
        let previous = std::mem::replace(&mut self.previous, score);
        let period = if previous.period != 0
            && score.min_diff != 0.0
            && !(score.max_diff > score.min_diff * 3.0
                || score.min_diff * 2.0 <= previous.min_diff * 3.0)
        {
            previous.period
        } else {
            score.period
        };
        (period, use_left)
    }

    fn search<const STEP: usize>(&mut self, input: &[T], channels: usize) -> PitchScore {
        if self.skip > EXACT_SKIP_LIMIT {
            self.hierarchical::<STEP>(input, channels)
        } else if self.skip == 1 && channels == 1 {
            exact_search(input, self.min, self.max)
        } else {
            average::<_, STEP>(input, self.skip * channels, &mut self.base, true);
            let coarse = exact_search(&self.base, self.min / self.skip, self.max / self.skip);
            if self.skip == 1 {
                coarse
            } else {
                let center = coarse.period * self.skip;
                let radius = 4 * self.skip;
                let search_input = if channels == 1 {
                    input
                } else {
                    average::<_, STEP>(input, channels, &mut self.base, true);
                    &self.base
                };
                exact_search(
                    search_input,
                    center.saturating_sub(radius).max(self.min),
                    (center + radius).min(self.max),
                )
            }
        }
    }

    fn hierarchical<const STEP: usize>(&mut self, input: &[T], channels: usize) -> PitchScore {
        let base_skip = self.base_skip;
        let coarse_skip = base_skip * self.coarse_factor;
        average::<_, STEP>(input, channels * base_skip, &mut self.base, false);
        average::<_, 1>(&self.base, self.coarse_factor, &mut self.coarse, false);

        let coarse = wide_search(
            &self.coarse,
            (self.min / coarse_skip).max(1),
            self.max / coarse_skip,
        );
        let mut neighborhood_max = coarse.max_diff;
        let (base_center, base_radius) = if self.mid_step > 1 {
            average::<_, 1>(&self.base, self.mid_step, &mut self.mid, false);
            let mid_skip = base_skip * self.mid_step;
            let center = (coarse.period * self.coarse_factor + self.mid_step / 2) / self.mid_step;
            let radius = (4 * self.coarse_factor).div_ceil(self.mid_step);
            let mid = wide_search(
                &self.mid,
                center
                    .saturating_sub(radius)
                    .max(self.min / mid_skip)
                    .max(1),
                (center + radius).min(self.max / mid_skip),
            );
            neighborhood_max = neighborhood_max.max(mid.max_diff);
            (mid.period * self.mid_step, 2 * self.mid_step)
        } else {
            (coarse.period * self.coarse_factor, 4 * self.coarse_factor)
        };
        let base = wide_search(
            &self.base,
            base_center
                .saturating_sub(base_radius)
                .max(self.min / base_skip)
                .max(1),
            (base_center + base_radius).min(self.max / base_skip),
        );
        let center = base.period * base_skip;
        let radius = base_skip + 1;
        let stride = base_skip * channels;
        let score_channels = channels / STEP;
        let mut best = PitchScore {
            period: self.min,
            min_diff: f64::INFINITY,
            max_diff: neighborhood_max.max(base.max_diff),
        };
        for period in center.saturating_sub(radius).max(self.min)..=(center + radius).min(self.max)
        {
            let samples = period * channels;
            let (left, right) = input[..2 * samples].split_at(samples);
            let difference: f64 = left
                .chunks(stride)
                .zip(right.chunks(stride))
                .map(|(a, b)| T::frame_distance(&a[..score_channels], &b[..score_channels]))
                .sum();
            let average = difference / (period.div_ceil(base_skip) * score_channels) as f64;
            if average < best.min_diff {
                best.min_diff = average;
                best.period = period;
            }
            if average > best.max_diff {
                best.max_diff = average;
            }
        }
        if T::INTEGER {
            best.min_diff = best.min_diff as i32 as f64;
            best.max_diff = best.max_diff as i32 as f64;
        } else if !best.min_diff.is_finite() {
            best.min_diff = 0.0;
        }
        best
    }
}

fn average<T: Pcm, const STEP: usize>(input: &[T], stride: usize, output: &mut [T], exact: bool) {
    let inverse = STEP as f32 / stride as f32;
    for (samples, result) in input.chunks_exact(stride).zip(output) {
        *result = T::mean::<STEP>(samples, inverse, exact);
    }
}

fn has_signal<T: Pcm>(input: &[T]) -> bool {
    let (blocks, tail) = input.as_chunks::<32>();
    blocks.iter().any(|block| {
        block
            .iter()
            .fold(false, |found, &x| found | (x != T::default()))
    }) || tail.iter().any(|&x| x != T::default())
}

fn pitch_difference<T: Pcm>(samples: &[T], period: usize) -> f64 {
    let (left, right) = samples[..2 * period].split_at(period);
    left.iter()
        .zip(right)
        .map(|(&a, &b)| T::distance(a, b))
        .sum()
}

fn wide_search<T: Pcm>(samples: &[T], min: usize, max: usize) -> PitchScore {
    let mut best = PitchScore {
        period: min,
        min_diff: f64::INFINITY,
        max_diff: 0.0,
    };
    for period in min..=max {
        let average = pitch_difference(samples, period) / period as f64;
        if average < best.min_diff {
            best.period = period;
            best.min_diff = average;
        }
        if average > best.max_diff {
            best.max_diff = average;
        }
    }
    best
}

fn exact_search<T: Pcm>(samples: &[T], min: usize, max: usize) -> PitchScore {
    let (mut best_period, mut worst_period) = (0, 255);
    let (mut min_diff, mut max_diff) = (1.0, 0.0);
    let scaled = |difference: f64, period: usize| {
        if T::INTEGER {
            // 低采样率 PCM16 与 Media3 的 Int 比较保持同样的环绕。
            (difference as i32).wrapping_mul(period as i32) as f64
        } else {
            difference * period as f64
        }
    };
    for period in min..=max {
        let diff = pitch_difference(samples, period);
        if scaled(diff, best_period) < scaled(min_diff, period) {
            min_diff = diff;
            best_period = period;
        }
        if scaled(diff, worst_period) > scaled(max_diff, period) {
            max_diff = diff;
            worst_period = period;
        }
    }
    let normalize = |difference: f64, period: usize| {
        if T::INTEGER {
            (difference as i32 / period as i32) as f64
        } else {
            difference / period as f64
        }
    };
    PitchScore {
        period: best_period,
        min_diff: normalize(min_diff, best_period),
        max_diff: normalize(max_diff, worst_period),
    }
}

struct Stream<T> {
    channels: usize,
    stretch: f64,
    ratio: f32,
    pitch: PitchSearch<T>,
    input: Vec<T>,
    output: Vec<T>,
    interpolation: Vec<T>,
    old_rate: u64,
    new_rate: u64,
    old_position: u64,
    new_position: u64,
    copy_frames: usize,
    copied_before_overlap: Option<usize>,
    rounding_error: f64,
}

impl<T: Pcm> Stream<T> {
    fn new(rate: usize, channels: usize, speed: f32, pitch: f32, out_rate: usize) -> Self {
        let search = PitchSearch::new(rate);
        let ratio = rate as f32 / out_rate as f32 * pitch;
        let mut old_rate = rate as u64;
        let mut new_rate = (rate as f32 / ratio) as u64;
        if new_rate != 0 {
            let shift = (old_rate | new_rate).trailing_zeros();
            old_rate >>= shift;
            new_rate >>= shift;
        }
        let capacity = 2 * search.max * channels;
        Self {
            channels,
            stretch: (speed / pitch) as f64,
            ratio,
            pitch: search,
            input: Vec::with_capacity(capacity),
            output: Vec::with_capacity(capacity),
            interpolation: Vec::new(),
            old_rate,
            new_rate,
            old_position: 0,
            new_position: 0,
            copy_frames: 0,
            copied_before_overlap: None,
            rounding_error: 0.0,
        }
    }

    fn queue(&mut self, input: &[u8]) {
        self.input
            .extend(input.chunks_exact(T::BYTES).map(T::decode));
        self.process(None);
    }

    fn end(&mut self) {
        let channels = self.channels;
        let frames = self.input.len() / channels;
        let (before, after) = match self.copied_before_overlap {
            Some(before) => (before, 0),
            None => (0, self.copy_frames),
        };
        let pending = (self.interpolation.len() / channels) as f64;
        let stretched = (frames as f64 + before as f64 - after as f64) / self.stretch
            + after as f64
            - before as f64
            + self.rounding_error;
        let tail = (stretched + pending) / self.ratio as f64 + 0.5;
        let expected = (self.output.len() / channels) as isize + tail as isize;
        self.rounding_error = 0.0;
        self.input.resize(
            self.input.len() + 4 * self.pitch.max * channels,
            T::default(),
        );
        self.process(Some((frames, stretched)));
        self.output.truncate(expected.max(0) as usize * channels);
        self.input.clear();
        self.copy_frames = 0;
        self.copied_before_overlap = None;
        self.interpolation.clear();
    }

    fn finish_acceleration(&mut self, start: usize, end: usize, stretched: f64) {
        let channels = self.channels;
        let frames = end - start;
        let real = &self.input[start * channels..end * channels];
        let count = if self.ratio == 1.0 {
            stretched.round()
        } else {
            stretched.ceil()
        } as usize;
        let count = count.min(frames);
        // 最后一个周期不足时只重定时真实帧，避免回放旧样本或把补零挤进输出。
        let ticks = count.saturating_sub(1).max(1) as u64;
        for frame in 0..count {
            let position = frame as u64 * (frames - 1) as u64;
            let left = (position / ticks) as usize * channels;
            let right = (left + channels).min(real.len() - channels);
            let weight = position % ticks;
            if weight == 0 {
                self.output.extend_from_slice(&real[left..left + channels]);
                continue;
            }
            self.output.extend(
                real[left..left + channels]
                    .iter()
                    .zip(&real[right..right + channels])
                    .map(|(&a, &b)| T::blend(a, b, ticks - weight, weight)),
            );
        }
        if self.ratio != 1.0 && frames > 0 {
            // 最后一帧只用作插值右端点，最终输出仍按原时钟裁剪。
            self.output
                .extend_from_slice(&real[real.len() - channels..]);
        }
    }

    fn flush(&mut self) {
        self.input.clear();
        self.output.clear();
        self.interpolation.clear();
        self.old_position = 0;
        self.new_position = 0;
        self.copy_frames = 0;
        self.copied_before_overlap = None;
        self.rounding_error = 0.0;
        self.pitch.previous = PitchScore::default();
    }

    fn pending_bytes(&self) -> usize {
        self.input.len() * T::BYTES
    }

    fn output_bytes(&self) -> usize {
        self.output.len() * T::BYTES
    }

    fn read(&mut self, output: &mut [u8]) -> usize {
        let bytes = self.output_bytes();
        if output.len() < bytes {
            return 0;
        }
        for (sample, dst) in self.output.drain(..).zip(output.chunks_exact_mut(T::BYTES)) {
            sample.encode(dst);
        }
        bytes
    }

    fn process(&mut self, end: Option<(usize, f64)>) {
        let output_start = self.output.len();
        if self.stretch > 1.00001_f32 as f64 || self.stretch < 0.99999_f32 as f64 {
            self.change_speed(end, output_start);
        } else {
            self.output.append(&mut self.input);
        }
        if self.ratio != 1.0 && self.output.len() > output_start {
            self.adjust_rate(output_start);
        }
    }

    fn change_speed(&mut self, end: Option<(usize, f64)>, output_start: usize) {
        let channels = self.channels;
        if let Some((frames, stretched)) = end {
            if self.copied_before_overlap.is_some() {
                self.finish_acceleration(0, frames, stretched);
                return;
            }
        }
        let input_frames = self.input.len() / channels;
        let window = 2 * self.pitch.max;
        let mut frame = 0;
        while input_frames - frame >= window {
            let start = frame * channels;
            if self.copy_frames != 0 {
                let mut count = window.min(self.copy_frames);
                if let Some(copied) = &mut self.copied_before_overlap {
                    // 为尚未形成完整周期的尾段保留一个搜索窗。
                    count = count.min(input_frames - frame - window + 1);
                    *copied += count;
                }
                self.output
                    .extend_from_slice(&self.input[start..start + count * channels]);
                frame += count;
                self.copy_frames -= count;
                continue;
            }

            let (period, use_left) = self
                .pitch
                .find(&self.input[start..start + window * channels], channels);
            let next = start + period * channels;
            if self.stretch > 1.0 {
                let overlap = if self.stretch >= 2.0 {
                    self.round_frames(period as f64 / (self.stretch - 1.0))
                } else {
                    let error = self.rounding_error;
                    let copy = self
                        .round_frames(period as f64 * (2.0 - self.stretch) / (self.stretch - 1.0));
                    let copied = self.copied_before_overlap.unwrap_or(0);
                    if use_left {
                        // 已见真实输入必须足以承担整周期删帧。把超出搜索窗的复制放在淡化前。
                        let before = copy.saturating_sub(window - 2 * period);
                        if copied < before {
                            if let Some((frames, stretched)) = end {
                                let produced = (self.output.len() - output_start) / channels;
                                let remaining = stretched - produced as f64;
                                let available = frames.saturating_sub(frame);
                                if available >= 2 * period
                                    && remaining <= available as f64
                                    && remaining + period as f64 > available as f64
                                {
                                    self.finish_acceleration(frame, frames, remaining);
                                    return;
                                }
                            } else {
                                self.rounding_error = error;
                                self.copied_before_overlap = Some(copied);
                                self.copy_frames = before - copied;
                                continue;
                            }
                        }
                    }
                    self.copy_frames = copy.saturating_sub(copied);
                    self.copied_before_overlap = copied.checked_sub(copy).filter(|&left| left > 0);
                    period
                };
                mix_frames(
                    &mut self.output,
                    &self.input[start..],
                    &self.input[next..],
                    overlap,
                    channels,
                );
                frame += period + overlap;
            } else {
                let overlap = if self.stretch < 0.5 {
                    self.round_frames(period as f64 * self.stretch / (1.0 - self.stretch))
                } else {
                    self.copy_frames = self.round_frames(
                        period as f64 * (2.0 * self.stretch - 1.0) / (1.0 - self.stretch),
                    );
                    period
                };
                self.output.extend_from_slice(&self.input[start..next]);
                mix_frames(
                    &mut self.output,
                    &self.input[next..],
                    &self.input[start..],
                    overlap,
                    channels,
                );
                frame += overlap;
            }
        }
        if frame != 0 {
            let samples = frame * channels;
            self.input.copy_within(samples.., 0);
            self.input.truncate(self.input.len() - samples);
        }
    }

    fn round_frames(&mut self, count: f64) -> usize {
        let adjusted = count + self.rounding_error;
        let floor = adjusted.floor();
        let rounded = floor + if adjusted - floor >= 0.5 { 1.0 } else { 0.0 };
        self.rounding_error = adjusted - rounded;
        rounded as usize
    }

    fn adjust_rate(&mut self, output_start: usize) {
        self.interpolation
            .extend_from_slice(&self.output[output_start..]);
        self.output.truncate(output_start);
        let channels = self.channels;
        for pair in self.interpolation.windows(2 * channels).step_by(channels) {
            let left_edge = self.old_position * self.new_rate;
            let right_edge = left_edge + self.new_rate;
            while right_edge > self.new_position * self.old_rate {
                let position = self.new_position * self.old_rate;
                let (left, right) = pair.split_at(channels);
                self.output.extend(
                    left.iter().zip(right).map(|(&a, &b)| {
                        T::blend(a, b, right_edge - position, position - left_edge)
                    }),
                );
                self.new_position += 1;
            }
            self.old_position += 1;
            if self.old_position == self.old_rate {
                self.old_position = 0;
                self.new_position = 0;
            }
        }
        let last_frame = self.interpolation.len() - channels;
        self.interpolation.copy_within(last_frame.., 0);
        self.interpolation.truncate(channels);
    }
}

fn mix_frames<T: Pcm>(
    output: &mut Vec<T>,
    left: &[T],
    right: &[T],
    frames: usize,
    channels: usize,
) {
    let samples = frames * channels;
    output.reserve(samples);
    for (index, (left, right)) in left[..samples]
        .chunks_exact(channels)
        .zip(right[..samples].chunks_exact(channels))
        .enumerate()
    {
        let (left_weight, right_weight) = ((frames - index) as u64, index as u64);
        output.extend(
            left.iter()
                .zip(right)
                .map(|(&a, &b)| T::blend(a, b, left_weight, right_weight)),
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn take(tempo: &mut Tempo, output: &mut Vec<u8>) {
        let size = tempo.output_bytes();
        let start = output.len();
        output.resize(start + size, 0);
        assert_eq!(tempo.read(&mut output[start..]), size);
        assert_eq!(tempo.output_bytes(), 0);
    }

    fn collect(tempo: &mut Tempo, input: &[u8], chunks: usize) -> Vec<u8> {
        let mut output = Vec::new();
        for chunk in input.chunks(chunks) {
            tempo.queue(chunk);
            take(tempo, &mut output);
        }
        tempo.end();
        assert_eq!(tempo.pending_bytes(), 0);
        take(tempo, &mut output);
        output
    }

    #[test]
    fn arbitrary_packet_boundaries_and_flush_keep_identical_output() {
        for (rate, channels, out_rate, speed, pitch, float) in [
            (8_000, 1, 8_000, 0.45, 1.0, true),
            (44_100, 2, 44_100, 1.5, 1.0, false),
            (48_000, 6, 44_100, 1.25, 1.15, true),
            (96_000, 2, 96_000, 0.8, 1.0, false),
            (192_000, 4, 48_000, 2.25, 0.95, true),
            (384_000, 2, 384_000, 3.0, 1.0, false),
        ] {
            let mut state = 77_u32;
            let mut input = vec![0x5a];
            for _ in 0..rate / 3 * channels {
                state = state.wrapping_mul(1664525).wrapping_add(1013904223);
                if float {
                    input.extend_from_slice(&(state as i32 as f32 / i32::MAX as f32).to_le_bytes());
                } else {
                    input.extend_from_slice(&(state as i16).to_le_bytes());
                }
            }
            // 跳过标记字节，模拟非对齐地址的缓冲区视图。
            let input = &input[1..];
            let frame_bytes = channels * if float { 4 } else { 2 };
            let mut tempo = Tempo::new(rate, channels, speed, pitch, out_rate, float);
            let expected = collect(&mut tempo, input, input.len());
            assert!(!expected.is_empty());
            tempo.flush();
            tempo.queue(&input[..97 * frame_bytes]);
            tempo.flush();
            let actual = collect(&mut tempo, input, 73 * frame_bytes);
            assert_eq!(
                expected, actual,
                "rate={rate} channels={channels} speed={speed}"
            );
        }
    }

    #[test]
    fn stereo_tracks_that_cancel_in_mono_use_one_channel_for_pitch_matching() {
        for (rate, float) in [
            (8_000, false),
            (48_000, false),
            (48_000, true),
            (192_000, true),
        ] {
            let mut mono = Vec::new();
            let mut stereo = Vec::new();
            let sample_bytes = if float { 4 } else { 2 };
            for frame in 0..rate / 10 + 13 {
                let t = std::f64::consts::TAU * 997.0 * frame as f64 / rate as f64;
                if float {
                    let sample = (t.sin() * 0.4) as f32;
                    mono.extend_from_slice(&sample.to_le_bytes());
                    stereo.extend_from_slice(&sample.to_le_bytes());
                    stereo.extend_from_slice(&(-sample).to_le_bytes());
                } else {
                    let sample = (t.sin() * 12_000.0) as i16;
                    mono.extend_from_slice(&sample.to_le_bytes());
                    stereo.extend_from_slice(&sample.to_le_bytes());
                    stereo.extend_from_slice(&(-sample).to_le_bytes());
                }
            }
            for speed in [0.5, 1.5, 2.0] {
                let mut mono_tempo = Tempo::new(rate, 1, speed, 1.0, rate, float);
                let mut stereo_tempo = Tempo::new(rate, 2, speed, 1.0, rate, float);
                let mono = collect(&mut mono_tempo, &mono, 131 * sample_bytes);
                let stereo = collect(&mut stereo_tempo, &stereo, 73 * 2 * sample_bytes);
                assert_eq!(mono.len() * 2, stereo.len(), "rate {rate}, speed {speed}");
                for (index, (sample, pair)) in mono
                    .chunks_exact(sample_bytes)
                    .zip(stereo.chunks_exact(2 * sample_bytes))
                    .enumerate()
                {
                    let (left, right) = pair.split_at(sample_bytes);
                    assert_eq!(left, sample, "left at {index}, rate {rate}, speed {speed}");
                    if float {
                        let a = f32::from_le_bytes(left.try_into().unwrap());
                        let b = f32::from_le_bytes(right.try_into().unwrap());
                        assert_eq!(a, -b);
                    } else {
                        let a = i16::from_le_bytes(left.try_into().unwrap());
                        let b = i16::from_le_bytes(right.try_into().unwrap());
                        assert_eq!(a, -b);
                    }
                }
            }
        }
    }

    #[test]
    fn long_stereo_periods_leave_real_frames_for_a_short_acceleration_tail() {
        let rate = 48_000;
        for (frames, output_rate, pitch) in [
            (1_320, rate, 1.0),
            (1_478, rate, 1.0),
            (4_800, rate, 1.0),
            (23_507, rate, 1.0),
            (4_800, 44_100, 1.0),
            (4_800, rate, 1.05),
        ] {
            let mut input = Vec::new();
            for frame in 0..frames {
                let phase = std::f64::consts::TAU * (frame as f64 / 600.0 + 0.125);
                let sample = (phase.sin() * 0.5) as f32;
                input.extend_from_slice(&sample.to_le_bytes());
                input.extend_from_slice(&(-sample).to_le_bytes());
            }
            let speed = 1.1;
            let mut tempo = Tempo::new(rate, 2, speed, pitch, output_rate, true);
            let output = collect(&mut tempo, &input, 73 * 8);
            let expected =
                (frames as f64 / speed as f64 * output_rate as f64 / rate as f64).round() as usize;
            assert!(
                (output.len() / 8).abs_diff(expected)
                    <= usize::from(output_rate != rate || pitch != 1.0)
            );
            assert!(output
                .chunks_exact(8)
                .rev()
                .take(12)
                .all(|pair| f32::from_le_bytes(pair[..4].try_into().unwrap()) != 0.0));
            if pitch == 1.0 && output_rate == rate {
                assert_eq!(&output[output.len() - 8..], &input[input.len() - 8..]);
            }
            tempo.flush();
            tempo.queue(&input[..input.len().min(1_478 * 8)]);
            tempo.flush();
            assert_eq!(output, collect(&mut tempo, &input, input.len()));
        }
    }

    #[test]
    fn acceleration_tail_does_not_replay_a_transient_into_real_silence() {
        let rate = 48_000;
        let input: Vec<_> = (0..4_800)
            .flat_map(|frame| {
                let phase = std::f64::consts::TAU * (frame as f64 / 600.0 + 0.125);
                let left = match frame {
                    4_500..=4_507 => 0.95_f32,
                    4_580.. => 0.0,
                    _ => (phase.sin() * 0.5) as f32,
                };
                [left.to_le_bytes(), (-left).to_le_bytes()]
                    .into_iter()
                    .flatten()
            })
            .collect();
        let mut tempo = Tempo::new(rate, 2, 1.1, 1.0, rate, true);
        let output = collect(&mut tempo, &input, 97 * 8);
        let left: Vec<_> = output
            .chunks_exact(8)
            .map(|frame| f32::from_le_bytes(frame[..4].try_into().unwrap()))
            .collect();
        let peaks: Vec<_> = left
            .iter()
            .enumerate()
            .filter(|&(_, &x)| x > 0.6)
            .map(|(i, _)| i)
            .collect();
        assert!(!peaks.is_empty() && peaks.len() <= 8);
        assert!(peaks.windows(2).all(|pair| pair[1] == pair[0] + 1));
        assert!(
            left.iter()
                .rev()
                .take_while(|&&sample| sample == 0.0)
                .count()
                >= 100
        );
    }

    #[test]
    fn stereo_sum_with_a_valid_period_keeps_using_both_channels() {
        let rate = 48_000;
        let mut search = PitchSearch::<f32>::new(rate);
        let input: Vec<_> = (0..2 * search.max)
            .flat_map(|frame| {
                let t = std::f64::consts::TAU * frame as f64 / rate as f64;
                let side = (0.4 * (997.0 * t).sin()) as f32;
                let mid = (0.0125 * (181.0 * t).sin()) as f32;
                [side + mid, -0.92 * side + mid]
            })
            .collect();
        let stereo = search.search::<1>(&input, 2);
        let left = search.search::<2>(&input, 2);
        assert!(stereo.max_diff > 0.0);
        assert_ne!(stereo.period, left.period);
        assert_eq!(search.find(&input, 2), (stereo.period, false));
    }

    #[test]
    fn a_short_output_buffer_preserves_queued_frames() {
        let mut tempo = Tempo::new(48_000, 2, 1.5, 1.0, 48_000, true);
        tempo.queue(&[0.5_f32.to_le_bytes(), (-0.5_f32).to_le_bytes()].concat());
        assert_eq!(tempo.pending_bytes(), 8);
        tempo.end();
        assert_eq!(tempo.output_bytes(), 8);
        assert_eq!(tempo.read(&mut [0; 7]), 0);
        let mut output = [0; 9];
        assert_eq!(tempo.read(&mut output[1..]), 8);
        assert_eq!(
            &output[1..],
            &[0.5_f32.to_le_bytes(), (-0.5_f32).to_le_bytes()].concat()
        );
        assert_eq!(tempo.pending_bytes(), 0);
        assert_eq!(tempo.output_bytes(), 0);
    }
}
