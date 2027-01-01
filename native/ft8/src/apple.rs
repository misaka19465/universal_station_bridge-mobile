// SPDX-License-Identifier: AGPL-3.0-or-later

//! Swift 通过 ft8_core.h 调用。输入与输出缓冲区不得重叠，长度由 Swift 数组提供。
//! 每个句柄由创建它的包装对象串行访问，且仅在 close 时释放一次。

use crate::{
    audio::{self, Decimator},
    codec,
    decoder::{Decoded, Receiver},
    spectrum::Spectrum,
};
use std::{
    ffi::{CStr, c_char},
    slice,
};

unsafe fn text<'a>(p: *const c_char) -> &'a str {
    if p.is_null() {
        return "";
    }
    unsafe { CStr::from_ptr(p) }.to_str().unwrap_or_default()
}

unsafe fn input<'a, T>(p: *const T, n: i32) -> &'a [T] {
    if p.is_null() || n <= 0 {
        return &[];
    }
    unsafe { slice::from_raw_parts(p, n as usize) }
}

unsafe fn output<'a, T>(p: *mut T, n: i32) -> &'a mut [T] {
    if p.is_null() || n <= 0 {
        return &mut [];
    }
    unsafe { slice::from_raw_parts_mut(p, n as usize) }
}

#[unsafe(no_mangle)]
unsafe extern "C" fn ft8_core_hash22(call: *const c_char) -> u32 {
    codec::ihashcall(unsafe { text(call) }, 22)
}
#[unsafe(no_mangle)]
unsafe extern "C" fn ft8_core_looks_like_grid(s: *const c_char) -> bool {
    codec::grid(unsafe { text(s) })
}
#[unsafe(no_mangle)]
unsafe extern "C" fn ft8_core_pack77(s: *const c_char, out: &mut [u8; 10]) -> i32 {
    let Some(payload) = codec::pack(unsafe { text(s) }, false) else {
        return -1;
    };
    *out = payload;
    0
}
#[unsafe(no_mangle)]
unsafe extern "C" fn ft8_core_pack_free_text(s: *const c_char, out: &mut [u8; 10]) -> i32 {
    let Some(payload) = codec::pack(unsafe { text(s) }, true) else {
        return -1;
    };
    *out = payload;
    0
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_add_crc(p: &[u8; 10], out: &mut [u8; 12]) {
    *out = codec::crc(p);
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_encode_tones(p: &[u8; 10], out: &mut [u8; 79]) {
    out.copy_from_slice(&codec::tones(p));
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_waveform_sample_count(rate: i32) -> i32 {
    codec::sample_count(rate)
}
#[unsafe(no_mangle)]
unsafe extern "C" fn ft8_core_synth_gfsk(
    tones: &[u8; 79],
    freq: f32,
    rate: i32,
    out: *mut f32,
    cap: i32,
) -> i32 {
    codec::synth(tones, freq, rate, unsafe { output(out, cap) }) as i32
}
#[unsafe(no_mangle)]
unsafe extern "C" fn ft8_core_synth_gfsk_pcm16(
    tones: &[u8; 79],
    freq: f32,
    rate: i32,
    amp: f32,
    out: *mut i16,
    cap: i32,
) -> i32 {
    codec::pcm(tones, freq, rate, amp, unsafe { output(out, cap) }) as i32
}

#[unsafe(no_mangle)]
extern "C" fn ft8_core_decoder_create(
    rate: i32,
    max: i32,
    low: i32,
    high: i32,
) -> Option<Box<Receiver>> {
    Receiver::new(rate, max, low, high).map(Box::new)
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_decoder_destroy(_: Box<Receiver>) {}
#[unsafe(no_mangle)]
unsafe extern "C" fn ft8_core_decoder_seed_callsign(dec: &mut Receiver, s: *const c_char) {
    dec.seed(unsafe { text(s) });
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_decoder_clear_xslot(dec: &mut Receiver) {
    dec.clear();
}
#[unsafe(no_mangle)]
unsafe extern "C" fn ft8_core_decoder_decode(
    dec: &mut Receiver,
    p: *const f32,
    n: i32,
    utc: i64,
    depth: i32,
    budget: i64,
    commit: bool,
) -> i32 {
    dec.decode(unsafe { input(p, n) }, utc, depth, budget, commit)
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_decoder_result(dec: &Receiver, index: i32, out: &mut Decoded) -> bool {
    let Some(row) = dec.rows.get(index as usize) else {
        return false;
    };
    *out = *row;
    true
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_spectrum_create(w: i32, avg: i32) -> Box<Spectrum> {
    Box::new(Spectrum::new(w, avg))
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_spectrum_destroy(_: Box<Spectrum>) {}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_spectrum_set_params(s: &mut Spectrum, w: i32, avg: i32) {
    s.set_params(w, avg);
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_spectrum_reset(s: &mut Spectrum) {
    s.reset();
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_decimator_create(ratio: i32, taps: i32) -> Option<Box<Decimator>> {
    Decimator::new(ratio, taps).map(Box::new)
}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_decimator_destroy(_: Box<Decimator>) {}
#[unsafe(no_mangle)]
extern "C" fn ft8_core_decimator_reset(d: &mut Decimator) {
    d.reset();
}

macro_rules! audio_methods {
    ($spec:ident,$dec:ident,$ty:ty) => {
        #[unsafe(no_mangle)]
        unsafe extern "C" fn $spec(
            s: &mut Spectrum,
            p: *const $ty,
            n: i32,
            out: *mut i32,
            cap: i32,
            denoise: bool,
        ) -> i32 {
            unsafe { s.compute(input(p, n), output(out, cap), denoise) as i32 }
        }
        #[unsafe(no_mangle)]
        unsafe extern "C" fn $dec(
            d: &mut Decimator,
            p: *const $ty,
            n: i32,
            out: *mut f32,
            cap: i32,
        ) -> i32 {
            unsafe { d.process(input(p, n), output(out, cap)) as i32 }
        }
    };
}
audio_methods!(
    ft8_core_spectrum_compute_float,
    ft8_core_decimator_process_float,
    f32
);
audio_methods!(
    ft8_core_spectrum_compute_int16,
    ft8_core_decimator_process_int16,
    i16
);
#[unsafe(no_mangle)]
extern "C" fn ft8_core_resample_oneshot_len(n: i32, from: i32, to: i32) -> i32 {
    audio::resampled_len(n, from, to)
}
#[unsafe(no_mangle)]
unsafe extern "C" fn ft8_core_resample_oneshot_float(
    p: *const f32,
    n: i32,
    from: i32,
    to: i32,
    out: *mut f32,
    cap: i32,
) -> i32 {
    unsafe { audio::resample(input(p, n), from, to, output(out, cap)) as i32 }
}
