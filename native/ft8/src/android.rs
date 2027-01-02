// SPDX-License-Identifier: AGPL-3.0-or-later

use crate::{
    audio::{self, Decimator},
    codec,
    decoder::{Decoded, Receiver},
    spectrum::Spectrum,
};
use jni::{
    Env, EnvUnowned, JValue,
    errors::{Error, Result, ThrowRuntimeExAndDefault},
    jni_sig, jni_str,
    objects::{JByteArray, JClass, JFloatArray, JIntArray, JShortArray, JString},
    sys::{jboolean, jobject},
};

// NOTE: JNI 导出名与 Ft8Jni 静态方法一一对应。数组按 JVM 实际长度检查，保留待抛出的 JVM 异常。
// NOTE: EnvUnowned 只用于 FFI 边界，在当前 JVM 栈帧借用 Env，并将 Rust panic 转为 Java 异常。
// NOTE: jni 的数组 API 会捕获 JVM 异常，出口须将越界错误还原，避免静默返回默认值。
macro_rules! native {
    ($name:ident ($env:ident $(, $arg:ident : $ty:ty)* $(,)?) -> $ret:ty $body:block) => {
        #[allow(non_snake_case)]
        #[unsafe(export_name=concat!("Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_", stringify!($name)))]
        extern "system" fn $name(mut unowned_env: EnvUnowned, _: JClass, $($arg:$ty),*) -> $ret {
            fn invoke($env: &mut Env, $($arg:$ty),*) -> Result<$ret> $body
            unowned_env.with_env(|env| {
                let result = invoke(env, $($arg),*);
                if matches!(result, Err(Error::IndexOutOfBounds)) {
                    env.throw_new(jni_str!("java/lang/ArrayIndexOutOfBoundsException"), jni_str!(""))?;
                }
                result
            }).resolve::<ThrowRuntimeExAndDefault>()
        }
    };
}

fn string(env: &mut Env, s: &JString) -> Result<String> {
    s.try_to_string(env)
}
fn input<const N: usize>(env: &Env, a: JByteArray) -> Result<[u8; N]> {
    let mut data = [0; N];
    a.get_region(env, 0, &mut data)?;
    Ok(data.map(|x| x as u8))
}
fn put(env: &Env, a: JByteArray, data: &[u8]) -> Result<()> {
    a.set_region(env, 0, &data.iter().map(|&v| v as i8).collect::<Vec<_>>())
}

native!(hash22(env, s: JString) -> i32 {
    Ok(codec::ihashcall(&string(env, &s)?, 22) as i32)
});
native!(looksLikeGrid(env, s: JString) -> jboolean {
    Ok(codec::grid(&string(env, &s)?))
});
native!(pack(env, s: JString, free: jboolean, out: JByteArray) -> jboolean {
    let Some(payload) = codec::pack(&string(env, &s)?, free) else {
        return Ok(false);
    };
    put(env, out, &payload)?;
    Ok(true)
});
native!(addCrc(env, data: JByteArray, out: JByteArray) -> () {
    let p = input(env, data)?;
    put(env, out, &codec::crc(&p))
});
native!(encodeTones(env, data: JByteArray, out: JByteArray) -> () {
    let p = input(env, data)?;
    put(env, out, &codec::tones(&p))
});
native!(waveformSampleCount(_env, rate: i32) -> i32 {
    Ok(codec::sample_count(rate))
});
native!(synthGfsk(env, data: JByteArray, freq: f32, rate: i32, out: JFloatArray) -> i32 {
    let tones = input(env, data)?;
    let mut buf = vec![0.; out.len(env)?];
    let n = codec::synth(&tones, freq, rate, &mut buf);
    out.set_region(env, 0, &buf[..n])?;
    Ok(n as i32)
});
native!(synthGfskPcm16(
    env,
    data: JByteArray,
    freq: f32,
    rate: i32,
    amp: f32,
    out: JShortArray,
) -> i32 {
    let tones = input(env, data)?;
    let mut buf = vec![0; out.len(env)?];
    let n = codec::pcm(&tones, freq, rate, amp, &mut buf);
    out.set_region(env, 0, &buf[..n])?;
    Ok(n as i32)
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
            Ok(())
        });
    }
}

native!(decoderCreate(_env, rate: i32, max: i32, low: i32, high: i32) -> i64 {
    Ok(Receiver::new(rate, max, low, high).map_or(0, handle))
});
destroy!(decoderDestroy, Receiver);
native!(decoderClearXslot(_env, id: i64) -> () {
    resource!(id, Receiver).clear();
    Ok(())
});
native!(decoderSeedCallsign(env, id: i64, s: JString) -> () {
    resource!(id, Receiver).seed(&string(env, &s)?);
    Ok(())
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
    let mut samples = vec![0.; a.len(env)?];
    a.get_region(env, 0, &mut samples)?;
    Ok(resource!(id, Receiver).decode(&samples, utc, depth, budget, commit))
});
native!(decoderResult(env, id: i64, index: i32) -> jobject {
    resource!(id, Receiver)
        .rows
        .get(index as usize)
        .map_or(Ok(std::ptr::null_mut()), |r| raw(env, r))
});

