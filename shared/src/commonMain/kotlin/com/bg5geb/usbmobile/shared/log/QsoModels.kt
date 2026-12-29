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

import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import kotlin.math.abs

/**
 * 单条通联日志记录（QSO）。
 * 结构化覆盖业余无线电核心 ADIF 字段，并通过 [extraFields] 无损保留其余扩展或第三方 ADIF 标签。
 */
data class QsoRecord(
    /** 本地 SQLite 自增主键；尚未入库的草稿为 0L。 */
    val id: Long = 0L,
    /** 稳定唯一标识（UUIDv4 字符串）；入库时若留空则自动生成。 */
    val uuid: String = "",
    /** 对方呼号（规范化大写，如 `JA1ABC`、`BV2/BG5GEB`）。 */
    val callsign: String,
    /** 通联开始 UTC 毫秒时间戳（ADIF `QSO_DATE` + `TIME_ON`，整秒精度）。 */
    val qsoStartUtcMillis: Long,
    /** 通联结束 UTC 毫秒时间戳（可选，对应 `QSO_DATE_OFF` + `TIME_OFF`）。 */
    val qsoEndUtcMillis: Long? = null,
    /** 发射频率（整数 Hz，对应 ADIF `FREQ`）。 */
    val freqHz: Long? = null,
    /** 接收频率（整数 Hz，异频通联时使用，对应 ADIF `FREQ_RX`）。 */
    val freqRxHz: Long? = null,
    /** ADIF 标准波段名（小写，如 `20m`、`40m`；留空时自动由 [freqHz] 推导）。 */
    val band: String = "",
    /** 接收波段名（对应 ADIF `BAND_RX`）。 */
    val bandRx: String = "",
    /** ADIF 主模式（大写，如 `FT8`、`MFSK`、`SSB`、`CW`）。 */
    val mode: String = "",
    /** ADIF 子模式（大写，如 `FT4`、`USB`、`LSB`、`JS8`、`PSK31`）。 */
    val submode: String = "",
    /** 本台发出的信号报告（如 `-12`、`+03`、`599`、`59`）。 */
    val rstSent: String = "",
    /** 本台收到的信号报告（如 `-08`、`599`、`59`）。 */
    val rstRcvd: String = "",
    /** 对方梅登黑德网格（对应 `GRIDSQUARE`）。 */
    val gridsquare: String = "",
    /** 本台梅登黑德网格（对应 `MY_GRIDSQUARE`）。 */
    val myGridsquare: String = "",
    /** 本台呼号（对应 `STATION_CALLSIGN`）。 */
    val stationCallsign: String = "",
    /** 操作员呼号（对应 `OPERATOR`）。 */
    val operatorCallsign: String = "",
    /** 发射功率（瓦特 W，对应 `TX_PWR`）。 */
    val txPowerWatts: Double? = null,
    /** 对方姓名（`NAME` / `NAME_INTL`）。 */
    val name: String = "",
    /** 对方通联地点（`QTH` / `QTH_INTL`）。 */
    val qth: String = "",
    /** 对方国家或地区（`COUNTRY` / `COUNTRY_INTL`）。 */
    val country: String = "",
    /** DXCC 实体编号（`DXCC`）。 */
    val dxcc: Int? = null,
    /** CQ 分区（`CQZ`）。 */
    val cqZone: Int? = null,
    /** ITU 分区（`ITUZ`）。 */
    val ituZone: Int? = null,
    /** 州或省代码（`STATE`）。 */
    val state: String = "",
    /** 本台电台型号（`MY_RIG` / `MY_RIG_INTL`）。 */
    val myRig: String = "",
    /** 本台天线（`MY_ANTENNA` / `MY_ANTENNA_INTL`）。 */
    val myAntenna: String = "",
    /** 对方设备（`RIG` / `RIG_INTL`）。 */
    val rig: String = "",
    /** 简短备注（`COMMENT` / `COMMENT_INTL`）。 */
    val comment: String = "",
    /** 详细笔记（`NOTES` / `NOTES_INTL`）。 */
    val notes: String = "",
    /** 户外/竞赛参考号（POTA / SOTA / IOTA / Contest）。 */
    val potaRef: String = "",
    val myPotaRef: String = "",
    val sotaRef: String = "",
    val mySotaRef: String = "",
    val iota: String = "",
    val contestId: String = "",
    val stx: String = "",
    val srx: String = "",
    /** 传播模式与卫星名称（`PROP_MODE` / `SAT_NAME`）。 */
    val propMode: String = "",
    val satName: String = "",
    /** 未结构化映射的其余 ADIF 字段（有序保留，实现导入导出 100% 无损）。 */
    val extraFields: List<AdiField> = emptyList(),
    /** 本地数据库记录创建时间（UTC 毫秒）。 */
    val createdAtUtcMillis: Long = 0L,
    /** 本地数据库记录最后更新时间（UTC 毫秒）。 */
    val updatedAtUtcMillis: Long = 0L,
) {
    val qsoDate: String get() = AdifDateTime.formatDate(qsoStartUtcMillis)
    val timeOn: String get() = AdifDateTime.formatTime(qsoStartUtcMillis)
    val qsoDateOff: String? get() = qsoEndUtcMillis?.let { AdifDateTime.formatDate(it) }
    val timeOff: String? get() = qsoEndUtcMillis?.let { AdifDateTime.formatTime(it) }

    val effectiveMode: String
        get() = AdifModeNormalizer.effectiveMode(mode, submode)

    val effectiveBand: String
        get() = AdifBand.normalize(band).ifEmpty {
            freqHz?.let { AdifBand.fromFreqHz(it)?.adifName }.orEmpty()
        }

    val effectiveBandRx: String
        get() = AdifBand.normalize(bandRx).ifEmpty {
            freqRxHz?.let { AdifBand.fromFreqHz(it)?.adifName }.orEmpty()
        }

    val adifBand: AdifBand?
        get() = AdifBand.parse(effectiveBand)

    val freqMhzString: String?
        get() = freqHz?.takeIf { it > 0L }?.let { AdifFrequency.formatHzToMhz(it) }

    val freqRxMhzString: String?
        get() = freqRxHz?.takeIf { it > 0L }?.let { AdifFrequency.formatHzToMhz(it) }

    /** 提取不含便携/异地前后缀的核心基础呼号（如 `BV2/BG5GEB/P` -> `BG5GEB`）。 */
    val baseCallsign: String
        get() = QsoCallsign.baseCallsign(callsign)

    /** 4 位大写主网格（如 `PM00`），供 VUCC 与已通联网格检索使用。 */
    val grid4: String
        get() = MaidenheadGrid.grid4(gridsquare)

    /** 从本台网格到对方网格的大圆距离（公里），任一网格无效时返回 null。 */
    val distanceKm: Double?
        get() = MaidenheadGrid.distanceKm(myGridsquare, gridsquare)

    /** 从本台网格指向对方网格的初始真方位角（0..360 度），任一网格无效时返回 null。 */
    val bearingDegrees: Double?
        get() = MaidenheadGrid.bearingDegrees(myGridsquare, gridsquare)

    /** 按字段名（忽略大小写）查询扩展 ADIF 字段值。 */
    fun extraField(name: String): String? {
        val target = name.trim().uppercase()
        return extraFields.lastOrNull { it.normalizedName == target }?.value
    }

    /** 规范化全部呼号、波段、模式、网格与时间戳精度（不修改 id/uuid/审计时间）。 */
    fun normalized(): QsoRecord {
        val normMode = AdifModeNormalizer.normalize(mode, submode)
        val normBand = AdifBand.normalize(band).ifEmpty {
            freqHz?.let { AdifBand.fromFreqHz(it)?.adifName }.orEmpty()
        }
        val normBandRx = AdifBand.normalize(bandRx).ifEmpty {
            freqRxHz?.let { AdifBand.fromFreqHz(it)?.adifName }.orEmpty()
        }
        val normExtra = extraFields.mapNotNull { field ->
            val key = field.normalizedName
            if (key.isEmpty()) null else AdiField(key, field.value, field.normalizedDataType)
        }
        return copy(
            callsign = QsoCallsign.normalize(callsign),
            qsoStartUtcMillis = AdifDateTime.truncateToSecond(qsoStartUtcMillis),
            qsoEndUtcMillis = qsoEndUtcMillis?.let { AdifDateTime.truncateToSecond(it) },
            band = normBand,
            bandRx = normBandRx,
            mode = normMode.mode,
            submode = normMode.submode,
            rstSent = rstSent.trim(),
            rstRcvd = rstRcvd.trim(),
            gridsquare = MaidenheadGrid.normalize(gridsquare),
            myGridsquare = MaidenheadGrid.normalize(myGridsquare),
            stationCallsign = QsoCallsign.normalize(stationCallsign),
            operatorCallsign = QsoCallsign.normalize(operatorCallsign),
            name = name.trim(),
            qth = qth.trim(),
            country = country.trim(),
            state = state.trim().uppercase(),
            myRig = myRig.trim(),
            myAntenna = myAntenna.trim(),
            rig = rig.trim(),
            comment = comment.trim(),
            notes = notes.trim(),
            potaRef = potaRef.trim().uppercase(),
            myPotaRef = myPotaRef.trim().uppercase(),
            sotaRef = sotaRef.trim().uppercase(),
            mySotaRef = mySotaRef.trim().uppercase(),
            iota = iota.trim().uppercase(),
            contestId = contestId.trim().uppercase(),
            stx = stx.trim(),
            srx = srx.trim(),
            propMode = propMode.trim().uppercase(),
            satName = satName.trim().uppercase(),
            extraFields = normExtra,
        )
    }
}

