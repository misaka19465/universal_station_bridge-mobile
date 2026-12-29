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
import com.bg5geb.usbmobile.shared.dxcc.DxccResolver
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import kotlin.math.abs
import kotlin.math.roundToInt

/** 解码报文筛选维度：全部报文、仅 CQ 呼叫、仅含本台呼号。 */
enum class DecodeMessageFilter {
    ALL,
    CQ,
    TO_ME,
}

/** 解码时隙展示顺序：最新时隙在前或按时间顺序最早在前。 */
enum class DecodeSortOrder {
    NEWEST_FIRST,
    OLDEST_FIRST,
}

/** SNR 信号强度分档，供两端在辅助指标中一致着色与标注。 */
enum class SnrQuality {
    STRONG,
    GOOD,
    MODERATE,
    WEAK,
    UNKNOWN,
}

/** 各筛选维度下的当前报文数量统计（不受当前筛选条件影响）。 */
data class DecodeFilterCounts(
    val all: Int = 0,
    val cq: Int = 0,
    val toMe: Int = 0,
)

/** 经过筛选与排序后的单个 FT8 时隙展示项。 */
data class FilteredFt8Slot(
    val slot: Ft8SlotRecord,
    val messages: List<Ft8Message>,
) {
    val sequenceId: Long get() = slot.sequenceId
    val slotUtcMillis: Long get() = slot.slotUtcMillis
    val formattedSlotUtc: String get() = slot.formattedSlotUtc
}

/** 经过筛选与排序后的通用文本模式（如 FT4 / JT65 / FT2）时隙分组。 */
data class FilteredTextSlot(
    val slotUtcMillis: Long,
    val formattedSlotUtc: String,
    val items: List<TextDecodeItem>,
)

/**
 * 解码页报文筛选、排序、格式化与偏好解析的共享纯逻辑，供 Android 与 iOS 共用。
 */
object DecodeMath {
    const val clockDriftWarningSec = 1.0f

    fun filterFt8Slots(
        slots: List<Ft8SlotRecord>,
        filter: DecodeMessageFilter,
        query: String,
        ownCallsign: String,
        sortOrder: DecodeSortOrder = DecodeSortOrder.NEWEST_FIRST,
        showWeakPrefix: Boolean = false,
        reception: ReceptionSession? = null,
        resolveDxccLabel: ((DxccEntity) -> String)? = null,
    ): List<FilteredFt8Slot> {
        if (slots.isEmpty()) return emptyList()
        val normalizedQuery = query.trim().uppercase()
        val ordered = when (sortOrder) {
            DecodeSortOrder.NEWEST_FIRST -> slots.sortedByDescending { it.sequenceId }
            DecodeSortOrder.OLDEST_FIRST -> slots.sortedBy { it.sequenceId }
        }
        val result = ArrayList<FilteredFt8Slot>(ordered.size)
        for (slot in ordered) {
            if (slot.messages.isEmpty()) continue
            val matched = slot.messages.filter { msg ->
                matchesFt8Filter(msg, filter, ownCallsign) &&
                    (normalizedQuery.isEmpty() || matchesFt8Query(
                        message = msg,
                        formattedText = reception?.formatMessage(msg, showWeakPrefix)
                            ?: msg.formattedText(showWeakPrefix = showWeakPrefix),
                        normalizedQuery = normalizedQuery,
                        dxccLabel = resolveDxccLabel?.let { resolver ->
                            DxccResolver.lookupFt8Message(msg, reception)?.let(resolver)
                        },
                    ))
            }
            if (matched.isNotEmpty()) {
                result += FilteredFt8Slot(slot = slot, messages = matched)
            }
        }
        return result
    }

    fun countFt8Messages(
        slots: List<Ft8SlotRecord>,
        ownCallsign: String,
    ): DecodeFilterCounts {
        var all = 0
        var cq = 0
        var toMe = 0
        for (slot in slots) {
            for (msg in slot.messages) {
                all++
                if (msg.isCq) cq++
                if (SpectrumMath.classifyMessage(msg, ownCallsign) == WaterfallMessageKind.TO_ME) toMe++
            }
        }
        return DecodeFilterCounts(all = all, cq = cq, toMe = toMe)
    }

