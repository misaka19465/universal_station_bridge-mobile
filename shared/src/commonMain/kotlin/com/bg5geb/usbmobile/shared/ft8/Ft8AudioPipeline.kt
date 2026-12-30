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

import com.bg5geb.usbmobile.shared.bridge.AudioBlock
import kotlin.math.abs
import kotlin.math.log10

/**
 * 接收音频流前端：将 USB 48 kHz 单声道 PCM 块经 Blackman-sinc FIR 抽取为 12 kHz，
 * 同步输出实时频谱帧（每 1920 样本 = 160 ms，6.25 Hz/bin）和 UTC 对齐的 15 秒 FT8 接收缓冲。
 *
 * 当发生音频断流、丢包或短暂重连时，在缺失区间补零并继续按 UTC 位置拼接后续样本，
 * 仍尝试解码当前周期；仅在主动重置（如时钟跳变、切换机型、发射）时清空缓冲。
 */
class Ft8AudioPipeline(
    dsp: Ft8Dsp,
    window: Ft8FftWindow = Ft8FftWindow.HANN,
    averaging: Ft8FftAveraging = Ft8FftAveraging.OFF,
    private val denoiseSpectrum: Boolean = false,
    private val emitEarlyWindow: Boolean = true,
) : AutoCloseable {
    private var denoise = denoiseSpectrum
    private var closed = false

    private var lastStream: Long = -1L
    private var expectedIndex: Long = -1L
    private var expectedUtcMillis: Long = -1L

    private val fftBuf = FloatArray(Ft8Constants.SPECTRUM_FFT_SAMPLES)
    private var fftFill = 0

    private val fullSlotSamples = Ft8Constants.SLOT_SECONDS * Ft8Constants.SAMPLE_RATE
    private val earlySlotSamples = (Ft8Constants.EARLY_DECODE_MILLIS * Ft8Constants.SAMPLE_RATE) / 1000
    private val minDecodeSamples = MIN_DECODE_SECONDS * Ft8Constants.SAMPLE_RATE
    private val slotBuf = FloatArray(fullSlotSamples)
    private var slotStartUtc: Long = -1L
    private var slotFill = 0
    private var capturedSamples = 0
    private var earlyEmitted = false

    /** 关闭时隙采集时只丢弃未完成的时隙，保留抽取器和频谱窗口的连续性。 */
    internal var slotCaptureEnabled = true
        set(value) {
            field = value
            if (!value) abandonSlot()
        }

    // NOTE: Kotlin 缓冲区先于原生资源分配，构造未完成时由已取得句柄的一方负责回滚。
    private val decimator = dsp.createDecimator(Ft8Constants.DECIMATION_RATIO, tapsPerRatio = 8)
        ?: throw Ft8DspUnavailable()
    private val spectrum = try {
        dsp.createSpectrum(window, averaging) ?: throw Ft8DspUnavailable()
    } catch (error: Throwable) {
        decimator.close()
        throw error
    }

    /** 当前正在采集的 UTC 周期起点（毫秒）；未启动或尚无样本时为 null。 */
    val activeSlotUtcMillis: Long?
        get() = if (slotStartUtc >= 0L && capturedSamples > 0) slotStartUtc else null

    data class StepOutput(
        val spectrumFrames: List<Ft8SpectrumFrame>,
        val capturedSlots: List<Ft8CapturedSlot>,
        val interrupted: Boolean,
        val slotStartUtcMillis: Long = -1L,
        val waitingForBoundary: Boolean = false,
        val slotElapsedMillis: Long = 0L,
        val waitingRemainingMillis: Long = 0L,
        val peakDbfs: Float = -120f,
        val abandonedSlotUtcMillis: Long? = null,
    )

    fun setSpectrumOptions(
        window: Ft8FftWindow,
        averaging: Ft8FftAveraging,
        denoise: Boolean,
    ) {
        if (closed) return
        spectrum.setParams(window, averaging)
        this.denoise = denoise
    }

    fun reset() {
        if (closed) return
        decimator.reset()
        spectrum.reset()
        lastStream = -1L
        expectedIndex = -1L
        expectedUtcMillis = -1L
        fftFill = 0
        abandonSlot()
    }

    /** 消费一块 48 kHz [AudioBlock]（通常为 10 ms / 480 样本）。 */
    fun push(block: AudioBlock): StepOutput = pushPcm48k(
        stream = block.stream,
        index = block.index,
        receivedAtMillis = block.receivedAtMillis,
        samples48k = block.samples,
    )

    /** 若断流期间当前 15 秒周期已经结束且已有足够音频，补零后吐出以便仍尝试解码。 */
    fun flushExpired(nowUtcMillis: Long): Ft8CapturedSlot? {
        if (closed || slotStartUtc < 0L) return null
        if (nowUtcMillis < slotStartUtc + Ft8Constants.SLOT_MILLIS) return null
        val emitted = if (capturedSamples >= minDecodeSamples && slotFill > 0) {
            if (slotFill < fullSlotSamples) {
                slotBuf.fill(0f, slotFill, fullSlotSamples)
            }
            Ft8CapturedSlot(slotStartUtc, slotBuf.copyOf(), isFullSlot = true)
        } else {
            null
        }
        reset()
        return emitted
    }

    /** 消费一块 48 kHz PCM16 数据，便于跨端原生调用和测试。 */
    fun pushPcm48k(
        stream: Long,
        index: Long,
        receivedAtMillis: Long,
        samples48k: ShortArray,
    ): StepOutput {
        check(!closed) { "Ft8AudioPipeline is closed" }
        val blockDurationMs = (samples48k.size * 1000L) / Ft8Constants.USB_SAMPLE_RATE
        val sampleUtc = slotStartUtc + slotFill * 1000L / Ft8Constants.SAMPLE_RATE
        val discontinuity = lastStream != -1L && (
            stream != lastStream ||
                index != expectedIndex ||
                abs(receivedAtMillis - expectedUtcMillis) > 250L ||
                (slotStartUtc >= 0 && abs(receivedAtMillis - sampleUtc) > 250L)
            )

        val slots = if (slotCaptureEnabled) ArrayList<Ft8CapturedSlot>(2) else null
        if (discontinuity) {
            decimator.reset()
            spectrum.reset()
            fftFill = 0
            if (slots != null) repositionAfterGap(receivedAtMillis, slots)
        }

        lastStream = stream
        expectedIndex = index + 1
        expectedUtcMillis = receivedAtMillis + blockDurationMs

        val peakDbfs = computePeakDbfs(samples48k)
        val samples12k = decimator.processInt16(samples48k)
        val frames = ArrayList<Ft8SpectrumFrame>(1)

        // NOTE: 频谱连续更新，无需等待周期边界。
        var offset = 0
        while (offset < samples12k.size) {
            val need = fftBuf.size - fftFill
            val take = minOf(need, samples12k.size - offset)
            samples12k.copyInto(fftBuf, fftFill, offset, offset + take)
            fftFill += take
            offset += take
            if (fftFill == fftBuf.size) {
                val bins = if (isDigitalSilence(fftBuf)) {
                    // NOTE: 全零静音直接输出全 0，忠实显示纯黑频谱与瀑布图，避免无噪降噪底抬升为蓝色。
                    spectrum.reset()
                    IntArray(fftBuf.size / 2)
                } else {
                    spectrum.computeFloat(fftBuf, fftBuf.size, denoise)
                }
                frames += Ft8SpectrumFrame(
                    timestampMillis = receivedAtMillis,
                    sampleRateHz = Ft8Constants.SAMPLE_RATE,
                    fftSize = fftBuf.size,
                    bins = bins,
                )
                fftFill = 0
            }
        }

        if (slots != null) captureSlots(receivedAtMillis, samples12k, slots)
        return StepOutput(
            spectrumFrames = frames,
            capturedSlots = slots.orEmpty(),
            interrupted = discontinuity,
            slotStartUtcMillis = slotStartUtc,
            waitingForBoundary = false,
            slotElapsedMillis = slotFill * 1000L / Ft8Constants.SAMPLE_RATE,
            waitingRemainingMillis = 0L,
            peakDbfs = peakDbfs,
            abandonedSlotUtcMillis = null,
        )
    }

    private fun isDigitalSilence(samples: FloatArray): Boolean {
        for (s in samples) {
            if (abs(s) >= SILENCE_SAMPLE_THRESHOLD) return false
        }
        return true
    }

    private fun computePeakDbfs(samples: ShortArray): Float {
        var peak = 0
        for (s in samples) {
            val v = if (s == Short.MIN_VALUE) 32768 else abs(s.toInt())
            if (v > peak) peak = v
        }
        if (peak == 0) return -120f
        return (20.0 * log10(peak / 32768.0)).toFloat().coerceIn(-120f, 0f)
    }

    companion object {
        private const val SILENCE_SAMPLE_THRESHOLD = 1e-6f
        private const val MIN_DECODE_SECONDS = 3
    }

    private fun startCycleAt(utcMillis: Long) {
        val cycleStart = utcMillis - utcMillis.mod(Ft8Constants.SLOT_MILLIS)
        val offsetSamples = ((utcMillis - cycleStart) * Ft8Constants.SAMPLE_RATE / 1000L)
            .toInt()
            .coerceIn(0, fullSlotSamples)
        if (offsetSamples > 0) {
            slotBuf.fill(0f, 0, offsetSamples)
        }
        slotStartUtc = cycleStart
        slotFill = offsetSamples
        capturedSamples = 0
        earlyEmitted = offsetSamples >= earlySlotSamples
    }

    private fun repositionAfterGap(utcMillis: Long, slots: MutableList<Ft8CapturedSlot>) {
        val blockSlotStart = utcMillis - utcMillis.mod(Ft8Constants.SLOT_MILLIS)
        val blockOffsetSamples = ((utcMillis - blockSlotStart) * Ft8Constants.SAMPLE_RATE / 1000L)
            .toInt()
            .coerceIn(0, fullSlotSamples)

        when {
            slotStartUtc == blockSlotStart && blockOffsetSamples >= slotFill -> {
                if (blockOffsetSamples > slotFill) {
                    slotBuf.fill(0f, slotFill, blockOffsetSamples)
                }
                if (emitEarlyWindow && !earlyEmitted && blockOffsetSamples >= earlySlotSamples) {
                    earlyEmitted = true
                    if (capturedSamples >= minDecodeSamples) {
                        slots += Ft8CapturedSlot(slotStartUtc, slotBuf.copyOf(earlySlotSamples), isFullSlot = false)
                    }
                }
                slotFill = blockOffsetSamples
            }
            slotStartUtc >= 0L && blockSlotStart > slotStartUtc -> {
                if (capturedSamples >= minDecodeSamples && slotFill > 0) {
                    if (slotFill < fullSlotSamples) {
                        slotBuf.fill(0f, slotFill, fullSlotSamples)
                    }
                    slots += Ft8CapturedSlot(slotStartUtc, slotBuf.copyOf(), isFullSlot = true)
                }
                startCycleAt(utcMillis)
            }
            else -> {
                startCycleAt(utcMillis)
            }
        }
    }

    private fun captureSlots(utcMillis: Long, samples: FloatArray, slots: MutableList<Ft8CapturedSlot>) {
        if (slotStartUtc < 0L) {
            startCycleAt(utcMillis)
        }

        // NOTE: 对齐后按样本数切分，避免网络到包抖动导致提前结束或丢弃跨界样本。
        var offset = 0
        while (offset < samples.size) {
            val take = minOf(fullSlotSamples - slotFill, samples.size - offset)
            samples.copyInto(slotBuf, slotFill, offset, offset + take)
            offset += take
            slotFill += take
            capturedSamples += take
            if (emitEarlyWindow && !earlyEmitted && slotFill >= earlySlotSamples) {
                earlyEmitted = true
                if (capturedSamples >= minDecodeSamples) {
                    slots += Ft8CapturedSlot(slotStartUtc, slotBuf.copyOf(earlySlotSamples), isFullSlot = false)
                }
            }
            if (slotFill == fullSlotSamples) {
                if (capturedSamples >= minDecodeSamples) {
                    slots += Ft8CapturedSlot(slotStartUtc, slotBuf.copyOf(), isFullSlot = true)
                }
                slotStartUtc += Ft8Constants.SLOT_MILLIS
                slotFill = 0
                capturedSamples = 0
                earlyEmitted = false
            }
        }
    }

    private fun abandonSlot() {
        slotStartUtc = -1L
        slotFill = 0
        capturedSamples = 0
        earlyEmitted = false
    }

    override fun close() {
        if (!closed) {
            closed = true
            try {
                spectrum.close()
            } finally {
                decimator.close()
            }
        }
    }
}
