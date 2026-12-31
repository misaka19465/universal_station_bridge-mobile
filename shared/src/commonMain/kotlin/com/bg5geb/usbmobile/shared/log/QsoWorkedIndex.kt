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

import com.bg5geb.usbmobile.shared.dxcc.DxccResolver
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

/** 同一统计范围内的通联记录。集合只在后台构建索引时写入。 */
internal class WorkedValues {
    val calls = HashSet<String>()
    val baseCalls = HashSet<String>()
    val grids = HashSet<String>()
    val prefixes = HashSet<String>()
    val entities = HashSet<Int>()
    val cqZones = HashSet<Int>()
    val ituZones = HashSet<Int>()

    fun matches(call: String, base: String?) = call in calls || (base != null && base in baseCalls)
}

/** 随日志变更刷新的通联快照。按波段和模式分组，多个集合复用呼号和网格字符串。 */
class QsoWorkedIndex private constructor(
    internal val all: WorkedValues,
    private val bands: Map<String, WorkedValues>,
    private val bandModes: Map<Pair<String, String>, WorkedValues>,
) {
    internal fun bandMode(band: String, mode: String): WorkedValues? = bandModes[band to mode]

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
        val normBase = if (matchBaseCallsign) QsoCallsign.baseCallsign(normCall) else null
        val normBand = AdifBand.normalize(band)
        val onBand = bands[normBand]
        val onBandMode = bandMode(normBand, AdifModeNormalizer.effectiveMode(mode, submode))
        val g4 = MaidenheadGrid.grid4(gridsquare)
        val callHit = all.matches(normCall, normBase)
        return WorkedStatus(
            workedCallsign = callHit,
            workedOnBand = onBand?.matches(normCall, normBase) == true,
            workedOnBandAndMode = onBandMode?.matches(normCall, normBase) == true,
            workedGrid4 = g4 in all.grids,
            workedGrid4OnBand = onBand?.grids?.contains(g4) == true,
            workedGrid4OnBandAndMode = onBandMode?.grids?.contains(g4) == true,
            hasValidGrid = g4.isNotEmpty(),
            hasValidCallsign = callHit || QsoCallsign.isPlausible(normCall),
            hasBand = normBand.isNotEmpty(),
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
        private val all = WorkedValues()
        private val bands = mutableMapOf<String, WorkedValues>()
        private val bandModes = mutableMapOf<Pair<String, String>, WorkedValues>()

        fun add(
            callsign: String,
            baseCallsign: String,
            band: String,
            effectiveMode: String,
            grid4: String,
            dxcc: Int?,
            cqZone: Int?,
            ituZone: Int?,
        ) {
            // NOTE: ADIF 中的分区可能比实体默认值更精确。缺字段时才按呼号离线推导。
            val entity = if (dxcc == null) DxccResolver.lookup(callsign) else DxccResolver.byCode(dxcc)
            val code = (dxcc ?: entity?.code)?.takeIf { it > 0 }
            val cq = cqZone?.takeIf { it in 1..40 } ?: entity?.cqZone
            val itu = ituZone?.takeIf { it in 1..90 } ?: entity?.ituZone
            val prefix = callsignPrefix(callsign)

            fun WorkedValues.record() {
                if (callsign.isNotEmpty()) calls += callsign
                if (baseCallsign.isNotEmpty()) baseCalls += baseCallsign
                if (grid4.isNotEmpty()) grids += grid4
                if (prefix != null) prefixes += prefix
                if (code != null) entities += code
                if (cq != null) cqZones += cq
                if (itu != null) ituZones += itu
            }

            all.record()
            if (band.isNotEmpty()) {
                bands.getOrPut(band, ::WorkedValues).record()
                if (effectiveMode.isNotEmpty()) {
                    bandModes.getOrPut(band to effectiveMode, ::WorkedValues).record()
                }
            }
        }

        fun build(): QsoWorkedIndex = QsoWorkedIndex(all, bands, bandModes)
    }

    companion object {
        val EMPTY = Builder().build()
        private val prefixPattern = Regex("^[2-9]?[A-Z]{1,2}[0-9]{1,4}")

        /** JTDX 的呼号前缀包含分区数字，和 DXCC 实体的主前缀是两种不同的判据。 */
        internal fun callsignPrefix(call: String): String? {
            if ('/' !in call) return prefixPattern.find(call)?.value
            val parts = call.split('/')
            val location = parts.filter { prefixPattern.containsMatchIn(it) }.minByOrNull { it.length }
                ?: return null
            val prefix = prefixPattern.find(location)?.value ?: return null
            val region = parts.last().toIntOrNull()
            return if (region == null) prefix else prefix.dropLast(1) + region
        }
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
