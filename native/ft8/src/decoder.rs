// SPDX-License-Identifier: AGPL-3.0-or-later

use crate::codec::{bytes, crc, grid, ihashcall};
use mfsk_core::{
    Ft8,
    decoder::{DecodeMethod, Decoder, Depth, Ft8Strategy, SlotInput, default_params},
    ft8::decode::DecodeResult,
    msg::{
        hash_table::CallsignHashTable,
        wsjt77::{Wsjt77Fields, unpack77_fields},
    },
};
use std::time::Instant;

pub struct Receiver {
    engine: Decoder<Ft8>,
    max_samples: usize,
    pub rows: Vec<Decoded>,
}

impl Receiver {
    pub fn new(rate: i32, max: i32, low: i32, high: i32) -> Option<Self> {
        if rate != 12000 || max <= 0 || low < 0 || high <= low || high > 6000 {
            return None;
        }
        let params = default_params(mfsk_core::Mode::Ft8)
            .band(low as f32, high as f32)
            .averaging(true);
        Some(Self {
            engine: Decoder::new(params),
            max_samples: max as usize,
            rows: vec![],
        })
    }

    pub fn seed(&mut self, call: &str) {
        self.engine.learn_callsign(call);
    }

    pub fn clear(&mut self) {
        self.engine.clear();
        self.rows.clear();
    }

    pub fn decode(
        &mut self,
        samples: &[f32],
        utc_ms: i64,
        depth: i32,
        budget_ms: i64,
        commit: bool,
    ) -> i32 {
        self.rows.clear();
        if samples.is_empty() || samples.len() > self.max_samples {
            return 0;
        }
        self.engine.params_mut().depth = match depth {
            0 => Depth::Fast,
            1 => Depth::Normal,
            2 => Depth::Deep,
            _ => return 0,
        };
        self.engine.extras_mut().tuning.strategy =
            (depth == 0 && !commit).then_some(Ft8Strategy::SinglePass);
        let start = Instant::now();
        let within_budget = || start.elapsed().as_millis() < budget_ms as u128;
        let mut slot = SlotInput::f32(samples);
        // NOTE: 只有最终轮使用 UTC 时隙序号，避免提前解与快速预览重复写入软合并历史。
        if commit && samples.len() >= 180000 {
            slot = slot.period(utc_ms.div_euclid(15000));
        }
        if budget_ms > 0 {
            slot = slot.budget(&within_budget);
        }
        let result = self.engine.decode(&slot);
        let table = self.engine.state().hash_table();
        self.rows.extend(
            result
                .rows
                .iter()
                .filter_map(|row| Decoded::new(&row.native, table)),
        );
        self.rows.len() as i32
    }
}

#[repr(C)]
#[derive(Clone, Copy, Default)]
pub struct Hashes {
    pub h10: u32,
    pub h12: u32,
    pub h22: u32,
}

impl Hashes {
    fn plain(call: &str) -> Self {
        if call.starts_with('<')
            || call.starts_with("CQ ")
            || matches!(call, "CQ" | "DE" | "QRZ" | "")
        {
            return Self::default();
        }
        let h22 = ihashcall(call, 22);
        Self {
            h10: h22 >> 12,
            h12: h22 >> 10,
            h22,
        }
    }
}

// NOTE: 与 Swift 模块 ft8_core.h 共享固定布局。所有文本均为以零结尾的 ASCII。
#[repr(C)]
#[derive(Clone, Copy)]
pub struct Decoded {
    pub snr: i32,
    pub dt: f32,
    pub soft_combined: bool,
    pub freq: f32,
    pub score: i32,
    pub hash: u16,
    pub i3: u8,
    pub n3: u8,
    pub payload: [u8; 10],
    pub a91: [u8; 12],
    pub report: i32,
    pub tu: i32,
    pub ack: i32,
    pub serial: i32,
    pub from_hash: Hashes,
    pub to_hash: Hashes,
    pub from: [u8; 24],
    pub to: [u8; 24],
    pub extra: [u8; 64],
    pub grid: [u8; 8],
    pub state: [u8; 8],
    pub class: [u8; 4],
    pub section: [u8; 8],
    pub dx2: [u8; 24],
}

fn ascii<const N: usize>(s: &str) -> [u8; N] {
    let mut buf = [0; N];
    let len = s.len().min(N - 1);
    buf[..len].copy_from_slice(&s.as_bytes()[..len]);
    buf
}

fn number(bits: &[u8]) -> u32 {
    bits.iter().fold(0, |n, b| n * 2 + u32::from(*b))
}

