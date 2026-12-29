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

package com.bg5geb.usbmobile.shared.log

import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import kotlin.math.abs

/** 呼号与网格的历史通联（B4 / 新台 / 新网格）判定结果。 */
data class WorkedStatus(
    val workedCallsign: Boolean = false,
    val workedOnBand: Boolean = false,
    val workedOnBandAndMode: Boolean = false,
    val workedGrid4: Boolean = false,
    val workedGrid4OnBand: Boolean = false,
    val workedGrid4OnBandAndMode: Boolean = false,
    val hasValidGrid: Boolean = false,
    val hasValidCallsign: Boolean = false,
    val hasBand: Boolean = false,
) {
    /** 全波段全模式首次遇到的新呼号（仅呼号有效时为真）。 */
    val isNewCallsign: Boolean get() = hasValidCallsign && !workedCallsign

    /** 当前波段首次遇到的呼号（仅呼号有效且已指定波段时为真）。 */
    val isNewBandForCallsign: Boolean get() = hasValidCallsign && hasBand && !workedOnBand

    /** 同波段同模式已通联（Worked Before / B4）。 */
    val isB4: Boolean get() = workedOnBandAndMode

    /** 全波段全模式首次遇到的 4 位主网格。 */
    val isNewGrid: Boolean get() = hasValidGrid && !workedGrid4

    /** 当前波段首次遇到的 4 位主网格（仅网格有效且已指定波段时为真）。 */
    val isNewGridOnBand: Boolean get() = hasValidGrid && hasBand && !workedGrid4OnBand
}

/**
 * 不可变内存已通联（B4）快速索引。
 * 随 SQLite 写入同步刷新，供解码列表与瀑布图在 UI 线程 O(1) 同步查询，避免阻塞界面。
 */
data class QsoWorkedIndex(
    val workedCalls: Set<String> = emptySet(),
    val workedBaseCalls: Set<String> = emptySet(),
    val workedCallBands: Set<String> = emptySet(),
    val workedBaseCallBands: Set<String> = emptySet(),
    val workedCallBandModes: Set<String> = emptySet(),
    val workedBaseCallBandModes: Set<String> = emptySet(),
    val workedGrids4: Set<String> = emptySet(),
    val workedGrid4Bands: Set<String> = emptySet(),
    val workedGrid4BandModes: Set<String> = emptySet(),
) {
    /**
     * 查询指定呼号/网格在目标波段与模式下的 B4 状态。
     * [matchBaseCallsign] 为 true 时将 `BV2/BG5GEB/P` 归并到主呼号 `BG5GEB` 判定。
     */
    fun check(
        callsign: String,
        band: String = "",
        mode: String = "",
        submode: String = "",
        gridsquare: String = "",
        matchBaseCallsign: Boolean = false,
    ): WorkedStatus {
        val normCall = QsoCallsign.normalize(callsign)
        val normBase = QsoCallsign.baseCallsign(normCall)
        val normBand = AdifBand.normalize(band)
        val effMode = AdifModeNormalizer.effectiveMode(mode, submode)
        val g4 = MaidenheadGrid.grid4(gridsquare)

        val callHit = normCall.isNotEmpty() && (
            normCall in workedCalls || (matchBaseCallsign && normBase in workedBaseCalls)
            )
        val callBandHit = normCall.isNotEmpty() && normBand.isNotEmpty() && (
            key2(normCall, normBand) in workedCallBands ||
                (matchBaseCallsign && key2(normBase, normBand) in workedBaseCallBands)
            )
        val callBandModeHit = normCall.isNotEmpty() && normBand.isNotEmpty() && effMode.isNotEmpty() && (
            key3(normCall, normBand, effMode) in workedCallBandModes ||
                (matchBaseCallsign && key3(normBase, normBand, effMode) in workedBaseCallBandModes)
            )

        val hasCall = normCall.isNotEmpty() && (QsoCallsign.isPlausible(normCall) || callHit)
        val hasBand = normBand.isNotEmpty()
        val hasGrid = g4.isNotEmpty()
        val gridHit = hasGrid && g4 in workedGrids4
        val gridBandHit = hasGrid && hasBand && key2(g4, normBand) in workedGrid4Bands
        val gridBandModeHit = hasGrid && hasBand && effMode.isNotEmpty() &&
            key3(g4, normBand, effMode) in workedGrid4BandModes

        return WorkedStatus(
            workedCallsign = callHit,
            workedOnBand = callBandHit,
            workedOnBandAndMode = callBandModeHit,
            workedGrid4 = gridHit,
            workedGrid4OnBand = gridBandHit,
            workedGrid4OnBandAndMode = gridBandModeHit,
            hasValidGrid = hasGrid,
            hasValidCallsign = hasCall,
            hasBand = hasBand,
        )
    }

    /** 针对解出的单条 [Ft8Message] 直接判定发方呼号与网格的 B4 状态。 */
    fun checkFt8Message(
        message: Ft8Message,
        band: String = "",
        mode: String = "FT8",
        matchBaseCallsign: Boolean = false,
    ): WorkedStatus = check(
        callsign = message.plainCallsignFrom,
        band = band,
        mode = mode,
        gridsquare = message.maidenGrid,
        matchBaseCallsign = matchBaseCallsign,
    )

    internal class Builder {
        private val calls = HashSet<String>()
        private val baseCalls = HashSet<String>()
        private val callBands = HashSet<String>()
        private val baseCallBands = HashSet<String>()
        private val callBandModes = HashSet<String>()
        private val baseCallBandModes = HashSet<String>()
        private val grids4 = HashSet<String>()
        private val grid4Bands = HashSet<String>()
        private val grid4BandModes = HashSet<String>()

        fun add(
            callsign: String,
            baseCallsign: String,
            band: String,
            effectiveMode: String,
            grid4: String,
        ) {
            if (callsign.isNotEmpty()) {
                calls += callsign
                if (band.isNotEmpty()) {
                    callBands += key2(callsign, band)
                    if (effectiveMode.isNotEmpty()) {
                        callBandModes += key3(callsign, band, effectiveMode)
                    }
                }
            }
            if (baseCallsign.isNotEmpty()) {
                baseCalls += baseCallsign
                if (band.isNotEmpty()) {
                    baseCallBands += key2(baseCallsign, band)
                    if (effectiveMode.isNotEmpty()) {
                        baseCallBandModes += key3(baseCallsign, band, effectiveMode)
                    }
                }
            }
            if (grid4.isNotEmpty()) {
                grids4 += grid4
                if (band.isNotEmpty()) {
                    grid4Bands += key2(grid4, band)
                    if (effectiveMode.isNotEmpty()) {
                        grid4BandModes += key3(grid4, band, effectiveMode)
                    }
                }
            }
        }

        fun build(): QsoWorkedIndex = QsoWorkedIndex(
            workedCalls = calls,
            workedBaseCalls = baseCalls,
            workedCallBands = callBands,
            workedBaseCallBands = baseCallBands,
            workedCallBandModes = callBandModes,
            workedBaseCallBandModes = baseCallBandModes,
            workedGrids4 = grids4,
            workedGrid4Bands = grid4Bands,
            workedGrid4BandModes = grid4BandModes,
        )
    }

    companion object {
        val EMPTY = QsoWorkedIndex()

        private fun key2(a: String, b: String): String = "$a\u001F$b"
        private fun key3(a: String, b: String, c: String): String = "$a\u001F$b\u001F$c"
    }
}

