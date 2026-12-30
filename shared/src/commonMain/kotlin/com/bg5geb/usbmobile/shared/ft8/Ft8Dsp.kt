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

/**
 * 跨平台 FT8 原生信号处理后端接口。
 * Android 由 JNI (`libft8core.so`) 实现，iOS 由 Swift 调用同一份 C 库 (`CFt8Core`) 实现。
 */
interface Ft8Dsp {
    fun hash22(callsign: String): Int
    fun hash12(callsign: String): Int
    fun hash10(callsign: String): Int
    fun looksLikeGrid(text: String): Boolean

    /** 使用 ft8_lib 打包 77-bit 负载；成功返回 10 字节，无法解析返回 null。 */
    fun pack77(message: String): ByteArray?

    /** 强制使用自由文本格式。有效长度为 1 至 13 个字符，无法编码时返回 null。 */
    fun packFreeText(text: String): ByteArray?

    /** 为 10 字节 77-bit 负载附加 14-bit CRC，返回 12 字节 a91。 */
    fun addCrc(payload: ByteArray): ByteArray

    /** 将 10 字节负载（或 12 字节 a91）编码为 79 个 8-GFSK 音调（0..7）。 */
    fun encodeTones(payload: ByteArray): ByteArray

    /** 指定采样率下完整 FT8 GFSK 波形样本数（79 * round(0.160 * sampleRate)）。 */
    fun waveformSampleCount(sampleRate: Int): Int

    /** 从 79 个音调合成浮点 GFSK 波形（-1.0..1.0）。 */
    fun synthGfsk(tones: ByteArray, freqHz: Float, sampleRate: Int): FloatArray

    /** 从 79 个音调直接合成 PCM16 单声道波形（可直接送往 48 kHz USB音频流）。 */
    fun synthGfskPcm16(tones: ByteArray, freqHz: Float, sampleRate: Int, amplitude: Float = 0.8f): ShortArray

    /** 创建解码器，原生资源不足时返回 null。 */
    fun createDecoder(
        sampleRate: Int = Ft8Constants.SAMPLE_RATE,
        maxSamples: Int = Ft8Constants.SLOT_SECONDS * Ft8Constants.SAMPLE_RATE,
        minFreqHz: Int = Ft8Constants.MIN_FREQ_HZ,
        maxFreqHz: Int = Ft8Constants.MAX_FREQ_HZ,
    ): Ft8NativeDecoder?

    /** 创建频谱分析器，原生资源不足时返回 null。 */
    fun createSpectrum(
        window: Ft8FftWindow = Ft8FftWindow.HANN,
        averaging: Ft8FftAveraging = Ft8FftAveraging.OFF,
    ): Ft8NativeSpectrum?

    /** 创建抽取器，原生资源不足时返回 null。 */
    fun createDecimator(
        ratio: Int = Ft8Constants.DECIMATION_RATIO,
        tapsPerRatio: Int = 8,
    ): Ft8NativeDecimator?

    fun resampleOneshotLen(inputLength: Int, fromRate: Int, toRate: Int): Int
    fun resampleOneshotFloat(input: FloatArray, fromRate: Int, toRate: Int): FloatArray
}

interface Ft8NativeDecoder : AutoCloseable {
    fun seedCallsign(callsign: String)
    fun clearXslot()
    fun reset(utcMillis: Long)
    fun feedFloat(samples: FloatArray, count: Int = samples.size): Int
    fun feedInt16(samples: ShortArray, count: Int = samples.size): Int
    fun setDeep(deep: Boolean)
    fun findSync(): Int
    fun analyze(candidateIndex: Int): Ft8RawDecode?
    fun subtract(a91: ByteArray, freqHz: Float, timeSec: Float): Boolean
}

interface Ft8NativeSpectrum : AutoCloseable {
    fun setParams(window: Ft8FftWindow, averaging: Ft8FftAveraging)
    fun reset()
    fun computeFloat(samples: FloatArray, count: Int = samples.size, denoise: Boolean = false): IntArray
    fun computeInt16(samples: ShortArray, count: Int = samples.size, denoise: Boolean = false): IntArray
}

interface Ft8NativeDecimator : AutoCloseable {
    fun reset()
    fun processInt16(samples: ShortArray, count: Int = samples.size): FloatArray
    fun processFloat(samples: FloatArray, count: Int = samples.size): FloatArray
}

internal class Ft8DspUnavailable : IllegalStateException()

internal expect fun platformDefaultFt8Dsp(): Ft8Dsp?

/** 平台默认 DSP 实例入口。Android 直接提供 JNI 实现，iOS 启动时注册 `CFt8Core` 桥接。 */
object PlatformFt8Dsp {
    @kotlin.concurrent.Volatile
    private var registered: Ft8Dsp? = null

    fun current(): Ft8Dsp? = registered ?: platformDefaultFt8Dsp()

    fun register(dsp: Ft8Dsp) {
        registered = dsp
    }
}
