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

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** WGS84 近似地理坐标（度）。 */
data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
)

/**
 * 梅登黑德（Maidenhead）网格定位校验、规范化、经纬度换算及大圆距离/方位角计算。
 * 支持标准 4 / 6 / 8 / 10 字符网格（如 `PM00`、`OM89xb`、`PM00ab12`）。
 */
object MaidenheadGrid {
    private const val EARTH_MEAN_RADIUS_KM = 6371.0088

    /** 校验网格定位格式是否合法（2 / 4 / 6 / 8 / 10 字符，满足 ADIF GRIDSQUARE 字符范围）。 */
    fun isValid(grid: String?): Boolean {
        val g = grid?.trim().orEmpty()
        if (g.length !in setOf(2, 4, 6, 8, 10)) return false
        val upper = g.uppercase()
        if (upper[0] !in 'A'..'R' || upper[1] !in 'A'..'R') return false
        if (upper.length >= 4 && (upper[2] !in '0'..'9' || upper[3] !in '0'..'9')) return false
        if (upper.length >= 6 && (upper[4] !in 'A'..'X' || upper[5] !in 'A'..'X')) return false
        if (upper.length >= 8 && (upper[6] !in '0'..'9' || upper[7] !in '0'..'9')) return false
        if (upper.length >= 10 && (upper[8] !in 'A'..'X' || upper[9] !in 'A'..'X')) return false
        return true
    }

    /**
     * 按通用梅登黑德大小写规范格式化合法网格（如 `pm00ab12` -> `PM00ab12`）。
     * 非法非空字符串原样去首尾空白返回，不丢弃用户输入。
     */
    fun normalize(grid: String?): String {
        val g = grid?.trim().orEmpty()
        if (g.isEmpty() || !isValid(g)) return g
        return buildString(g.length) {
            append(g[0].uppercaseChar())
            append(g[1].uppercaseChar())
            if (g.length >= 4) {
                append(g[2])
                append(g[3])
            }
            if (g.length >= 6) {
                append(g[4].lowercaseChar())
                append(g[5].lowercaseChar())
            }
            if (g.length >= 8) {
                append(g[6])
                append(g[7])
            }
            if (g.length >= 10) {
                append(g[8].lowercaseChar())
                append(g[9].lowercaseChar())
            }
        }
    }

    /** 提取 4 位大写主网格（用于 VUCC 与已通联网格索引），不足 4 位或非法返回空串。 */
    fun grid4(grid: String?): String {
        val g = grid?.trim().orEmpty()
        if (g.length < 4 || !isValid(g)) return ""
        return g.substring(0, 4).uppercase()
    }

    /** 将梅登黑德网格转换为该网格中心点的经纬度（度）。 */
    fun toLatLon(grid: String?): GeoPoint? {
        val g = grid?.trim().orEmpty()
        if (!isValid(g)) return null
        val upper = g.uppercase()

        var lon = (upper[0] - 'A') * 20.0 - 180.0
        var lat = (upper[1] - 'A') * 10.0 - 90.0
        var lonStep = 20.0
        var latStep = 10.0

        if (upper.length >= 4) {
            lonStep /= 10.0 // 2.0 deg
            latStep /= 10.0 // 1.0 deg
            lon += (upper[2] - '0') * lonStep
            lat += (upper[3] - '0') * latStep
        }
        if (upper.length >= 6) {
            lonStep /= 24.0
            latStep /= 24.0
            lon += (upper[4] - 'A') * lonStep
            lat += (upper[5] - 'A') * latStep
        }
        if (upper.length >= 8) {
            lonStep /= 10.0
            latStep /= 10.0
            lon += (upper[6] - '0') * lonStep
            lat += (upper[7] - '0') * latStep
        }
        if (upper.length >= 10) {
            lonStep /= 24.0
            latStep /= 24.0
            lon += (upper[8] - 'A') * lonStep
            lat += (upper[9] - 'A') * latStep
        }

        return GeoPoint(
            latitude = lat + latStep * 0.5,
            longitude = lon + lonStep * 0.5,
        )
    }

