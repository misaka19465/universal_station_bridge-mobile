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

import com.bg5geb.usbmobile.shared.DigitalMode
import com.bg5geb.usbmobile.shared.bridge.AudioBlock
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.ft8.Ft8FftAveraging
import com.bg5geb.usbmobile.shared.ft8.Ft8FftWindow
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8SpectrumFrame
import com.bg5geb.usbmobile.shared.radio.FrequencyControlOutcome
import com.bg5geb.usbmobile.shared.radio.FrequencySource
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState

/** 接收会话当前状态，完整区分离线、占用、静音、无声、断流、时钟跳变、等待时隙与正常接收。 */
enum class ReceptionStatus {
    INACTIVE,
    OFFLINE,
    CONNECTING,
    OCCUPIED,
    RECONNECTING,
    TRANSMITTING,
    WAITING_AUDIO,
    MUTED,
    SILENT,
    MODEL_SWITCHING,
    CLOCK_JUMPED,
    WAITING_SLOT,
    RECEIVING,
    DSP_UNAVAILABLE,
}

/** 导致不完整时隙被丢弃或接收中断的原因。 */
enum class InterruptionReason {
    DISCONNECTED,
    AUDIO_DROPOUT,
    CLOCK_JUMP,
    MODEL_CHANGED,
    BACKGROUNDED,
    TRANSMITTED,
}

/** 一次接收中断记录；挂起恢复时会同时标示中断起止区间，并保留此前已解出的结果。 */
data class SlotInterruption(
    val reason: InterruptionReason,
    val startedAtUtcMillis: Long,
    val endedAtUtcMillis: Long? = null,
    val affectedSlotUtcMillis: Long? = null,
) {
    val formattedTimeRange: String
        get() = if (endedAtUtcMillis != null) {
            "${formatUtcTime(startedAtUtcMillis)}–${formatUtcTime(endedAtUtcMillis)}"
        } else {
            formatUtcTime(startedAtUtcMillis)
        }
}

/** UTC 时隙同步与进度信息。 */
data class SlotSyncState(
    val utcMillis: Long = 0L,
    val periodSeconds: Int = Ft8Constants.SLOT_SECONDS,
    val aligned: Boolean = false,
    val currentSlotUtcMillis: Long? = null,
    val nextBoundaryUtcMillis: Long? = null,
    val elapsedMillis: Long = 0L,
    val remainingMillis: Long = 0L,
    val progress: Float = 0f,
    val isEvenSlot: Boolean = true,
    val explicitPeriodMillis: Long = -1L,
) {
    val periodMillis: Long
        get() = when {
            explicitPeriodMillis >= 0L -> explicitPeriodMillis
            periodSeconds > 0 -> periodSeconds * 1000L
            else -> 0L
        }
    val hasFixedPeriod: Boolean get() = periodMillis > 0L
    val formattedUtc: String get() = formatUtcTime(utcMillis)
}

/** 单个 FT8 时隙的聚合解码结果（合并 13.5 s 提前解与 15.0 s 完整解，按 payload 去重）。 */
data class Ft8SlotRecord(
    val slotUtcMillis: Long,
    val messages: List<Ft8Message>,
    val echoes: List<Ft8Message> = emptyList(),
    val junkDropped: Int = 0,
    val meanTimeOffsetSec: Float = Float.NaN,
    val replyToMePresent: Boolean = false,
    val passes: Int = 0,
    val isFinal: Boolean = false,
    val interrupted: InterruptionReason? = null,
    /** 单调递增的接收时段序号，用于在时钟回拨后隔离同 UTC 时隙的新旧结果并按接收顺序排序。 */
    val sequenceId: Long = 0L,
) {
    val formattedSlotUtc: String get() = formatUtcTime(slotUtcMillis)
}

/** 内置模式和扩展接收引擎共用的标识。 */
data class ReceptionModeId(val id: String) {
    companion object {
        val NONE = ReceptionModeId(DigitalMode.NONE.name)
        val FT8 = ReceptionModeId(DigitalMode.FT8.name)
    }
}

