// SPDX-License-Identifier: AGPL-3.0-or-later

pub use mfsk_core::msg::hash_table::ihashcall;
use mfsk_core::{Ft8, engine::tx, fec::ldpc::bp::append_crc14, msg::wsjt77};

pub fn grid(text: &str) -> bool {
    !text.eq_ignore_ascii_case("RR73") && wsjt77::pack_grid4(text).is_some()
}

pub fn bytes<const N: usize>(bits: &[u8]) -> [u8; N] {
    let mut out = [0; N];
    for (i, &bit) in bits.iter().enumerate() {
        out[i / 8] |= bit << (7 - i % 8);
    }
    out
}

fn bits(data: &[u8; 10]) -> [u8; 77] {
    std::array::from_fn(|i| (data[i / 8] >> (7 - i % 8)) & 1)
}

pub fn crc(data: &[u8; 10]) -> [u8; 12] {
    bytes(&append_crc14(&bits(data)))
}
pub fn tones(data: &[u8; 10]) -> Vec<u8> {
    tx::message_to_tones::<Ft8>(&bits(data))
}

pub fn pack(text: &str, free: bool) -> Option<[u8; 10]> {
    if !text.is_ascii() || text.contains('\0') || text.trim().is_empty() || text.len() > 37 {
        return None;
    }
    if free {
        if text.trim().len() > 13 {
            return None;
        }
        return Some(bytes(&wsjt77::pack77_free_text(text)?));
    }
    let mut words: Vec<_> = text
        .split_ascii_whitespace()
        .map(str::to_ascii_uppercase)
        .collect();
    let special = matches!(words[0].as_str(), "CQ" | "DE" | "QRZ");
    let structured = special
        || words.len() >= 2
            && wsjt77::is_valid_callsign(&words[0])
            && wsjt77::is_valid_callsign(&words[1]);
    let mut guinea = Vec::new();
    if structured {
        let sender =
            if words[0] == "CQ" && words.len() >= 3 && !wsjt77::is_valid_callsign(&words[1]) {
                2
            } else {
                1
            };
        for (i, word) in words.iter_mut().enumerate().take(sender + 1) {
            if i != sender && (i != 0 || special) {
                continue;
            }
            let base = word.trim_end_matches("/P").trim_end_matches("/R");
            if base.starts_with("3DA0") && (5..=7).contains(&base.len()) {
                word.remove(2);
            } else if base.starts_with("3X")
                && (5..=7).contains(&base.len())
                && base.as_bytes()[2].is_ascii_alphabetic()
                && base.as_bytes()[3].is_ascii_digit()
            {
                // NOTE: 3X 前缀占用 Q 开头的 28 位码。整句校验拒绝 Q 开头的明文呼号，
                // 因此用基础呼号校验交换信息，再写入 pack28 生成的完整呼号码。
                let token = wsjt77::pack28(&format!("Q{}", &base[2..]))?;
                guinea.push((i == sender, token));
                word.drain(..2);
            }
        }
        let last = words.last_mut()?;
        let report = last.strip_prefix('R').unwrap_or(last);
        if report.starts_with(['+', '-']) {
            let db = report.parse::<i32>().ok()?;
            if report.len() > 3 || !(-50..=50).contains(&db) {
                return None;
            }
            *last = format!("{}{db:+03}", if last.starts_with('R') { "R" } else { "" });
        }
        if words.len() >= 2 && !special {
            let suffix = words.get(2).map_or("", String::as_str);
            if !wsjt77::is_standard_callsign(&words[1])
                && matches!(suffix, "" | "RRR" | "RR73" | "73")
            {
                words[0] = format!("<{}>", words[0]);
            } else {
                for call in &mut words[..2] {
                    if !wsjt77::is_standard_callsign(call) && wsjt77::is_valid_callsign(call) {
                        *call = format!("<{call}>");
                    }
                }
            }
        }
    }
    let mut packed = wsjt77::pack77_message(&words.join(" "), &Default::default()).ok()?;
    if structured && packed.i3 == 0 && packed.n3 == 0 {
        return None;
    }
    for (sender, token) in guinea {
        let start = match (packed.i3, packed.n3) {
            (1 | 2, _) => {
                if sender {
                    29
                } else {
                    0
                }
            }
            (0, 3 | 4) => {
                if sender {
                    28
                } else {
                    0
                }
            }
            _ => return None,
        };
        for i in 0..28 {
            packed.bits[start + i] = ((token >> (27 - i)) & 1) as u8;
        }
    }
    Some(bytes(&packed.bits))
}

pub fn sample_count(rate: i32) -> i32 {
    if !(100..=384000).contains(&rate) {
        return 0;
    }
    tx::synth_len::<Ft8>(rate as u32) as i32
}

pub fn synth(tones: &[u8; 79], freq: f32, rate: i32, out: &mut [f32]) -> usize {
    let n = sample_count(rate) as usize;
    if n == 0 || n > out.len() || !freq.is_finite() || tones.iter().any(|&x| x > 7) {
        return 0;
    }
    tx::synthesize_into::<Ft8>(&mut out[..n], tones, rate as u32, freq, 1.);
    n
}

pub fn pcm(tones: &[u8; 79], freq: f32, rate: i32, amp: f32, out: &mut [i16]) -> usize {
    let n = sample_count(rate) as usize;
    if n == 0
        || n > out.len()
        || !freq.is_finite()
        || !amp.is_finite()
        || tones.iter().any(|&x| x > 7)
    {
        return 0;
    }
    tx::synthesize_i16_into::<Ft8>(
        &mut out[..n],
        tones,
        rate as u32,
        freq,
        (amp.clamp(0., 1.) * 32767.).round() as i16,
    );
    n
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn complete_messages_only() {
        for text in [
            "CQ POTA BG5GEB PM01",
            "CQ DX Z33Z KN11",
            "CQ 003 BG5GEB PM01",
            "CQ SV8/DM5HF",
            "CQ 3DA0XYZ PM01",
            "CQ 3XA0XYZ PM01",
            "K1ABC BG5GEB -31",
            "K1ABC BG5GEB R-50",
            "K1ABC BG5GEB +50",
            "K1ABC BG5GEB/P R PM01",
            "HELLO WORLD",
            "TNX 73 DE GEB",
            "ABCDEFGHIJKLM",
        ] {
            assert!(pack(text, false).is_some(), "{text}");
        }
        for text in [
            "",
            " ",
            "ABC!",
            "ABCDEFGHIJKLMN",
            "CQ",
            "CQ POTA",
            "CQ ABCDE BG5GEB PM01",
            "CQ BG5GEB PM01 EXTRA",
            "CQ BG5GEB PM0100",
            "CQ SV8/DM5HF PM01",
            "CQ AB1CDE/XYZ12",
            "K1ABC BG5GEB +51",
            "K1ABC BG5GEB R-51",
            "K1ABC BG5GEB R",
            "K1ABC BG5GEB -10X",
            "K1ABC/R BG5GEB/P RR73",
            "K1ABC/P BG5GEB/R 73",
            "W1AW K1AB ???",
        ] {
            assert!(pack(text, false).is_none(), "{text}");
        }
    }
    #[test]
    fn no_partial_transmit() {
        let mut pcm_out = [123; 16];
        let mut signal = [7.; 16];
        assert_eq!(pcm(&[0; 79], 1000., 48000, 0.8, &mut pcm_out), 0);
        assert_eq!(synth(&[0; 79], 1000., 12000, &mut signal), 0);
        assert_eq!(pcm_out, [123; 16]);
        assert_eq!(signal, [7.; 16]);
    }
}
