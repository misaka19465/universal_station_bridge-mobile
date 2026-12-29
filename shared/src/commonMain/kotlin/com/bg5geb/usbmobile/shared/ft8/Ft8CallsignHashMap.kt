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
 * 持久化呼号哈希映射表，沿用 FT8AF MessageHashMap 语义：
 * 以 22-bit -> 12-bit -> 10-bit 优先级还原 `<...>` 复合/非标准呼号。
 */
class Ft8CallsignHashMap {
    private val by22 = mutableMapOf<Long, String>()
    private val by12 = mutableMapOf<Long, String>()
    private val by10 = mutableMapOf<Long, String>()

    fun seedCallsign(callsign: String, dsp: Ft8Dsp) {
        val clean = callsign.trim().uppercase().removeSurrounding("<", ">")
        if (clean.length !in 3..11 || !Ft8Message.isPlausibleCallsign(clean) || clean == "QRZ") return
        val h22 = dsp.hash22(clean).toLong() and 0x3FFFFFL
        if (h22 == 0L) return
        addCallsign(clean, hash22 = h22, hash12 = h22 ushr 10, hash10 = h22 ushr 12)
    }

    /** 各位宽独立记录首次收到的明文呼号，原生接口用 0 表示未提供该字段。 */
    fun addCallsign(callsign: String, hash22: Long = 0L, hash12: Long = 0L, hash10: Long = 0L) {
        val clean = callsign.trim().uppercase()
        if (clean.isEmpty() || clean.startsWith("<") || ' ' in clean ||
            clean == "CQ" || clean == "QRZ" || clean == "DE"
        ) return
        if (hash22 in 1L..0x3FFFFFL && hash22 !in by22) by22[hash22] = clean
        if (hash12 in 1L..0xFFFL && hash12 !in by12) by12[hash12] = clean
        if (hash10 in 1L..0x3FFL && hash10 !in by10) by10[hash10] = clean
    }

    fun resolve(hash22: Long = 0L, hash12: Long = 0L, hash10: Long = 0L): String {
        val hit = by22[hash22] ?: by12[hash12] ?: by10[hash10] ?: return "<...>"
        return "<$hit>"
    }

    /** 外层键为哈希位宽。 */
    fun snapshot(): Map<Int, Map<Long, String>> = mapOf(22 to by22.toMap(), 12 to by12.toMap(), 10 to by10.toMap())

    fun clear() {
        by22.clear()
        by12.clear()
        by10.clear()
    }

    /** 将原生解码结果归一化为 [Ft8Message]，自动解析 `<...>` 并记录新听到的呼号哈希。 */
    fun toMessage(raw: Ft8RawDecode, utcMillis: Long, dsp: Ft8Dsp, isWeakSignal: Boolean = false): Ft8Message {
        val from = if (raw.callsignFrom == "<...>") {
            resolve(raw.callFromHash22, raw.callFromHash12, raw.callFromHash10)
        } else {
            raw.callsignFrom
        }
        val to = if (raw.callsignTo == "<...>") {
            resolve(raw.callToHash22, raw.callToHash12, raw.callToHash10)
        } else {
            raw.callsignTo
        }

        if (raw.i3 == 4) {
            val plainFrom = from.replace("<", "").replace(">", "")
            if (plainFrom.isNotEmpty() && plainFrom != "...") {
                seedCallsign(plainFrom, dsp)
            }
        }
        addCallsign(to, raw.callToHash22, raw.callToHash12, raw.callToHash10)
        addCallsign(from, raw.callFromHash22, raw.callFromHash12, raw.callFromHash10)

        return Ft8Message(
            utcMillis = utcMillis,
            i3 = raw.i3,
            n3 = raw.n3,
            snr = raw.snr,
            timeSec = raw.timeOffsetSec,
            freqHz = raw.freqHz,
            score = raw.score,
            messageHash = raw.messageHash,
            callsignFrom = from,
            callsignTo = to,
            extraInfo = raw.extraInfo,
            maidenGrid = raw.maidenGrid,
            report = raw.report,
            rttyTu = raw.rttyTu,
            rFlag = raw.rFlag,
            euSerial = raw.euSerial,
            rttyState = raw.rttyState,
            arrlClass = raw.arrlClass,
            arrlRac = raw.arrlRac,
            dxCallTo2 = raw.dxCallTo2,
            callFromHash10 = raw.callFromHash10,
            callFromHash12 = raw.callFromHash12,
            callFromHash22 = raw.callFromHash22,
            callToHash10 = raw.callToHash10,
            callToHash12 = raw.callToHash12,
            callToHash22 = raw.callToHash22,
            isWeakSignal = isWeakSignal,
            payload = raw.payload.copyOf(),
            a91 = raw.a91.copyOf(),
        )
    }
}

/** 过滤本台发射回环与 CRC 伪解码，沿用 FT8AF OwnTxEchoFilter 规则。 */
object Ft8EchoFilter {
    data class Filtered(
        val kept: List<Ft8Message>,
        val echoes: List<Ft8Message>,
        val junkCount: Int,
        val replyToMePresent: Boolean,
    ) {
        val meanTimeOffsetSec: Float
            get() = if (kept.isEmpty()) Float.NaN else kept.sumOf { it.timeSec.toDouble() }.toFloat() / kept.size
    }

    fun matchesOwnCallsign(candidate: String, ownCallsign: String): Boolean {
        val own = ownCallsign.trim().uppercase().replace("<", "").replace(">", "")
        if (own.isEmpty()) return false
        val clean = candidate.trim().uppercase().replace("<", "").replace(">", "")
        if (clean.isEmpty() || clean == "...") return false
        if (clean == own) return true
        val ownBase = Ft8MessagePacker.extractStandardCallsign(own)
        val candBase = Ft8MessagePacker.extractStandardCallsign(clean)
        return ownBase.isNotEmpty() && ownBase == candBase && (clean.contains("/") || own.contains("/"))
    }

    fun filter(decoded: List<Ft8Message>, ownCallsign: String = ""): Filtered {
        val kept = ArrayList<Ft8Message>(decoded.size)
        val echoes = ArrayList<Ft8Message>()
        var junk = 0
        var replyToMe = false

        for (msg in decoded) {
            if (msg.isJunkDecode) {
                junk++
                continue
            }
            if (matchesOwnCallsign(msg.plainCallsignFrom, ownCallsign)) {
                echoes += msg.copy(isOwnEcho = true)
                continue
            }
            if (matchesOwnCallsign(msg.plainCallsignTo, ownCallsign) ||
                matchesOwnCallsign(msg.plainDxCallTo2, ownCallsign)
            ) {
                replyToMe = true
            }
            kept += msg
        }

        return Filtered(
            kept = kept,
            echoes = echoes,
            junkCount = junk,
            replyToMePresent = replyToMe,
        )
    }
}
