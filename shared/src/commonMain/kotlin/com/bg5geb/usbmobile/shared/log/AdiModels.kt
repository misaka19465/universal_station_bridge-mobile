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

/** ADIF 单条字段（`<NAME:LENGTH[:TYPE]>VALUE`）。字段名统一规范为大写。 */
data class AdiField(
    val name: String,
    val value: String,
    val dataType: String? = null,
) {
    val normalizedName: String
        get() = name.trim().uppercase()

    val normalizedDataType: String?
        get() = dataType?.trim()?.uppercase()?.ifEmpty { null }

    companion object {
        /** 校验 ADIF 字段名语法（首字符为 A-Z 或 '_'，其余仅允许 A-Z / 0-9 / '_' / '-'）。 */
        fun isValidName(name: String): Boolean {
            if (name.isEmpty()) return false
            for (ch in name) {
                val ok = (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '_' || ch == '-'
                if (!ok) return false
            }
            return name[0] in 'A'..'Z' || name[0] == '_'
        }

        /** 校验 ADIF 数据类型标识符语法（非空 ASCII 字母或数字）。 */
        fun isValidDataType(dataType: String): Boolean =
            dataType.isNotEmpty() && dataType.all { it in 'A'..'Z' || it in '0'..'9' }
    }
}

/** ADIF 文件头（位于 `<EOH>` 之前的说明文本与头字段）。 */
data class AdiHeader(
    val preamble: String = "",
    val fields: List<AdiField> = emptyList(),
) {
    fun get(name: String): String? {
        val target = name.trim().uppercase()
        return fields.lastOrNull { it.normalizedName == target }?.value
    }

    val adifVersion: String? get() = get("ADIF_VER")
    val programId: String? get() = get("PROGRAMID")
    val programVersion: String? get() = get("PROGRAMVERSION")
    val createdTimestamp: String? get() = get("CREATED_TIMESTAMP")
}

/** ADIF 单条 QSO 记录（由 `<EOR>` 结束的一组字段，按读取顺序保留全部字段）。 */
data class AdiRecord(
    val fields: List<AdiField>,
) {
    /** 返回最后一个同名字段的值（忽略大小写），无匹配返回 null。 */
    fun get(name: String): String? {
        val target = name.trim().uppercase()
        return fields.lastOrNull { it.normalizedName == target }?.value
    }

    /** 返回全部同名字段（忽略大小写）。 */
    fun getAll(name: String): List<AdiField> {
        val target = name.trim().uppercase()
        return fields.filter { it.normalizedName == target }
    }

    /** 转换为大写键名映射；若存在重复字段名，后者覆盖前者。 */
    fun asMap(): Map<String, String> {
        val map = LinkedHashMap<String, String>(fields.size)
        for (field in fields) {
            map[field.normalizedName] = field.value
        }
        return map
    }
}

/** ADI 解析与导入诊断级别。 */
enum class AdiDiagnosticSeverity {
    INFO,
    WARNING,
    ERROR,
}

/** 机器可读的 ADI 解析 / 导入诊断码，供界面按多语言文案渲染。 */
enum class AdiDiagnosticCode {
    UNTERMINATED_TAG,
    INVALID_TAG,
    TRUNCATED_VALUE,
    UTF8_CHAR_LENGTH_FALLBACK,
    INVALID_ENCODING_FALLBACK,
    DUPLICATE_FIELD,
    UNEXPECTED_EOH,
    UNTERMINATED_RECORD,
    MISSING_HEADER_END,
    MISSING_CALLSIGN,
    INVALID_QSO_DATETIME,
    STATION_CALLSIGN_MISMATCH,
    STATION_CALLSIGN_MISSING,
    DUPLICATE_QSO_SKIPPED,
}

/** 单条 ADI 解析或导入诊断信息。 */
data class AdiDiagnostic(
    val severity: AdiDiagnosticSeverity,
    val code: AdiDiagnosticCode,
    val byteOffset: Int = -1,
    val line: Int = -1,
    val recordIndex: Int? = null,
    val fieldName: String? = null,
    val detail: String = "",
)

/** 完整解析后的 ADI 文档。 */
data class AdiDocument(
    val header: AdiHeader? = null,
    val records: List<AdiRecord> = emptyList(),
    val diagnostics: List<AdiDiagnostic> = emptyList(),
)

/** ADI 字段长度计数策略。 */
enum class AdiLengthMode {
    /** ADIF 3.1.x / WSJT-X 规范：按 UTF-8 字节长度计数（推荐默认）。 */
    UTF8_BYTES,
    /** 兼容部分按 Unicode 字符数计数的第三方工具。 */
    CHAR_COUNT,
}

/** 非 ASCII 文本（如中文姓名、QTH、备注）写出策略。 */
enum class AdiIntlPolicy {
    /**
     * 标准兼容模式（默认）：纯 ASCII 写入基础字段（如 `COMMENT`、`QTH`），
     * 含非 ASCII 文本时写入对应 `*_INTL` 字段（如 `COMMENT_INTL`、`QTH_INTL`）。
     */
    STANDARD_INTL,
    /** 直接以 UTF-8 写入基础字段（适用于不识别 `*_INTL` 的旧版软件）。 */
    RAW_UTF8,
}

/** ADI 读取选项。 */
data class AdiReadOptions(
    /** 遇到未以 `<EOR>` 结尾的尾部残缺记录时是否仍输出该记录（默认跳过以避免残缺数据）。 */
    val includeUnterminatedRecord: Boolean = false,
) {
    companion object {
        val DEFAULT = AdiReadOptions()
    }
}

/** ADI 写出选项。 */
data class AdiWriteOptions(
    val adifVersion: String = ADIF_SPEC_VERSION,
    val programId: String = DEFAULT_PROGRAM_ID,
    val programVersion: String = "",
    val preamble: String = DEFAULT_PREAMBLE,
    val includeHeader: Boolean = true,
    val createdTimestampUtcMillis: Long? = null,
    val lengthMode: AdiLengthMode = AdiLengthMode.UTF8_BYTES,
    val intlPolicy: AdiIntlPolicy = AdiIntlPolicy.STANDARD_INTL,
    val lineSeparator: String = "\r\n",
    val fieldSeparator: String = " ",
    /** 是否在导出记录中附带 `APP_USBMOBILE_UUID`，便于跨设备导回与精确去重。 */
    val includeAppUuid: Boolean = true,
) {
    companion object {
        const val ADIF_SPEC_VERSION = "3.1.5"
        const val DEFAULT_PROGRAM_ID = "USB Mobile"
        const val DEFAULT_PREAMBLE = "ADIF Export from USB Mobile"
        val DEFAULT = AdiWriteOptions()
    }
}