fn raw(env: &mut Env, r: &Decoded) -> Result<jobject> {
    use JValue::{Float, Int, Long, Object};
    let payload = env.byte_array_from_slice(&r.payload)?;
    let a91 = env.byte_array_from_slice(&r.a91)?;
    let from = r.from_hash;
    let to = r.to_hash;
    let text = [
        &r.from[..],
        &r.to,
        &r.extra,
        &r.grid,
        &r.state,
        &r.class,
        &r.section,
        &r.dx2,
    ]
    .into_iter()
    .map(|value| env.new_string(String::from_utf8_lossy(value).trim_end_matches('\0')))
    .collect::<Result<Vec<_>>>()?;
    Ok(env
        .new_object(
            jni_str!("com/bg5geb/usbmobile/shared/ft8/Ft8RawDecode"),
            jni_sig!("(IFZFIIIII[B[BIIIJJJJJJLjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"),
            &[
                Int(r.snr),
                Float(r.dt),
                JValue::Bool(r.soft_combined),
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
                Object(&text[0]),
                Object(&text[1]),
                Object(&text[2]),
                Object(&text[3]),
                Object(&text[4]),
                Object(&text[5]),
                Object(&text[6]),
                Object(&text[7]),
            ],
        )?
        .into_raw())
}

native!(spectrumCreate(_env, w: i32, avg: i32) -> i64 {
    Ok(handle(Spectrum::new(w, avg)))
});
destroy!(spectrumDestroy, Spectrum);
native!(spectrumReset(_env, id: i64) -> () {
    resource!(id, Spectrum).reset();
    Ok(())
});
native!(spectrumSetParams(_env, id: i64, w: i32, avg: i32) -> () {
    resource!(id, Spectrum).set_params(w, avg);
    Ok(())
});
native!(decimatorCreate(_env, ratio: i32, taps: i32) -> i64 {
    Ok(Decimator::new(ratio, taps).map_or(0, handle))
});
destroy!(decimatorDestroy, Decimator);
native!(decimatorReset(_env, id: i64) -> () {
    resource!(id, Decimator).reset();
    Ok(())
});

macro_rules! audio_methods {
    ($spec:ident,$dec:ident,$array:ty,$zero:expr) => {
        native!($spec(
            env,
            id: i64,
            a: $array,
            n: i32,
            out: JIntArray,
            denoise: jboolean,
        ) -> i32 {
            if n <= 0 || n > a.len(env)? as i32 {
                return Ok(0);
            }
            let mut samples = vec![$zero; n as usize];
            a.get_region(env, 0, &mut samples)?;
            let mut bins = vec![0; samples.len() / 2];
            let written = resource!(id, Spectrum).compute(&samples, &mut bins, denoise);
            out.set_region(env, 0, &bins[..written])?;
            Ok(written as i32)
        });
        native!($dec(env, id: i64, a: $array, n: i32, out: JFloatArray) -> i32 {
            if n <= 0 || n > a.len(env)? as i32 {
                return Ok(0);
            }
            let mut samples = vec![$zero; n as usize];
            a.get_region(env, 0, &mut samples)?;
            let mut buf = vec![0.; out.len(env)?];
            let written = resource!(id, Decimator).process(&samples, &mut buf);
            out.set_region(env, 0, &buf[..written])?;
            Ok(written as i32)
        });
    };
}
audio_methods!(
    spectrumComputeFloat,
    decimatorProcessFloat,
    JFloatArray,
    0f32
);
audio_methods!(
    spectrumComputeInt16,
    decimatorProcessInt16,
    JShortArray,
    0i16
);

native!(resampleOneshotLen(_env, n: i32, from: i32, to: i32) -> i32 {
    Ok(audio::resampled_len(n, from, to))
});
native!(resampleOneshotFloat(
    env,
    a: JFloatArray,
    n: i32,
    from: i32,
    to: i32,
    out: JFloatArray,
) -> i32 {
    if n <= 0 || n > a.len(env)? as i32 {
        return Ok(0);
    }
    let mut samples = vec![0.; n as usize];
    a.get_region(env, 0, &mut samples)?;
    let mut buf = vec![0.; out.len(env)?];
    let written = audio::resample(&samples, from, to, &mut buf);
    out.set_region(env, 0, &buf[..written])?;
    Ok(written as i32)
});
