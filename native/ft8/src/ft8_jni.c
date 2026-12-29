// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 BG5GEB <bg5geb@misakanet.team>
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU Affero General Public License as published
// by the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU Affero General Public License for more details.
//
// You should have received a copy of the GNU Affero General Public License
// along with this program.  If not, see <https://www.gnu.org/licenses/>.

// Thin JNI bridge for Android and JVM host tests -> native/ft8/include/ft8_core.h.
// Java/Kotlin class: com.bg5geb.usbmobile.shared.ft8.Ft8Jni

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "ft8_core.h"

static jstring to_jstring(JNIEnv* env, const char* s)
{
    return (*env)->NewStringUTF(env, s ? s : "");
}

// --- Callsign hash & grid validation ---------------------------------------

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_hash22(JNIEnv* env, jclass cls, jstring callsign)
{
    (void)cls;
    if (!callsign)
        return 0;
    const char* c = (*env)->GetStringUTFChars(env, callsign, NULL);
    if (!c)
        return 0;
    uint32_t h = ft8_core_hash22(c);
    (*env)->ReleaseStringUTFChars(env, callsign, c);
    return (jint)h;
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_hash12(JNIEnv* env, jclass cls, jstring callsign)
{
    (void)cls;
    if (!callsign)
        return 0;
    const char* c = (*env)->GetStringUTFChars(env, callsign, NULL);
    if (!c)
        return 0;
    uint32_t h = ft8_core_hash12(c);
    (*env)->ReleaseStringUTFChars(env, callsign, c);
    return (jint)h;
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_hash10(JNIEnv* env, jclass cls, jstring callsign)
{
    (void)cls;
    if (!callsign)
        return 0;
    const char* c = (*env)->GetStringUTFChars(env, callsign, NULL);
    if (!c)
        return 0;
    uint32_t h = ft8_core_hash10(c);
    (*env)->ReleaseStringUTFChars(env, callsign, c);
    return (jint)h;
}

JNIEXPORT jboolean JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_looksLikeGrid(JNIEnv* env, jclass cls, jstring text)
{
    (void)cls;
    if (!text)
        return JNI_FALSE;
    const char* c = (*env)->GetStringUTFChars(env, text, NULL);
    if (!c)
        return JNI_FALSE;
    bool ok = ft8_core_looks_like_grid(c);
    (*env)->ReleaseStringUTFChars(env, text, c);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// --- Packing, encoding & GFSK synthesis ------------------------------------

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_pack77(JNIEnv* env, jclass cls,
                                                   jstring message, jbyteArray payloadOut)
{
    (void)cls;
    if (!message || !payloadOut)
        return -1;
    if ((*env)->GetArrayLength(env, payloadOut) < FT8_CORE_PAYLOAD_BYTES)
        return -1;
    const char* c = (*env)->GetStringUTFChars(env, message, NULL);
    if (!c)
        return -1;
    uint8_t payload[FT8_CORE_PAYLOAD_BYTES];
    int rc = ft8_core_pack77(c, payload);
    (*env)->ReleaseStringUTFChars(env, message, c);
    if (rc == 0)
        (*env)->SetByteArrayRegion(env, payloadOut, 0, FT8_CORE_PAYLOAD_BYTES, (const jbyte*)payload);
    return (jint)rc;
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_packFreeText(JNIEnv* env, jclass cls,
                                                         jstring text, jbyteArray payloadOut)
{
    (void)cls;
    if (!text || !payloadOut || (*env)->GetArrayLength(env, payloadOut) < FT8_CORE_PAYLOAD_BYTES)
        return -1;
    const char* c = (*env)->GetStringUTFChars(env, text, NULL);
    if (!c)
        return -1;
    uint8_t payload[FT8_CORE_PAYLOAD_BYTES];
    int rc = ft8_core_pack_free_text(c, payload);
    (*env)->ReleaseStringUTFChars(env, text, c);
    if (rc == 0)
        (*env)->SetByteArrayRegion(env, payloadOut, 0, FT8_CORE_PAYLOAD_BYTES, (const jbyte*)payload);
    return (jint)rc;
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_addCrc(JNIEnv* env, jclass cls,
                                                   jbyteArray payload, jbyteArray a91Out)
{
    (void)cls;
    if (!payload || !a91Out)
        return;
    if ((*env)->GetArrayLength(env, payload) < FT8_CORE_PAYLOAD_BYTES ||
        (*env)->GetArrayLength(env, a91Out) < FT8_CORE_A91_BYTES)
        return;
    uint8_t p[FT8_CORE_PAYLOAD_BYTES];
    uint8_t a91[FT8_CORE_A91_BYTES];
    (*env)->GetByteArrayRegion(env, payload, 0, FT8_CORE_PAYLOAD_BYTES, (jbyte*)p);
    ft8_core_add_crc(p, a91);
    (*env)->SetByteArrayRegion(env, a91Out, 0, FT8_CORE_A91_BYTES, (const jbyte*)a91);
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_encodeTones(JNIEnv* env, jclass cls,
                                                        jbyteArray payload, jbyteArray tonesOut)
{
    (void)cls;
    if (!payload || !tonesOut)
        return;
    if ((*env)->GetArrayLength(env, payload) < FT8_CORE_PAYLOAD_BYTES ||
        (*env)->GetArrayLength(env, tonesOut) < FT8_CORE_NUM_TONES)
        return;
    uint8_t p[FT8_CORE_PAYLOAD_BYTES];
    uint8_t tones[FT8_CORE_NUM_TONES];
    (*env)->GetByteArrayRegion(env, payload, 0, FT8_CORE_PAYLOAD_BYTES, (jbyte*)p);
    ft8_core_encode_tones(p, tones);
    (*env)->SetByteArrayRegion(env, tonesOut, 0, FT8_CORE_NUM_TONES, (const jbyte*)tones);
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_waveformSampleCount(JNIEnv* env, jclass cls,
                                                                jint sampleRate)
{
    (void)env;
    (void)cls;
    return (jint)ft8_core_waveform_sample_count((int)sampleRate);
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_synthGfsk(JNIEnv* env, jclass cls,
                                                      jbyteArray tones, jfloat freqHz,
                                                      jint sampleRate, jfloatArray signalOut)
{
    (void)cls;
    if (!tones || !signalOut)
        return 0;
    if ((*env)->GetArrayLength(env, tones) < FT8_CORE_NUM_TONES)
        return 0;
    jsize cap = (*env)->GetArrayLength(env, signalOut);
    if (cap <= 0)
        return 0;
    uint8_t t[FT8_CORE_NUM_TONES];
    (*env)->GetByteArrayRegion(env, tones, 0, FT8_CORE_NUM_TONES, (jbyte*)t);
    jfloat* sig = (*env)->GetFloatArrayElements(env, signalOut, NULL);
    if (!sig)
        return 0;
    int written = ft8_core_synth_gfsk(t, (float)freqHz, (int)sampleRate, (float*)sig, (int)cap);
    (*env)->ReleaseFloatArrayElements(env, signalOut, sig, 0);
    return (jint)written;
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_synthGfskPcm16(JNIEnv* env, jclass cls,
                                                           jbyteArray tones, jfloat freqHz,
                                                           jint sampleRate, jfloat amplitude,
                                                           jshortArray pcmOut)
{
    (void)cls;
    if (!tones || !pcmOut)
        return 0;
    if ((*env)->GetArrayLength(env, tones) < FT8_CORE_NUM_TONES)
        return 0;
    jsize cap = (*env)->GetArrayLength(env, pcmOut);
    if (cap <= 0)
        return 0;
    uint8_t t[FT8_CORE_NUM_TONES];
    (*env)->GetByteArrayRegion(env, tones, 0, FT8_CORE_NUM_TONES, (jbyte*)t);
    jshort* pcm = (*env)->GetShortArrayElements(env, pcmOut, NULL);
    if (!pcm)
        return 0;
    int written = ft8_core_synth_gfsk_pcm16(t, (float)freqHz, (int)sampleRate,
                                            (float)amplitude, (int16_t*)pcm, (int)cap);
    (*env)->ReleaseShortArrayElements(env, pcmOut, pcm, 0);
    return (jint)written;
}

// --- Multi-pass FT8 decoder ------------------------------------------------

JNIEXPORT jlong JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderCreate(JNIEnv* env, jclass cls,
                                                          jint sampleRate, jint maxSamples,
                                                          jint minFreqHz, jint maxFreqHz)
{
    (void)env;
    (void)cls;
    ft8_core_decoder_t* d = ft8_core_decoder_create((int)sampleRate, (int)maxSamples,
                                                    (int)minFreqHz, (int)maxFreqHz);
    return (jlong)(intptr_t)d;
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderDestroy(JNIEnv* env, jclass cls, jlong handle)
{
    (void)env;
    (void)cls;
    ft8_core_decoder_destroy((ft8_core_decoder_t*)(intptr_t)handle);
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderSeedCallsign(JNIEnv* env, jclass cls,
                                                                jlong handle, jstring callsign)
{
    (void)cls;
    if (!callsign)
        return;
    const char* c = (*env)->GetStringUTFChars(env, callsign, NULL);
    if (!c)
        return;
    ft8_core_decoder_seed_callsign((ft8_core_decoder_t*)(intptr_t)handle, c);
    (*env)->ReleaseStringUTFChars(env, callsign, c);
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderClearXslot(JNIEnv* env, jclass cls, jlong handle)
{
    (void)env;
    (void)cls;
    ft8_core_decoder_clear_xslot((ft8_core_decoder_t*)(intptr_t)handle);
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderReset(JNIEnv* env, jclass cls,
                                                         jlong handle, jlong utcMs)
{
    (void)env;
    (void)cls;
    ft8_core_decoder_reset((ft8_core_decoder_t*)(intptr_t)handle, (int64_t)utcMs);
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderFeedFloat(JNIEnv* env, jclass cls,
                                                             jlong handle, jfloatArray samples,
                                                             jint count)
{
    (void)cls;
    if (!samples || count <= 0)
        return 0;
    jsize len = (*env)->GetArrayLength(env, samples);
    int n = (count < len) ? (int)count : (int)len;
    jfloat* data = (*env)->GetFloatArrayElements(env, samples, NULL);
    if (!data)
        return 0;
    int fed = ft8_core_decoder_feed_float((ft8_core_decoder_t*)(intptr_t)handle,
                                          (const float*)data, n);
    (*env)->ReleaseFloatArrayElements(env, samples, data, JNI_ABORT);
    return (jint)fed;
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderFeedInt16(JNIEnv* env, jclass cls,
                                                             jlong handle, jshortArray samples,
                                                             jint count)
{
    (void)cls;
    if (!samples || count <= 0)
        return 0;
    jsize len = (*env)->GetArrayLength(env, samples);
    int n = (count < len) ? (int)count : (int)len;
    jshort* data = (*env)->GetShortArrayElements(env, samples, NULL);
    if (!data)
        return 0;
    int fed = ft8_core_decoder_feed_int16((ft8_core_decoder_t*)(intptr_t)handle,
                                          (const int16_t*)data, n);
    (*env)->ReleaseShortArrayElements(env, samples, data, JNI_ABORT);
    return (jint)fed;
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderSetDeep(JNIEnv* env, jclass cls,
                                                           jlong handle, jboolean deep)
{
    (void)env;
    (void)cls;
    ft8_core_decoder_set_deep((ft8_core_decoder_t*)(intptr_t)handle, deep == JNI_TRUE);
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderFindSync(JNIEnv* env, jclass cls, jlong handle)
{
    (void)env;
    (void)cls;
    return (jint)ft8_core_decoder_find_sync((ft8_core_decoder_t*)(intptr_t)handle);
}

JNIEXPORT jobject JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderAnalyze(JNIEnv* env, jclass cls,
                                                           jlong handle, jint candidateIdx)
{
    (void)cls;
    ft8_core_decoded_t out;
    if (!ft8_core_decoder_analyze((ft8_core_decoder_t*)(intptr_t)handle, (int)candidateIdx, &out))
        return NULL;

    jclass resultCls = (*env)->FindClass(env, "com/bg5geb/usbmobile/shared/ft8/Ft8RawDecode");
    if (!resultCls)
        return NULL;
    jmethodID ctor = (*env)->GetMethodID(
        env, resultCls, "<init>",
        "(IFFFIIIII[B[BIIIJJJJJJLjava/lang/String;Ljava/lang/String;Ljava/lang/String;"
        "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    if (!ctor)
        return NULL;

    jbyteArray jPayload = (*env)->NewByteArray(env, FT8_CORE_PAYLOAD_BYTES);
    jbyteArray jA91 = (*env)->NewByteArray(env, FT8_CORE_A91_BYTES);
    if (!jPayload || !jA91)
        return NULL;
    (*env)->SetByteArrayRegion(env, jPayload, 0, FT8_CORE_PAYLOAD_BYTES, (const jbyte*)out.payload);
    (*env)->SetByteArrayRegion(env, jA91, 0, FT8_CORE_A91_BYTES, (const jbyte*)out.a91);

    jstring jFrom = to_jstring(env, out.callsign_from);
    jstring jTo = to_jstring(env, out.callsign_to);
    jstring jExtra = to_jstring(env, out.extra_info);
    jstring jGrid = to_jstring(env, out.maiden_grid);
    jstring jRttyState = to_jstring(env, out.rtty_state);
    jstring jArrlClass = to_jstring(env, out.arrl_class);
    jstring jArrlRac = to_jstring(env, out.arrl_rac);
    jstring jDxTo2 = to_jstring(env, out.dx_call_to2);

    return (*env)->NewObject(
        env, resultCls, ctor,
        (jint)out.snr, (jfloat)out.time_sec, (jfloat)out.time_offset_sec, (jfloat)out.freq_hz,
        (jint)out.score, (jint)out.message_hash, (jint)out.i3, (jint)out.n3,
        (jint)out.report, jPayload, jA91,
        (jint)out.rtty_tu, (jint)out.r_flag, (jint)out.eu_serial,
        (jlong)out.call_from_hash10, (jlong)out.call_from_hash12, (jlong)out.call_from_hash22,
        (jlong)out.call_to_hash10, (jlong)out.call_to_hash12, (jlong)out.call_to_hash22,
        jFrom, jTo, jExtra, jGrid, jRttyState, jArrlClass, jArrlRac, jDxTo2);
}

JNIEXPORT jboolean JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decoderSubtract(JNIEnv* env, jclass cls,
                                                            jlong handle, jbyteArray a91,
                                                            jfloat freqHz, jfloat timeSec)
{
    (void)cls;
    if (!a91 || (*env)->GetArrayLength(env, a91) < FT8_CORE_PAYLOAD_BYTES)
        return JNI_FALSE;
    uint8_t buf[FT8_CORE_A91_BYTES];
    memset(buf, 0, sizeof(buf));
    jsize len = (*env)->GetArrayLength(env, a91);
    if (len > FT8_CORE_A91_BYTES)
        len = FT8_CORE_A91_BYTES;
    (*env)->GetByteArrayRegion(env, a91, 0, len, (jbyte*)buf);
    bool ok = ft8_core_decoder_subtract((ft8_core_decoder_t*)(intptr_t)handle,
                                        buf, (float)freqHz, (float)timeSec);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// --- Spectrum / waterfall FFT ----------------------------------------------

JNIEXPORT jlong JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_spectrumCreate(JNIEnv* env, jclass cls,
                                                           jint windowType, jint avgMode)
{
    (void)env;
    (void)cls;
    return (jlong)(intptr_t)ft8_core_spectrum_create((int)windowType, (int)avgMode);
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_spectrumDestroy(JNIEnv* env, jclass cls, jlong handle)
{
    (void)env;
    (void)cls;
    ft8_core_spectrum_destroy((ft8_core_spectrum_t*)(intptr_t)handle);
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_spectrumSetParams(JNIEnv* env, jclass cls,
                                                              jlong handle, jint windowType,
                                                              jint avgMode)
{
    (void)env;
    (void)cls;
    ft8_core_spectrum_set_params((ft8_core_spectrum_t*)(intptr_t)handle,
                                 (int)windowType, (int)avgMode);
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_spectrumReset(JNIEnv* env, jclass cls, jlong handle)
{
    (void)env;
    (void)cls;
    ft8_core_spectrum_reset((ft8_core_spectrum_t*)(intptr_t)handle);
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_spectrumComputeFloat(JNIEnv* env, jclass cls,
                                                                 jlong handle, jfloatArray input,
                                                                 jint nSamples, jintArray outBins,
                                                                 jboolean denoise)
{
    (void)cls;
    if (!input || !outBins || nSamples <= 1)
        return 0;
    jsize inLen = (*env)->GetArrayLength(env, input);
    int n = (nSamples < inLen) ? (int)nSamples : (int)inLen;
    jsize outCap = (*env)->GetArrayLength(env, outBins);
    jfloat* inData = (*env)->GetFloatArrayElements(env, input, NULL);
    if (!inData)
        return 0;
    jint* outData = (*env)->GetIntArrayElements(env, outBins, NULL);
    if (!outData)
    {
        (*env)->ReleaseFloatArrayElements(env, input, inData, JNI_ABORT);
        return 0;
    }
    int written = ft8_core_spectrum_compute_float((ft8_core_spectrum_t*)(intptr_t)handle,
                                                  (const float*)inData, n,
                                                  (int32_t*)outData, (int)outCap,
                                                  denoise == JNI_TRUE);
    (*env)->ReleaseIntArrayElements(env, outBins, outData, 0);
    (*env)->ReleaseFloatArrayElements(env, input, inData, JNI_ABORT);
    return (jint)written;
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_spectrumComputeInt16(JNIEnv* env, jclass cls,
                                                                 jlong handle, jshortArray input,
                                                                 jint nSamples, jintArray outBins,
                                                                 jboolean denoise)
{
    (void)cls;
    if (!input || !outBins || nSamples <= 1)
        return 0;
    jsize inLen = (*env)->GetArrayLength(env, input);
    int n = (nSamples < inLen) ? (int)nSamples : (int)inLen;
    jsize outCap = (*env)->GetArrayLength(env, outBins);
    jshort* inData = (*env)->GetShortArrayElements(env, input, NULL);
    if (!inData)
        return 0;
    jint* outData = (*env)->GetIntArrayElements(env, outBins, NULL);
    if (!outData)
    {
        (*env)->ReleaseShortArrayElements(env, input, inData, JNI_ABORT);
        return 0;
    }
    int written = ft8_core_spectrum_compute_int16((ft8_core_spectrum_t*)(intptr_t)handle,
                                                  (const int16_t*)inData, n,
                                                  (int32_t*)outData, (int)outCap,
                                                  denoise == JNI_TRUE);
    (*env)->ReleaseIntArrayElements(env, outBins, outData, 0);
    (*env)->ReleaseShortArrayElements(env, input, inData, JNI_ABORT);
    return (jint)written;
}

// --- Resampling / FIR decimation -------------------------------------------

JNIEXPORT jlong JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decimatorCreate(JNIEnv* env, jclass cls,
                                                            jint ratio, jint tapsPerRatio)
{
    (void)env;
    (void)cls;
    return (jlong)(intptr_t)ft8_core_decimator_create((int)ratio, (int)tapsPerRatio);
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decimatorDestroy(JNIEnv* env, jclass cls, jlong handle)
{
    (void)env;
    (void)cls;
    ft8_core_decimator_destroy((ft8_core_decimator_t*)(intptr_t)handle);
}

JNIEXPORT void JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decimatorReset(JNIEnv* env, jclass cls, jlong handle)
{
    (void)env;
    (void)cls;
    ft8_core_decimator_reset((ft8_core_decimator_t*)(intptr_t)handle);
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decimatorProcessInt16(JNIEnv* env, jclass cls,
                                                                  jlong handle, jshortArray inArr,
                                                                  jint nIn, jfloatArray outArr)
{
    (void)cls;
    if (!inArr || !outArr || nIn <= 0)
        return 0;
    jsize inLen = (*env)->GetArrayLength(env, inArr);
    int n = (nIn < inLen) ? (int)nIn : (int)inLen;
    jsize outCap = (*env)->GetArrayLength(env, outArr);
    jshort* inData = (*env)->GetShortArrayElements(env, inArr, NULL);
    if (!inData)
        return 0;
    jfloat* outData = (*env)->GetFloatArrayElements(env, outArr, NULL);
    if (!outData)
    {
        (*env)->ReleaseShortArrayElements(env, inArr, inData, JNI_ABORT);
        return 0;
    }
    int written = ft8_core_decimator_process_int16((ft8_core_decimator_t*)(intptr_t)handle,
                                                   (const int16_t*)inData, n,
                                                   (float*)outData, (int)outCap);
    (*env)->ReleaseFloatArrayElements(env, outArr, outData, 0);
    (*env)->ReleaseShortArrayElements(env, inArr, inData, JNI_ABORT);
    return (jint)written;
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_decimatorProcessFloat(JNIEnv* env, jclass cls,
                                                                  jlong handle, jfloatArray inArr,
                                                                  jint nIn, jfloatArray outArr)
{
    (void)cls;
    if (!inArr || !outArr || nIn <= 0)
        return 0;
    jsize inLen = (*env)->GetArrayLength(env, inArr);
    int n = (nIn < inLen) ? (int)nIn : (int)inLen;
    jsize outCap = (*env)->GetArrayLength(env, outArr);
    jfloat* inData = (*env)->GetFloatArrayElements(env, inArr, NULL);
    if (!inData)
        return 0;
    jfloat* outData = (*env)->GetFloatArrayElements(env, outArr, NULL);
    if (!outData)
    {
        (*env)->ReleaseFloatArrayElements(env, inArr, inData, JNI_ABORT);
        return 0;
    }
    int written = ft8_core_decimator_process_float((ft8_core_decimator_t*)(intptr_t)handle,
                                                   (const float*)inData, n,
                                                   (float*)outData, (int)outCap);
    (*env)->ReleaseFloatArrayElements(env, outArr, outData, 0);
    (*env)->ReleaseFloatArrayElements(env, inArr, inData, JNI_ABORT);
    return (jint)written;
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_resampleOneshotLen(JNIEnv* env, jclass cls,
                                                               jint nIn, jint fromRate, jint toRate)
{
    (void)env;
    (void)cls;
    return (jint)ft8_core_resample_oneshot_len((int)nIn, (int)fromRate, (int)toRate);
}

JNIEXPORT jint JNICALL
Java_com_bg5geb_usbmobile_shared_ft8_Ft8Jni_resampleOneshotFloat(JNIEnv* env, jclass cls,
                                                                 jfloatArray inArr, jint nIn,
                                                                 jint fromRate, jint toRate,
                                                                 jfloatArray outArr)
{
    (void)cls;
    if (!inArr || !outArr || nIn <= 0)
        return 0;
    jsize inLen = (*env)->GetArrayLength(env, inArr);
    int n = (nIn < inLen) ? (int)nIn : (int)inLen;
    jsize outCap = (*env)->GetArrayLength(env, outArr);
    jfloat* inData = (*env)->GetFloatArrayElements(env, inArr, NULL);
    if (!inData)
        return 0;
    jfloat* outData = (*env)->GetFloatArrayElements(env, outArr, NULL);
    if (!outData)
    {
        (*env)->ReleaseFloatArrayElements(env, inArr, inData, JNI_ABORT);
        return 0;
    }
    int written = ft8_core_resample_oneshot_float((const float*)inData, n,
                                                  (int)fromRate, (int)toRate,
                                                  (float*)outData, (int)outCap);
    (*env)->ReleaseFloatArrayElements(env, outArr, outData, 0);
    (*env)->ReleaseFloatArrayElements(env, inArr, inData, JNI_ABORT);
    return (jint)written;
}
