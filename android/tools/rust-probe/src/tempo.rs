// Experimental port of the Melora FastSonicAudioProcessor float stereo path.
// See the repository LICENSE and the Media3 notices in THIRD_PARTY_NOTICES.md.

const CHANNELS: usize = 2;
const MINIMUM_PITCH_HZ: usize = 65;
const MAXIMUM_PITCH_HZ: usize = 400;
const AMDF_RATE_HZ: usize = 4_000;

#[derive(Clone, Copy)]
struct PitchScore {
    period: usize,
    min_diff: f64,
    max_diff: f64,
}

struct PitchSearch {
    min_period: usize,
    max_period: usize,
    skip: usize,
    base_skip: usize,
    coarse_factor: usize,
    mid_step: usize,
    base: Vec<f32>,
    mid: Vec<f32>,
    coarse: Vec<f32>,
    previous: PitchScore,
}

impl PitchSearch {
    fn new(rate: usize) -> Self {
        let max_period = rate / MINIMUM_PITCH_HZ;
        let window = 2 * max_period;
        let skip = (rate / AMDF_RATE_HZ).max(1);
        let base_skip = skip.div_ceil(12).max(2);
        let coarse_factor = (skip / base_skip).max(1);
        let mid_step = if coarse_factor >= 6 { 3 } else { 1 };
        let base_len = if skip > 12 {
            window / base_skip
        } else {
            window
        };
        Self {
            min_period: rate / MAXIMUM_PITCH_HZ,
            max_period,
            skip,
            base_skip,
            coarse_factor,
            mid_step,
            base: vec![0.0; base_len],
            mid: vec![
                0.0;
                if skip > 12 && mid_step > 1 {
                    base_len / mid_step
                } else {
                    0
                }
            ],
            coarse: vec![
                0.0;
                if skip > 12 {
                    base_len / coarse_factor
                } else {
                    0
                }
            ],
            previous: PitchScore {
                period: 0,
                min_diff: 0.0,
                max_diff: 0.0,
            },
        }
    }

    fn find(&mut self, stereo: &[f32]) -> usize {
        let score = if self.skip > 12 {
            self.hierarchical(stereo)
        } else {
            average_exact(stereo, self.skip * CHANNELS, &mut self.base);
            let coarse = exact(
                &self.base,
                self.min_period / self.skip,
                self.max_period / self.skip,
            );
            if self.skip == 1 {
                coarse
            } else {
                let center = coarse.period * self.skip;
                let radius = 4 * self.skip;
                average_exact(stereo, CHANNELS, &mut self.base);
                exact(
                    &self.base,
                    center.saturating_sub(radius).max(self.min_period),
                    (center + radius).min(self.max_period),
                )
            }
        };
        let previous = self.previous;
        let period = if score.period == 0 {
            self.min_period
        } else {
            score.period
        };
        self.previous = PitchScore { period, ..score };
        if previous.period != 0
            && score.min_diff != 0.0
            && !(score.max_diff > score.min_diff * 3.0
                || score.min_diff * 2.0 <= previous.min_diff * 3.0)
        {
            previous.period
        } else {
            period
        }
    }

    fn hierarchical(&mut self, stereo: &[f32]) -> PitchScore {
        let base_skip = self.base_skip;
        let coarse_skip = base_skip * self.coarse_factor;
        average(stereo, CHANNELS * base_skip, &mut self.base);
        average(&self.base, self.coarse_factor, &mut self.coarse);

        let coarse = wide(
            &self.coarse,
            (self.min_period / coarse_skip).max(1),
            self.max_period / coarse_skip,
        );
        let mut score_max = coarse.max_diff;
        let (base_center, base_radius) = if self.mid_step > 1 {
            average(&self.base, self.mid_step, &mut self.mid);
            let mid_skip = base_skip * self.mid_step;
            let center = (coarse.period * self.coarse_factor + self.mid_step / 2) / self.mid_step;
            let radius = (4 * self.coarse_factor).div_ceil(self.mid_step);
            let mid = wide(
                &self.mid,
                center
                    .saturating_sub(radius)
                    .max(self.min_period / mid_skip)
                    .max(1),
                (center + radius).min(self.max_period / mid_skip),
            );
            score_max = score_max.max(mid.max_diff);
            (mid.period * self.mid_step, 2 * self.mid_step)
        } else {
            (coarse.period * self.coarse_factor, 4 * self.coarse_factor)
        };
        let base = wide(
            &self.base,
            base_center
                .saturating_sub(base_radius)
                .max(self.min_period / base_skip)
                .max(1),
            (base_center + base_radius).min(self.max_period / base_skip),
        );

        let center = base.period * base_skip;
        let radius = base_skip + 1;
        let mut best = PitchScore {
            period: self.min_period,
            min_diff: f64::INFINITY,
            max_diff: score_max.max(base.max_diff),
        };
        for period in center.saturating_sub(radius).max(self.min_period)
            ..=(center + radius).min(self.max_period)
        {
            let samples = period * CHANNELS;
            let stride = base_skip * CHANNELS;
            let (left, right) = stereo[..2 * samples].split_at(samples);
            let diff: f64 = left
                .chunks(stride)
                .zip(right.chunks(stride))
                .map(|(a, b)| (((a[0] + a[1]) - (b[0] + b[1])).abs()) as f64)
                .sum();
            let avg = diff / (period.div_ceil(base_skip) * CHANNELS) as f64;
            if avg < best.min_diff {
                best.min_diff = avg;
                best.period = period;
            }
            best.max_diff = best.max_diff.max(avg);
        }
        if !best.min_diff.is_finite() {
            best.min_diff = 0.0;
        }
        best
    }
}

