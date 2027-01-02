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

package com.bg5geb.usbmobile.shared.qso

import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8MessagePacker
import com.bg5geb.usbmobile.shared.log.MaidenheadGrid
import com.bg5geb.usbmobile.shared.log.QsoCallsign
import com.bg5geb.usbmobile.shared.reception.DecodeMath
import com.bg5geb.usbmobile.shared.reception.Ft8SlotRecord
import com.bg5geb.usbmobile.shared.reception.SpectrumMath
import kotlin.math.roundToInt

/** 同频时 RX 和 TX 双向联动。异频时两者独立，手动选频不改变联动模式。 */
data class Ft8Tuning(
    val rxHz: Int,
    val txHz: Int,
    val sameFrequency: Boolean,
    val holdTx: Boolean,
    val widthHz: Int,
) {
    val linked: Boolean get() = SpectrumMath.shouldFollowTargetFreq(sameFrequency, holdTx)

    fun tune(tx: Boolean, hz: Int): Ft8Tuning {
        val value = SpectrumMath.clampTxFreqHz(hz, widthHz)
        return when {
            linked -> copy(rxHz = value, txHz = value)
            tx -> copy(txHz = value)
            else -> copy(rxHz = value)
        }
    }

    fun toggleLink(): Ft8Tuning = if (linked) copy(holdTx = true)
        else copy(sameFrequency = true, holdTx = false, txHz = rxHz)

    fun normalized(): Ft8Tuning = copy(txHz = SpectrumMath.clampTxFreqHz(txHz, widthHz)).tune(false, rxHz)
}

enum class Ft8Problem { STATION, TARGET, FREQUENCY, DEVICE, ENCODING, INTERRUPTED }

/** 与 FT8 自由文本编码器一致。拒绝超长或不支持的字符，避免预览和实际发射内容不符。 */
object Ft8FreeText {
    private val spaces = Regex(" +")

    fun normalize(input: String): String? {
        val text = input.trim(' ')
        if (text.length !in 1..13 || text.any {
                it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it !in " +-./?"
            }) return null
        return text.uppercase().replace(spaces, " ")
    }
}