    /** 由经纬度生成指定精度（4 / 6 / 8）的梅登黑德网格；越界返回 null。 */
    fun fromLatLon(latitude: Double, longitude: Double, precision: Int = 6): String? {
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        if (latitude < -90.0 || latitude > 90.0 || longitude < -180.0 || longitude > 180.0) return null
        if (precision !in setOf(4, 6, 8)) return null

        // NOTE: 极值 +180 / +90 轻微向内钳位，避免索引越界至 'S'。
        var lon = (longitude + 180.0).coerceIn(0.0, 359.999999)
        var lat = (latitude + 90.0).coerceIn(0.0, 179.999999)

        val fieldLon = floor(lon / 20.0).toInt().coerceIn(0, 17)
        val fieldLat = floor(lat / 10.0).toInt().coerceIn(0, 17)
        lon -= fieldLon * 20.0
        lat -= fieldLat * 10.0

        val sqLon = floor(lon / 2.0).toInt().coerceIn(0, 9)
        val sqLat = floor(lat / 1.0).toInt().coerceIn(0, 9)
        lon -= sqLon * 2.0
        lat -= sqLat * 1.0

        return buildString(precision) {
            append(('A'.code + fieldLon).toChar())
            append(('A'.code + fieldLat).toChar())
            append(('0'.code + sqLon).toChar())
            append(('0'.code + sqLat).toChar())
            if (precision >= 6) {
                val subLon = floor(lon / (2.0 / 24.0)).toInt().coerceIn(0, 23)
                val subLat = floor(lat / (1.0 / 24.0)).toInt().coerceIn(0, 23)
                lon -= subLon * (2.0 / 24.0)
                lat -= subLat * (1.0 / 24.0)
                append(('a'.code + subLon).toChar())
                append(('a'.code + subLat).toChar())
                if (precision >= 8) {
                    val extLon = floor(lon / (2.0 / 240.0)).toInt().coerceIn(0, 9)
                    val extLat = floor(lat / (1.0 / 240.0)).toInt().coerceIn(0, 9)
                    append(('0'.code + extLon).toChar())
                    append(('0'.code + extLat).toChar())
                }
            }
        }
    }

    /** 计算两个网格中心点之间的大圆距离（公里）。 */
    fun distanceKm(fromGrid: String?, toGrid: String?): Double? {
        val a = toLatLon(fromGrid) ?: return null
        val b = toLatLon(toGrid) ?: return null
        val lat1 = a.latitude.toRadians()
        val lat2 = b.latitude.toRadians()
        val dLat = (b.latitude - a.latitude).toRadians()
        val dLon = (b.longitude - a.longitude).toRadians()
        val sinLat = sin(dLat / 2.0)
        val sinLon = sin(dLon / 2.0)
        val h = sinLat * sinLat + cos(lat1) * cos(lat2) * sinLon * sinLon
        val c = 2.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
        return EARTH_MEAN_RADIUS_KM * c
    }

    /** 计算从本台网格指向对方网格的初始真方位角（0.0..<360.0 度）。 */
    fun bearingDegrees(fromGrid: String?, toGrid: String?): Double? {
        val a = toLatLon(fromGrid) ?: return null
        val b = toLatLon(toGrid) ?: return null
        val lat1 = a.latitude.toRadians()
        val lat2 = b.latitude.toRadians()
        val dLon = (b.longitude - a.longitude).toRadians()
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        if (x == 0.0 && y == 0.0) return 0.0
        val deg = atan2(y, x).toDegrees()
        return (deg % 360.0 + 360.0) % 360.0
    }

    private fun Double.toRadians(): Double = this * PI / 180.0
    private fun Double.toDegrees(): Double = this * 180.0 / PI
}
