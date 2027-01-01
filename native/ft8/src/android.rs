// SPDX-License-Identifier: AGPL-3.0-or-later

use crate::{
    audio::{self, Decimator},
    codec,
    decoder::{Decoded, Receiver},
    spectrum::Spectrum,
};
use jni::{
    JNIEnv,
    errors::Result,
    objects::{JByteArray, JClass, JFloatArray, JIntArray, JShortArray, JString, JValueGen},
    sys::{jboolean, jobject},
};

// NOTE: JNI 导出名与 Ft8Jni 静态方法一一对应。数组按 JVM 实际长度检查，保留待抛出的 JVM 异常。
macro_rules! native {
    ($name:ident ($env:ident $(, $arg:ident : $ty:ty)* $(,)?) -> $ret:ty $body:block) => {
        #[allow(non_snake_case,unused_mut)]
        #[unsafe(export_name=concat!("Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_", stringify!($name)))]
        extern "system" fn $name(mut $env: JNIEnv, _: JClass, $($arg:$ty),*) -> $ret $body
    };
}

fn string(env: &mut JNIEnv, s: &JString) -> Result<String> {
    Ok(env.get_string(s)?.into())
}
fn input<const N: usize>(env: &JNIEnv, a: JByteArray) -> Option<[u8; N]> {
    let mut data = [0; N];
    env.get_byte_array_region(a, 0, &mut data).ok()?;
    Some(data.map(|x| x as u8))
}
fn put(env: &JNIEnv, a: JByteArray, data: &[u8]) -> bool {
    env.set_byte_array_region(a, 0, &data.iter().map(|&v| v as i8).collect::<Vec<_>>())
        .is_ok()
}

native!(hash22(env, s: JString) -> i32 {
    string(&mut env, &s).map_or(0, |s| codec::ihashcall(&s, 22) as i32)
});
native!(looksLikeGrid(env, s: JString) -> jboolean {
    string(&mut env, &s).is_ok_and(|s| codec::grid(&s)).into()
});
native!(pack(env, s: JString, free: jboolean, out: JByteArray) -> jboolean {
    string(&mut env, &s)
        .ok()
        .and_then(|s| codec::pack(&s, free != 0))
        .is_some_and(|p| put(&env, out, &p))
        .into()
});
native!(addCrc(env, data: JByteArray, out: JByteArray) -> () {
    if let Some(p) = input(&env, data) {
        put(&env, out, &codec::crc(&p));
    }
});
native!(encodeTones(env, data: JByteArray, out: JByteArray) -> () {
    if let Some(p) = input(&env, data) {
        put(&env, out, &codec::tones(&p));
    }
});
native!(waveformSampleCount(_env, rate: i32) -> i32 {
    codec::sample_count(rate)
});
native!(synthGfsk(env, data: JByteArray, freq: f32, rate: i32, out: JFloatArray) -> i32 {
    let Some(tones) = input(&env, data) else {
        return 0;
    };
    let mut buf = vec![0.; env.get_array_length(&out).unwrap_or(0) as usize];
    let n = codec::synth(&tones, freq, rate, &mut buf);
    env.set_float_array_region(out, 0, &buf[..n])
        .map_or(0, |_| n as i32)
});
native!(synthGfskPcm16(
    env,
    data: JByteArray,
    freq: f32,
    rate: i32,
    amp: f32,
    out: JShortArray,
) -> i32 {
    let Some(tones) = input(&env, data) else {
        return 0;
    };
    let mut buf = vec![0; env.get_array_length(&out).unwrap_or(0) as usize];
    let n = codec::pcm(&tones, freq, rate, amp, &mut buf);
    env.set_short_array_region(out, 0, &buf[..n])
        .map_or(0, |_| n as i32)
});

// NOTE: 句柄由对应的 Kotlin 实例独占，所有访问（包括 close）串行执行。
fn handle<T>(value: T) -> i64 {
    Box::into_raw(Box::new(value)) as i64
}
macro_rules! resource {
    ($id:ident,$ty:ty) => {
        unsafe { &mut *($id as *mut $ty) }
    };
}
macro_rules! destroy {
    ($name:ident,$ty:ty) => {
        native!($name(_env, id: i64) -> () {
            if id != 0 {
                unsafe {
                    drop(Box::from_raw(id as *mut $ty));
                }
            }
        });
    }
}

native!(decoderCreate(_env, rate: i32, max: i32, low: i32, high: i32) -> i64 {
    Receiver::new(rate, max, low, high).map_or(0, handle)
});
destroy!(decoderDestroy, Receiver);
native!(decoderClearXslot(_env, id: i64) -> () {
    resource!(id, Receiver).clear()
});
native!(decoderSeedCallsign(env, id: i64, s: JString) -> () {
    if let Ok(call) = string(&mut env, &s) {
        resource!(id, Receiver).seed(&call);
    }
});
native!(decoderDecode(
    env,
    id: i64,
    a: JFloatArray,
    utc: i64,
    depth: i32,
    budget: i64,
    commit: jboolean,
) -> i32 {
    let mut samples = vec![0.; env.get_array_length(&a).unwrap_or(0) as usize];
    if env.get_float_array_region(a, 0, &mut samples).is_err() {
        return 0;
    }
    resource!(id, Receiver).decode(&samples, utc, depth, budget, commit != 0)
});
native!(decoderResult(env, id: i64, index: i32) -> jobject {
    resource!(id, Receiver)
        .rows
        .get(index as usize)
        .and_then(|r| raw(&mut env, r).ok())
        .unwrap_or(std::ptr::null_mut())
});

