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

package com.bg5geb.usbmobile.shared.reception

import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8EchoFilter
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 接收音频输入电平分档，阈值与 FT8AF AudioInputLevel 保持一致。
 */
enum class AudioLevelStatus {
    SILENT,
    LOW,
    GOOD,
    HIGH,
    CLIPPING,
}

/**
 * 250 ms 窗口内的接收音频电平快照（峰值、RMS 及对应 dBFS）。
 */
data class AudioInputLevel(
    val peak: Float,
    val rms: Float,
    val peakDbfs: Float,
    val rmsDbfs: Float,
    val status: AudioLevelStatus,
) {
    val peakFraction: Float get() = peak.coerceIn(0f, 1f)
    val rmsFraction: Float get() = rms.coerceIn(0f, 1f)
    val peakPercent: Int get() = (peakFraction * 100f).roundToInt()

    companion object {
        const val MIN_DBFS = -120f
        internal const val CLIP_PEAK = 0.985f
        internal const val HIGH_PEAK_DBFS = -3f
        internal const val SILENT_RMS_DBFS = -75f
        internal const val LOW_RMS_DBFS = -45f

        val SILENCE = AudioInputLevel(
            peak = 0f,
            rms = 0f,
            peakDbfs = MIN_DBFS,
            rmsDbfs = MIN_DBFS,
            status = AudioLevelStatus.SILENT,
        )

        fun fromPeakRms(peak: Float, rms: Float): AudioInputLevel {
            val p = if (peak.isFinite()) max(0f, peak) else 0f
            val r = if (rms.isFinite()) max(0f, rms) else 0f
            val peakDb = toDbfs(p)
            val rmsDb = toDbfs(r)
            return AudioInputLevel(
                peak = p,
                rms = r,
                peakDbfs = peakDb,
                rmsDbfs = rmsDb,
                status = classify(p, peakDb, rmsDb),
            )
        }

        /** 由单一 dBFS 峰值构造电平快照（用于仅拿到设备 ADC 峰值时的电平表回退）。 */
        fun fromPeakDbfs(peakDbfs: Float): AudioInputLevel {
            if (!peakDbfs.isFinite() || peakDbfs <= MIN_DBFS) return SILENCE
            val clamped = peakDbfs.coerceIn(MIN_DBFS, 0f)
            val linear = 10.0.pow(clamped / 20.0).toFloat().coerceIn(0f, 1f)
            return fromPeakRms(peak = linear, rms = linear * 0.707f)
        }

        fun computePcm16(samples: ShortArray): AudioInputLevel {
            if (samples.isEmpty()) return SILENCE
            var peak = 0f
            var sumSq = 0.0
            for (sample in samples) {
                val norm = if (sample == Short.MIN_VALUE) 1f else abs(sample.toInt()) / 32768f
                if (norm > peak) peak = norm
                sumSq += norm.toDouble() * norm.toDouble()
            }
            val rms = sqrt(sumSq / samples.size).toFloat()
            return fromPeakRms(peak, rms)
        }

        internal fun toDbfs(linear: Float): Float {
            if (linear <= 0f) return MIN_DBFS
            val db = (20.0 * log10(linear.toDouble())).toFloat()
            return if (db < MIN_DBFS) MIN_DBFS else db
        }

        internal fun classify(peak: Float, peakDbfs: Float, rmsDbfs: Float): AudioLevelStatus = when {
            peak >= CLIP_PEAK -> AudioLevelStatus.CLIPPING
            peakDbfs >= HIGH_PEAK_DBFS -> AudioLevelStatus.HIGH
            rmsDbfs < SILENT_RMS_DBFS -> AudioLevelStatus.SILENT
            rmsDbfs < LOW_RMS_DBFS -> AudioLevelStatus.LOW
            else -> AudioLevelStatus.GOOD
        }
    }
}

/**
 * 250 ms（48 kHz 下 12,000 样本）接收电平窗口累加器，与 FT8AF InputAudioLevel 节拍一致。
 */
internal class AudioLevelWindowAccumulator(
    private val windowSamples: Int = Ft8Constants.USB_SAMPLE_RATE / 4,
) {
    private var peak = 0f
    private var sumSq = 0.0
    private var count = 0
    private var hasEmitted = false

    fun pushPcm16(samples: ShortArray): AudioInputLevel? {
        if (samples.isEmpty()) return null
        for (sample in samples) {
            val norm = if (sample == Short.MIN_VALUE) 1f else abs(sample.toInt()) / 32768f
            if (norm > peak) peak = norm
            sumSq += norm.toDouble() * norm.toDouble()
            count++
        }
        if (count >= windowSamples || !hasEmitted) {
            val rms = sqrt(sumSq / count.coerceAtLeast(1)).toFloat()
            val snapshot = AudioInputLevel.fromPeakRms(peak, rms)
            if (count >= windowSamples) {
                peak = 0f
                sumSq = 0.0
                count = 0
            }
            hasEmitted = true
            return snapshot
        }
        return null
    }

    fun reset() {
        peak = 0f
        sumSq = 0.0
        count = 0
        hasEmitted = false
    }
}

