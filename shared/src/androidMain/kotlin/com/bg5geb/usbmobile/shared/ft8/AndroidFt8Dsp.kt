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

package com.bg5geb.usbmobile.shared.ft8

import kotlin.concurrent.Volatile

internal object Ft8Jni {
    @Volatile
    private var loaded = false

    fun ensureLoaded() {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    System.loadLibrary("ft8core")
                    loaded = true
                }
            }
        }
    }

    @JvmStatic external fun hash22(callsign: String): Int
    @JvmStatic external fun hash12(callsign: String): Int
    @JvmStatic external fun hash10(callsign: String): Int
    @JvmStatic external fun looksLikeGrid(text: String): Boolean

    @JvmStatic external fun pack77(message: String, payloadOut: ByteArray): Int
    @JvmStatic external fun packFreeText(text: String, payloadOut: ByteArray): Int
    @JvmStatic external fun addCrc(payload: ByteArray, a91Out: ByteArray)
    @JvmStatic external fun encodeTones(payload: ByteArray, tonesOut: ByteArray)
    @JvmStatic external fun waveformSampleCount(sampleRate: Int): Int
    @JvmStatic external fun synthGfsk(tones: ByteArray, freqHz: Float, sampleRate: Int, signalOut: FloatArray): Int
    @JvmStatic external fun synthGfskPcm16(
        tones: ByteArray,
        freqHz: Float,
        sampleRate: Int,
        amplitude: Float,
        pcmOut: ShortArray,
    ): Int

    @JvmStatic external fun decoderCreate(sampleRate: Int, maxSamples: Int, minFreqHz: Int, maxFreqHz: Int): Long
    @JvmStatic external fun decoderDestroy(handle: Long)
    @JvmStatic external fun decoderSeedCallsign(handle: Long, callsign: String)
    @JvmStatic external fun decoderClearXslot(handle: Long)
    @JvmStatic external fun decoderReset(handle: Long, utcMs: Long)
    @JvmStatic external fun decoderFeedFloat(handle: Long, samples: FloatArray, count: Int): Int
    @JvmStatic external fun decoderFeedInt16(handle: Long, samples: ShortArray, count: Int): Int
    @JvmStatic external fun decoderSetDeep(handle: Long, deep: Boolean)
    @JvmStatic external fun decoderFindSync(handle: Long): Int
    @JvmStatic external fun decoderAnalyze(handle: Long, candidateIdx: Int): Ft8RawDecode?
    @JvmStatic external fun decoderSubtract(handle: Long, a91: ByteArray, freqHz: Float, timeSec: Float): Boolean

    @JvmStatic external fun spectrumCreate(windowType: Int, avgMode: Int): Long
    @JvmStatic external fun spectrumDestroy(handle: Long)
    @JvmStatic external fun spectrumSetParams(handle: Long, windowType: Int, avgMode: Int)
    @JvmStatic external fun spectrumReset(handle: Long)
    @JvmStatic external fun spectrumComputeFloat(
        handle: Long,
        input: FloatArray,
        nSamples: Int,
        outBins: IntArray,
        denoise: Boolean,
    ): Int
    @JvmStatic external fun spectrumComputeInt16(
        handle: Long,
        input: ShortArray,
        nSamples: Int,
        outBins: IntArray,
        denoise: Boolean,
    ): Int

    @JvmStatic external fun decimatorCreate(ratio: Int, tapsPerRatio: Int): Long
    @JvmStatic external fun decimatorDestroy(handle: Long)
    @JvmStatic external fun decimatorReset(handle: Long)
    @JvmStatic external fun decimatorProcessInt16(
        handle: Long,
        input: ShortArray,
        nIn: Int,
        out: FloatArray,
    ): Int
    @JvmStatic external fun decimatorProcessFloat(
        handle: Long,
        input: FloatArray,
        nIn: Int,
        out: FloatArray,
    ): Int

    @JvmStatic external fun resampleOneshotLen(nIn: Int, fromRate: Int, toRate: Int): Int
    @JvmStatic external fun resampleOneshotFloat(
        input: FloatArray,
        nIn: Int,
        fromRate: Int,
        toRate: Int,
        out: FloatArray,
    ): Int
}

