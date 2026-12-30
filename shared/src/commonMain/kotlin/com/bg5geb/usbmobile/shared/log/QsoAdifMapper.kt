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

import kotlin.math.roundToLong

/**
 * [QsoRecord] 与 [AdiRecord] 之间的双向无损映射器。
 * - 读取时处理标准字段、国际字符字段（`*_INTL`）、跨午夜 `TIME_OFF` 与 `FREQ`->`BAND` 推导，
 *   并将其余全部未映射字段原样保存至 [QsoRecord.extraFields]；
 * - 写出时遵循 ADIF 3.1.5 规范与 [AdiWriteOptions.intlPolicy]，完整还原扩展字段。
 */
object QsoAdifMapper {
    private const val ONE_DAY_MILLIS = 86_400_000L
    private const val MIDNIGHT_ROLLOVER_MIN_DELTA_MILLIS = 12L * 3_600_000L
    internal const val APP_UUID_FIELD = "APP_USBMOBILE_UUID"

    private val CORE_FIELDS = setOf(
        "CALL",
        "QSO_DATE",
        "TIME_ON",
        "QSO_DATE_OFF",
        "TIME_OFF",
        "FREQ",
        "FREQ_RX",
        "BAND",
        "BAND_RX",
        "MODE",
        "SUBMODE",
        "RST_SENT",
        "RST_RCVD",
        "GRIDSQUARE",
        "MY_GRIDSQUARE",
        "STATION_CALLSIGN",
        "OPERATOR",
        "TX_PWR",
        "NAME",
        "NAME_INTL",
        "QTH",
        "QTH_INTL",
        "COUNTRY",
        "COUNTRY_INTL",
        "DXCC",
        "CQZ",
        "ITUZ",
        "STATE",
        "MY_RIG",
        "MY_RIG_INTL",
        "MY_ANTENNA",
        "MY_ANTENNA_INTL",
        "RIG",
        "RIG_INTL",
        "COMMENT",
        "COMMENT_INTL",
        "NOTES",
        "NOTES_INTL",
        "POTA_REF",
        "MY_POTA_REF",
        "SOTA_REF",
        "MY_SOTA_REF",
        "IOTA",
        "CONTEST_ID",
        "STX",
        "SRX",
        "PROP_MODE",
        "SAT_NAME",
        APP_UUID_FIELD,
    )

