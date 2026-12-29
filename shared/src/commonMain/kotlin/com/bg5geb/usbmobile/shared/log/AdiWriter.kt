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

import com.bg5geb.usbmobile.shared.AppVersion

/**
 * 符合 ADIF 3.1.5 规范的 `.adi` 写出器。
 * 支持按文档整包写出与按记录增量写出，默认使用 UTF-8 字节计数与 CRLF 换行。
 */
object AdiWriter {
    /** 将完整 [AdiDocument] 编码为 UTF-8 字节数组。 */
    fun writeBytes(document: AdiDocument, options: AdiWriteOptions = AdiWriteOptions()): ByteArray =
        writeString(document, options).encodeToByteArray()

    /** 将完整 [AdiDocument] 编码为文本字符串。 */
    fun writeString(document: AdiDocument, options: AdiWriteOptions = AdiWriteOptions()): String {
        val sb = StringBuilder(document.records.size * 256 + 256)
        if (options.includeHeader) {
            val header = document.header ?: defaultHeader(options)
            appendHeader(sb, header, options)
        }
        for (record in document.records) {
            appendRecord(sb, record, options)
        }
        return sb.toString()
    }

    /** 构造默认应用导出文件头。 */
    fun defaultHeader(options: AdiWriteOptions = AdiWriteOptions()): AdiHeader {
        val fields = ArrayList<AdiField>(4)
        if (options.adifVersion.isNotBlank()) {
            fields += AdiField("ADIF_VER", options.adifVersion.trim())
        }
        options.createdTimestampUtcMillis?.let { utc ->
            fields += AdiField("CREATED_TIMESTAMP", AdifDateTime.formatCreatedTimestamp(utc))
        }
        if (options.programId.isNotBlank()) {
            fields += AdiField("PROGRAMID", options.programId.trim())
        }
        val version = options.programVersion.trim().ifEmpty { AppVersion.prefix }
        if (version.isNotEmpty()) {
            fields += AdiField("PROGRAMVERSION", version)
        }
        return AdiHeader(preamble = options.preamble, fields = fields)
    }

    /** 向 [out] 追加 ADIF 文件头与 `<EOH>`。 */
    fun appendHeader(out: Appendable, header: AdiHeader, options: AdiWriteOptions = AdiWriteOptions()) {
        val nl = options.lineSeparator
        val preamble = header.preamble.trimEnd('\r', '\n')
        if (preamble.isNotEmpty()) {
            // NOTE: ADIF 3.1.5 规定首字符为 '<' 表示无文件头；若说明文本以 '<' 开头则前置空格，避免严格解析器误判。
            if (preamble.startsWith('<')) out.append(' ')
            out.append(preamble)
            out.append(nl)
        } else {
            // NOTE: 空说明文本时前置换行，确保带文件头的 .adi 首字符不为 '<'。
            out.append(nl)
        }
        for (field in header.fields) {
            appendField(out, field, options.lengthMode)
            out.append(nl)
        }
        out.append("<EOH>")
        out.append(nl)
    }

    /** 向 [out] 追加单条 ADIF 记录与 `<EOR>`。 */
    fun appendRecord(out: Appendable, record: AdiRecord, options: AdiWriteOptions = AdiWriteOptions()) {
        if (record.fields.isEmpty()) return
        for (field in record.fields) {
            appendField(out, field, options.lengthMode)
            out.append(options.fieldSeparator)
        }
        out.append("<EOR>")
        out.append(options.lineSeparator)
    }

    /** 格式化单个字段标签及内容：`<NAME:L>` 或 `<NAME:L:T>` 后紧跟值。 */
    fun appendField(out: Appendable, field: AdiField, lengthMode: AdiLengthMode = AdiLengthMode.UTF8_BYTES) {
        val name = field.normalizedName
        require(AdiField.isValidName(name)) { "Invalid ADIF field name: $name" }
        val length = when (lengthMode) {
            AdiLengthMode.UTF8_BYTES -> field.value.encodeToByteArray().size
            AdiLengthMode.CHAR_COUNT -> field.value.length
        }
        val type = field.normalizedDataType
        if (type != null) {
            require(AdiField.isValidDataType(type)) { "Invalid ADIF data type: $type" }
        }
        out.append('<')
        out.append(name)
        out.append(':')
        out.append(length.toString())
        if (type != null) {
            out.append(':')
            out.append(type)
        }
        out.append('>')
        out.append(field.value)
    }

    /** 紧凑序列化扩展字段列表，供 SQLite `extra_adif` 列无损保存。 */
    internal fun encodeFieldSequence(fields: List<AdiField>): String {
        if (fields.isEmpty()) return ""
        val sb = StringBuilder(fields.size * 24)
        for (field in fields) {
            appendField(sb, field, AdiLengthMode.UTF8_BYTES)
        }
        return sb.toString()
    }
}
