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
 * 校验 FT8 结构化报文，交由原生后端打包并合成波形。
 * 覆盖标准报文 (i3=1/2)、非标准/复合呼号 (i3=4)、Field Day (i3=0, n3=3/4) 与自由文本 (i3=0, n3=0)。
 */
object Ft8MessagePacker {
    const val MAXGRID4 = 32_400

    private val STD_CALL_REGEX = Regex("(?:[A-Z0-9]?[A-Z0-9][0-9]|3DA0|3X[A-Z][0-9])[A-Z]{1,3}")
    private val CALL_REGEX = Regex("[A-Z0-9]+(?:/[A-Z0-9]+)*")
    private val REPORT_REGEX = Regex("R?[+-][0-9]{1,2}")
    private val GRID4_REGEX = Regex("[A-R][A-R][0-9][0-9]")
    private val CQ_NUM_REGEX = Regex("[0-9]{3}")
    private val CQ_ALPHA_REGEX = Regex("[A-Z]{1,4}")

    fun isStandardCallsign(callsign: String): Boolean {
        val clean = callsign.trim().uppercase().removeSurrounding("<", ">")
        val base = if (clean.endsWith("/P") || clean.endsWith("/R")) {
            clean.substring(0, clean.length - 2)
        } else {
            clean
        }
        return STD_CALL_REGEX.matches(base)
    }

    private fun isCallsign(call: String): Boolean =
        call.length in 3..11 && CALL_REGEX.matches(call) &&
            call.any { it in '0'..'9' } && call.any { it in 'A'..'Z' }

    fun isReport(extraInfo: String): Boolean {
        val text = extraInfo.trim().uppercase()
        return REPORT_REGEX.matches(text) && text.removePrefix("R").toInt() in -50..50
    }

    /** 标准报文的确认位和网格或信号报告。无法无损编码时返回 null。 */
    fun packR1G15(extra: String): Int? {
        val text = extra.trim().uppercase()
        when (text) {
            "" -> return MAXGRID4 + 1
            "RRR" -> return MAXGRID4 + 2
            "RR73" -> return MAXGRID4 + 3
            "73" -> return MAXGRID4 + 4
        }

        val grid = text.removePrefix("R ")
        if (GRID4_REGEX.matches(grid)) {
            val field = (grid[0] - 'A') * 18 + (grid[1] - 'A')
            val square = (grid[2] - '0') * 10 + (grid[3] - '0')
            return (field * 100 + square) or (if (grid != text) 0x8000 else 0)
        }
        if (!isReport(text)) return null
        val db = text.removePrefix("R").toInt()
        // NOTE: -50 至 -31 dB 映射到 51 至 70，避开 RRR、RR73、73 等保留值。
        val code = if (db < -30) db + 101 else db
        return (MAXGRID4 + 35 + code) or (if (text.startsWith("R")) 0x8000 else 0)
    }

    private val ByteArray.i3: Int get() = (this[9].toInt() ushr 3) and 7

    /** 打包为 77 位负载。报文类型、呼号或交换信息无法完整表示时返回 null。 */
    fun packPayload(message: Ft8Message, dsp: Ft8Dsp): ByteArray? {
        if (message.i3 == 0 && message.n3 == 0) {
            return dsp.packFreeText(message.extraInfo)
        }

        val extra = message.extraInfo.trim().uppercase()
        val from = message.callsignFrom.trim().uppercase().removeSurrounding("<", ">")
        val rawTo = message.callsignTo.trim().uppercase().removeSurrounding("<", ">")
        val modifier = message.modifier.trim().uppercase()
        if (modifier.isNotEmpty() && rawTo != "CQ") return null
        val to = if (modifier.isEmpty()) rawTo else "CQ $modifier"
        val isCq = to == "CQ" || to.startsWith("CQ ")
        if (to.startsWith("CQ ")) {
            val mod = to.substring(3)
            if (!CQ_NUM_REGEX.matches(mod) && !CQ_ALPHA_REGEX.matches(mod)) return null
        }
        if (!isCallsign(from) || !(isCq || to == "DE" || to == "QRZ" || isCallsign(to))) return null
        if (message.rFlag !in 0..1) return null
        if (message.i3 == 0 && message.n3 in 3..4) {
            val count = message.euSerial
            if (count !in (if (message.n3 == 3) 1..16 else 17..32)) return null
            val category = message.arrlClass.uppercase().singleOrNull() ?: return null
            if (category !in 'A'..'F' || message.arrlRac.any { it !in 'A'..'Z' && it !in 'a'..'z' }) return null
            if (listOf(to, from).any { it.endsWith("/P") || it.endsWith("/R") }) return null
            val ack = if (message.rFlag == 1) "R " else ""
            return dsp.pack77("$to $from $ack$count$category ${message.arrlRac.uppercase()}")
                ?.takeIf { payload ->
                    val n3 = ((payload[8].toInt() and 1) shl 2) or ((payload[9].toInt() and 0xff) ushr 6)
                    payload.i3 == 0 && n3 == message.n3
                }
        }
        if (message.i3 != 1 && message.i3 != 2 && message.i3 != 4) return null

        val portable = from.endsWith("/P") || to.endsWith("/P")
        val rover = from.endsWith("/R") || to.endsWith("/R")
        if (portable && rover) return null

        val gridOrReport = packR1G15(extra) ?: return null
        if (message.rFlag == 1 && gridOrReport and 0x8000 == 0) return null
        if (!isStandardCallsign(from) && isCq && (to != "CQ" || extra.isNotEmpty())) return null
        val text = listOf(to, from, extra).filter(String::isNotEmpty).joinToString(" ")
        return dsp.pack77(text)?.takeIf { it.i3 == 1 || it.i3 == 2 || it.i3 == 4 }
    }

    /** 打包并附加 14-bit CRC，返回 12 字节 a91。 */
    fun packA91(message: Ft8Message, dsp: Ft8Dsp): ByteArray? {
        val payload = packPayload(message, dsp) ?: return null
        return dsp.addCrc(payload)
    }

    /** 打包、编码 79 音调并合成 12 kHz 浮点 GFSK 波形。 */
    fun encodeWaveform12k(message: Ft8Message, freqHz: Float, dsp: Ft8Dsp): FloatArray? {
        val payload = packPayload(message, dsp) ?: return null
        val tones = dsp.encodeTones(payload)
        return dsp.synthGfsk(tones, freqHz, Ft8Constants.SAMPLE_RATE)
            .takeIf { it.isNotEmpty() && it.size == dsp.waveformSampleCount(Ft8Constants.SAMPLE_RATE) }
    }

    /** 打包、编码 79 音调并合成 48 kHz 单声道 PCM16 波形（可直接经 USB 发送）。 */
    fun encodeWaveform48kPcm16(
        message: Ft8Message,
        freqHz: Float,
        dsp: Ft8Dsp,
        amplitude: Float = 0.8f,
    ): ShortArray? {
        val payload = packPayload(message, dsp) ?: return null
        val tones = dsp.encodeTones(payload)
        return dsp.synthGfskPcm16(tones, freqHz, Ft8Constants.USB_SAMPLE_RATE, amplitude)
            .takeIf { it.isNotEmpty() && it.size == dsp.waveformSampleCount(Ft8Constants.USB_SAMPLE_RATE) }
    }
}