fn raw(env: &mut JNIEnv, r: &Decoded) -> Result<jobject> {
    use JValueGen::{Float, Int, Long, Object};
    let payload = env.byte_array_from_slice(&r.payload)?;
    let a91 = env.byte_array_from_slice(&r.a91)?;
    let from = r.from_hash;
    let to = r.to_hash;
    let text = |value: &[u8]| env.new_string(String::from_utf8_lossy(value).trim_end_matches('\0'));
    Ok(env
        .new_object(
            "com/bg5geb/usbmobile/shared/ft8/Ft8RawDecode",
            concat!(
                "(IFZFIIIII[B[BIIIJJJJJJ",
                "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;",
                "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"
            ),
            &[
                Int(r.snr),
                Float(r.dt),
                JValueGen::Bool(r.soft_combined.into()),
                Float(r.freq),
                Int(r.score),
                Int(r.hash.into()),
                Int(r.i3.into()),
                Int(r.n3.into()),
                Int(r.report),
                Object(&payload),
                Object(&a91),
                Int(r.tu),
                Int(r.ack),
                Int(r.serial),
                Long(from.h10.into()),
                Long(from.h12.into()),
                Long(from.h22.into()),
                Long(to.h10.into()),
                Long(to.h12.into()),
                Long(to.h22.into()),
                Object(&text(&r.from)?.into()),
                Object(&text(&r.to)?.into()),
                Object(&text(&r.extra)?.into()),
                Object(&text(&r.grid)?.into()),
                Object(&text(&r.state)?.into()),
                Object(&text(&r.class)?.into()),
                Object(&text(&r.section)?.into()),
                Object(&text(&r.dx2)?.into()),
            ],
        )?
        .into_raw())
}

native!(spectrumCreate(_env, w: i32, avg: i32) -> i64 {
    handle(Spectrum::new(w, avg))
});
destroy!(spectrumDestroy, Spectrum);
native!(spectrumReset(_env, id: i64) -> () {
    resource!(id, Spectrum).reset()
});
native!(spectrumSetParams(_env, id: i64, w: i32, avg: i32) -> () {
    resource!(id, Spectrum).set_params(w, avg)
});
native!(decimatorCreate(_env, ratio: i32, taps: i32) -> i64 {
    Decimator::new(ratio, taps).map_or(0, handle)
});
destroy!(decimatorDestroy, Decimator);
native!(decimatorReset(_env, id: i64) -> () {
    resource!(id, Decimator).reset()
});

macro_rules! audio_methods {
    ($spec:ident,$dec:ident,$array:ty,$read:ident,$zero:expr) => {
        native!($spec(
            env,
            id: i64,
            a: $array,
            n: i32,
            out: JIntArray,
            denoise: jboolean,
        ) -> i32 {
            if n <= 0 || n > env.get_array_length(&a).unwrap_or(0) {
                return 0;
            }
            let mut samples = vec![$zero; n as usize];
            if env.$read(a, 0, &mut samples).is_err() {
                return 0;
            }
            let mut bins = vec![0; samples.len() / 2];
            let written = resource!(id, Spectrum).compute(&samples, &mut bins, denoise != 0);
            env.set_int_array_region(out, 0, &bins[..written])
                .map_or(0, |_| written as i32)
        });
        native!($dec(env, id: i64, a: $array, n: i32, out: JFloatArray) -> i32 {
            if n <= 0 || n > env.get_array_length(&a).unwrap_or(0) {
                return 0;
            }
            let mut samples = vec![$zero; n as usize];
            if env.$read(a, 0, &mut samples).is_err() {
                return 0;
            }
            let mut buf = vec![0.; env.get_array_length(&out).unwrap_or(0) as usize];
            let written = resource!(id, Decimator).process(&samples, &mut buf);
            env.set_float_array_region(out, 0, &buf[..written])
                .map_or(0, |_| written as i32)
        });
    };
}
audio_methods!(
    spectrumComputeFloat,
    decimatorProcessFloat,
    JFloatArray,
    get_float_array_region,
    0f32
);
audio_methods!(
    spectrumComputeInt16,
    decimatorProcessInt16,
    JShortArray,
    get_short_array_region,
    0i16
);

native!(resampleOneshotLen(_env, n: i32, from: i32, to: i32) -> i32 {
    audio::resampled_len(n, from, to)
});
native!(resampleOneshotFloat(
    env,
    a: JFloatArray,
    n: i32,
    from: i32,
    to: i32,
    out: JFloatArray,
) -> i32 {
    if n <= 0 || n > env.get_array_length(&a).unwrap_or(0) {
        return 0;
    }
    let mut samples = vec![0.; n as usize];
    if env.get_float_array_region(a, 0, &mut samples).is_err() {
        return 0;
    }
    let mut buf = vec![0.; env.get_array_length(&out).unwrap_or(0) as usize];
    let written = audio::resample(&samples, from, to, &mut buf);
    env.set_float_array_region(out, 0, &buf[..written])
        .map_or(0, |_| written as i32)
});
