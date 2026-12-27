//! 固定流行预设和现场大厅的双声道计算基准。参数与 PcmEffectsEngine.kt 一致。

use std::{array, f64::consts::PI};

const CHUNK_FRAMES: usize = 512;
const FREQUENCIES: [f64; 10] = [
    31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0,
];
const GAINS: [f32; 10] = [1.5, 2.0, 2.4, 0.7, -1.2, -1.0, 0.5, 2.4, 3.0, 1.0];
const DELAYS: [f64; 6] = [0.0297, 0.0371, 0.0411, 0.0437, 0.0050, 0.0017];
const FEEDBACK: f64 = 0.82;

struct Shelf {
    b: [f64; 3],
    a: [f64; 2],
}

impl Shelf {
    fn new(rate: f64, frequency: f64, delta: f64) -> Self {
        let a = 10.0_f64.powf(delta / 40.0);
        let omega = 2.0 * PI * frequency / rate;
        let cosine = omega.cos();
        let beta = a.sqrt() * omega.sin() * ((a + 1.0 / a) * 0.25 + 2.0).sqrt();
        let plus = a + 1.0;
        let minus = a - 1.0;
        let numerator = plus + minus * cosine;
        let denominator = plus - minus * cosine;
        let norm = denominator + beta;
        Self {
            b: [
                a * (numerator + beta) / norm,
                -2.0 * a * (minus + plus * cosine) / norm,
                a * (numerator - beta) / norm,
            ],
            a: [
                2.0 * (minus - plus * cosine) / norm,
                (denominator - beta) / norm,
            ],
        }
    }

    fn power(&self, cosine: f64, sine: f64) -> f64 {
        let cos_double = 2.0 * cosine * cosine - 1.0;
        let sin_double = 2.0 * sine * cosine;
        let [b0, b1, b2] = self.b;
        let [a1, a2] = self.a;
        let nr = b0 + b1 * cosine + b2 * cos_double;
        let ni = b1 * sine + b2 * sin_double;
        let dr = 1.0 + a1 * cosine + a2 * cos_double;
        let di = a1 * sine + a2 * sin_double;
        (nr * nr + ni * ni) / (dr * dr + di * di)
    }

    fn process(&self, samples: &mut [f64], state: &mut [f64; 2]) {
        let [b0, b1, b2] = self.b;
        let [a1, a2] = self.a;
        let [mut z1, mut z2] = *state;
        for sample in samples {
            let input = *sample;
            let output = b0 * input + z1;
            z1 = b1 * input - a1 * output + z2;
            z2 = b2 * input - a2 * output;
            *sample = output;
        }
        *state = [z1, z2].map(|z| if z.abs() < 1e-24 { 0.0 } else { z });
    }
}

struct Delay {
    buffer: Vec<f32>,
    cursor: usize,
    damped: f64,
}

impl Delay {
    fn new(rate: f64, seconds: f64) -> Self {
        Self {
            buffer: vec![0.0; ((seconds * rate) as usize).max(1)],
            cursor: 0,
            damped: 0.0,
        }
    }

    fn store(&mut self, next: f64) {
        self.buffer[self.cursor] = next as f32;
        self.cursor += 1;
        if self.cursor == self.buffer.len() {
            self.cursor = 0;
        }
    }
}

fn process_room(
    samples: &mut [f32],
    channel: usize,
    wet: &mut [f64],
    delays: &mut [Delay; 6],
    damping: f64,
    comb_gain: f64,
) {
    wet.fill(0.0);
    let (combs, all_passes) = delays.split_at_mut(4);
    for line in combs {
        for (frame, wet_sample) in samples.chunks_exact(2).zip(wet.iter_mut()) {
            let delayed = f64::from(line.buffer[line.cursor]);
            line.damped += damping * (delayed - line.damped);
            line.store(f64::from(frame[channel]) + FEEDBACK * line.damped);
            *wet_sample += delayed * comb_gain;
        }
    }
    for line in all_passes {
        for wet_sample in wet.iter_mut() {
            let delayed = f64::from(line.buffer[line.cursor]);
            let diffused = delayed - 0.5 * *wet_sample;
            line.store(*wet_sample + 0.5 * diffused);
            *wet_sample = diffused;
        }
    }
    for (frame, wet_sample) in samples.chunks_exact_mut(2).zip(wet) {
        frame[channel] = (frame[channel] + *wet_sample as f32 * 0.45) * 0.9119215;
    }
}

