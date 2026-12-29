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
 * FT8 报文 77-bit 打包与波形生成，沿用 FT8AF FT8Package / GenerateFT8 规则。
 * 覆盖标准报文 (i3=1/2)、非标准/复合呼号 (i3=4)、Field Day (i3=0, n3=3/4) 与自由文本 (i3=0, n3=0)。
 */
object Ft8MessagePacker {
    const val NTOKENS = 2_063_592
    const val MAX22 = 4_194_304
    const val MAXGRID4 = 32_400

    private const val A1 = " 0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val A2 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val A3 = "0123456789"
    private const val A4 = " ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val A5 = " 0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ/"

    private val STD_CALL_REGEX = Regex("(?:[A-Z0-9]?[A-Z0-9][0-9]|3DA0|3X[A-Z][0-9])[A-Z]{1,3}")
    private val CALL_REGEX = Regex("[A-Z0-9]+(?:/[A-Z0-9]+)*")
    private val REPORT_REGEX = Regex("R?[+-][0-9]{1,2}")
    private val GRID4_REGEX = Regex("[A-R][A-R][0-9][0-9]")
    private val CQ_NUM_REGEX = Regex("[0-9]{3}")
    private val CQ_ALPHA_REGEX = Regex("[A-Z]{1,4}")
    private val SHORT_PREFIX_REGEX = Regex("[A-Z0-9][0-9][A-Z]")
    private val GUINEA_PREFIX_REGEX = Regex("3X[A-Z]")

    val ARRL_SECTIONS: List<String> = listOf(
        "AB", "AK", "AL", "AR", "AZ", "BC", "CO", "CT", "DE", "EB",
        "EMA", "ENY", "EPA", "EWA", "GA", "GH", "IA", "ID", "IL", "IN",
        "KS", "KY", "LA", "LAX", "NS", "MB", "MDC", "ME", "MI", "MN",
        "MO", "MS", "MT", "NC", "ND", "NE", "NFL", "NH", "NL", "NLI",
        "NM", "NNJ", "NNY", "TER", "NTX", "NV", "OH", "OK", "ONE", "ONN",
        "ONS", "OR", "ORG", "PAC", "PR", "QC", "RI", "SB", "SC", "SCV",
        "SD", "SDG", "SF", "SFL", "SJV", "SK", "SNJ", "STX", "SV", "TN",
        "UT", "VA", "VI", "VT", "WCF", "WI", "WMA", "WNY", "WPA", "WTX",
        "WV", "WWA", "WY", "DX", "PE", "NB",
    )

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

    fun extractStandardCallsign(compoundCallsign: String): String {
        val clean = compoundCallsign.trim().uppercase().removeSurrounding("<", ">")
        if (!clean.contains("/")) return clean
        val parts = clean.split("/").filter { it.isNotEmpty() }
        if (parts.isEmpty()) return clean
        for (part in parts) {
            if (STD_CALL_REGEX.matches(part)) return part
        }
        return parts.maxByOrNull { it.length } ?: clean
    }

    fun formatCallsign6(callsign: String): String {
        var c6 = callsign.trim().uppercase()
        c6 = when {
            c6.length in 4..7 && c6.startsWith("3DA0") -> "3D0" + c6.substring(4)
            c6.length in 4..7 && GUINEA_PREFIX_REGEX.matches(c6.substring(0, 3)) -> "Q" + c6.substring(2)
            c6.length >= 3 && SHORT_PREFIX_REGEX.matches(c6.substring(0, 3)) -> " $c6"
            else -> c6
        }
        return if (c6.length < 6) c6.padEnd(6, ' ') else c6.substring(0, 6)
    }

    fun packR1P1(callsign: String): Int =
        if (callsign.endsWith("/R") || callsign.endsWith("/P")) 1 else 0

    fun packC28(callsign: String, dsp: Ft8Dsp): Int {
        val clean = callsign.trim().uppercase()
        when (clean) {
            "DE" -> return 0
            "QRZ" -> return 1
            "CQ" -> return 2
        }
        if (clean.startsWith("CQ ") && clean.length > 3) {
            val mod = clean.substring(3).trim()
            if (CQ_NUM_REGEX.matches(mod)) {
                return mod.toInt() + 3
            }
            if (CQ_ALPHA_REGEX.matches(mod)) {
                return 1003 + mod.fold(0) { value, c -> value * 27 + (c - 'A' + 1) }
            }
        }

        val c6 = formatCallsign6(clean)
        if (!isStandardCallsign(clean)) {
            return NTOKENS + (dsp.hash22(clean) and 0x3FFFFF)
        }

        val i0 = A1.indexOf(c6[0])
        val i1 = A2.indexOf(c6[1])
        val i2 = A3.indexOf(c6[2])
        val i3 = A4.indexOf(c6[3])
        val i4 = A4.indexOf(c6[4])
        val i5 = A4.indexOf(c6[5])
        if (i0 < 0 || i1 < 0 || i2 < 0 || i3 < 0 || i4 < 0 || i5 < 0) {
            return NTOKENS + (dsp.hash22(clean) and 0x3FFFFF)
        }
        var n28 = i0
        n28 = n28 * 36 + i1
        n28 = n28 * 10 + i2
        n28 = n28 * 27 + i3
        n28 = n28 * 27 + i4
        n28 = n28 * 27 + i5
        return NTOKENS + MAX22 + n28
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
            return packFieldDay(to, from, message, dsp)
        }
        if (message.i3 != 1 && message.i3 != 2 && message.i3 != 4) return null

