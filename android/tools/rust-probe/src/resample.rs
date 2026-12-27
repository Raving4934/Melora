//! PcmResampler 的双声道单批基准，固定输出 48 kHz。首尾只填滤波窗口。
use std::f64::consts::PI;

fn kernel(radius: usize, phase: f64, cutoff: f64, symmetric: bool) -> Vec<f64> {
    let taps = if symmetric { radius } else { 2 * radius };
    let mut weights = Vec::with_capacity(taps);
    for i in 0..taps {
        let d = if symmetric {
            i as f64
        } else {
            i as f64 - radius as f64 + 1.0 - phase
        };
        let angle = PI * d / radius as f64;
        let sinc = if d == 0.0 {
            cutoff
        } else {
            (PI * d * cutoff).sin() / (PI * d)
        };
        weights.push(if d == radius as f64 {
            0.0
        } else {
            sinc * (0.42 + 0.5 * angle.cos() + 0.08 * (2.0 * angle).cos())
        });
    }
    let sum: f64 = weights.iter().sum();
    let gain = if symmetric {
        2.0 * sum - weights[0]
    } else {
        sum
    };
    for w in &mut weights {
        *w /= gain;
    }
    weights
}

pub fn run(input: &[f32], output: &mut [f32], rate: usize) -> usize {
    let (step, phases, radius) = match rate {
        44_100 => (147, 160, 8),
        96_000 | 192_000 | 384_000 => (rate / 48_000, 1, rate / 1_000),
        _ => return 0,
    };
    let count = (input.len() / 2 * phases + step / 2) / step;
    if !input.len().is_multiple_of(2) || count > output.len() / 2 || count == 0 {
        return 0;
    }
    let cutoff = 0.94 * (phases as f64 / step as f64).min(1.0);
    let kernels: Vec<_> = (0..phases)
        .map(|p| kernel(radius, p as f64 / phases as f64, cutoff, phases == 1))
        .collect();
    let mut padded = vec![0f32; input.len() + 4 * radius];
    padded[2 * radius..2 * radius + input.len()].copy_from_slice(input);
    for (index, dst) in output[..2 * count].chunks_exact_mut(2).enumerate() {
        let pos = index * step;
        let weights = &kernels[pos % phases];
        let first = 2 * (pos / phases);
        let window = &padded[first..first + 4 * radius + 2];
        let mut sum = [0.0; 2];
        if phases == 1 {
            let center = radius * 2;
            for ch in 0..2 {
                sum[ch] = weights[0] * window[center + ch] as f64;
            }
            for (i, &w) in weights.iter().enumerate().skip(1) {
                for ch in 0..2 {
                    let pair = window[center - 2 * i + ch] + window[center + 2 * i + ch];
                    sum[ch] += w * pair as f64;
                }
            }
        } else {
            for (&w, frame) in weights.iter().zip(window[2..].chunks_exact(2)) {
                for ch in 0..2 {
                    sum[ch] += w * frame[ch] as f64;
                }
            }
        }
        for ch in 0..2 {
            dst[ch] = (sum[ch] as f32).clamp(-1.0, 1.0);
        }
    }
    2 * count
}

#[test]
fn rate_duration_stereo_and_dc() {
    for rate in [44_100, 96_000, 192_000, 384_000] {
        let input = [0.5, -0.25].repeat(rate / 100);
        let mut output = vec![0f32; 960];
        assert_eq!(run(&input, &mut output, rate), 960);
        for frame in output[128..832].chunks_exact(2) {
            assert_eq!(frame, &[0.5, -0.25]);
        }
        assert_eq!(run(&input, &mut output[..959], rate), 0);
    }
}

#[test]
fn fractional_tail_and_tiny_input() {
    for frames in [1, 2, 7, 513, 1023] {
        let mut output = vec![0.0; frames * 4];
        assert_eq!(
            run(&vec![0.0; 2 * frames], &mut output, 44_100),
            2 * ((frames * 160 + 73) / 147)
        );
        assert!(output.iter().all(|&v| v == 0.0));
    }
}