/** 业余无线电呼号规范化、校验与复合呼号拆解工具。 */
object QsoCallsign {
    private val STD_CALL_REGEX = Regex("(?:[A-Z0-9]?[A-Z0-9][0-9]|3DA0|3X[A-Z][0-9])[A-Z]{1,4}")
    private val CALL_CHARS_REGEX = Regex("[A-Z0-9]+(?:/[A-Z0-9]+)*")

    fun normalize(callsign: String?): String =
        callsign?.trim()?.uppercase()?.removeSurrounding("<", ">")?.trim().orEmpty()

    /** 基础合法性校验：允许标准与斜杠复合呼号（至少 2 字符，含字母或数字）。 */
    fun isPlausible(callsign: String?): Boolean {
        val clean = normalize(callsign)
        if (clean.length !in 2..32) return false
        if (!CALL_CHARS_REGEX.matches(clean)) return false
        return clean.any { it in 'A'..'Z' } && clean.any { it in '0'..'9' }
    }

    /**
     * 从复合呼号中提取主呼号（如 `BV2/BG5GEB/P` -> `BG5GEB`，`VP2E/BG5GEB` -> `BG5GEB`，`BG5GEB/QRP` -> `BG5GEB`）。
     */
    fun baseCallsign(callsign: String?): String {
        val clean = normalize(callsign)
        if (!clean.contains('/')) return clean
        val parts = clean.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return clean
        val candidates = parts.filter { part ->
            part.length >= 3 && part.any { it in 'A'..'Z' } && part.any { it in '0'..'9' }
        }
        // NOTE: 部分以字母结尾的 DXCC 前缀（如 VP2E、VK9X、KH8S、C6A）同样满足标准呼号格式，
        // 在全部匹配段中优先取最长者可正确落到主呼号。
        val stdMatches = candidates.filter { STD_CALL_REGEX.matches(it) }
        if (stdMatches.isNotEmpty()) return stdMatches.maxBy { it.length }
        if (candidates.isNotEmpty()) return candidates.maxBy { it.length }
        return parts.maxBy { it.length }
    }
}

