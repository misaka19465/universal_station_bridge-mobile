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

import kotlin.math.abs

/** FT8 协议与信号处理常量，与 FT8AF / ft8_lib 保持一致。 */
object Ft8Constants {
    const val SAMPLE_RATE = 12_000
    const val USB_SAMPLE_RATE = 48_000
    const val DECIMATION_RATIO = USB_SAMPLE_RATE / SAMPLE_RATE
    const val PAYLOAD_BYTES = 10
    const val A91_BYTES = 12
    const val NUM_TONES = 79
    const val SYMBOL_PERIOD_SEC = 0.160f
    const val SYMBOL_BT = 2.0f
    const val SLOT_SECONDS = 15
    const val SLOT_MILLIS = 15_000L
    const val EARLY_DECODE_MILLIS = 13_500
    const val SPECTRUM_FFT_SAMPLES = 1920
    const val MIN_FREQ_HZ = 100
    const val MAX_FREQ_HZ = 3500
    const val SNR_UNKNOWN = Int.MIN_VALUE
    const val REPORT_NONE = -100
}

/** 解码深度，对应 FT8AF 的 FAST / BALANCED / DEEP 三档。 */
enum class Ft8DecodeDepth(
    val runsDeepPass: Boolean,
    val runsSubtractLoop: Boolean,
) {
    FAST(runsDeepPass = false, runsSubtractLoop = false),
    BALANCED(runsDeepPass = true, runsSubtractLoop = false),
    DEEP(runsDeepPass = true, runsSubtractLoop = true),
}

/** 频谱显示预加窗类型，编码值与 FT8AF fft_display.h 保持一致。 */
enum class Ft8FftWindow(val nativeCode: Int) {
    RECT(0),
    HANN(1),
    HAMMING(2),
    BLACKMAN(3),
    BLACKMAN_HARRIS(4),
}

/** 频谱显示跨帧 EMA 平滑模式，编码值与 FT8AF fft_display.h 保持一致。 */
enum class Ft8FftAveraging(val nativeCode: Int) {
    OFF(0),
    EMA_05(1),
    EMA_025(2),
}

/** 原生 C 解码器返回的单条候选解包结果。 */
class Ft8RawDecode(
    val snr: Int,
    /** 瀑布图中的候选时间，用于原生信号减法。 */
    val timeSec: Float,
    /** 相对 UTC 时隙中标称发射起点的时间偏差（DT）。 */
    val timeOffsetSec: Float,
    val freqHz: Float,
    val score: Int,
    val messageHash: Int,
    val i3: Int,
    val n3: Int,
    val report: Int,
    val payload: ByteArray,
    val a91: ByteArray,
    val rttyTu: Int,
    val rFlag: Int,
    val euSerial: Int,
    val callFromHash10: Long,
    val callFromHash12: Long,
    val callFromHash22: Long,
    val callToHash10: Long,
    val callToHash12: Long,
    val callToHash22: Long,
    val callsignFrom: String,
    val callsignTo: String,
    val extraInfo: String,
    val maidenGrid: String,
    val rttyState: String,
    val arrlClass: String,
    val arrlRac: String,
    val dxCallTo2: String,
)

