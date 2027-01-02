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
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.log.AdifModeNormalizer
import com.bg5geb.usbmobile.shared.log.MaidenheadGrid
import com.bg5geb.usbmobile.shared.log.QsoCallsign
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.DecodeColorRule.*

/** 整条解码记录共用前景色和背景色，空颜色沿用系统样式。删除线只穿过报文正文。 */
data class DecodeHighlight(
    val entity: DxccEntity?,
    val textRgb: Int? = null,
    val backgroundRgb: Int? = null,
    val markerRgb: Int? = null,
    val bold: Boolean = false,
    val strike: Boolean = false,
)

/**
 * 同一批解码结果共用的标色上下文。日志未就绪时传 null，避免把所有台误报为新台。
 * 文字按报文类型选择，背景按发方在日志中的通联状态选择。
 */
class DecodeHighlighter(
    private val colors: DecodeColors,
    private val dark: Boolean,
    private val ownCallsign: String,
    private val worked: QsoWorkedIndex?,
    private val rig: RigFrequencyState,
    mode: String,
) {
    private val effectiveMode = AdifModeNormalizer.effectiveMode(mode)

    fun ft8(message: Ft8Message, slotUtcMillis: Long, reception: ReceptionSession?): DecodeHighlight =
        highlight(
            kind = SpectrumMath.classifyMessage(message, ownCallsign),
            sender = reception?.resolveSenderCallsign(message) ?: message.plainCallsignFrom,
            grid = message.maidenGrid.ifBlank { message.extraInfo.substringAfterLast(' ') },
            lastWord = message.extraInfo.substringAfterLast(' '),
            slotUtcMillis = slotUtcMillis,
        )

    fun text(item: TextDecodeItem): DecodeHighlight {
        val last = item.text.trimEnd().substringAfterLast(' ')
        return highlight(
            kind = DecodeMath.classifyTextItem(item, ownCallsign),
            sender = item.callsignFrom,
            grid = last,
            lastWord = last,
            slotUtcMillis = item.slotUtcMillis,
        )
    }

    internal fun priority(message: Ft8Message, call: String, utc: Long, dx: String): TapPriority {
        val kind = SpectrumMath.classifyMessage(message, ownCallsign)
        if (kind == WaterfallMessageKind.TO_ME) return TapPriority.MINE
        if (call == dx) return TapPriority.DX
        val last = message.extraInfo.substringAfterLast(' ')
        val signOff = last == "73" || last == "RR73"
        val cq = kind == WaterfallMessageKind.CQ
        val grid = message.maidenGrid.ifBlank { last }
        // NOTE: B4 可以不画底色。新网格等已启用的判据仍优先，不能从最终的色值推断通联状态。
        val rule = worked?.let { status(it, call, DxccResolver.lookup(call), grid, utc) }
        val marked = rule != null && rule != WORKED &&
            (cq || signOff && colors.signOffAsCq || colors.enabled(STANDARD) || colors.markStandard)
        return when {
            marked && cq -> TapPriority.MARKED_CQ
            marked && signOff -> TapPriority.MARKED_SIGN_OFF
            marked -> TapPriority.MARKED_OTHER
            rule == WORKED -> if (cq || signOff) TapPriority.WORKED_CQ else TapPriority.WORKED_OTHER
            cq -> TapPriority.CQ
            else -> TapPriority.OTHER
        }
    }

    private fun highlight(
        kind: WaterfallMessageKind,
        sender: String,
        grid: String,
        lastWord: String,
        slotUtcMillis: Long,
    ): DecodeHighlight {
        val call = QsoCallsign.normalize(sender)
        val entity = DxccResolver.lookup(call)
        val valid = QsoCallsign.isPlausible(call) && call != "R73" &&
            !(call.length == 4 && MaidenheadGrid.isValid(call))
        val type = when {
            kind == WaterfallMessageKind.TO_ME -> MY_CALL
            kind == WaterfallMessageKind.CQ -> CQ
            !valid -> return DecodeHighlight(entity)
            colors.signOffAsCq && (lastWord == "73" || lastWord == "RR73") -> CQ
            else -> STANDARD
        }
        val markerOnly = type == STANDARD && !colors.enabled(STANDARD)
        if (markerOnly && !colors.markStandard) return DecodeHighlight(entity)
        val status = if (valid && worked != null) {
            status(worked, call, entity, grid, slotUtcMillis)
        } else null
        val statusColor = status?.takeIf(colors::enabled)?.let { colors.rgb(it, dark) }
        if (markerOnly) return DecodeHighlight(entity, markerRgb = statusColor)

        val text = if (colors.enabled(type)) colors.rgb(type, dark) else null
        val invert = colors.invertColors && text != null
        return DecodeHighlight(
            entity = entity,
            textRgb = if (invert) statusColor ?: (if (dark) 0x19232D else 0xFFFFFF) else text,
            backgroundRgb = if (invert) text else statusColor,
            bold = status != null && status != WORKED,
            strike = status == WORKED && colors.strikeWorked,
        )
    }

    private fun status(
        index: QsoWorkedIndex,
        call: String,
        entity: DxccEntity?,
        grid: String,
        slotUtcMillis: Long,
    ): DecodeColorRule? {
        // TODO: 接收引擎为每个时隙保存有效波段后，直接读取该快照。缺失历史时不能用换频后的波段填补断连空档。
        val band = if (rig.history.isEmpty()) rig.effectiveBandName else rig.frequencyAt(slotUtcMillis)?.bandName.orEmpty()
        val all = index.all
        val here = index.bandMode(band, effectiveMode)

        fun <T> first(
            value: T?,
            global: Set<T>,
            local: Set<T>?,
            newRule: DecodeColorRule,
            bandRule: DecodeColorRule,
        ): DecodeColorRule? = when {
            value == null -> null
            value !in global -> newRule.takeIf(colors::enabled)
            band.isNotEmpty() && effectiveMode.isNotEmpty() && local?.contains(value) != true ->
                bandRule.takeIf(colors::enabled)
            else -> null
        }

        // NOTE: JTDX 按判据而非按范围排序，例如本波段新 DXCC 优先于全局新网格。
        if (entity != null) {
            first(entity.cqZone, all.cqZones, here?.cqZones, NEW_CQ_ZONE, BAND_CQ_ZONE)?.let { return it }
            first(entity.ituZone, all.ituZones, here?.ituZones, NEW_ITU_ZONE, BAND_ITU_ZONE)?.let { return it }
            first(entity.code, all.entities, here?.entities, NEW_DXCC, BAND_DXCC)?.let { return it }
        }
        if (colors.enabled(NEW_GRID) || colors.enabled(BAND_GRID)) {
            val square = MaidenheadGrid.grid4(grid).takeUnless { it.isEmpty() || it == "RR73" }
            first(square, all.grids, here?.grids, NEW_GRID, BAND_GRID)?.let { return it }
        }
        if (colors.enabled(NEW_PREFIX) || colors.enabled(BAND_PREFIX)) {
            val prefix = QsoWorkedIndex.callsignPrefix(call)
            first(prefix, all.prefixes, here?.prefixes, NEW_PREFIX, BAND_PREFIX)?.let { return it }
        }
        return first(call, all.calls, here?.calls, NEW_CALL, BAND_CALL)
            ?: WORKED.takeIf { here?.calls?.contains(call) == true }
    }
}