/** Tx1 至 Tx6 是标准交换。自由文本单次发送，不进入自动应答。只有播完的波形才能进入 sent。 */
data class Ft8Contact(
    val ownCall: String = "",
    val ownGrid: String = "",
    val dxCall: String = "",
    val dxGrid: String = "",
    val report: Int = -10,
    val txNumber: Int = 6,
    val customText: String = "",
    val even: Boolean = true,
    val automatic: Boolean = true,
    val armed: Boolean = false,
    val listening: Boolean = false,
    val problem: Ft8Problem? = null,
    val sent: List<Ft8Message> = emptyList(),
) {
    val reportText: String get() = DecodeMath.formatCompactSnr(report)
    val validStation: Boolean get() = !ownCall.startsWith("<") && Ft8MessagePacker.isStandardCallsign(ownCall) &&
        ownGrid.length >= 4 && MaidenheadGrid.isValid(ownGrid) && ownGrid.take(4) != "RR73"
    val validTarget: Boolean get() = dxCall != ownCall && !dxCall.startsWith("<") &&
        Ft8MessagePacker.isStandardCallsign(dxCall) &&
        (dxGrid.isEmpty() || (dxGrid.length >= 4 && MaidenheadGrid.isValid(dxGrid)))
    val distanceKm: Int? get() = MaidenheadGrid.distanceKm(ownGrid, dxGrid)?.roundToInt()
    val isCustom: Boolean get() = txNumber == 0
    val ready: Boolean get() = validStation && when (txNumber) {
        0 -> Ft8FreeText.normalize(customText) == customText
        6 -> true
        else -> txNumber in 1..5 && validTarget
    }
    val preview: String get() = if (isCustom) customText else previewFor(txNumber)

    fun previewFor(number: Int): String {
        if (!validStation || (number != 6 && (number !in 1..5 || !validTarget))) return ""
        return standardMessage(number).formattedText()
    }

    internal fun custom(text: String): Ft8Contact? =
        Ft8FreeText.normalize(text)?.let { copy(txNumber = 0, customText = it) }

    internal fun message(): Ft8Message = if (isCustom) {
        Ft8Message(i3 = 0, n3 = 0, extraInfo = customText)
    } else standardMessage(txNumber)

    private fun standardMessage(number: Int): Ft8Message = Ft8Message(
        callsignFrom = ownCall,
        callsignTo = if (number == 6) "CQ" else dxCall,
        extraInfo = when (number) {
            1, 6 -> ownGrid.take(4)
            2 -> reportText
            3 -> "R$reportText"
            4 -> "RR73"
            5 -> "73"
            else -> error("Tx$number")
        },
    )

    internal fun target(call: String, grid: String): Ft8Contact {
        val dx = call.trim().uppercase()
        val changed = dx != dxCall
        return copy(
            dxCall = dx,
            dxGrid = grid.trim().uppercase(),
            txNumber = when {
                dx.isEmpty() -> 6
                changed -> 1
                else -> txNumber
            },
            report = if (changed || dx.isEmpty()) -10 else report,
            problem = null,
        )
    }

    internal fun reply(msg: Ft8Message, utc: Long, sender: String): Ft8Contact? {
        val call = sender.trim().uppercase()
        if (msg.isOwnEcho || call == ownCall || !Ft8MessagePacker.isStandardCallsign(call)) return null
        val addressed = ownCall.isNotBlank() && ownCall == msg.plainCallsignTo.uppercase()
        val extra = msg.extraInfo.trim().uppercase()
        val grid = msg.maidenGrid.ifEmpty { extra }.uppercase()
        val next = when {
            !addressed -> 1
            extra == "RR73" || extra == "RRR" || extra == "73" -> 5
            Ft8MessagePacker.isReport(extra) -> if (extra.startsWith("R") || msg.rFlag == 1) 4 else 3
            else -> 2
        }
        return copy(
            dxCall = call,
            dxGrid = grid.takeIf { it != "RR73" && it.length >= 4 && MaidenheadGrid.isValid(it) }
                ?: dxGrid.takeIf { call == dxCall }.orEmpty(),
            report = if (msg.hasSnr) msg.snr.coerceIn(-50, 50) else -10,
            even = (utc / Ft8Constants.SLOT_MILLIS) % 2L != 0L,
            txNumber = next,
            problem = null,
        )
    }

    // NOTE: 只接受目标电台刚刚发给本台的下一步，不能因旧解码、重发或旁台报告而推进。
    internal fun advance(msg: Ft8Message, utc: Long): Ft8Contact? {
        if (msg.i3 !in 1..2 || msg.plainCallsignFrom != dxCall || msg.plainCallsignTo != ownCall) return null
        val next = reply(msg, utc, dxCall) ?: return null
        if (txNumber !in 1..3 || next.txNumber != txNumber + 2) return null
        if (msg.extraInfo.trim() == "73") return null
        return next.copy(report = if (txNumber == 1) next.report else report, listening = false)
    }
}

/** 只跟随最新接收周期里新增的 DX 发方。增量解码归并时不重复覆盖手动选频。 */
internal class DxFollower(private var previous: Ft8SlotRecord?) {
    fun update(
        slot: Ft8SlotRecord?,
        contact: Ft8Contact,
        sender: (Ft8Message) -> String,
    ): Int? {
        val old = previous
        previous = slot
        val dx = QsoCallsign.baseCallsign(contact.dxCall)
        if (slot == null || slot === old || dx.isBlank() || dx == QsoCallsign.baseCallsign(contact.ownCall)) return null
        if (old != null && slot.sequenceId < old.sequenceId) return null
        fun matches(msg: Ft8Message) = !msg.isOwnEcho && msg.freqHz.isFinite() &&
            QsoCallsign.baseCallsign(sender(msg)) == dx
        val signal = slot.messages.asSequence().filter(::matches)
            .maxWithOrNull(compareBy<Ft8Message> { contact.ownCall.isNotEmpty() && it.plainCallsignTo == contact.ownCall }
                .thenBy { it.snr }) ?: return null
        val hz = signal.freqHz.roundToInt()
        if (old?.sequenceId == slot.sequenceId && old.slotUtcMillis == slot.slotUtcMillis &&
            old.messages.any { matches(it) && it.freqHz.roundToInt() == hz }
        ) return null
        return hz
    }
}

internal fun nextFt8Start(now: Long, even: Boolean): Long {
    val period = Ft8Constants.SLOT_MILLIS
    val next = now.floorDiv(period) + 1
    return (if ((next % 2L == 0L) == even) next else next + 1) * period
}
