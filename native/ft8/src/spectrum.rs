// SPDX-License-Identifier: AGPL-3.0-or-later

use crate::audio::Sample;
use realfft::{RealFftPlanner, RealToComplex};
use std::{f32::consts::TAU, sync::Arc};

pub struct Spectrum {
    window: i32,
    averaging: i32,
    plan: Option<Arc<dyn RealToComplex<f32>>>,
    weights: Vec<f32>,
    ema: Vec<f32>,
}

impl Spectrum {
    pub fn new(window: i32, averaging: i32) -> Self {
        Self {
            window,
            averaging,
            plan: None,
            weights: vec![],
            ema: vec![],
        }
    }

    pub fn set_params(&mut self, window: i32, averaging: i32) {
        if self.window != window || self.averaging != averaging {
            self.window = window;
            self.averaging = averaging;
            self.weights.clear();
            self.reset();
        }
    }

    pub fn reset(&mut self) {
        self.ema.clear();
    }

    pub fn compute(&mut self, input: &[impl Sample], out: &mut [i32], denoise: bool) -> usize {
        let bins = input.len() / 2;
        let n = bins * 2;
        if bins == 0 || bins > out.len() {
            return 0;
        }
        if self.weights.len() != n {
            self.plan = Some(RealFftPlanner::new().plan_fft_forward(n));
            self.weights = (0..n)
                .map(|i| {
                    let x = TAU * i as f32 / (n - 1) as f32;
                    match self.window {
                        1 => 0.5 - 0.5 * x.cos(),
                        2 => 0.54 - 0.46 * x.cos(),
                        3 => 0.42 - 0.5 * x.cos() + 0.08 * (2. * x).cos(),
                        4 => {
                            0.35875 - 0.48829 * x.cos() + 0.14128 * (2. * x).cos()
                                - 0.01168 * (3. * x).cos()
                        }
                        _ => 1.,
                    }
                })
                .collect();
            self.reset();
        }
        let plan = self.plan.as_ref().unwrap();
        let mut samples: Vec<_> = self
            .weights
            .iter()
            .zip(input)
            .map(|(w, x)| w * x.normalized())
            .collect();
        let mut freq = plan.make_output_vec();
        if plan.process(&mut samples, &mut freq).is_err() {
            return 0;
        }
        let mut db: Vec<_> = freq[..bins].iter().map(|x| x.norm()).collect();
        if self.averaging != 0 {
            if self.ema.is_empty() {
                self.ema.clone_from(&db);
            } else {
                let alpha = if self.averaging == 1 { 0.5 } else { 0.25 };
                for (avg, x) in self.ema.iter_mut().zip(&mut db) {
                    *avg += alpha * (*x - *avg);
                    *x = *avg;
                }
            }
        }
        for x in &mut db {
            *x = 20. * (*x + 1e-12).log10();
        }
        if denoise {
            let width = (bins / 20).max(8).min(bins);
            let mut prefix = vec![0.; bins + 1];
            for i in 0..bins {
                prefix[i + 1] = prefix[i] + db[i];
            }
            for (i, x) in db.iter_mut().enumerate() {
                let left = i.saturating_sub(width / 2).min(bins - width);
                *x -= (prefix[left + width] - prefix[left]) / width as f32;
            }
        }
        // NOTE: 以中位数估计噪底，单个强台不会压暗整行瀑布图。
        let median = *db
            .clone()
            .select_nth_unstable_by(bins / 2, f32::total_cmp)
            .1;
        let floor = if denoise { 0 } else { 40 };
        let gain = (255 - floor) as f32 / 50.;
        for (dst, x) in out.iter_mut().zip(db) {
            *dst = (floor + ((x - median) * gain) as i32).clamp(0, 255);
        }
        bins
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn window_average_denoise_and_reset() {
        let tone: Vec<_> = (0..1920).map(|i| (TAU * i as f32 / 8.).sin()).collect();
        let mut spec = Spectrum::new(1, 1);
        let mut bins = [0; 960];
        for window in 0..=4 {
            spec.set_params(window, 2);
            for denoise in [false, true] {
                assert_eq!(spec.compute(&tone, &mut bins, denoise), 960);
                assert_eq!(bins[240], 255);
                assert!(bins.iter().all(|x| (0..=255).contains(x)));
            }
            spec.reset();
            spec.compute(&[0i16; 1920], &mut bins, false);
            assert_eq!(bins, [40; 960]);
        }
    }
}