object AndroidFt8Dsp : Ft8Dsp {
    private fun jni(): Ft8Jni {
        Ft8Jni.ensureLoaded()
        return Ft8Jni
    }

    override fun hash22(callsign: String): Int = jni().hash22(callsign)
    override fun hash12(callsign: String): Int = jni().hash12(callsign)
    override fun hash10(callsign: String): Int = jni().hash10(callsign)
    override fun looksLikeGrid(text: String): Boolean = jni().looksLikeGrid(text)

    override fun pack77(message: String): ByteArray? {
        val out = ByteArray(Ft8Constants.PAYLOAD_BYTES)
        return if (jni().pack77(message, out) == 0) out else null
    }

    override fun packFreeText(text: String): ByteArray? {
        val out = ByteArray(Ft8Constants.PAYLOAD_BYTES)
        return if (jni().packFreeText(text, out) == 0) out else null
    }

    override fun addCrc(payload: ByteArray): ByteArray {
        val out = ByteArray(Ft8Constants.A91_BYTES)
        jni().addCrc(payload, out)
        return out
    }

    override fun encodeTones(payload: ByteArray): ByteArray {
        val out = ByteArray(Ft8Constants.NUM_TONES)
        jni().encodeTones(payload, out)
        return out
    }

    override fun waveformSampleCount(sampleRate: Int): Int = jni().waveformSampleCount(sampleRate)

    override fun synthGfsk(tones: ByteArray, freqHz: Float, sampleRate: Int): FloatArray {
        val len = waveformSampleCount(sampleRate)
        if (len <= 0) return FloatArray(0)
        val out = FloatArray(len)
        val written = jni().synthGfsk(tones, freqHz, sampleRate, out)
        return if (written == len) out else out.copyOf(written)
    }

    override fun synthGfskPcm16(
        tones: ByteArray,
        freqHz: Float,
        sampleRate: Int,
        amplitude: Float,
    ): ShortArray {
        val len = waveformSampleCount(sampleRate)
        if (len <= 0) return ShortArray(0)
        val out = ShortArray(len)
        val written = jni().synthGfskPcm16(tones, freqHz, sampleRate, amplitude, out)
        return if (written == len) out else out.copyOf(written)
    }

    override fun createDecoder(
        sampleRate: Int,
        maxSamples: Int,
        minFreqHz: Int,
        maxFreqHz: Int,
    ): Ft8NativeDecoder {
        val handle = jni().decoderCreate(sampleRate, maxSamples, minFreqHz, maxFreqHz)
        check(handle != 0L) { "Failed to create native FT8 decoder" }
        return JniDecoder(handle)
    }

    override fun createSpectrum(
        window: Ft8FftWindow,
        averaging: Ft8FftAveraging,
    ): Ft8NativeSpectrum {
        val handle = jni().spectrumCreate(window.nativeCode, averaging.nativeCode)
        check(handle != 0L) { "Failed to create native FT8 spectrum analyzer" }
        return JniSpectrum(handle)
    }

    override fun createDecimator(ratio: Int, tapsPerRatio: Int): Ft8NativeDecimator {
        val safeRatio = ratio.coerceAtLeast(1)
        val handle = jni().decimatorCreate(safeRatio, tapsPerRatio)
        check(handle != 0L) { "Failed to create native FT8 decimator" }
        return JniDecimator(handle, safeRatio)
    }

    override fun resampleOneshotLen(inputLength: Int, fromRate: Int, toRate: Int): Int =
        jni().resampleOneshotLen(inputLength, fromRate, toRate)

    override fun resampleOneshotFloat(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        val outLen = resampleOneshotLen(input.size, fromRate, toRate)
        if (outLen <= 0) return FloatArray(0)
        val out = FloatArray(outLen)
        val written = jni().resampleOneshotFloat(input, input.size, fromRate, toRate, out)
        return if (written == outLen) out else out.copyOf(written)
    }

    private class JniDecoder(private var handle: Long) : Ft8NativeDecoder {
        private fun activeHandle(): Long {
            check(handle != 0L) { "Native FT8 decoder is closed" }
            return handle
        }