enum class ModeResultKind { NONE, TEXT_MESSAGES, IMAGE }

data class ReceptionModeDescriptor(
    val id: ReceptionModeId,
    val name: String,
    val periodSeconds: Int,
    val resultKind: ModeResultKind,
    val supportsTransmit: Boolean,
    val periodMillis: Long = periodSeconds.coerceAtLeast(0) * 1000L,
) {
    val hasFixedPeriod: Boolean get() = periodMillis > 0L
    val formattedPeriodSeconds: String get() = DecodeMath.formatPeriodSeconds(periodMillis)
}

data class TextDecodeItem(
    val slotUtcMillis: Long,
    val text: String,
    val freqHz: Float = 0f,
    val snr: Int = Ft8Constants.SNR_UNKNOWN,
    val timeSec: Float = Float.NaN,
    val isCq: Boolean = false,
    val callsignFrom: String = "",
    val callsignTo: String = "",
) {
    val hasSnr: Boolean get() = snr != Ft8Constants.SNR_UNKNOWN
    val hasTimeOffset: Boolean get() = timeSec.isFinite()
}

sealed interface ModeOutput {
    data class Ft8Output(
        val slots: List<Ft8SlotRecord> = emptyList(),
        val completedSlots: Int = 0,
    ) : ModeOutput

    data class TextOutput(
        val items: List<TextDecodeItem> = emptyList(),
        val completedSlots: Int = 0,
    ) : ModeOutput

    data class ImageOutput(
        val width: Int = 0,
        val height: Int = 0,
        val completedLines: Int = 0,
        val totalLines: Int = 0,
        val complete: Boolean = false,
        val revision: Long = 0L,
        val pixelsArgb: IntArray? = null,
    ) : ModeOutput {
        val progress: Float
            get() = when {
                totalLines > 0 -> (completedLines.toFloat() / totalLines.toFloat()).coerceIn(0f, 1f)
                complete -> 1f
                else -> 0f
            }

        val hasImage: Boolean
            get() = width > 0 && height > 0 && (completedLines > 0 || complete)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ImageOutput) return false
            return width == other.width &&
                height == other.height &&
                completedLines == other.completedLines &&
                totalLines == other.totalLines &&
                complete == other.complete &&
                revision == other.revision &&
                pixelsArgb.contentEquals(other.pixelsArgb)
        }

        override fun hashCode(): Int {
            var result = width
            result = 31 * result + height
            result = 31 * result + completedLines
            result = 31 * result + totalLines
            result = 31 * result + complete.hashCode()
            result = 31 * result + revision.hashCode()
            result = 31 * result + (pixelsArgb?.contentHashCode() ?: 0)
            return result
        }
    }
}

/** 接收偏好设置；变更时在线生效，不打断当前时隙采集。 */
data class ReceptionPreferences(
    val ownCallsign: String = "",
    val decodeDepth: Ft8DecodeDepth = Ft8DecodeDepth.DEEP,
    val noiseReduction: Boolean = false,
    val fftWindow: Ft8FftWindow = Ft8FftWindow.HANN,
    val fftAveraging: Ft8FftAveraging = Ft8FftAveraging.OFF,
)

/** 接收引擎处理单块音频后返回给会话的同步、频谱和中断信息。 */
data class ModeStepResult(
    val spectrumFrames: List<Ft8SpectrumFrame> = emptyList(),
    val peakDbfs: Float? = null,
    val aligned: Boolean = false,
    val currentSlotUtcMillis: Long? = null,
    val nextBoundaryUtcMillis: Long? = null,
    val elapsedMillis: Long = 0L,
    val remainingMillis: Long = 0L,
    val interrupted: Boolean = false,
    val abandonedSlotUtcMillis: Long? = null,
    val output: ModeOutput? = null,
)

/**
 * 可扩展的数字模式接收引擎接口。
 * 新模式实现此接口即可接入同一路 48 kHz USB 音频并独立保存结果，无需修改设备会话。
 */