impl Decoded {
    fn new(r: &DecodeResult, table: &CallsignHashTable) -> Option<Self> {
        use Wsjt77Fields::*;
        let bits = r.message77();
        let payload = bytes(bits);
        let a91 = crc(&payload);
        let i3 = number(&bits[74..]) as u8;
        let mut row = Self {
            snr: r.snr_db.round() as i32,
            dt: r.dt_sec,
            soft_combined: matches!(r.method, Some(DecodeMethod::SoftCombined { .. })),
            freq: r.freq_hz,
            score: r.sync_score.round() as i32,
            hash: ((u16::from(a91[9]) & 7) << 11)
                | (u16::from(a91[10]) << 3)
                | u16::from(a91[11] >> 5),
            i3,
            n3: if i3 == 0 {
                number(&bits[71..74]) as u8
            } else {
                0
            },
            payload,
            a91,
            report: -100,
            tu: 0,
            ack: 0,
            serial: 0,
            from_hash: Hashes::default(),
            to_hash: Hashes::default(),
            from: [0; 24],
            to: [0; 24],
            extra: [0; 64],
            grid: [0; 8],
            state: [0; 8],
            class: [0; 4],
            section: [0; 8],
            dx2: [0; 24],
        };
        let fields = unpack77_fields(bits, table)?;
        match fields {
            FreeText(text) | Telemetry(text) => row.extra = ascii(&text),
            Standard {
                call1,
                call2,
                exchange,
            } => {
                row.calls(&call1, &call2);
                row.extra = ascii(&exchange);
                row.ack = bits[58].into();
                let value = exchange.strip_prefix("R ").unwrap_or(&exchange);
                if grid(value) {
                    row.grid = ascii(value);
                }
                let value = exchange.strip_prefix('R').unwrap_or(&exchange);
                if value.starts_with(['+', '-']) {
                    row.report = value.parse().ok()?;
                }
            }
            Nonstandard {
                call1,
                call2,
                exchange,
            } => {
                row.calls(&call1, &call2?);
                row.extra = ascii(exchange);
                if bits[73] == 0 {
                    let hashed = if bits[70] == 0 {
                        &mut row.to_hash
                    } else {
                        &mut row.from_hash
                    };
                    hashed.h12 = number(&bits[..12]);
                }
            }
            FieldDay {
                call1,
                call2,
                ack,
                transmitters,
                class,
                section,
            } => {
                row.calls(&call1, &call2);
                row.ack = ack.into();
                row.serial = transmitters as i32;
                row.class[0] = class as u8;
                row.section = ascii(section);
            }
            DxPedition {
                call1,
                call2,
                call3,
                report,
            } => {
                row.calls(&call1, &call3);
                row.dx2 = ascii(&call2);
                row.from_hash.h10 = number(&bits[56..66]);
                row.report = report.parse().ok()?;
            }
            RttyRoundup {
                thank_you,
                call1,
                call2,
                ack,
                rst,
                exchange,
            } => {
                row.calls(&call1, &call2);
                row.tu = thank_you.into();
                row.ack = ack.into();
                row.report = rst.parse().ok()?;
                row.state = ascii(&exchange);
            }
            EuVhfContest {
                call1,
                call2,
                ack,
                exchange,
                grid6,
            } => {
                row.calls(&call1, &call2);
                row.to_hash.h12 = number(&bits[..12]);
                row.from_hash.h22 = number(&bits[12..34]);
                row.ack = ack.into();
                row.report = exchange[..2].parse().ok()?;
                row.serial = exchange[2..].parse().ok()?;
                row.grid = ascii(&grid6);
            }
            _ => row.extra = ascii(&fields.render()),
        }
        // NOTE: 保留空中传送的哈希位宽，供共享层在别的时隙学到呼号后解析。
        let offsets = match (row.i3, row.n3) {
            (1 | 2, _) => Some((0, 29)),
            (3, _) => Some((1, 29)),
            (0, 3 | 4) => Some((0, 28)),
            _ => None,
        };
        if let Some((a, b)) = offsets {
            for (offset, h) in [(a, &mut row.to_hash), (b, &mut row.from_hash)] {
                if let Some(hash) = number(&bits[offset..offset + 28])
                    .checked_sub(2_063_592)
                    .filter(|n| *n < 1 << 22)
                {
                    h.h22 = hash;
                }
            }
        }
        Some(row)
    }

    fn calls(&mut self, to: &str, from: &str) {
        // NOTE: 3DA0 呼号在标准 28 位呼号字段中压缩为 3D0。
        let expand = |call: &str| {
            if matches!(self.i3, 1 | 2) && call.starts_with("3D0") {
                call.replacen("3D0", "3DA0", 1)
            } else {
                call.to_owned()
            }
        };
        let (to, from) = (expand(to), expand(from));
        self.to = ascii(&to);
        self.from = ascii(&from);
        self.to_hash = Hashes::plain(&to);
        self.from_hash = Hashes::plain(&from);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::codec::{pack, synth, tones};

    fn weak(seed: u32) -> Vec<f32> {
        let payload = pack("CQ JA1ABC PM95", false).unwrap();
        let mut x = seed.wrapping_mul(2654435761).wrapping_add(1);
        let mut slot = vec![0.; 180000];
        let tones = tones(&payload).try_into().unwrap();
        synth(&tones, 1500., 12000, &mut slot[6000..]);
        for v in &mut slot {
            x = x.wrapping_mul(1664525).wrapping_add(1013904223);
            let noise = (x >> 16) as i16 as f32 * 3f32.sqrt() / 32768.;
            *v = noise + *v * (0.01f32 * 5000. / 6000.).sqrt();
        }
        slot
    }

    #[test]
    fn combines_only_completed_same_direction_periods() {
        let mut rx = Receiver::new(12000, 180000, 100, 3500).unwrap();
        // NOTE: 两次独立噪声下的 -20 dB 报文，单次均无法解出。
        let a = weak(7);
        let b = weak(8);
        for (commit, reset, next, expected) in [
            (false, false, 30000, 0),
            (true, true, 30000, 0),
            (true, false, 15000, 0),
            (true, false, 30000, 1),
        ] {
            rx.clear();
            assert_eq!(rx.decode(&a, 0, 0, 0, commit), 0);
            if reset {
                rx.clear();
            }
            assert_eq!(
                rx.decode(&b, next, 0, 0, true),
                expected,
                "commit={commit} reset={reset} next={next}"
            );
        }
        assert!(rx.rows[0].soft_combined);
        assert_eq!(rx.rows[0].payload, pack("CQ JA1ABC PM95", false).unwrap());
    }
}