/** 瀑布图报文标注的三类配色：普通青色、CQ 黄色、含本台呼号粉色。 */
enum class WaterfallMessageKind {
    NORMAL,
    CQ,
    TO_ME,
}

/**
 * 频谱、瀑布图、报文标注与触摸选频的共享纯逻辑，供 Android 与 iOS 共用。
 */
object SpectrumMath {
    const val ft8SignalBandwidthHz = 50f
    const val waterfallCycles = 2
    const val waterfallSymbolsPerCycle = 93
    const val waterfallVisibleRows = waterfallCycles * waterfallSymbolsPerCycle
    const val touchLineTimeoutFrames = 60
    const val txStepHz = 50
    val silentLevel: AudioInputLevel = AudioInputLevel.SILENCE

    fun levelFromPeakDbfs(peakDbfs: Float): AudioInputLevel = AudioInputLevel.fromPeakDbfs(peakDbfs)

    /**
     * FT8AF 同频应答与「保持发射频率」优先关系：
     * 仅在开启同频应答且未开启保持发射频率时，应答才跟随对方频点。
     */
    fun shouldFollowTargetFreq(sameFrequency: Boolean, holdTx: Boolean): Boolean =
        sameFrequency && !holdTx

    /**
     * 触摸频谱/瀑布图松手时是否应更新本台发射音频频点。
     * 异频或开启「保持发射频率」时允许选频；纯同频应答时仅预览频率。
     */
    fun canSelectTxOnSpectrum(sameFrequency: Boolean, holdTx: Boolean): Boolean =
        !shouldFollowTargetFreq(sameFrequency, holdTx)

    /** 计算在给定频谱宽度下需要显示的 FFT bin 数量。 */
    fun visibleBinCount(totalBins: Int, sampleRateHz: Int, spectrumWidthHz: Int): Int {
        if (totalBins <= 0) return 0
        val nyquist = sampleRateHz / 2f
        if (nyquist <= 0f || spectrumWidthHz <= 0) return totalBins
        val count = (spectrumWidthHz.toFloat() / nyquist * totalBins).roundToInt()
        return count.coerceIn(1, totalBins)
    }

    /** 柱状图相邻 bin 合并（沿用 FT8AF BinAggregation.MODE_MAX 默认行为）。 */
    fun combineBinMax(bins: IntArray, index: Int): Int {
        if (bins.isEmpty() || index !in bins.indices) return 0
        val a = bins[index]
        val b = if (index + 1 < bins.size) bins[index + 1] else a
        return max(a, b).coerceIn(0, 255)
    }

    /**
     * FT8AF / FT8CN 瀑布图配色映射（0..255 -> ARGB8888）：
     * 0 = 纯黑，1..127 = 黑到蓝，128..191 = 蓝到青，192..255 = 青到白。
     */
    fun waterfallArgb(intensity: Int): Int {
        val v = intensity.coerceIn(0, 255)
        return when {
            v == 0 -> 0xFF000000.toInt()
            v < 128 -> 0xFF000000.toInt() or (v shl 1)
            v < 192 -> {
                val g = ((v - 127) shl 2).coerceIn(0, 255)
                0xFF0000FF.toInt() or (g shl 8)
            }
            else -> {
                val r = ((v - 191) shl 2).coerceIn(0, 255)
                0xFF00FFFF.toInt() or (r shl 16)
            }
        }
    }

    /** 将一帧 FFT bin 批量转换为瀑布图 ARGB 行，避免渲染热路径重复分配。 */
    fun fillWaterfallRowArgb(
        bins: IntArray,
        visibleBins: Int,
        dest: IntArray,
        destOffset: Int = 0,
    ) {
        val count = min(visibleBins, min(bins.size, dest.size - destOffset)).coerceAtLeast(0)
        for (i in 0 until count) {
            dest[destOffset + i] = waterfallArgb(bins[i])
        }
    }

