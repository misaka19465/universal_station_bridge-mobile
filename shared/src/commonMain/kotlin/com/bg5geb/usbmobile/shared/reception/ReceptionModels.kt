package com.bg5geb.usbmobile.shared.reception

import com.bg5geb.usbmobile.shared.DigitalMode
import com.bg5geb.usbmobile.shared.bridge.AudioBlock
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.ft8.Ft8FftAveraging
import com.bg5geb.usbmobile.shared.ft8.Ft8FftWindow
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8SpectrumFrame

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
) {
    val periodMillis: Long get() = periodSeconds.coerceAtLeast(1) * 1000L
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

/** 通用数字模式标识；首版产品仅暴露 FT8，便于后续扩展其他周期的文本或图像模式。 */
data class ReceptionModeId(val id: String) {
    companion object {
        val FT8 = ReceptionModeId(DigitalMode.FT8.name)
    }
}

enum class ModeResultKind { TEXT_MESSAGES, IMAGE }

data class ReceptionModeDescriptor(
    val id: ReceptionModeId,
    val name: String,
    val periodSeconds: Int,
    val resultKind: ModeResultKind,
    val supportsTransmit: Boolean,
)

data class TextDecodeItem(
    val slotUtcMillis: Long,
    val text: String,
    val freqHz: Float = 0f,
    val snr: Int = Ft8Constants.SNR_UNKNOWN,
)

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
    ) : ModeOutput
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

/** 接收会话发布的完整状态，供 Android Compose 与 iOS SwiftUI 共用。 */
data class ReceptionState(
    val active: Boolean = false,
    val status: ReceptionStatus = ReceptionStatus.INACTIVE,
    val activeModeId: ReceptionModeId = ReceptionModeId.FT8,
    val availableModes: List<ReceptionModeDescriptor> = listOf(FT8_MODE_DESCRIPTOR),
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
}

val FT8_MODE_DESCRIPTOR = ReceptionModeDescriptor(
    id = ReceptionModeId.FT8,
    name = DigitalMode.FT8.name,
    periodSeconds = DigitalMode.FT8.periodSeconds,
    resultKind = ModeResultKind.TEXT_MESSAGES,
    supportsTransmit = true,
)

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

internal fun computeSlotSync(utcMillis: Long, periodSeconds: Int): SlotSyncState {
    val periodMs = periodSeconds.coerceAtLeast(1) * 1000L
    val elapsed = utcMillis.mod(periodMs)
    val slotStart = utcMillis - elapsed
    val remaining = periodMs - elapsed
    val isEven = ((slotStart / periodMs) and 1L) == 0L
    return SlotSyncState(
        utcMillis = utcMillis,
        periodSeconds = periodSeconds,
        aligned = false,
        currentSlotUtcMillis = slotStart,
        nextBoundaryUtcMillis = slotStart + periodMs,
        elapsedMillis = elapsed,
        remainingMillis = remaining,
        progress = (elapsed.toFloat() / periodMs.toFloat()).coerceIn(0f, 1f),
        isEvenSlot = isEven,
    )
}