interface ReceptionModeEngine : AutoCloseable {
    val descriptor: ReceptionModeDescriptor

    /** 当前正在采集的已对齐时隙起点；等待边界或未启动时为 null。 */
    val activeSlotUtcMillis: Long?

    fun onPreferencesChanged(preferences: ReceptionPreferences)

    /** 放弃当前不完整时隙并重置流状态；已完成的解码结果必须保留。 */
    fun resetCapture(reason: InterruptionReason? = null): Long?

    /** 消费一块 48 kHz PCM 音频。 */
    fun onAudioBlock(block: AudioBlock, hadSignal: Boolean): ModeStepResult

    fun currentOutput(): ModeOutput

    fun clearHistory()
}

/** 需要操作员核对的换频异常。 */
enum class DialNotice { NONE, UNCONFIRMED, REJECTED }

/** 接收会话发布的完整状态，供 Android Compose 与 iOS SwiftUI 共用。 */
data class ReceptionState(
    val active: Boolean = false,
    val status: ReceptionStatus = ReceptionStatus.INACTIVE,
    val activeModeId: ReceptionModeId = ReceptionModeId.FT8,
    val availableModes: List<ReceptionModeDescriptor> = BUILT_IN_MODES,
    val sync: SlotSyncState = SlotSyncState(),
    val isDecoding: Boolean = false,
    val decodingSlotUtcMillis: Long? = null,
    val audioPeakDbfs: Float? = null,
    val audioLevel: AudioInputLevel? = null,
    val totalPackets: Long = 0L,
    val spectrumFrameCount: Long = 0L,
    val droppedDecodeJobs: Long = 0L,
    val txFreqHz: Int = DEFAULT_TX_FREQ_HZ,
    val ft8Slots: List<Ft8SlotRecord> = emptyList(),
    val interruptions: List<SlotInterruption> = emptyList(),
    val lastInterruption: SlotInterruption? = null,
    val noDecodesAfterCompleteSlot: Boolean = false,
    val modeOutputs: Map<ReceptionModeId, ModeOutput> = emptyMap(),
) {
    val ft8Messages: List<Ft8Message> get() = ft8Slots.flatMap { it.messages }
    val visibleFt8Slots: List<Ft8SlotRecord> get() = ft8Slots.filter { it.messages.isNotEmpty() }
    val latestSlotMessages: List<Ft8Message> get() = ft8Slots.firstOrNull()?.messages.orEmpty()
    val totalFt8Messages: Int get() = ft8Slots.sumOf { it.messages.size }
    val activeMode: ReceptionModeDescriptor
        get() = availableModes.firstOrNull { it.id == activeModeId } ?: FT8_MODE_DESCRIPTOR
    val activeOutput: ModeOutput?
        get() = modeOutputs[activeModeId] ?: if (activeModeId == ReceptionModeId.FT8) {
            ModeOutput.Ft8Output(ft8Slots)
        } else {
            null
        }
    val activeIsFt8: Boolean
        get() = activeModeId == ReceptionModeId.FT8 || activeOutput is ModeOutput.Ft8Output
    val activeFt8Slots: List<Ft8SlotRecord>
        get() = when (val out = activeOutput) {
            is ModeOutput.Ft8Output -> out.slots
            else -> if (activeModeId == ReceptionModeId.FT8) ft8Slots else emptyList()
        }

    /** 换频进度由页头指示，正常调谐和回读不占用报文区。 */
    fun dialNotice(rig: RigFrequencyState): DialNotice {
        if (!activeIsFt8 || !rig.active || rig.changingFrequency) return DialNotice.NONE
        val result = rig.lastControlResult
        if (result != null && sync.utcMillis - result.atUtcMillis in 0L..4_999L) {
            when (result.outcome) {
                FrequencyControlOutcome.REJECTED_BY_RADIO, FrequencyControlOutcome.READBACK_MISMATCH,
                FrequencyControlOutcome.OUT_OF_RANGE -> return DialNotice.REJECTED
                else -> Unit
            }
        }
        return if (rig.source == FrequencySource.MANUAL_FALLBACK) DialNotice.UNCONFIRMED else DialNotice.NONE
    }

    val activeTextItems: List<TextDecodeItem>
        get() = (activeOutput as? ModeOutput.TextOutput)?.items.orEmpty()
    val activeImageOutput: ModeOutput.ImageOutput?
        get() = activeOutput as? ModeOutput.ImageOutput
    val activeModeHasResults: Boolean
        get() = when (activeMode.resultKind) {
            ModeResultKind.NONE -> false
            ModeResultKind.IMAGE -> activeImageOutput?.hasImage == true
            ModeResultKind.TEXT_MESSAGES -> if (activeIsFt8) {
                activeFt8Slots.any { it.messages.isNotEmpty() }
            } else {
                activeTextItems.isNotEmpty()
            }
        }
}