        val portable = from.endsWith("/P") || to.endsWith("/P")
        val rover = from.endsWith("/R") || to.endsWith("/R")
        if (portable && rover) return null

        val gridOrReport = packR1G15(extra) ?: return null
        if (message.rFlag == 1 && gridOrReport and 0x8000 == 0) return null
        if (!isStandardCallsign(from)) {
            if (isCq) {
                if (to != "CQ" || extra.isNotEmpty()) return null
                return packNonstandard(to, from, extra, true, dsp)
            }
            if (isCallsign(to) && (extra.isEmpty() || extra == "RRR" || extra == "RR73" || extra == "73")) {
                return packNonstandard(to, from, extra, false, dsp)
            }
        }
        return packStandard(to, from, gridOrReport, if (portable) 2 else 1, dsp)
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
    }

    private fun packStandard(
        to: String,
        from: String,
        r1g15: Int,
        i3: Int,
        dsp: Ft8Dsp,
    ): ByteArray {
        val r1p1 = if (isStandardCallsign(to)) packR1P1(to) else 0
        val r2p2 = if (isStandardCallsign(from)) packR1P1(from) else 0
        val c28To = packC28(to.dropLast(2 * r1p1), dsp)
        val c28From = packC28(from.dropLast(2 * r2p2), dsp)

        val data = ByteArray(Ft8Constants.PAYLOAD_BYTES)
        data[0] = (c28To ushr 20).toByte()
        data[1] = (c28To ushr 12).toByte()
        data[2] = (c28To ushr 4).toByte()
        data[3] = (((c28To and 0x0F) shl 4) or (r1p1 shl 3) or (c28From ushr 25)).toByte()
        data[4] = (c28From ushr 17).toByte()
        data[5] = (c28From ushr 9).toByte()
        data[6] = (c28From ushr 1).toByte()
        data[7] = (((c28From and 0x01) shl 7) or (r2p2 shl 6) or (r1g15 ushr 10)).toByte()
        data[8] = (r1g15 ushr 2).toByte()
        data[9] = (((r1g15 and 0x03) shl 6) or ((i3 and 0x07) shl 3)).toByte()
        return data
    }

    private fun packNonstandard(
        rawTo: String,
        rawFrom: String,
        extra: String,
        isCq: Boolean,
        dsp: Ft8Dsp,
    ): ByteArray {
        val hash12 = if (isCq) 0 else dsp.hash12(rawTo)
        var n58 = 0L
        for (ch in rawFrom) {
            n58 = n58 * 38L + A5.indexOf(ch)
        }

        val data = ByteArray(Ft8Constants.PAYLOAD_BYTES)
        data[0] = (hash12 ushr 4).toByte()
        data[1] = (((hash12 and 0x0F) shl 4) or ((n58 ushr 54).toInt() and 0x0F)).toByte()
        data[2] = (n58 ushr 46).toByte()
        data[3] = (n58 ushr 38).toByte()
        data[4] = (n58 ushr 30).toByte()
        data[5] = (n58 ushr 22).toByte()
        data[6] = (n58 ushr 14).toByte()
        data[7] = (n58 ushr 6).toByte()
        data[8] = ((n58 shl 2).toInt() and 0xFC).toByte()
        if (isCq) {
            data[9] = 0x60.toByte()
        } else {
            data[9] = 0x20.toByte()
            when (extra) {
                "RRR" -> {
                    data[8] = (data[8].toInt() and 0xFE).toByte()
                    data[9] = (data[9].toInt() or 0x80).toByte()
                }
                "RR73" -> {
                    data[8] = (data[8].toInt() or 0x01).toByte()
                }
                "73" -> {
                    data[8] = (data[8].toInt() or 0x01).toByte()
                    data[9] = (data[9].toInt() or 0x80).toByte()
                }
            }
        }
        return data
    }

    private fun packFieldDay(to: String, from: String, message: Ft8Message, dsp: Ft8Dsp): ByteArray? {
        val n3Bits = message.n3
        val n4 = message.euSerial - if (n3Bits == 3) 1 else 17
        val fdClass = message.arrlClass.uppercase().singleOrNull() ?: return null
        val s7 = ARRL_SECTIONS.indexOf(message.arrlRac.uppercase()) + 1
        if (n4 !in 0..15 || fdClass !in 'A'..'F' || s7 == 0) return null
        // NOTE: Field Day 没有 /P、/R 标志位，不能把带后缀的呼号当作基础呼号发送。
        if (packR1P1(to) != 0 || packR1P1(from) != 0) return null
        val n28a = packC28(to, dsp).toLong()
        val n28b = packC28(from, dsp).toLong()
        val r1 = message.rFlag
        val k3 = fdClass - 'A'

        val data = ByteArray(Ft8Constants.PAYLOAD_BYTES)
        data[0] = (n28a ushr 20).toByte()
        data[1] = (n28a ushr 12).toByte()
        data[2] = (n28a ushr 4).toByte()
        data[3] = (((n28a and 0x0FL) shl 4) or ((n28b ushr 24) and 0x0FL)).toByte()
        data[4] = (n28b ushr 16).toByte()
        data[5] = (n28b ushr 8).toByte()
        data[6] = (n28b and 0xFFL).toByte()
        data[7] = ((r1 shl 7) or (n4 shl 3) or k3).toByte()
        data[8] = ((s7 shl 1) or ((n3Bits ushr 2) and 1)).toByte()
        data[9] = ((n3Bits and 0x03) shl 6).toByte()
        return data
    }
}