/** QSO 入库校验错误码。 */
enum class QsoValidationError {
    EMPTY_CALLSIGN,
    INVALID_CALLSIGN,
    INVALID_START_TIME,
    END_BEFORE_START,
    EMPTY_MODE,
    INVALID_FREQ,
    INVALID_FREQ_RX,
    INVALID_GRIDSQUARE,
    INVALID_MY_GRIDSQUARE,
    INVALID_TX_POWER,
    INVALID_EXTRA_FIELD,
}

/** QSO 入库校验规则。 */
object QsoValidation {
    // 1900-01-01T00:00:00Z .. 2199-12-31T23:59:59Z
    private const val MIN_VALID_UTC_MS = -2_208_988_800_000L
    private const val MAX_VALID_UTC_MS = 7_258_118_399_000L

    fun validate(record: QsoRecord): List<QsoValidationError> {
        val norm = record.normalized()
        val errors = ArrayList<QsoValidationError>()

        if (norm.callsign.isEmpty()) {
            errors += QsoValidationError.EMPTY_CALLSIGN
        } else if (!QsoCallsign.isPlausible(norm.callsign)) {
            errors += QsoValidationError.INVALID_CALLSIGN
        }

        if (norm.qsoStartUtcMillis !in MIN_VALID_UTC_MS..MAX_VALID_UTC_MS) {
            errors += QsoValidationError.INVALID_START_TIME
        }

        val end = norm.qsoEndUtcMillis
        if (end != null && end < norm.qsoStartUtcMillis) {
            errors += QsoValidationError.END_BEFORE_START
        }

        if (norm.mode.isEmpty()) {
            errors += QsoValidationError.EMPTY_MODE
        }

        val f = norm.freqHz
        if (f != null && f <= 0L) {
            errors += QsoValidationError.INVALID_FREQ
        }

        val fRx = norm.freqRxHz
        if (fRx != null && fRx <= 0L) {
            errors += QsoValidationError.INVALID_FREQ_RX
        }

        if (norm.gridsquare.isNotEmpty() && !MaidenheadGrid.isValid(norm.gridsquare)) {
            errors += QsoValidationError.INVALID_GRIDSQUARE
        }

        if (norm.myGridsquare.isNotEmpty() && !MaidenheadGrid.isValid(norm.myGridsquare)) {
            errors += QsoValidationError.INVALID_MY_GRIDSQUARE
        }

        val pwr = norm.txPowerWatts
        if (pwr != null && (!pwr.isFinite() || pwr < 0.0)) {
            errors += QsoValidationError.INVALID_TX_POWER
        }

        val hasInvalidExtra = record.extraFields.any { field ->
            val name = field.normalizedName
            val type = field.normalizedDataType
            !AdiField.isValidName(name) || (type != null && !AdiField.isValidDataType(type))
        }
        if (hasInvalidExtra) {
            errors += QsoValidationError.INVALID_EXTRA_FIELD
        }

        return errors
    }
}