val NONE_MODE_DESCRIPTOR = ReceptionModeDescriptor(
    id = ReceptionModeId.NONE,
    name = DigitalMode.NONE.name,
    periodSeconds = DigitalMode.NONE.periodSeconds,
    resultKind = ModeResultKind.NONE,
    supportsTransmit = false,
)

val FT8_MODE_DESCRIPTOR = ReceptionModeDescriptor(
    id = ReceptionModeId.FT8,
    name = DigitalMode.FT8.name,
    periodSeconds = DigitalMode.FT8.periodSeconds,
    resultKind = ModeResultKind.TEXT_MESSAGES,
    supportsTransmit = true,
)

internal val BUILT_IN_MODES = listOf(NONE_MODE_DESCRIPTOR, FT8_MODE_DESCRIPTOR)

const val DEFAULT_TX_FREQ_HZ = 1500
internal const val MAX_FT8_SLOT_HISTORY = 60
internal const val MAX_INTERRUPTION_HISTORY = 30
internal const val MAX_SPECTRUM_HISTORY = 240

/** 将 UTC 毫秒格式化为 HH:mm:ss，供两端展示时隙与当前 UTC。 */
fun formatUtcTime(utcMillis: Long): String {
    val totalSeconds = utcMillis.floorDiv(1000L).mod(86_400L)
    val hours = (totalSeconds / 3600L).toInt()
    val minutes = ((totalSeconds % 3600L) / 60L).toInt()
    val seconds = (totalSeconds % 60L).toInt()
    return "${twoDigits(hours)}:${twoDigits(minutes)}:${twoDigits(seconds)}"
}

private fun twoDigits(value: Int): String = if (value < 10) "0$value" else value.toString()

internal fun computeSlotSync(utcMillis: Long, periodSeconds: Int): SlotSyncState =
    computeSlotSyncMillis(utcMillis, periodSeconds.coerceAtLeast(0) * 1000L)

internal fun computeSlotSyncMillis(utcMillis: Long, periodMillis: Long): SlotSyncState {
    if (periodMillis <= 0L) {
        return SlotSyncState(
            utcMillis = utcMillis,
            periodSeconds = 0,
            aligned = false,
            currentSlotUtcMillis = null,
            nextBoundaryUtcMillis = null,
            elapsedMillis = 0L,
            remainingMillis = 0L,
            progress = 0f,
            isEvenSlot = true,
            explicitPeriodMillis = 0L,
        )
    }
    val elapsed = utcMillis.mod(periodMillis)
    val slotStart = utcMillis - elapsed
    val remaining = periodMillis - elapsed
    val isEven = ((slotStart / periodMillis) and 1L) == 0L
    return SlotSyncState(
        utcMillis = utcMillis,
        periodSeconds = ((periodMillis + 500L) / 1000L).toInt().coerceAtLeast(1),
        aligned = false,
        currentSlotUtcMillis = slotStart,
        nextBoundaryUtcMillis = slotStart + periodMillis,
        elapsedMillis = elapsed,
        remainingMillis = remaining,
        progress = (elapsed.toFloat() / periodMillis.toFloat()).coerceIn(0f, 1f),
        isEvenSlot = isEven,
        explicitPeriodMillis = periodMillis,
    )
}