        override fun seedCallsign(callsign: String) = Ft8Jni.decoderSeedCallsign(activeHandle(), callsign)
        override fun clearXslot() = Ft8Jni.decoderClearXslot(activeHandle())
        override fun reset(utcMillis: Long) = Ft8Jni.decoderReset(activeHandle(), utcMillis)
        override fun feedFloat(samples: FloatArray, count: Int): Int =
            Ft8Jni.decoderFeedFloat(activeHandle(), samples, count)
        override fun feedInt16(samples: ShortArray, count: Int): Int =
            Ft8Jni.decoderFeedInt16(activeHandle(), samples, count)
        override fun setDeep(deep: Boolean) = Ft8Jni.decoderSetDeep(activeHandle(), deep)
        override fun findSync(): Int = Ft8Jni.decoderFindSync(activeHandle())
        override fun analyze(candidateIndex: Int): Ft8RawDecode? =
            Ft8Jni.decoderAnalyze(activeHandle(), candidateIndex)
        override fun subtract(a91: ByteArray, freqHz: Float, timeSec: Float): Boolean =
            Ft8Jni.decoderSubtract(activeHandle(), a91, freqHz, timeSec)

        override fun close() {
            if (handle != 0L) {
                Ft8Jni.decoderDestroy(handle)
                handle = 0L
            }
        }
    }

    private class JniSpectrum(private var handle: Long) : Ft8NativeSpectrum {
        private fun activeHandle(): Long {
            check(handle != 0L) { "Native FT8 spectrum analyzer is closed" }
            return handle
        }

        override fun setParams(window: Ft8FftWindow, averaging: Ft8FftAveraging) =
            Ft8Jni.spectrumSetParams(activeHandle(), window.nativeCode, averaging.nativeCode)

        override fun reset() = Ft8Jni.spectrumReset(activeHandle())

        override fun computeFloat(samples: FloatArray, count: Int, denoise: Boolean): IntArray {
            val n = minOf(count, samples.size)
            val bins = n / 2
            if (bins <= 0) return IntArray(0)
            val out = IntArray(bins)
            val written = Ft8Jni.spectrumComputeFloat(activeHandle(), samples, n, out, denoise)
            return if (written == bins) out else out.copyOf(written)
        }

        override fun computeInt16(samples: ShortArray, count: Int, denoise: Boolean): IntArray {
            val n = minOf(count, samples.size)
            val bins = n / 2
            if (bins <= 0) return IntArray(0)
            val out = IntArray(bins)
            val written = Ft8Jni.spectrumComputeInt16(activeHandle(), samples, n, out, denoise)
            return if (written == bins) out else out.copyOf(written)
        }

        override fun close() {
            if (handle != 0L) {
                Ft8Jni.spectrumDestroy(handle)
                handle = 0L
            }
        }
    }

    private class JniDecimator(private var handle: Long, private val ratio: Int) : Ft8NativeDecimator {
        private fun activeHandle(): Long {
            check(handle != 0L) { "Native FT8 decimator is closed" }
            return handle
        }

        override fun reset() = Ft8Jni.decimatorReset(activeHandle())

        override fun processInt16(samples: ShortArray, count: Int): FloatArray {
            val n = minOf(count, samples.size)
            if (n <= 0) return FloatArray(0)
            val out = FloatArray(n / ratio + 2)
            val written = Ft8Jni.decimatorProcessInt16(activeHandle(), samples, n, out)
            return out.copyOf(written)
        }

        override fun processFloat(samples: FloatArray, count: Int): FloatArray {
            val n = minOf(count, samples.size)
            if (n <= 0) return FloatArray(0)
            val out = FloatArray(n / ratio + 2)
            val written = Ft8Jni.decimatorProcessFloat(activeHandle(), samples, n, out)
            return out.copyOf(written)
        }

        override fun close() {
            if (handle != 0L) {
                Ft8Jni.decimatorDestroy(handle)
                handle = 0L
            }
        }
    }
}

internal actual fun platformDefaultFt8Dsp(): Ft8Dsp? = AndroidFt8Dsp