/**
 * 重复通联判定规则（用于导入前查重与自动去重）。
 */
data class DuplicateMatchRule(
    /** 允许的通联开始时间误差（秒，默认 ±60 秒，兼容不同软件记录起止时刻或 HHMM 截断）。 */
    val timeToleranceSeconds: Int = 60,
    /** 是否要求波段一致（若均无波段但有频率，则比较频率差在 10 kHz 以内）。 */
    val matchBand: Boolean = true,
    /** 是否要求模式一致（若仅一方带子模式且父模式相同，如 SSB 与 SSB/USB，视为一致）。 */
    val matchMode: Boolean = true,
) {
    val timeToleranceMillis: Long get() = timeToleranceSeconds.coerceAtLeast(0) * 1000L

    companion object {
        val DEFAULT = DuplicateMatchRule()
    }
}

/** QSO 重复条目比对逻辑（数据库内查重与导入文件内部去重共用）。 */
object QsoDuplicateMatcher {
    private const val FREQ_FALLBACK_TOLERANCE_HZ = 10_000L

    fun isDuplicate(
        a: QsoRecord,
        b: QsoRecord,
        rule: DuplicateMatchRule = DuplicateMatchRule(),
    ): Boolean {
        if (a.uuid.isNotEmpty() && a.uuid == b.uuid) return true

        val callA = QsoCallsign.normalize(a.callsign)
        val callB = QsoCallsign.normalize(b.callsign)
        if (callA.isEmpty() || callA != callB) return false

        val dt = abs(a.qsoStartUtcMillis - b.qsoStartUtcMillis)
        if (dt > rule.timeToleranceMillis) return false

        if (rule.matchBand && !bandsMatch(a, b)) return false
        if (rule.matchMode && !modesMatch(a, b)) return false

        return true
    }

    private fun bandsMatch(a: QsoRecord, b: QsoRecord): Boolean {
        val bandA = a.effectiveBand
        val bandB = b.effectiveBand
        if (bandA.isNotEmpty() && bandB.isNotEmpty()) {
            return bandA == bandB
        }
        if (bandA.isEmpty() && bandB.isEmpty()) {
            val fa = a.freqHz
            val fb = b.freqHz
            if (fa != null && fb != null) {
                return abs(fa - fb) <= FREQ_FALLBACK_TOLERANCE_HZ
            }
            return true
        }
        return false
    }

    private fun modesMatch(a: QsoRecord, b: QsoRecord): Boolean {
        val modeA = AdifModeNormalizer.normalize(a.mode, a.submode)
        val modeB = AdifModeNormalizer.normalize(b.mode, b.submode)
        if (modeA.effectiveMode == modeB.effectiveMode) return true
        // NOTE: 例如一方记录了 MODE=SSB（无 SUBMODE），另一方记录了 MODE=SSB + SUBMODE=USB，视为同一通联模式。
        if (modeA.mode.isNotEmpty() && modeA.mode == modeB.mode &&
            (modeA.submode.isEmpty() || modeB.submode.isEmpty())
        ) {
            return true
        }
        return false
    }
}