    /**
     * 将触点横坐标换算为频率（Hz）。
     * 允许选频时与发射频率上限（3500 Hz 及频谱宽度内边距）保持一致，避免预览与松手提交不一致；
     * 同频仅预览模式允许查看至 spectrumWidth - 100。
     */
    fun touchXToFreqHz(
        touchX: Float,
        viewWidth: Float,
        spectrumWidthHz: Int,
        canSelectTx: Boolean,
    ): Int {
        if (viewWidth <= 0f || spectrumWidthHz <= 0 || !touchX.isFinite() || touchX < 0f) return -1
        val raw = (spectrumWidthHz.toFloat() * (touchX / viewWidth)).roundToInt()
        return if (canSelectTx) {
            clampTxFreqHz(raw, spectrumWidthHz)
        } else {
            val upper = max(Ft8Constants.MIN_FREQ_HZ, spectrumWidthHz - 100)
            raw.coerceIn(Ft8Constants.MIN_FREQ_HZ, upper)
        }
    }

    /** 将触点横坐标换算为纯预览频率（Hz），限制在 [100, spectrumWidth - 100]。 */
    fun touchXToPreviewFreqHz(touchX: Float, viewWidth: Float, spectrumWidthHz: Int): Int =
        touchXToFreqHz(touchX, viewWidth, spectrumWidthHz, canSelectTx = false)

    /** 将选定的发射音频频点钳位到合法 FT8 范围与当前频谱显示宽度内。 */
    fun clampTxFreqHz(freqHz: Int, spectrumWidthHz: Int): Int {
        val displayUpper = max(Ft8Constants.MIN_FREQ_HZ, spectrumWidthHz - 100)
        val upper = min(displayUpper, Ft8Constants.MAX_FREQ_HZ)
        return freqHz.coerceIn(Ft8Constants.MIN_FREQ_HZ, upper)
    }

    /** 步进调整发射音频频点（供无障碍增减操作使用）。 */
    fun stepTxFreqHz(currentFreqHz: Int, deltaHz: Int, spectrumWidthHz: Int): Int =
        clampTxFreqHz(currentFreqHz + deltaHz, spectrumWidthHz)

    /** 判定报文在瀑布图上的标注类别（含本台呼号 > CQ > 普通，含 DXpedition 第二接收方呼号）。 */
    fun classifyMessage(message: Ft8Message, ownCallsign: String): WaterfallMessageKind {
        if (Ft8EchoFilter.matchesOwnCallsign(message.plainCallsignFrom, ownCallsign) ||
            Ft8EchoFilter.matchesOwnCallsign(message.plainCallsignTo, ownCallsign) ||
            Ft8EchoFilter.matchesOwnCallsign(message.plainDxCallTo2, ownCallsign)
        ) {
            return WaterfallMessageKind.TO_ME
        }
        return if (message.isCq) WaterfallMessageKind.CQ else WaterfallMessageKind.NORMAL
    }

    /** 生成频率标尺的主刻度列表（0, 500, 1000, ... <= spectrumWidthHz）。 */
    fun rulerTicksHz(spectrumWidthHz: Int, stepHz: Int = 500): List<Int> {
        if (spectrumWidthHz <= 0 || stepHz <= 0) return emptyList()
        val ticks = ArrayList<Int>(spectrumWidthHz / stepHz + 1)
        var freq = 0
        while (freq <= spectrumWidthHz) {
            ticks += freq
            freq += stepHz
        }
        return ticks
    }

    /** 将 UTC 毫秒格式化为 HH:mm:ss，供两端瀑布图时隙时间戳共用。 */
    fun formatUtc(utcMillis: Long): String = formatUtcTime(utcMillis)
}

/**
 * 移植自 FT8AF WaterfallLabelGate：确保同一模式下每个时隙的报文标注至多盖章一次。
 */
class WaterfallLabelGate {
    private var lastPeriodMillis: Long = Long.MIN_VALUE
    private var lastStampedSlot: Long = Long.MIN_VALUE

    fun shouldStamp(periodMillis: Long, slotIndex: Long): Boolean {
        if (periodMillis == lastPeriodMillis && slotIndex == lastStampedSlot) return false
        lastPeriodMillis = periodMillis
        lastStampedSlot = slotIndex
        return true
    }

    fun shouldStamp(periodMillis: Long, messages: List<Ft8Message>): Boolean {
        if (messages.isEmpty()) return false
        val decodedUtc = messages[0].utcMillis
        val slotIndex = if (periodMillis > 0L) decodedUtc / periodMillis else decodedUtc
        return shouldStamp(periodMillis, slotIndex)
    }

    fun reset() {
        lastPeriodMillis = Long.MIN_VALUE
        lastStampedSlot = Long.MIN_VALUE
    }
}