    fun filterTextItems(
        items: List<TextDecodeItem>,
        filter: DecodeMessageFilter,
        query: String,
        ownCallsign: String,
        sortOrder: DecodeSortOrder = DecodeSortOrder.NEWEST_FIRST,
    ): List<FilteredTextSlot> {
        if (items.isEmpty()) return emptyList()
        val normalizedQuery = query.trim().uppercase()
        val matched = items.filter { item ->
            matchesTextFilter(item, filter, ownCallsign) &&
                (normalizedQuery.isEmpty() || matchesTextQuery(item, normalizedQuery))
        }
        if (matched.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<Long, MutableList<TextDecodeItem>>()
        for (item in matched) {
            grouped.getOrPut(item.slotUtcMillis) { ArrayList() }.add(item)
        }
        val entries = grouped.entries.toList()
        val ordered = when (sortOrder) {
            DecodeSortOrder.NEWEST_FIRST -> entries.sortedByDescending { it.key }
            DecodeSortOrder.OLDEST_FIRST -> entries.sortedBy { it.key }
        }
        return ordered.map { (utc, slotItems) ->
            FilteredTextSlot(
                slotUtcMillis = utc,
                formattedSlotUtc = formatUtcTime(utc),
                items = slotItems,
            )
        }
    }

    fun countTextItems(
        items: List<TextDecodeItem>,
        ownCallsign: String,
    ): DecodeFilterCounts {
        var all = 0
        var cq = 0
        var toMe = 0
        for (item in items) {
            all++
            if (isTextItemCq(item)) cq++
            if (classifyTextItem(item, ownCallsign) == WaterfallMessageKind.TO_ME) toMe++
        }
        return DecodeFilterCounts(all = all, cq = cq, toMe = toMe)
    }

    fun isTextItemCq(item: TextDecodeItem): Boolean {
        if (item.isCq) return true
        val head = item.text.trim().substringBefore(' ').uppercase()
        return head == "CQ" || head == "DE" || head == "QRZ"
    }

    fun classifyTextItem(item: TextDecodeItem, ownCallsign: String): WaterfallMessageKind {
        val my = ownCallsign.trim().uppercase()
        if (my.isNotEmpty()) {
            val from = item.callsignFrom.replace("<", "").replace(">", "").trim().uppercase()
            val to = item.callsignTo.replace("<", "").replace(">", "").trim().uppercase()
            if (from == my || to == my) return WaterfallMessageKind.TO_ME
            val tokens = item.text.uppercase().split(' ', ';', ',').map {
                it.replace("<", "").replace(">", "").trim()
            }
            if (my in tokens) return WaterfallMessageKind.TO_ME
        }
        return if (isTextItemCq(item)) WaterfallMessageKind.CQ else WaterfallMessageKind.NORMAL
    }

    fun matchesFt8Filter(
        message: Ft8Message,
        filter: DecodeMessageFilter,
        ownCallsign: String,
    ): Boolean = when (filter) {
        DecodeMessageFilter.ALL -> true
        DecodeMessageFilter.CQ -> message.isCq
        DecodeMessageFilter.TO_ME ->
            SpectrumMath.classifyMessage(message, ownCallsign) == WaterfallMessageKind.TO_ME
    }

    fun matchesTextFilter(
        item: TextDecodeItem,
        filter: DecodeMessageFilter,
        ownCallsign: String,
    ): Boolean = when (filter) {
        DecodeMessageFilter.ALL -> true
        DecodeMessageFilter.CQ -> isTextItemCq(item)
        DecodeMessageFilter.TO_ME ->
            classifyTextItem(item, ownCallsign) == WaterfallMessageKind.TO_ME
    }

    fun matchesFt8Query(
        message: Ft8Message,
        formattedText: String,
        normalizedQuery: String,
        dxccLabel: String? = null,
    ): Boolean {
        if (normalizedQuery.isEmpty()) return true
        if (formattedText.uppercase().contains(normalizedQuery)) return true
        if (message.plainCallsignFrom.uppercase().contains(normalizedQuery)) return true
        if (message.plainCallsignTo.uppercase().contains(normalizedQuery)) return true
        if (message.plainDxCallTo2.uppercase().contains(normalizedQuery)) return true
        if (message.maidenGrid.uppercase().contains(normalizedQuery)) return true
        if (message.modifier.uppercase().contains(normalizedQuery)) return true
        if (message.extraInfo.uppercase().contains(normalizedQuery)) return true
        if (!dxccLabel.isNullOrEmpty() && dxccLabel.uppercase().contains(normalizedQuery)) return true
        return false
    }

    fun matchesTextQuery(item: TextDecodeItem, normalizedQuery: String): Boolean {
        if (normalizedQuery.isEmpty()) return true
        if (item.text.uppercase().contains(normalizedQuery)) return true
        if (item.callsignFrom.uppercase().contains(normalizedQuery)) return true
        if (item.callsignTo.uppercase().contains(normalizedQuery)) return true
        return false
    }

    fun formatSnr(snr: Int): String {
        if (snr == Ft8Constants.SNR_UNKNOWN) return "--"
        val sign = if (snr >= 0) "+" else "-"
        val magnitude = abs(snr)
        val digits = if (magnitude < 10) "0$magnitude" else magnitude.toString()
        return "$sign$digits dB"
    }

    fun formatDt(timeSec: Float): String {
        if (!timeSec.isFinite()) return "--"
        val tenths = (timeSec * 10f).roundToInt()
        if (tenths == 0) return "0.0 s"
        val sign = if (tenths > 0) "+" else "-"
        val absTenths = abs(tenths)
        return "$sign${absTenths / 10}.${absTenths % 10} s"
    }

    fun formatFreqHz(freqHz: Float): String {
        if (!freqHz.isFinite() || freqHz <= 0f) return "--"
        return "${freqHz.roundToInt()} Hz"
    }

    fun formatCompactSnr(snr: Int): String {
        if (snr == Ft8Constants.SNR_UNKNOWN) return "--"
        val sign = if (snr >= 0) "+" else "-"
        val magnitude = abs(snr)
        val digits = if (magnitude < 10) "0$magnitude" else magnitude.toString()
        return "$sign$digits"
    }

    fun formatCompactDt(timeSec: Float): String {
        if (!timeSec.isFinite()) return "--"
        val tenths = (timeSec * 10f).roundToInt()
        if (tenths == 0) return "0.0"
        val sign = if (tenths > 0) "+" else "-"
        val absTenths = abs(tenths)
        return "$sign${absTenths / 10}.${absTenths % 10}"
    }

    fun formatCompactFreq(freqHz: Float): String {
        if (!freqHz.isFinite() || freqHz <= 0f) return "--"
        return freqHz.roundToInt().toString()
    }

    /** 距离当前周期结束的剩余整秒数（向上取整），供极简进度条右侧倒计时显示。 */
    fun remainingSeconds(remainingMillis: Long): Int =
        ((remainingMillis.coerceAtLeast(0L) + 999L) / 1000L).toInt()

    fun isClockDriftWarning(timeSec: Float): Boolean =
        timeSec.isFinite() && abs(timeSec) >= clockDriftWarningSec

    fun classifySnr(snr: Int): SnrQuality = when {
        snr == Ft8Constants.SNR_UNKNOWN -> SnrQuality.UNKNOWN
        snr >= 0 -> SnrQuality.STRONG
        snr >= -10 -> SnrQuality.GOOD
        snr >= -18 -> SnrQuality.MODERATE
        else -> SnrQuality.WEAK
    }

    /** 将周期毫秒格式化为可读秒数：15000 -> "15"，7500 -> "7.5"，0 -> ""。 */
    fun formatPeriodSeconds(periodMillis: Long): String {
        if (periodMillis <= 0L) return ""
        val tenths = ((periodMillis + 50L) / 100L)
        val whole = tenths / 10L
        val frac = tenths % 10L
        return if (frac == 0L) whole.toString() else "$whole.$frac"
    }

    /** 格式化已过时间：整数周期模式按整秒展示，小数周期模式（如 7.5 s）保留一位小数。 */
    fun formatElapsedSeconds(elapsedMillis: Long, periodMillis: Long): String {
        val clamped = elapsedMillis.coerceAtLeast(0L)
        val fractionalPeriod = periodMillis > 0L && (periodMillis % 1000L) != 0L
        if (!fractionalPeriod) {
            return (clamped / 1000L).toString()
        }
        val tenths = clamped / 100L
        return "${tenths / 10L}.${tenths % 10L}"
    }

    fun parseDecodeDepth(name: String?): Ft8DecodeDepth =
        Ft8DecodeDepth.entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) }
            ?: Ft8DecodeDepth.DEEP

    fun parseMessageFilter(name: String?): DecodeMessageFilter =
        DecodeMessageFilter.entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) }
            ?: DecodeMessageFilter.ALL

    fun parseSortOrder(name: String?): DecodeSortOrder =
        DecodeSortOrder.entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) }
            ?: DecodeSortOrder.NEWEST_FIRST
}
