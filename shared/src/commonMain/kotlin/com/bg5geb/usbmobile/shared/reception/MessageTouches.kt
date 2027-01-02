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

import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8MessagePacker
import com.bg5geb.usbmobile.shared.log.QsoCallsign
import kotlin.time.TimeSource

/** 以被点击行的高度为基准。没有对应列的报文保留整行，不能被相邻报文占用。 */
internal enum class TapPriority(
    private val workedOther: Int = 0,
    private val other: Int = 0,
    private val markedOther: Int = 0,
    private val workedCq: Int = 0,
    private val cq: Int = 0,
) {
    MINE(75, 70, 50, 50, 30),
    DX(75, 65, 40, 40, 25),
    MARKED_CQ(70, 60, 35, 40, 20),
    MARKED_SIGN_OFF(60, 45, 20, 25),
    CQ(50, 35),
    MARKED_OTHER,
    WORKED_CQ(30, 15),
    OTHER,
    WORKED_OTHER;

    fun percentOf(row: TapPriority): Int = when (row) {
        WORKED_OTHER -> workedOther
        OTHER -> other
        MARKED_OTHER -> markedOther
        WORKED_CQ -> workedCq
        CQ -> cq
        else -> 0
    }
}

/** 一次按下的不可变快照。行位置、筛选结果或解码批次变化时，松手仍指向同一条报文。 */
class MessagePress internal constructor(
    val target: MessageEntry,
    internal val call: String,
    internal val originalCall: String,
    internal val correction: MessageRedirect?,
    /** 待发纠错在抬手时立即生效，不等待第二次点击。 */
    val immediate: Boolean = false,
) {
    internal val redirected: Boolean get() = call != originalCall
}

internal class MessageRedirect(val from: Set<String>, val until: Long)

/** 一次通联会话共用，只有完整点击才更新纠错记录，滚动和长按不会改变选择。 */
internal class MessageTouches(
    private val sender: (Ft8Message) -> String,
    private val slots: () -> List<Ft8SlotRecord>,
    time: TimeSource = TimeSource.Monotonic,
) {
    private val epoch = time.markNow()
    private val now get() = epoch.elapsedNow().inWholeMilliseconds
    private var recent: MessageRedirect? = null
    private val protectedUntil = mutableMapOf<String, Long>()

    fun reset() {
        recent = null
        protectedUntil.clear()
    }

    fun press(
        row: MessageEntry,
        above: MessageEntry?,
        below: MessageEntry?,
        fraction: Double,
        highlighter: DecodeHighlighter,
        own: String,
        dx: String,
        armed: Boolean = false,
    ): MessagePress? {
        if (!row.canReply(own)) return null
        val message = checkNotNull(row.message)
        val call = QsoCallsign.normalize(sender(message))
        if (call.isBlank() || call == own) return null
        val at = now
        val correction = recent?.takeIf { at < it.until && call in it.from }
        if (armed && correction == null) return null
        val direct = MessagePress(row, call, call, correction, immediate = armed)
        if (correction != null || at < (protectedUntil[call] ?: 0) || above == null && below == null ||
            !Ft8MessagePacker.isStandardCallsign(call) || fraction !in 0.0..1.0
        ) return direct

        val priority = highlighter.priority(message, call, row.utcMillis, dx)
        fun neighbor(entry: MessageEntry?): Pair<MessagePress, Int>? {
            if (entry == null || entry.utcMillis != row.utcMillis || entry.sequenceId != row.sequenceId ||
                !entry.canReply(own)
            ) return null
            val msg = checkNotNull(entry.message)
            val other = QsoCallsign.normalize(sender(msg))
            if (other == call || other == own || !Ft8MessagePacker.isStandardCallsign(other)) return null
            val percent = highlighter.priority(msg, other, entry.utcMillis, dx).percentOf(priority)
            if (percent == 0 || msg.isCq && nowCallingAnother(entry, other, own)) return null
            return MessagePress(entry, other, call, null) to percent
        }

        val top = neighbor(above)
        val bottom = neighbor(below)
        val up = top?.second ?: 0
        val down = bottom?.second ?: 0
        // NOTE: 两侧竞争时等比例收缩，原行至少保留四分之一。
        val scale = 0.75 / maxOf(75, up + down)
        return when {
            top != null && fraction < up * scale -> top.first
            bottom != null && fraction >= 1.0 - down * scale -> bottom.first
            else -> direct
        }
    }

    // NOTE: 只在触摸 CQ 邻行时检查未筛选的接收历史，避免搜索或守听过滤隐藏更新的应答。
    private fun nowCallingAnother(row: MessageEntry, call: String, own: String): Boolean {
        for (slot in slots()) {
            if (slot.sequenceId < row.sequenceId ||
                slot.sequenceId == row.sequenceId && slot.slotUtcMillis <= row.utcMillis
            ) continue
            val latest = slot.messages.firstOrNull { QsoCallsign.normalize(sender(it)) == call } ?: continue
            return latest.plainCallsignTo.isNotBlank() &&
                SpectrumMath.classifyMessage(latest, own) == WaterfallMessageKind.NORMAL &&
                latest.extraInfo != "73" && latest.extraInfo != "RR73"
        }
        return false
    }

    /** 两次都落在扩展区时只准备。按呼号纠错，但允许发射时必须匹配到具体的同一条报文。 */
    fun starts(first: MessagePress, second: MessagePress?): Boolean =
        second != null && first.target.key == second.target.key && first.call == second.call &&
            (!first.redirected || !second.redirected)

    fun commit(first: MessagePress, second: MessagePress?): MessageRedirect? {
        val end = second ?: first
        val at = now
        protectedUntil.entries.removeAll { it.value <= at }
        if (end.correction != null) protectedUntil[end.call] = at + 30_000
        val origins = listOfNotNull(first, second)
            .filter { it.redirected && it.target.key == end.target.key && it.call == end.call }
            .map { it.originalCall }.toSet()
        recent = if (origins.isEmpty()) null else MessageRedirect(origins, at + 3_000)
        return recent
    }
}
