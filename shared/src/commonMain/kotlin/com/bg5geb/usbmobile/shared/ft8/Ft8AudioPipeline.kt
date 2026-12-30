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
    private var expectedSample: Long = -1L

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
    private var alignNextBlock = false

    /** 关闭时隙采集时只丢弃未完成的时隙，保留抽取器和频谱窗口的连续性。 */
    internal var slotCaptureEnabled = true
        set(value) {
            field = value
            if (!value) abandonSlot()
        }

    // NOTE: Kotlin 缓冲区先于原生资源分配，构造未完成时由已取得句柄的一方负责回滚。
    private val decimator = dsp.createDecimator(Ft8Constants.DECIMATION_RATIO, tapsPerRatio = TAPS_PER_RATIO)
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
        expectedSample = -1L
        fftFill = 0
        abandonSlot()
    }

    /** 消费一块 48 kHz [AudioBlock]（通常为 10 ms / 480 样本）。 */
    fun push(block: AudioBlock): StepOutput = pushSamples(
        stream = block.stream,
        index = block.index,
        firstSample = decimatedStart(block.firstSampleUtcNanos),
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

    /** 注入独立 PCM16 数据，时间参数直接指定抽取后首样点的位置。USB 实时接收使用 [push]。 */
    fun pushPcm48k(
        stream: Long,
        index: Long,
        receivedAtMillis: Long,
        samples48k: ShortArray,
    ): StepOutput = pushSamples(stream, index, receivedAtMillis * SAMPLES_PER_MS, samples48k)

    private fun pushSamples(stream: Long, index: Long, firstSample: Long, samples48k: ShortArray): StepOutput {
        check(!closed) { "Ft8AudioPipeline is closed" }
        val cursor = slotStartUtc * SAMPLES_PER_MS + slotFill
        val discontinuity = lastStream != -1L && (
            stream != lastStream ||
                index != expectedIndex ||
                abs(firstSample - expectedSample) > 250 * SAMPLES_PER_MS ||
                (slotStartUtc >= 0 && abs(firstSample - cursor) > 250 * SAMPLES_PER_MS)
            )

        val slots = if (slotCaptureEnabled) ArrayList<Ft8CapturedSlot>(2) else null
        if (discontinuity) {
            decimator.reset()
            spectrum.reset()
            fftFill = 0
            alignNextBlock = true
        }

        lastStream = stream
        expectedIndex = index + 1

        val peakDbfs = computePeakDbfs(samples48k)
        val samples12k = decimator.processInt16(samples48k)
        expectedSample = firstSample + samples12k.size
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
                    timestampMillis = firstSample.floorDiv(SAMPLES_PER_MS),
                    sampleRateHz = Ft8Constants.SAMPLE_RATE,
                    fftSize = fftBuf.size,
                    bins = bins,
                )
                fftFill = 0
            }
        }

        if (slots != null) captureSlots(firstSample, samples12k, slots)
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
        private const val SAMPLES_PER_MS = Ft8Constants.SAMPLE_RATE / 1000L
        private const val TAPS_PER_RATIO = 8
        private const val SILENCE_SAMPLE_THRESHOLD = 1e-6f
        private const val MIN_DECODE_SECONDS = 3

        // NOTE: 65 抽头 FIR 的群延迟是 32 帧，首输出在输入下标 3，净回退 29 帧。
        //       拆分整秒防止 UTC 纳秒乘采样率溢出，直到落在 12 kHz 样点上才取整。
        internal fun decimatedStart(ns: Long): Long {
            val ratio = Ft8Constants.DECIMATION_RATIO
            val delay = TAPS_PER_RATIO * ratio - (ratio - 1)
            val second = 1_000_000_000L
            val fraction = ns.mod(second) * Ft8Constants.USB_SAMPLE_RATE - delay * second
            return ns.floorDiv(second) * Ft8Constants.SAMPLE_RATE +
                (fraction + ratio * second / 2).floorDiv(ratio * second)
        }
    }

    private fun startCycleAt(sample: Long) {
        val cycleStart = sample.floorDiv(fullSlotSamples) * Ft8Constants.SLOT_MILLIS
        val offsetSamples = sample.mod(fullSlotSamples)
        if (offsetSamples > 0) {
            slotBuf.fill(0f, 0, offsetSamples)
        }
        slotStartUtc = cycleStart
        slotFill = offsetSamples
        capturedSamples = 0
        earlyEmitted = offsetSamples >= earlySlotSamples
        alignNextBlock = false
    }

    private fun alignBlock(sample: Long, size: Int, slots: MutableList<Ft8CapturedSlot>): Int {
        val position = sample - slotStartUtc * SAMPLES_PER_MS
        if (position >= fullSlotSamples) {
            if (capturedSamples >= minDecodeSamples) {
                slotBuf.fill(0f, slotFill, fullSlotSamples)
                slots += Ft8CapturedSlot(slotStartUtc, slotBuf.copyOf(), isFullSlot = true)
            }
            startCycleAt(sample)
            return 0
        }
        // NOTE: 校时后新包可能与已有样点重叠，甚至落在刚结束的时隙。只跳过重叠前缀，
        //       整包重叠则下一包继续定位。真正的 UTC 回拨由接收会话显式 reset。
        val overlap = (slotFill - position).coerceIn(0L, size.toLong()).toInt()
        alignNextBlock = overlap == size
        if (position > slotFill) {
            slotBuf.fill(0f, slotFill, position.toInt())
            slotFill = position.toInt()
            emitEarlyIfReady(slots)
        }
        return overlap
    }

    private fun emitEarlyIfReady(slots: MutableList<Ft8CapturedSlot>) {
        if (!emitEarlyWindow || earlyEmitted || slotFill < earlySlotSamples) return
        earlyEmitted = true
        if (capturedSamples >= minDecodeSamples) {
            slots += Ft8CapturedSlot(slotStartUtc, slotBuf.copyOf(earlySlotSamples), isFullSlot = false)
        }
    }

    private fun captureSlots(sample: Long, samples: FloatArray, slots: MutableList<Ft8CapturedSlot>) {
        if (slotStartUtc == -1L) {
            startCycleAt(sample)
        }

        // NOTE: 时隙内按样本数连续写入，避免把逐包时间戳抖动调制到波形上。每次跨界后
        //       用下一包的采集时间校准新时隙，限制采样时钟与 UTC 的偏差逐周期累积。
        var offset = if (alignNextBlock) alignBlock(sample, samples.size, slots) else 0
        while (offset < samples.size) {
            val take = minOf(fullSlotSamples - slotFill, samples.size - offset)
            samples.copyInto(slotBuf, slotFill, offset, offset + take)
            offset += take
            slotFill += take
            capturedSamples += take
            emitEarlyIfReady(slots)
            if (slotFill == fullSlotSamples) {
                if (capturedSamples >= minDecodeSamples) {
                    slots += Ft8CapturedSlot(slotStartUtc, slotBuf.copyOf(), isFullSlot = true)
                }
                slotStartUtc += Ft8Constants.SLOT_MILLIS
                slotFill = 0
                capturedSamples = 0
                earlyEmitted = false
                alignNextBlock = true
            }
        }
    }

    private fun abandonSlot() {
        slotStartUtc = -1L
        slotFill = 0
        capturedSamples = 0
        earlyEmitted = false
        alignNextBlock = false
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
