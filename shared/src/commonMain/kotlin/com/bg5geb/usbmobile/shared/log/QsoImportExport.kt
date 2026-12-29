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
 * `.adi` 文件预检与导入选项。
 */
data class AdiImportOptions(
    /**
     * 本台期望的台站呼号（通常来自设置页「本台呼号」）。
     * 非空时检查导入记录的 `STATION_CALLSIGN`（缺失时回退检查 `OPERATOR`）：
     * 若不匹配仅产生警告统计与诊断，绝不拒绝导入。
     */
    val expectedStationCallsign: String = "",
    /** 重复条目判定规则（同时用于与数据库内已有记录去重以及导入文件内部自去重）。 */
    val duplicateRule: DuplicateMatchRule = DuplicateMatchRule(),
    /** ADI 读取选项。 */
    val readOptions: AdiReadOptions = AdiReadOptions(),
) {
    companion object {
        val DEFAULT = AdiImportOptions()
    }
}

/**
 * 导入前预检结果（不修改数据库）：提前汇报待导入条数、将自动跳过的重复条数及台站呼号不匹配警告。
 */
data class AdiImportPreview(
    val header: AdiHeader? = null,
    val totalRecordsRead: Int = 0,
    val newRecordsCount: Int = 0,
    val duplicateExistingCount: Int = 0,
    val duplicateInFileCount: Int = 0,
    val invalidCount: Int = 0,
    val stationCallsignMismatchCount: Int = 0,
    val stationCallsignMissingCount: Int = 0,
    val mismatchedStationCallsigns: Set<String> = emptySet(),
    val diagnostics: List<AdiDiagnostic> = emptyList(),
) {
    val totalDuplicateCount: Int get() = duplicateExistingCount + duplicateInFileCount
    val hasStationCallsignWarning: Boolean get() = stationCallsignMismatchCount > 0
}

/**
 * `.adi` 实际导入结果（已自动跳过重复条目，台站呼号不匹配仅记录警告而不拒绝导入）。
 */
data class AdiImportResult(
    val header: AdiHeader? = null,
    val totalRecordsRead: Int = 0,
    val importedCount: Int = 0,
    val duplicateExistingCount: Int = 0,
    val duplicateInFileCount: Int = 0,
    val invalidCount: Int = 0,
    val stationCallsignMismatchCount: Int = 0,
    val stationCallsignMissingCount: Int = 0,
    val mismatchedStationCallsigns: Set<String> = emptySet(),
    val diagnostics: List<AdiDiagnostic> = emptyList(),
) {
    val totalDuplicateCount: Int get() = duplicateExistingCount + duplicateInFileCount
    val hasStationCallsignWarning: Boolean get() = stationCallsignMismatchCount > 0
}

/** 全量导出结果元数据。 */
data class AdiExportResult(
    val recordCount: Int,
    val byteCount: Int,
)
