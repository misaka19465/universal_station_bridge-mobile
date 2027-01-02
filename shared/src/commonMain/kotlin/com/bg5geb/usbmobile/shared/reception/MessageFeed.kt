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

import com.bg5geb.usbmobile.shared.dxcc.DxccEntity
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.log.AdifDateTime
import com.bg5geb.usbmobile.shared.log.QsoCallsign
import com.bg5geb.usbmobile.shared.qso.Ft8Contact
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import kotlin.math.abs
import kotlin.math.roundToInt

/** 同一接收周期的标题、解码行或已发送行。key 在筛选和提前解合并时保持稳定。 */
class MessageEntry internal constructor(
    val key: String,
    val utcMillis: Long,
    val text: String,
    val isDivider: Boolean = false,
    val band: String = "",
    val message: Ft8Message? = null,
    val item: TextDecodeItem? = null,
    val sent: Boolean = false,
    internal val sequenceId: Long = 0,
) {
    val utc get() = formatUtcTime(utcMillis)

    fun canReply(ownCall: String): Boolean = message != null && !sent && !message.isOwnEcho &&
        message.plainCallsignFrom.isNotBlank() && !message.plainCallsignFrom.equals(ownCall, ignoreCase = true)

    fun highlight(highlighter: DecodeHighlighter, reception: ReceptionSession?): DecodeHighlight = when {
        sent || isDivider -> DecodeHighlight(entity = null, bold = sent)
        message != null -> highlighter.ft8(message, utcMillis, reception)
        else -> highlighter.text(checkNotNull(item))
    }
}

/** 两端共用同一个分组与排序入口。仅在解码结果或展示条件改变时重建。 */
object MessageFeed {
    private const val MONITOR_RADIUS_HZ = 10

    /** 按 JTDX 2.2.159 周期分隔行格式生成 UTC 日期与时间（短周期带秒，整分周期省去秒）。 */
    fun formatPeriodTime(utcMillis: Long, includeSeconds: Boolean = true): String {
        val parts = AdifDateTime.fromEpochMillis(utcMillis)
        val dd = parts.day.toString().padStart(2, '0')
        val mm = parts.month.toString().padStart(2, '0')
        val yy = parts.year.mod(100).toString().padStart(2, '0')
        val hh = parts.hour.toString().padStart(2, '0')
        val min = parts.minute.toString().padStart(2, '0')
        return if (includeSeconds) {
            val ss = parts.second.toString().padStart(2, '0')
            "$dd.$mm.$yy $hh:$min:$ss UTC"
        } else {
            "$dd.$mm.$yy $hh:$min UTC"
        }
    }

    fun decoded(
        state: ReceptionState,
        filter: DecodeMessageFilter,
        query: String,
        ownCallsign: String,
        sortOrder: DecodeSortOrder,
        showWeakPrefix: Boolean,
        rig: RigFrequencyState,
        reception: ReceptionSession?,
        resolveDxccLabel: ((DxccEntity) -> String)?,
    ): List<MessageEntry> = buildList {
        val includeSeconds = state.activeMode.periodMillis <= 0L || (state.activeMode.periodMillis % 60_000L) != 0L
        if (state.activeIsFt8) {
            for (group in DecodeMath.filterFt8Slots(
                state.activeFt8Slots, filter, query, ownCallsign, sortOrder, showWeakPrefix, reception, resolveDxccLabel,
            )) {
                add(divider("div_ft8_${group.sequenceId}_${group.slotUtcMillis}", group.slotUtcMillis, includeSeconds, rig))
                appendFt8(group.slot, group.messages, reception, showWeakPrefix)
            }
        } else {
            for (group in DecodeMath.filterTextItems(state.activeTextItems, filter, query, ownCallsign, sortOrder)) {
                add(divider("div_txt_${group.slotUtcMillis}", group.slotUtcMillis, includeSeconds, rig))
                group.items.forEachIndexed { index, item ->
                    add(MessageEntry("txt_${group.slotUtcMillis}_$index", group.slotUtcMillis, item.text, item = item))
                }
            }
        }
    }