    /**
     * 将单条 [AdiRecord] 转换为规范化 [QsoRecord]。
     * 若缺少呼号或通联日期时间非法，向 [diagnostics] 写入错误诊断并返回 null。
     */
    fun fromAdiRecord(
        record: AdiRecord,
        recordIndex: Int? = null,
        diagnostics: MutableList<AdiDiagnostic>? = null,
    ): QsoRecord? {
        val rawCall = record.get("CALL")?.trim().orEmpty()
        if (QsoCallsign.normalize(rawCall).isEmpty()) {
            diagnostics?.add(
                AdiDiagnostic(
                    severity = AdiDiagnosticSeverity.ERROR,
                    code = AdiDiagnosticCode.MISSING_CALLSIGN,
                    recordIndex = recordIndex,
                    fieldName = "CALL",
                )
            )
            return null
        }

        val rawDate = record.get("QSO_DATE")?.trim()
        val rawTime = record.get("TIME_ON")?.trim()
        val startUtc = AdifDateTime.toEpochMillis(rawDate, rawTime)
        if (startUtc == null) {
            diagnostics?.add(
                AdiDiagnostic(
                    severity = AdiDiagnosticSeverity.ERROR,
                    code = AdiDiagnosticCode.INVALID_QSO_DATETIME,
                    recordIndex = recordIndex,
                    fieldName = if (AdifDateTime.isValidDate(rawDate)) "TIME_ON" else "QSO_DATE",
                    detail = "${rawDate.orEmpty()} ${rawTime.orEmpty()}".trim(),
                )
            )
            return null
        }

        val endUtc = parseEndUtcMillis(
            startUtcMillis = startUtc,
            startDate = rawDate!!,
            rawDateOff = record.get("QSO_DATE_OFF"),
            rawTimeOff = record.get("TIME_OFF"),
        )

        val freqHz = AdifFrequency.parseMhzToHz(record.get("FREQ"))
        val freqRxHz = AdifFrequency.parseMhzToHz(record.get("FREQ_RX"))
        val modePair = AdifModeNormalizer.normalize(record.get("MODE"), record.get("SUBMODE"))

        val preservedTwins = ArrayList<AdiField>()
        val name = readIntlPair(record, "NAME", "NAME_INTL", preservedTwins)
        val qth = readIntlPair(record, "QTH", "QTH_INTL", preservedTwins)
        val country = readIntlPair(record, "COUNTRY", "COUNTRY_INTL", preservedTwins)
        val myRig = readIntlPair(record, "MY_RIG", "MY_RIG_INTL", preservedTwins)
        val myAntenna = readIntlPair(record, "MY_ANTENNA", "MY_ANTENNA_INTL", preservedTwins)
        val rig = readIntlPair(record, "RIG", "RIG_INTL", preservedTwins)
        val comment = readIntlPair(record, "COMMENT", "COMMENT_INTL", preservedTwins)
        val notes = readIntlPair(record, "NOTES", "NOTES_INTL", preservedTwins)

        val extraFields = ArrayList<AdiField>()
        for (field in record.fields) {
            if (field.normalizedName !in CORE_FIELDS) {
                extraFields += AdiField(field.normalizedName, field.value, field.normalizedDataType)
            }
        }
        // NOTE: 若源文件同时提供了不同的 ASCII 与 *_INTL 值（如 NAME 与 NAME_INTL），把未被主字段承接的一侧保留在 extraFields。
        extraFields.addAll(preservedTwins)

        return QsoRecord(
            uuid = record.get(APP_UUID_FIELD)?.trim().orEmpty(),
            callsign = rawCall,
            qsoStartUtcMillis = startUtc,
            qsoEndUtcMillis = endUtc,
            freqHz = freqHz,
            freqRxHz = freqRxHz,
            band = record.get("BAND").orEmpty(),
            bandRx = record.get("BAND_RX").orEmpty(),
            mode = modePair.mode,
            submode = modePair.submode,
            rstSent = record.get("RST_SENT").orEmpty(),
            rstRcvd = record.get("RST_RCVD").orEmpty(),
            gridsquare = record.get("GRIDSQUARE").orEmpty(),
            myGridsquare = record.get("MY_GRIDSQUARE").orEmpty(),
            stationCallsign = record.get("STATION_CALLSIGN").orEmpty(),
            operatorCallsign = record.get("OPERATOR").orEmpty(),
            txPowerWatts = parsePowerWatts(record.get("TX_PWR")),
            name = name,
            qth = qth,
            country = country,
            dxcc = parseOptionalInt(record.get("DXCC")),
            cqZone = parseOptionalInt(record.get("CQZ")),
            ituZone = parseOptionalInt(record.get("ITUZ")),
            state = record.get("STATE").orEmpty(),
            myRig = myRig,
            myAntenna = myAntenna,
            rig = rig,
            comment = comment,
            notes = notes,
            potaRef = record.get("POTA_REF").orEmpty(),
            myPotaRef = record.get("MY_POTA_REF").orEmpty(),
            sotaRef = record.get("SOTA_REF").orEmpty(),
            mySotaRef = record.get("MY_SOTA_REF").orEmpty(),
            iota = record.get("IOTA").orEmpty(),
            contestId = record.get("CONTEST_ID").orEmpty(),
            stx = record.get("STX").orEmpty(),
            srx = record.get("SRX").orEmpty(),
            propMode = record.get("PROP_MODE").orEmpty(),
            satName = record.get("SAT_NAME").orEmpty(),
            extraFields = extraFields,
        ).normalized()
    }