/** 通联日志内核错误分类，供 Android / iOS 统一处理与提示。 */
enum class QsoLogErrorCode {
    VALIDATION_FAILED,
    NOT_FOUND,
    STORAGE_ERROR,
    IO_ERROR,
    CLOSED,
}

/** 通联日志操作异常。 */
class QsoLogException(
    val code: QsoLogErrorCode,
    val validationErrors: List<QsoValidationError> = emptyList(),
    message: String = code.name,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * 常用通联记录草稿构造器，便于数字模式（FT8 等）与手动记录统一生成规范化 [QsoRecord]。
 */
object QsoDraftBuilder {
    /** 将 FT8 整数 dB 信号报告格式化为标准 ADIF 报告（如 `-12`、`+03`）。 */
    fun formatFt8Report(snrDb: Int): String {
        if (snrDb == Ft8Constants.SNR_UNKNOWN || snrDb == Ft8Constants.REPORT_NONE) return ""
        val sign = if (snrDb >= 0) "+" else "-"
        val mag = abs(snrDb)
        val digits = if (mag < 10) "0$mag" else mag.toString()
        return "$sign$digits"
    }

    /**
     * 构造 FT8 通联记录草稿。
     * 当 [dialFreqHz] 为正时自动叠加 [audioOffsetHz] 计算实际射频频点并推导波段。
     *
     * TODO: 接入电台频率内核后，[dialFreqHz] 与 [band] 必须取自 `RadioFrequencySession` 的
     * 权威实测/回退频率（`RigFrequencyState.effectiveFreqHz` 或 `frequencyAt(qsoStartUtcMillis)`），
     * 以忠实记录电台上的实际频率，而非用户手动选择的 `selectedFreqHz`。
     */
    fun forFt8(
        remoteCallsign: String,
        qsoStartUtcMillis: Long,
        qsoEndUtcMillis: Long? = null,
        ownCallsign: String = "",
        myGrid: String = "",
        remoteGrid: String = "",
        rstSentDb: Int = Ft8Constants.REPORT_NONE,
        rstRcvdDb: Int = Ft8Constants.REPORT_NONE,
        dialFreqHz: Long? = null,
        audioOffsetHz: Int = 0,
        band: String = "",
        radioName: RadioName? = null,
        txPowerWatts: Double? = null,
        comment: String = "",
    ): QsoRecord {
        val rfFreqHz = dialFreqHz?.takeIf { it > 0L }?.let { dial ->
            (dial + audioOffsetHz.toLong()).takeIf { it > 0L }
        }
        return QsoRecord(
            callsign = remoteCallsign,
            qsoStartUtcMillis = qsoStartUtcMillis,
            qsoEndUtcMillis = qsoEndUtcMillis,
            freqHz = rfFreqHz,
            band = band,
            mode = "FT8",
            rstSent = formatFt8Report(rstSentDb),
            rstRcvd = formatFt8Report(rstRcvdDb),
            gridsquare = remoteGrid,
            myGridsquare = myGrid,
            stationCallsign = ownCallsign,
            operatorCallsign = ownCallsign,
            txPowerWatts = txPowerWatts,
            myRig = radioName?.designation.orEmpty(),
            comment = comment,
        ).normalized()
    }

    /** 构造最小必填字段的通联记录草稿（便于 Swift 等不支持 Kotlin 默认参数的调用方使用）。 */
    fun minimal(
        remoteCallsign: String,
        mode: String,
        qsoStartUtcMillis: Long,
    ): QsoRecord = QsoRecord(
        callsign = remoteCallsign,
        mode = mode,
        qsoStartUtcMillis = qsoStartUtcMillis,
    ).normalized()

    /**
     * 构造通用模式（CW / SSB / FT4 / FM / RTTY 等）通联记录草稿。
     *
     * TODO: 接入电台频率内核后，[freqHz] 与 [band] 必须取自 `RigFrequencyState.effectiveFreqHz`
     * （或 `RadioFrequencySession.frequencyAt(qsoStartUtcMillis)`），忠实反映电台实际频率而非手动选频值。
     */
    fun forMode(
        remoteCallsign: String,
        mode: String,
        qsoStartUtcMillis: Long,
        submode: String = "",
        qsoEndUtcMillis: Long? = null,
        freqHz: Long? = null,
        band: String = "",
        rstSent: String = "",
        rstRcvd: String = "",
        remoteGrid: String = "",
        ownCallsign: String = "",
        myGrid: String = "",
        radioName: RadioName? = null,
        txPowerWatts: Double? = null,
        comment: String = "",
    ): QsoRecord = QsoRecord(
        callsign = remoteCallsign,
        qsoStartUtcMillis = qsoStartUtcMillis,
        qsoEndUtcMillis = qsoEndUtcMillis,
        freqHz = freqHz,
        band = band,
        mode = mode,
        submode = submode,
        rstSent = rstSent,
        rstRcvd = rstRcvd,
        gridsquare = remoteGrid,
        myGridsquare = myGrid,
        stationCallsign = ownCallsign,
        operatorCallsign = ownCallsign,
        txPowerWatts = txPowerWatts,
        myRig = radioName?.designation.orEmpty(),
        comment = comment,
    ).normalized()
}