    /** 固定保留接收频点附近、当前 DX、本台相关和已发报文，独立于解码页的筛选偏好。 */
    fun monitor(
        slots: List<Ft8SlotRecord>,
        contact: Ft8Contact,
        rxHz: Int,
        sortOrder: DecodeSortOrder,
        showWeakPrefix: Boolean,
        rig: RigFrequencyState,
        reception: ReceptionSession?,
    ): List<MessageEntry> {
        class PeriodGroup(
            val dividerKey: String,
            val utcMillis: Long,
            val sequenceId: Long,
            val entries: MutableList<MessageEntry>,
        )

        val groups = mutableListOf<PeriodGroup>()
        val dx = QsoCallsign.baseCallsign(contact.dxCall)
        val own = QsoCallsign.baseCallsign(contact.ownCall)
        for (slot in slots) {
            val messages = slot.messages.filter { msg ->
                // NOTE: 和 JTDX 的 RX 窗口一致，以显示的整数 Hz 判断，含两侧的 10 Hz 边界。
                msg.freqHz.isFinite() && abs(msg.freqHz.roundToInt() - rxHz) <= MONITOR_RADIUS_HZ ||
                    addresses(msg, own) || mentionsDx(msg, dx, reception)
            }
            if (messages.isEmpty()) continue
            val entries = mutableListOf<MessageEntry>()
            entries.appendFt8(slot, messages, reception, showWeakPrefix)
            groups.add(PeriodGroup("div_ft8_${slot.sequenceId}_${slot.slotUtcMillis}", slot.slotUtcMillis, slot.sequenceId, entries))
        }
        val txOnly = LinkedHashMap<Long, PeriodGroup>()
        for ((index, msg) in contact.sent.withIndex()) {
            val entry = MessageEntry("tx_${msg.utcMillis}_$index", msg.utcMillis, msg.formattedText(), message = msg, sent = true)
            val existing = groups.filter { it.utcMillis == msg.utcMillis }.maxByOrNull { it.sequenceId }
            if (existing != null) {
                existing.entries.add(entry)
            } else {
                txOnly.getOrPut(msg.utcMillis) {
                    PeriodGroup("div_tx_${msg.utcMillis}", msg.utcMillis, Long.MIN_VALUE, mutableListOf()).also(groups::add)
                }.entries.add(entry)
            }
        }
        val comparator = when (sortOrder) {
            DecodeSortOrder.NEWEST_FIRST -> compareByDescending<PeriodGroup> { it.utcMillis }.thenByDescending { it.sequenceId }
            DecodeSortOrder.OLDEST_FIRST -> compareBy<PeriodGroup> { it.utcMillis }.thenBy { it.sequenceId }
        }
        groups.sortWith(comparator)
        return buildList {
            for (group in groups) {
                add(divider(group.dividerKey, group.utcMillis, includeSeconds = true, rig))
                addAll(group.entries)
            }
        }
    }

    private fun divider(key: String, utcMillis: Long, includeSeconds: Boolean, rig: RigFrequencyState) =
        MessageEntry(
            key = key,
            utcMillis = utcMillis,
            text = formatPeriodTime(utcMillis, includeSeconds),
            isDivider = true,
            band = rig.bandNameAt(utcMillis),
        )

    private fun addresses(msg: Ft8Message, base: String): Boolean =
        base.isNotBlank() && (QsoCallsign.baseCallsign(msg.plainCallsignTo) == base ||
            QsoCallsign.baseCallsign(msg.plainDxCallTo2) == base)

    private fun mentionsDx(msg: Ft8Message, dx: String, reception: ReceptionSession?): Boolean {
        if (dx.isBlank()) return false
        if (addresses(msg, dx) ||
            QsoCallsign.baseCallsign(reception?.resolveSenderCallsign(msg) ?: msg.plainCallsignFrom) == dx
        ) return true
        // NOTE: 自由文本没有收发方字段，只匹配完整呼号，不能把较长呼号的一部分当成目标。
        return msg.i3 == 0 && msg.n3 == 0 && msg.extraInfo.split(' ').any { QsoCallsign.baseCallsign(it) == dx }
    }

    private fun MutableList<MessageEntry>.appendFt8(
        slot: Ft8SlotRecord,
        messages: List<Ft8Message>,
        reception: ReceptionSession?,
        showWeakPrefix: Boolean,
    ) {
        // NOTE: 插入新报文不能让按下时的高亮框换行。不同负载可能显示成同一段文字，仅对完全重复的行编号。
        val occurrences = mutableMapOf<String, Int>()
        for (msg in messages) {
            val formatted = reception?.formatMessage(msg, showWeakPrefix) ?: msg.formattedText(showWeakPrefix = showWeakPrefix)
            val identity = "${msg.freqHz}_${msg.payload.toHexString()}_$formatted"
            val occurrence = occurrences[identity] ?: 0
            occurrences[identity] = occurrence + 1
            val key = "ft8_${slot.sequenceId}_${slot.slotUtcMillis}_${occurrence}_$identity"
            add(MessageEntry(key, slot.slotUtcMillis, formatted, message = msg, sequenceId = slot.sequenceId))
        }
    }
}