    /** 将 [QsoRecord] 转换为标准有序的 [AdiRecord]。 */
    fun toAdiRecord(
        qso: QsoRecord,
        options: AdiWriteOptions = AdiWriteOptions(),
    ): AdiRecord {
        val norm = qso.normalized()
        val fields = ArrayList<AdiField>(24 + norm.extraFields.size)
        val emittedNames = HashSet<String>(32)

        fun emit(name: String, value: String?) {
            val v = value ?: return
            if (v.isEmpty()) return
            fields += AdiField(name, v)
            emittedNames += name
        }

        fun emitText(baseName: String, intlName: String, value: String) {
            if (value.isEmpty()) {
                // NOTE: 主字段为空时同时屏蔽伴生 ASCII/INTL 扩展字段，防止用户清空内容后导出时复活旧值。
                emittedNames += baseName
                emittedNames += intlName
                return
            }
            val targetName = when (options.intlPolicy) {
                AdiIntlPolicy.STANDARD_INTL -> if (isPureAsciiPrintable(value)) baseName else intlName
                AdiIntlPolicy.RAW_UTF8 -> baseName
            }
            emit(targetName, value)
        }

        emit("CALL", norm.callsign)
        emit("QSO_DATE", norm.qsoDate)
        emit("TIME_ON", norm.timeOn)
        norm.qsoEndUtcMillis?.let {
            emit("QSO_DATE_OFF", AdifDateTime.formatDate(it))
            emit("TIME_OFF", AdifDateTime.formatTime(it))
        }
        emit("BAND", norm.effectiveBand)
        emit("FREQ", norm.freqMhzString)
        emit("BAND_RX", norm.effectiveBandRx)
        emit("FREQ_RX", norm.freqRxMhzString)
        emit("MODE", norm.mode)
        emit("SUBMODE", norm.submode)
        emit("RST_SENT", norm.rstSent)
        emit("RST_RCVD", norm.rstRcvd)
        emit("GRIDSQUARE", norm.gridsquare)
        emit("MY_GRIDSQUARE", norm.myGridsquare)
        emit("STATION_CALLSIGN", norm.stationCallsign)
        emit("OPERATOR", norm.operatorCallsign)
        norm.txPowerWatts?.let { emit("TX_PWR", formatPowerWatts(it)) }

        emitText("NAME", "NAME_INTL", norm.name)
        emitText("QTH", "QTH_INTL", norm.qth)
        emitText("COUNTRY", "COUNTRY_INTL", norm.country)
        norm.dxcc?.let { emit("DXCC", it.toString()) }
        norm.cqZone?.let { emit("CQZ", it.toString()) }
        norm.ituZone?.let { emit("ITUZ", it.toString()) }
        emit("STATE", norm.state)
        emitText("MY_RIG", "MY_RIG_INTL", norm.myRig)
        emitText("MY_ANTENNA", "MY_ANTENNA_INTL", norm.myAntenna)
        emitText("RIG", "RIG_INTL", norm.rig)
        emitText("COMMENT", "COMMENT_INTL", norm.comment)
        emitText("NOTES", "NOTES_INTL", norm.notes)

        emit("POTA_REF", norm.potaRef)
        emit("MY_POTA_REF", norm.myPotaRef)
        emit("SOTA_REF", norm.sotaRef)
        emit("MY_SOTA_REF", norm.mySotaRef)
        emit("IOTA", norm.iota)
        emit("CONTEST_ID", norm.contestId)
        emit("STX", norm.stx)
        emit("SRX", norm.srx)
        emit("PROP_MODE", norm.propMode)
        emit("SAT_NAME", norm.satName)
        if (options.includeAppUuid) {
            emit(APP_UUID_FIELD, norm.uuid)
        } else {
            emittedNames += APP_UUID_FIELD
        }

        // 追加所有未冲突且语法合法的扩展字段（含保留的 ASCII/INTL 伴生值及第三方 QSL/LoTW/APP_* 标签）
        for (extra in norm.extraFields) {
            val key = extra.normalizedName
            val type = extra.normalizedDataType
            if (!AdiField.isValidName(key) || key in emittedNames) continue
            if (type != null && !AdiField.isValidDataType(type)) continue
            fields += AdiField(key, extra.value, type)
        }

        return AdiRecord(fields)
    }

    private fun readIntlPair(
        record: AdiRecord,
        baseName: String,
        intlName: String,
        preserved: MutableList<AdiField>,
    ): String {
        val base = record.get(baseName)?.trim().orEmpty()
        val intl = record.get(intlName)?.trim().orEmpty()
        if (intl.isNotEmpty()) {
            if (base.isNotEmpty() && base != intl) {
                preserved += AdiField(baseName, base)
            }
            return intl
        }
        return base
    }

    private fun parseEndUtcMillis(
        startUtcMillis: Long,
        startDate: String,
        rawDateOff: String?,
        rawTimeOff: String?,
    ): Long? {
        val dateOff = rawDateOff?.trim().orEmpty()
        val timeOff = rawTimeOff?.trim().orEmpty()
        if (dateOff.isEmpty() && timeOff.isEmpty()) return null

        if (dateOff.isNotEmpty() && timeOff.isNotEmpty()) {
            return AdifDateTime.toEpochMillis(dateOff, timeOff)
        }
        if (timeOff.isNotEmpty()) {
            val sameDay = AdifDateTime.toEpochMillis(startDate, timeOff) ?: return null
            if (sameDay >= startUtcMillis) return sameDay
            // NOTE: 部分工具仅写 TIME_OFF 省略 QSO_DATE_OFF；仅当倒挂跨度 >= 12 小时才按跨 UTC 午夜顺延次日，
            // 避免将 HHMM 分钟截断或小幅时钟偏差误判为近 24 小时的跨日通联。
            return if (startUtcMillis - sameDay >= MIDNIGHT_ROLLOVER_MIN_DELTA_MILLIS) {
                sameDay + ONE_DAY_MILLIS
            } else {
                null
            }
        }
        return null
    }

    private fun parsePowerWatts(raw: String?): Double? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val stripped = clean.removeSuffix("W").removeSuffix("w").trim()
        val value = stripped.toDoubleOrNull() ?: return null
        return value.takeIf { it.isFinite() && it >= 0.0 }
    }

    private fun formatPowerWatts(watts: Double): String {
        if (!watts.isFinite() || watts < 0.0) return ""
        val scaled = (watts * 100.0).roundToLong()
        val whole = scaled / 100L
        val frac = (scaled % 100L).toInt()
        return when {
            frac == 0 -> whole.toString()
            frac % 10 == 0 -> "$whole.${frac / 10}"
            else -> "$whole.${frac.toString().padStart(2, '0')}"
        }
    }

    private fun parseOptionalInt(raw: String?): Int? =
        raw?.trim()?.toIntOrNull()?.takeIf { it >= 0 }

    private fun isPureAsciiPrintable(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            val ok = (code in 0x20..0x7E) || ch == '\r' || ch == '\n' || ch == '\t'
            if (!ok) return false
        }
        return true
    }
}