fn average(input: &[f32], stride: usize, output: &mut [f32]) {
    let scale = 1.0 / stride as f32;
    for (frames, sample) in input.chunks_exact(stride).zip(output) {
        *sample = frames.iter().sum::<f32>() * scale;
    }
}

fn average_exact(input: &[f32], stride: usize, output: &mut [f32]) {
    for (frames, sample) in input.chunks_exact(stride).zip(output) {
        *sample = (frames.iter().map(|&value| value as f64).sum::<f64>() / stride as f64) as f32;
    }
}

fn pitch_difference(samples: &[f32], period: usize) -> f64 {
    let (left, right) = samples[..2 * period].split_at(period);
    left.iter()
        .zip(right)
        .map(|(&a, &b)| (a - b).abs() as f64)
        .sum()
}

fn wide(samples: &[f32], min_period: usize, max_period: usize) -> PitchScore {
    let mut best = PitchScore {
        period: min_period,
        min_diff: f64::INFINITY,
        max_diff: 0.0,
    };
    for period in min_period..=max_period {
        let avg = pitch_difference(samples, period) / period as f64;
        if avg < best.min_diff {
            best.period = period;
            best.min_diff = avg;
        }
        best.max_diff = best.max_diff.max(avg);
    }
    best
}

fn exact(samples: &[f32], min_period: usize, max_period: usize) -> PitchScore {
    let (mut best_period, mut worst_period) = (0, 255);
    let (mut min_diff, mut max_diff) = (1.0, 0.0);
    for period in min_period..=max_period {
        let diff = pitch_difference(samples, period);
        if diff * (best_period as f64) < min_diff * period as f64 {
            best_period = period;
            min_diff = diff;
        }
        if diff * (worst_period as f64) > max_diff * period as f64 {
            worst_period = period;
            max_diff = diff;
        }
    }
    PitchScore {
        period: best_period,
        min_diff: min_diff / best_period as f64,
        max_diff: max_diff / worst_period as f64,
    }
}

fn process(
    mut input: &[f32],
    output: &mut [f32],
    written: &mut usize,
    pending_copy: &mut usize,
    pitch: &mut PitchSearch,
) -> usize {
    let initial = input.len();
    let window = 2 * pitch.max_period * CHANNELS;
    while input.len() >= window && *written < output.len() {
        let available = output.len() - *written;
        if *pending_copy > 0 {
            let count = (*pending_copy).min(available);
            output[*written..*written + count].copy_from_slice(&input[..count]);
            *written += count;
            *pending_copy -= count;
            input = &input[count..];
        } else {
            let period = pitch.find(&input[..window]);
            let span = period * CHANNELS;
            let count = span.min(available);
            let (ramp_down, ramp_up) = input[..2 * span].split_at(span);
            for (frame, ((down, up), out)) in ramp_down
                .chunks_exact(CHANNELS)
                .zip(ramp_up.chunks_exact(CHANNELS))
                .zip(output[*written..*written + count].chunks_exact_mut(CHANNELS))
                .enumerate()
            {
                for channel in 0..CHANNELS {
                    out[channel] = (down[channel] * (period - frame) as f32
                        + up[channel] * frame as f32)
                        / period as f32;
                }
            }
            // At 1.5×, overlap two pitch periods and copy one more unchanged.
            input = &input[2 * span..];
            *written += count;
            *pending_copy = span;
        }
    }
    initial - input.len()
}

/// 1.5× pitch-preserving stereo Float32 batch processing at the input rate.
/// Returns the number of interleaved samples written, or zero for invalid sizes.
/// Output needs room for round(input frames × 2/3) stereo frames.
pub fn run(input: &[f32], output: &mut [f32], rate: usize) -> usize {
    if !(4_000..=384_000).contains(&rate) || !input.len().is_multiple_of(CHANNELS) {
        return 0;
    }
    let output_samples = ((input.len() + 1) / 3) * CHANNELS;
    if output_samples == 0 || output.len() < output_samples {
        return 0;
    }
    let output = &mut output[..output_samples];
    let mut pitch = PitchSearch::new(rate);
    let (mut written, mut pending) = (0, 0);
    let consumed = process(input, output, &mut written, &mut pending, &mut pitch);
    if written < output_samples {
        let tail = &input[consumed..];
        let mut padded = vec![0.0; tail.len() + 4 * pitch.max_period * CHANNELS];
        padded[..tail.len()].copy_from_slice(tail);
        process(&padded, output, &mut written, &mut pending, &mut pitch);
    }
    written
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maintains_stereo_and_correct_duration_at_all_probe_rates() {
        for rate in [44_100, 96_000, 192_000, 384_000] {
            let frames = rate / 3 + 1;
            let input = [0.25, -0.5].repeat(frames);
            let mut output = vec![99.0; input.len()];
            let written = run(&input, &mut output, rate);
            assert_eq!(written, 2 * ((2 * frames + 1) / 3));
            // Only the EOS overlap may fade the constant input into zero padding.
            let first_half_frames = written / (2 * CHANNELS);
            assert!(output[..first_half_frames * CHANNELS]
                .chunks_exact(2)
                .all(|f| { (f[0] - 0.25).abs() < 1e-6 && (f[1] + 0.5).abs() < 1e-6 }));
            assert_eq!(output[written], 99.0);
        }
    }

    #[test]
    fn empty_short_and_invalid_buffers_are_bounded() {
        for rate in [44_100, 384_000] {
            let mut output = [0.0; 4];
            assert_eq!(run(&[], &mut output, rate), 0);
            assert_eq!(run(&[0.5, 0.0], &mut output, rate), 2);
            assert_eq!(output[0], 0.5);
            assert_eq!(run(&[1.0; 5], &mut output, rate), 0);
            assert_eq!(run(&[1.0; 10], &mut output, rate), 0);
        }
    }
}
