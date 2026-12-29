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

/** 日志列表排序方式。 */
enum class QsoSortOrder {
    NEWEST_FIRST,
    OLDEST_FIRST,
    CALLSIGN_ASC,
    FREQ_ASC,
}

/** 日志分页检索筛选条件。 */
data class QsoFilter(
    /** 关键词模糊检索（匹配呼号、网格、姓名、QTH、国家、备注、笔记、POTA/SOTA/IOTA/竞赛名）。 */
    val searchQuery: String = "",
    /** 精确呼号筛选（忽略大小写）。 */
    val callsign: String? = null,
    /** 波段筛选（如 `20m`、`40m`，忽略大小写）。 */
    val band: String? = null,
    /** 模式筛选（同时匹配主模式与子模式，如 `FT8`、`FT4`、`SSB`、`USB`、`CW`）。 */
    val mode: String? = null,
    /** 本台呼号筛选（对应 `STATION_CALLSIGN`）。 */
    val stationCallsign: String? = null,
    /** 对方网格前缀筛选（如 `PM00`）。 */
    val gridPrefix: String? = null,
    /** 起始 UTC 毫秒（含）。 */
    val startUtcMillis: Long? = null,
    /** 结束 UTC 毫秒（含）。 */
    val endUtcMillis: Long? = null,
    val sortOrder: QsoSortOrder = QsoSortOrder.NEWEST_FIRST,
) {
    companion object {
        val ALL = QsoFilter()
    }
}

/** 分页查询结果。 */
data class QsoPage(
    val items: List<QsoRecord>,
    val totalCount: Int,
    val offset: Int,
    val limit: Int,
) {
    val hasMore: Boolean get() = offset + items.size < totalCount
}

/** 本地统一日志库的统计汇总。 */
data class QsoStats(
    val totalQsos: Int = 0,
    val uniqueCallsigns: Int = 0,
    val uniqueGrids4: Int = 0,
    val uniqueDxcc: Int = 0,
    val countByBand: Map<String, Int> = emptyMap(),
    val countByMode: Map<String, Int> = emptyMap(),
    val earliestQsoUtcMillis: Long? = null,
    val latestQsoUtcMillis: Long? = null,
)