/** 经过呼号哈希解析与标准化后的 FT8 报文。 */
data class Ft8Message(
    val utcMillis: Long = 0L,
    val i3: Int = 1,
    val n3: Int = 0,
    val snr: Int = Ft8Constants.SNR_UNKNOWN,
    /** 时间偏差（DT），已扣除标称发射延时与短时傅里叶变换的窗口延时。 */
    val timeSec: Float = 0f,
    val freqHz: Float = 0f,
    val score: Int = 0,
    val messageHash: Int = 0,
    val callsignFrom: String = "",
    val callsignTo: String = "",
    val modifier: String = "",
    val extraInfo: String = "",
    val maidenGrid: String = "",
    val report: Int = Ft8Constants.REPORT_NONE,
    val rttyTu: Int = 0,
    val rFlag: Int = 0,
    val euSerial: Int = 0,
    val rttyState: String = "",
    val arrlClass: String = "",
    val arrlRac: String = "",
    val dxCallTo2: String = "",
    val callFromHash10: Long = 0L,
    val callFromHash12: Long = 0L,
    val callFromHash22: Long = 0L,
    val callToHash10: Long = 0L,
    val callToHash12: Long = 0L,
    val callToHash22: Long = 0L,
    val isWeakSignal: Boolean = false,
    val isOwnEcho: Boolean = false,
    val payload: ByteArray = ByteArray(0),
    val a91: ByteArray = ByteArray(0),
) {
    val hasSnr: Boolean get() = snr != Ft8Constants.SNR_UNKNOWN

    val isCq: Boolean
        get() {
            val head = callsignTo.trim().substringBefore(' ').uppercase()
            return head == "CQ" || head == "DE" || head == "QRZ"
        }

    val plainCallsignFrom: String
        get() = callsignFrom.trim().removeSurrounding("<", ">")

    val plainCallsignTo: String
        get() {
            if (isCq) return ""
            return callsignTo.trim().removeSurrounding("<", ">")
        }

    val plainDxCallTo2: String
        get() = dxCallTo2.trim().removeSurrounding("<", ">")

    /** 偶数时隙（00s / 30s）返回 true，奇数时隙（15s / 45s）返回 false。 */
    val isEvenSlot: Boolean
        get() = ((utcMillis / Ft8Constants.SLOT_MILLIS) and 1L) == 0L

    /** 过滤 14-bit CRC 碰撞产生的伪解码，沿用 FT8AF Ft8Message.isJunkDecode 规则。 */
    val isJunkDecode: Boolean
        get() {
            if (i3 == 0 && (n3 == 0 || n3 == 2 || n3 == 5 || n3 == 6)) return extraInfo.isBlank()
            if (i3 == 0 && n3 == 1) {
                return !isPlausibleCallsign(callsignTo)
            }
            return !isPlausibleCallsign(callsignFrom)
        }

    fun formattedText(
        hashMap: Ft8CallsignHashMap? = null,
        showWeakPrefix: Boolean = false,
    ): String {
        val core = when {
            i3 == 0 && n3 == 0 -> extraInfo.uppercase().take(13)
            i3 == 0 && (n3 == 2 || n3 == 5 || n3 == 6) -> extraInfo
            i3 == 0 && (n3 == 3 || n3 == 4) -> {
                val r = if (rFlag == 0) "" else "R "
                "$callsignTo $callsignFrom $r$euSerial$arrlClass $arrlRac".trim()
            }
            i3 == 0 && n3 == 1 -> {
                val fox = hashMap?.resolve(hash10 = callFromHash10) ?: "<...>"
                val sign = if (report >= 0) "+" else "-"
                "$callsignTo RR73; $dxCallTo2 $fox $sign${abs(report)}"
            }
            i3 == 3 -> {
                val tu = if (rttyTu == 0) "" else "TU; "
                val r = if (rFlag == 0) "" else "R "
                "$tu$callsignTo $callsignFrom $r$report $rttyState".trim()
            }
            i3 == 5 -> {
                val tu = if (rttyTu == 0) "" else "TU; "
                val r = if (rFlag == 0) "" else "R"
                val sign = if (report >= 0) "+" else ""
                "$tu$callsignTo $callsignFrom $r$sign$report $maidenGrid".trim()
            }
            isCq && modifier.isNotEmpty() && MODIFIER_REGEX.matches(modifier) ->
                listOf(callsignTo, modifier, callsignFrom, extraInfo).filter { it.isNotEmpty() }.joinToString(" ")
            else ->
                listOf(callsignTo, callsignFrom, extraInfo).filter { it.isNotEmpty() }.joinToString(" ")
        }
        return if (isWeakSignal && showWeakPrefix) "*$core" else core
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Ft8Message) return false
        return utcMillis == other.utcMillis &&
            i3 == other.i3 &&
            n3 == other.n3 &&
            snr == other.snr &&
            timeSec == other.timeSec &&
            freqHz == other.freqHz &&
            score == other.score &&
            messageHash == other.messageHash &&
            callsignFrom == other.callsignFrom &&
            callsignTo == other.callsignTo &&
            modifier == other.modifier &&
            extraInfo == other.extraInfo &&
            maidenGrid == other.maidenGrid &&
            report == other.report &&
            rttyTu == other.rttyTu &&
            rFlag == other.rFlag &&
            euSerial == other.euSerial &&
            rttyState == other.rttyState &&
            arrlClass == other.arrlClass &&
            arrlRac == other.arrlRac &&
            dxCallTo2 == other.dxCallTo2 &&
            callFromHash10 == other.callFromHash10 &&
            callFromHash12 == other.callFromHash12 &&
            callFromHash22 == other.callFromHash22 &&
            callToHash10 == other.callToHash10 &&
            callToHash12 == other.callToHash12 &&
            callToHash22 == other.callToHash22 &&
            isWeakSignal == other.isWeakSignal &&
            isOwnEcho == other.isOwnEcho &&
            payload.contentEquals(other.payload) &&
            a91.contentEquals(other.a91)
    }

    override fun hashCode(): Int {
        var result = utcMillis.hashCode()
        result = 31 * result + i3
        result = 31 * result + n3
        result = 31 * result + messageHash
        result = 31 * result + callsignFrom.hashCode()
        result = 31 * result + callsignTo.hashCode()
        result = 31 * result + extraInfo.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }

    companion object {
        private val MODIFIER_REGEX = Regex("[0-9]{3}|[A-Z]{1,4}")

        /** 校验呼号是否只含有效字符（或 `<...>` 占位符），与 FT8AF Ft8Message.isPlausibleCallsign 一致。 */
        fun isPlausibleCallsign(callsign: String?): Boolean {
            val trimmed = callsign?.trim().orEmpty()
            if (trimmed.isEmpty()) return false
            if (trimmed == "<...>") return true
            val inner = if (trimmed.startsWith("<") && trimmed.endsWith(">") && trimmed.length > 2) {
                trimmed.substring(1, trimmed.length - 1)
            } else {
                trimmed
            }
            for (c in inner) {
                val ok = (c in 'A'..'Z') || (c in '0'..'9') || c == '/'
                if (!ok) return false
            }
            return true
        }
    }
}

/** 单次时隙多轮解码结果。 */
data class Ft8SlotResult(
    val utcMillis: Long,
    val messages: List<Ft8Message>,
    val echoes: List<Ft8Message>,
    val junkDropped: Int,
    val meanTimeOffsetSec: Float,
    val replyToMePresent: Boolean,
    val passes: Int,
)

/** 一帧实时频谱 / 瀑布图行数据（0..255）。 */
class Ft8SpectrumFrame(
    val timestampMillis: Long,
    val sampleRateHz: Int,
    val fftSize: Int,
    val bins: IntArray,
    val sequence: Long = 0L,
)

/** 从 48 kHz 音频流中切出的完整 12 kHz FT8 时隙缓冲。 */
class Ft8CapturedSlot(
    val slotStartUtcMillis: Long,
    val samples12k: FloatArray,
    val isFullSlot: Boolean,
)
