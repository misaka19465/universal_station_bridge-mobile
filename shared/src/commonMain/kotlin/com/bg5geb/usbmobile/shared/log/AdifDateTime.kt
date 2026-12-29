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

/**
 * 纯 Kotlin 公共层 UTC 日历与 ADIF 日期时间（`YYYYMMDD` / `HHMMSS` / `HHMM`）换算工具。
 * 采用 Howard Hinnant 的整除日历算法，在 Android 与 iOS 上零外部日期库依赖且全闰年精确。
 */
object AdifDateTime {
    private const val SECONDS_PER_DAY = 86_400L
    private const val MILLIS_PER_SECOND = 1_000L

    data class UtcParts(
        val year: Int,
        val month: Int,
        val day: Int,
        val hour: Int,
        val minute: Int,
        val second: Int,
    ) {
        val qsoDate: String
            get() = "${fourDigits(year)}${twoDigits(month)}${twoDigits(day)}"

        val timeOn: String
            get() = "${twoDigits(hour)}${twoDigits(minute)}${twoDigits(second)}"

        val createdTimestamp: String
            get() = "$qsoDate $timeOn"

        val isoUtc: String
            get() = "${fourDigits(year)}-${twoDigits(month)}-${twoDigits(day)} ${twoDigits(hour)}:${twoDigits(minute)}:${twoDigits(second)}"
    }

    /** 校验公历日期字符串（ADIF `YYYYMMDD`，要求真实存在的公历日期）。 */
    fun isValidDate(date: String?): Boolean {
        val d = date?.trim().orEmpty()
        if (d.length != 8 || !d.all { it in '0'..'9' }) return false
        val year = d.substring(0, 4).toInt()
        val month = d.substring(4, 6).toInt()
        val day = d.substring(6, 8).toInt()
        if (year < 1900 || month !in 1..12) return false
        return day in 1..daysInMonth(year, month)
    }

    /** 校验 ADIF UTC 时间字符串（支持 `HHMMSS` 或 4 位 `HHMM`）。 */
    fun isValidTime(time: String?): Boolean {
        val t = time?.trim().orEmpty()
        if ((t.length != 4 && t.length != 6) || !t.all { it in '0'..'9' }) return false
        val hour = t.substring(0, 2).toInt()
        val minute = t.substring(2, 4).toInt()
        val second = if (t.length == 6) t.substring(4, 6).toInt() else 0
        return hour in 0..23 && minute in 0..59 && second in 0..59
    }

    /** 将合法的 `HHMM` 或 `HHMMSS` 规范为 6 位 `HHMMSS`；非法返回 null。 */
    fun normalizeTime(time: String?): String? {
        val t = time?.trim().orEmpty()
        if (!isValidTime(t)) return null
        return if (t.length == 4) "${t}00" else t
    }

    /** 将 ADIF `QSO_DATE`（YYYYMMDD）与 `TIME_ON`（HHMMSS 或 HHMM）解析为 UTC 毫秒时间戳。 */
    fun toEpochMillis(date: String?, time: String?): Long? {
        val d = date?.trim().orEmpty()
        val normalizedTime = normalizeTime(time) ?: return null
        if (!isValidDate(d)) return null
        val year = d.substring(0, 4).toInt()
        val month = d.substring(4, 6).toInt()
        val day = d.substring(6, 8).toInt()
        val hour = normalizedTime.substring(0, 2).toInt()
        val minute = normalizedTime.substring(2, 4).toInt()
        val second = normalizedTime.substring(4, 6).toInt()
        val epochDays = daysFromCivil(year, month, day)
        val totalSeconds = epochDays * SECONDS_PER_DAY + hour * 3600L + minute * 60L + second
        return totalSeconds * MILLIS_PER_SECOND
    }

    /** 将 UTC 毫秒时间戳拆解为精确公历 UTC 字段（向下取整到整秒）。 */
    fun fromEpochMillis(epochMillis: Long): UtcParts {
        val totalSeconds = epochMillis.floorDiv(MILLIS_PER_SECOND)
        val epochDays = totalSeconds.floorDiv(SECONDS_PER_DAY)
        val secondsOfDay = totalSeconds.mod(SECONDS_PER_DAY).toInt()
        val (year, month, day) = civilFromDays(epochDays)
        val hour = secondsOfDay / 3600
        val minute = (secondsOfDay % 3600) / 60
        val second = secondsOfDay % 60
        return UtcParts(year, month, day, hour, minute, second)
    }

    fun formatDate(epochMillis: Long): String = fromEpochMillis(epochMillis).qsoDate

    fun formatTime(epochMillis: Long): String = fromEpochMillis(epochMillis).timeOn

    fun formatCreatedTimestamp(epochMillis: Long): String = fromEpochMillis(epochMillis).createdTimestamp

    /** 将毫秒时间戳向下对齐至整秒，与 ADIF 秒级时间精度保持一致。 */
    fun truncateToSecond(epochMillis: Long): Long =
        epochMillis.floorDiv(MILLIS_PER_SECOND) * MILLIS_PER_SECOND

    fun isLeapYear(year: Int): Boolean =
        (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)

    fun daysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if (isLeapYear(year)) 29 else 28
        else -> 0
    }

    /** Howard Hinnant `days_from_civil`：返回相对 1970-01-01 的天数。 */
    internal fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = (year - if (month <= 2) 1 else 0).toLong()
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val m = month.toLong()
        val doy = (153 * (m + if (m > 2) -3 else 9) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    /** Howard Hinnant `civil_from_days`：由相对 1970-01-01 的天数还原 `(year, month, day)`。 */
    internal fun civilFromDays(epochDays: Long): Triple<Int, Int, Int> {
        val z = epochDays + 719_468
        val era = (if (z >= 0) z else z - 146_096) / 146_097
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (mp + if (mp < 10) 3 else -9).toInt()
        val year = (y + if (m <= 2) 1 else 0).toInt()
        return Triple(year, m, d)
    }

    private fun twoDigits(value: Int): String = value.toString().padStart(2, '0')
    private fun fourDigits(value: Int): String = value.toString().padStart(4, '0')
}