/// 处理交错立体声 Float32。每次调用从静音状态开始。
pub fn run(input: &[f32], output: &mut [f32], rate: usize) -> usize {
    if input.is_empty() || !(4_000..=384_000).contains(&rate) || !input.len().is_multiple_of(2) {
        return 0;
    }
    let Some(samples) = output.get_mut(..input.len()) else {
        return 0;
    };
    let rate = rate as f64;
    let shelves: Vec<_> = FREQUENCIES
        .windows(2)
        .zip(GAINS.windows(2))
        .filter_map(|(hz, db)| {
            let center = (hz[0] * hz[1]).sqrt();
            let delta = f64::from(db[1] - db[0]);
            (center < rate * 0.45 && delta.abs() > 0.0001).then(|| Shelf::new(rate, center, delta))
        })
        .collect();
    let mut gain = 10.0_f64.powf(f64::from(GAINS[0]) / 20.0);
    let upper = 12_000.0_f64.min(rate * 0.45);
    let mut energy = 0.0;
    for i in 0..64 {
        let hz = 60.0 * (upper / 60.0).powf((f64::from(i) + 0.5) / 64.0);
        let omega = 2.0 * PI * hz / rate;
        let cosine = omega.cos();
        let sine = omega.sin();
        let power = shelves.iter().fold(gain * gain, |power, shelf| {
            power * shelf.power(cosine, sine)
        });
        energy += power;
    }
    gain /= (energy / 64.0).sqrt();

    let mut filter_state = [[[0.0; 2]; 9]; 2];
    let mut delays: [[Delay; 6]; 2] = array::from_fn(|channel| {
        DELAYS.map(|seconds| Delay::new(rate, seconds + channel as f64 * 0.0007))
    });
    let damping = 1.0 - (-2.0 * PI * 4_000.0 / rate).exp();
    let comb_gain = (1.0 - FEEDBACK * FEEDBACK).sqrt() / 2.0;
    let release = 1.0 - (-1.0 / (rate * 0.12)).exp();
    let hold_frames = (rate * 0.015) as usize;
    let mut peak_gain = 1.0;
    let mut hold = 0;
    let mut scratch = [0.0; CHUNK_FRAMES];
    for (source, target) in input
        .chunks(CHUNK_FRAMES * 2)
        .zip(samples.chunks_mut(CHUNK_FRAMES * 2))
    {
        let buf = &mut scratch[..source.len() / 2];
        for channel in 0..2 {
            for (value, frame) in buf.iter_mut().zip(source.chunks_exact(2)) {
                let raw = frame[channel];
                *value = if raw.is_finite() {
                    f64::from(raw.clamp(-1.0, 1.0)) * gain
                } else {
                    0.0
                };
            }
            for (shelf, state) in shelves.iter().zip(&mut filter_state[channel]) {
                shelf.process(buf, state);
            }
            for (frame, value) in target.chunks_exact_mut(2).zip(buf.iter()) {
                frame[channel] = *value as f32;
            }
            process_room(
                target,
                channel,
                buf,
                &mut delays[channel],
                damping,
                comb_gain,
            );
        }
        for frame in target.chunks_exact_mut(2) {
            let peak = f64::from(frame[0].abs().max(frame[1].abs()));
            let required = if peak > 0.98 { 0.98 / peak } else { 1.0 };
            if required <= peak_gain {
                peak_gain = required;
                hold = hold_frames;
            } else if hold > 0 {
                hold -= 1;
            } else {
                peak_gain += (1.0 - peak_gain) * release;
            }
            for sample in frame {
                *sample = (f64::from(*sample) * peak_gain) as f32;
            }
        }
    }
    samples.len()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn impulse_stays_in_its_channel_and_leaves_a_tail() {
        for rate in [44_100, 96_000, 192_000, 384_000] {
            let mut input = vec![0.0; 2 * (rate / 8 + 1)];
            input[0] = 0.5;
            let mut output = vec![1.0; input.len() + 1];
            assert_eq!(run(&input, &mut output, rate), input.len());
            let processed = &output[..input.len()];
            assert!((0.3..0.7).contains(&processed[0]));
            assert!(processed.chunks_exact(2).all(|frame| frame[1] == 0.0));
            assert!(processed[rate / 10..].iter().any(|s| s.abs() > 0.001));
            assert_eq!(output[input.len()], 1.0);
        }
    }

    #[test]
    fn sanitizes_invalid_samples_and_holds_peak_limit() {
        let mut input = vec![1.0; 44_100];
        input[..4].copy_from_slice(&[f32::NAN, f32::INFINITY, -3.0, -3.0]);
        let mut output = vec![0.0; input.len()];
        assert_eq!(run(&input, &mut output, 44_100), input.len());
        assert_eq!(&output[..2], &[0.0, 0.0]);
        assert!(output.iter().all(|sample| sample.abs() <= 0.980_001));
    }
}
