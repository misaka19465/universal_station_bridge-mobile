// SPDX-License-Identifier: AGPL-3.0-or-later

use std::f64::consts::PI;

pub trait Sample: Copy {
    fn normalized(self) -> f32;
}
impl Sample for f32 {
    fn normalized(self) -> f32 {
        self
    }
}
impl Sample for i16 {
    fn normalized(self) -> f32 {
        self as f32 / 32768.0
    }
}

fn lowpass(scale: usize, taps: usize, phases: usize) -> Vec<f32> {
    let half = scale * taps;
    let cutoff = 0.45 / scale as f64;
    let mut kernel: Vec<_> = (0..=2 * half)
        .map(|i| {
            let x = PI * (i as f64 - half as f64);
            let sinc = if i == half {
                2.0 * cutoff
            } else {
                (2.0 * cutoff * x).sin() / x
            };
            let angle = PI * i as f64 / half as f64;
            (sinc * (0.42 - 0.5 * angle.cos() + 0.08 * (2.0 * angle).cos())) as f32
        })
        .collect();
    for phase in 0..phases {
        let sum: f64 = kernel[phase..]
            .iter()
            .step_by(phases)
            .map(|&x| f64::from(x))
            .sum();
        for coefficient in kernel[phase..].iter_mut().step_by(phases) {
            *coefficient /= sum as f32;
        }
    }
    kernel
}

pub struct Decimator {
    ratio: usize,
    kernel: Vec<f32>,
    history: Vec<f32>,
    pos: usize,
    phase: usize,
}

impl Decimator {
    pub fn new(ratio: i32, taps: i32) -> Option<Self> {
        let ratio = ratio.max(1) as usize;
        let taps = if taps < 1 { 8 } else { taps as usize };
        if ratio.checked_mul(taps)? > 1_000_000 {
            return None;
        }
        let kernel = lowpass(ratio, taps, 1);
        Some(Self {
            ratio,
            history: vec![0.; kernel.len()],
            kernel,
            pos: 0,
            phase: 0,
        })
    }

    pub fn reset(&mut self) {
        self.history.fill(0.);
        self.pos = 0;
        self.phase = 0;
    }

    pub fn process(&mut self, input: &[impl Sample], out: &mut [f32]) -> usize {
        if (self.phase + input.len()) / self.ratio > out.len() {
            return 0;
        }
        let mut written = 0;
        for sample in input {
            self.history[self.pos] = sample.normalized();
            self.pos = (self.pos + 1) % self.history.len();
            self.phase += 1;
            // NOTE: 每收到完整的一组输入才输出一点，跨 USB 音频包保留相位和滤波延迟。
            if self.phase == self.ratio {
                self.phase = 0;
                let (new, old) = self.history.split_at(self.pos);
                out[written] = old
                    .iter()
                    .chain(new)
                    .zip(&self.kernel)
                    .map(|(x, h)| x * h)
                    .sum();
                written += 1;
            }
        }
        written
    }
}

pub fn resampled_len(n: i32, from: i32, to: i32) -> i32 {
    if n <= 0 || from <= 0 || to <= 0 {
        return 0;
    }
    (i64::from(n) * i64::from(to) / i64::from(from))
        .try_into()
        .unwrap_or(0)
}

pub fn resample(input: &[f32], from: i32, to: i32, out: &mut [f32]) -> usize {
    let n = resampled_len(input.len() as i32, from, to) as usize;
    if n == 0 || n > out.len() {
        return 0;
    }
    if from == to {
        out[..n].copy_from_slice(input);
        return n;
    }
    let (mut gcd, mut rem) = (from, to);
    while rem != 0 {
        (gcd, rem) = (rem, gcd % rem);
    }
    let (up, down) = ((to / gcd) as usize, (from / gcd) as usize);
    if up.max(down) > 1_000_000 {
        return 0;
    }
    let h = lowpass(up.max(down), 8, up);
    // NOTE: 直接在各输出时刻取对应的多相系数，补偿群延迟。输入范围外视为静音。
    let delay = h.len() / 2 / down;
    for (i, dst) in out[..n].iter_mut().enumerate() {
        let t = (i + delay) as u64 * down as u64;
        let end = (t / up as u64) as usize;
        let phase = (t % up as u64) as usize;
        *dst = h[phase..]
            .iter()
            .step_by(up)
            .zip((0..=end).rev())
            .filter_map(|(coeff, j)| input.get(j).map(|x| x * coeff))
            .sum();
    }
    n
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn phase_survives_irregular_chunks_and_reset() {
        let mut dec = Decimator::new(4, 8).unwrap();
        assert_eq!(dec.kernel.len(), 65);
        let mut input = [0i16; 480];
        input[3] = 30000;
        let mut expected = [0.; 120];
        assert_eq!(dec.process(&input, &mut expected), 120);
        assert!(expected[8] > 0.2);
        dec.reset();
        let mut actual = [0.; 120];
        let mut n = 0;
        for block in input.chunks(13) {
            n += dec.process(block, &mut actual[n..]);
        }
        assert_eq!(actual, expected);
    }

    #[test]
    fn impulse_centroid_matches_usb_timestamps_in_all_four_phases() {
        let mut dec = Decimator::new(4, 8).unwrap();
        for index in 160..164 {
            dec.reset();
            let mut input = [0i16; 480];
            input[index] = 12000;
            let mut out = [0.; 120];
            assert_eq!(dec.process(&input, &mut out), 120);
            let moment: f32 = out
                .iter()
                .enumerate()
                .map(|(j, x)| (4 * j) as f32 * x)
                .sum();
            let center = moment / out.iter().sum::<f32>();
            assert!((center - index as f32 - 29.).abs() < 0.01);
        }
    }

    #[test]
    fn fractional_rate_preserves_dc_and_duration() {
        let mut out = [0.; 1200];
        assert_eq!(resample(&[1.; 4410], 44100, 12000, &mut out), 1200);
        assert!(out[10..1190].iter().all(|x| (x - 1.).abs() < 1e-5));
    }
}
