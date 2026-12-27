// Blackman 窗 sinc 滤波。相位以 1/phases 输入帧为单位，回收历史只减去完整帧。
use std::f64::consts::PI;

pub(crate) struct Resampler {
    step: usize,
    phases: usize,
    channels: usize,
    symmetric: bool,
    radius: usize,
    taps: usize,
    kernels: Vec<f64>,
    samples: Vec<f32>,
    next: usize,
    ready: usize,
}

impl Resampler {
    pub fn new(step: usize, phases: usize, channels: usize, symmetric: bool) -> Self {
        let radius = if symmetric {
            48 * step
        } else {
            (8 * step).div_ceil(phases).clamp(8, 64)
        };
        let taps = if symmetric { radius } else { 2 * radius };
        // 系数最多缓存 512 KiB。互质大分母只保留当前相位的工作区。
        let cached = phases <= 65_536 / taps;
        let mut kernels = vec![0.0; if cached { taps * phases } else { taps }];
        if cached {
            for (p, weights) in kernels.chunks_exact_mut(taps).enumerate() {
                kernel(weights, radius, step, phases, p);
            }
        }
        Self {
            step,
            phases,
            channels,
            symmetric,
            radius,
            taps,
            kernels,
            samples: vec![0.0; radius * channels],
            next: 0,
            ready: 0,
        }
    }

    pub fn flush(&mut self) {
        self.samples.clear();
        self.samples.resize(self.radius * self.channels, 0.0);
        self.next = 0;
        self.ready = 0;
    }

    pub fn queue(&mut self, input: Option<&[u8]>) -> usize {
        let stride = self.channels * 4;
        if let Some(bytes) = input {
            let frames = bytes.len() / stride;
            let (samples, _) = bytes[..frames * stride].as_chunks::<4>();
            self.samples
                .extend(samples.iter().copied().map(f32::from_le_bytes));
        } else {
            self.samples
                .resize(self.samples.len() + self.radius * self.channels, 0.0);
        }
        // 既要凑齐右半窗，又不能超过整段音频的舍入时长。尾部补零只补齐窗口。
        let frames = self.samples.len() / self.channels;
        let window =
            (frames.saturating_sub(2 * self.radius) * self.phases).saturating_sub(self.next);
        let duration = if input.is_some() {
            window + self.radius * self.phases
        } else {
            window
        };
        self.ready = window
            .div_ceil(self.step)
            .min((duration + self.step / 2) / self.step);
        self.ready * stride
    }

    pub fn read(&mut self, output: &mut [u8]) -> usize {
        let stride = self.channels * 4;
        let count = self.ready.min(output.len() / stride);
        for frame in output[..count * stride].chunks_exact_mut(stride) {
            let offset = self.next / self.phases * self.channels;
            let phase = self.next % self.phases;
            let weights = if self.kernels.len() == self.taps && self.phases != 1 {
                kernel(
                    &mut self.kernels,
                    self.radius,
                    self.step,
                    self.phases,
                    phase,
                );
                &self.kernels[..]
            } else {
                &self.kernels[phase * self.taps..(phase + 1) * self.taps]
            };
            let window = &self.samples[offset..offset + (2 * self.radius + 1) * self.channels];
            if self.channels == 2 {
                filter::<2>(window, weights, self.symmetric, 2, 0, frame);
            } else {
                for (ch, dst) in frame.chunks_exact_mut(4).enumerate() {
                    filter::<1>(window, weights, self.symmetric, self.channels, ch, dst);
                }
            }
            self.next += self.step;
        }
        self.ready -= count;
        let consumed = (self.next / self.phases).min(self.samples.len() / self.channels);
        self.samples.copy_within(consumed * self.channels.., 0);
        self.samples
            .truncate(self.samples.len() - consumed * self.channels);
        self.next -= consumed * self.phases;
        count * stride
    }
}

#[inline(always)]
fn filter<const N: usize>(
    window: &[f32],
    weights: &[f64],
    symmetric: bool,
    channels: usize,
    channel: usize,
    out: &mut [u8],
) {
    let mut sum = [0.0; N];
    if symmetric {
        let (left, right) = window.split_at(weights.len() * channels);
        for ch in 0..N {
            sum[ch] = weights[0] * right[channel + ch] as f64;
        }
        let pairs = left
            .rchunks_exact(channels)
            .zip(right[channels..].chunks_exact(channels));
        for (&weight, (a, b)) in weights[1..].iter().zip(pairs) {
            for ch in 0..N {
                sum[ch] += weight * (a[channel + ch] + b[channel + ch]) as f64;
            }
        }
    } else {
        for (&weight, frame) in weights
            .iter()
            .zip(window[channels..].chunks_exact(channels))
        {
            for ch in 0..N {
                sum[ch] += weight * frame[channel + ch] as f64;
            }
        }
    }
    for (value, dst) in sum.into_iter().zip(out.chunks_exact_mut(4)) {
        dst.copy_from_slice(&(value as f32).clamp(-1.0, 1.0).to_le_bytes());
    }
}

fn kernel(weights: &mut [f64], radius: usize, step: usize, phases: usize, phase: usize) {
    let symmetric = weights.len() == radius;
    let cutoff = 0.94 * (phases as f64 / step as f64).min(1.0);
    let shift = phase as f64 / phases as f64;
    let radius = radius as f64;
    for (i, w) in weights.iter_mut().enumerate() {
        let d = if symmetric {
            i as f64
        } else {
            i as f64 - radius + 1.0 - shift
        };
        let angle = PI * d / radius;
        let sinc = if d == 0.0 {
            cutoff
        } else {
            (PI * d * cutoff).sin() / (PI * d)
        };
        *w = if d == radius {
            0.0
        } else {
            sinc * (0.42 + 0.5 * angle.cos() + 0.08 * (2.0 * angle).cos())
        };
    }
    let sum: f64 = weights.iter().sum();
    let gain = if symmetric {
        2.0 * sum - weights[0]
    } else {
        sum
    };
    for w in weights {
        *w /= gain;
    }
}

#[test]
fn split_read_and_flush_preserve_phase_and_clear_history() {
    for (step, phases, symmetric) in [(147, 160, false), (44_117, 48_000, false), (8, 1, true)] {
        let mut rate = Resampler::new(step, phases, 2, symmetric);
        let input = [0.5f32.to_le_bytes(), (-0.25f32).to_le_bytes()]
            .concat()
            .repeat(1024);
        let bytes = rate.queue(Some(&input));
        let mut whole = vec![0; bytes];
        assert_eq!(rate.read(&mut whole), bytes);
        assert_eq!(&whole[bytes - 8..], &input[..8]);
        rate.flush();
        assert_eq!(rate.queue(Some(&input)), bytes);
        let mut split = vec![0; bytes];
        assert_eq!(rate.read(&mut split[..25]), 24);
        assert_eq!(rate.read(&mut split[24..]), bytes - 24);
        assert_eq!(split, whole);
        assert_eq!(
            bytes + rate.queue(None),
            (1024 * phases + step / 2) / step * 8
        );
    }
}

#[test]
fn incomplete_frames_and_sparse_decimation_do_not_advance_early() {
    let mut rate = Resampler::new(192, 1, 1, false);
    for (length, expected) in [(95, 0), (96, 4), (97, 4)] {
        rate.flush();
        assert_eq!(rate.queue(Some(&vec![0; length * 4 + 3])), expected);
        assert_eq!(rate.read(&mut [0; 4]), expected);
        assert_eq!(rate.queue(None), 0);
    }
}
