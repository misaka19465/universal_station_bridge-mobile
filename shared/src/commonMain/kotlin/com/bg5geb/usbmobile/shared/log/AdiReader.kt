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
 * 容错型 ADIF 3.1.5 `.adi` 文件解析器。
 *
 * 特性：
 * - 完整处理 UTF-8 BOM、可选文件头（`<EOH>`）、大小写不敏感标签、标签间注释与值内 `<`/`>` 字符；
 * - 优先按标准 UTF-8 字节长度切分字段，当第三方日志按字符数计数非 ASCII 内容时自动回退并记录诊断；
 * - 对遗留 ISO-8859-1 非法 UTF-8 字节序列自动降级解码而非丢弃或崩溃；
 * - 提供流式回调 [parseStreaming]，便于大文件直接分批导入数据库。
 */
object AdiReader {
    fun parse(text: String, options: AdiReadOptions = AdiReadOptions()): AdiDocument =
        parse(text.encodeToByteArray(), options)

    fun parse(bytes: ByteArray, options: AdiReadOptions = AdiReadOptions()): AdiDocument {
        var header: AdiHeader? = null
        val records = ArrayList<AdiRecord>()
        val diagnostics = parseStreaming(
            bytes = bytes,
            options = options,
            onHeader = { header = it },
            onRecord = { records += it },
        )
        return AdiDocument(header = header, records = records, diagnostics = diagnostics)
    }

    /**
     * 单遍顺序解析 `.adi` 字节流，边解析边通过回调输出文件头与记录，返回全部诊断信息。
     */
    fun parseStreaming(
        bytes: ByteArray,
        options: AdiReadOptions = AdiReadOptions(),
        onHeader: (AdiHeader) -> Unit = {},
        onRecord: (AdiRecord) -> Unit = {},
    ): List<AdiDiagnostic> {
        val diagnostics = ArrayList<AdiDiagnostic>()
        if (bytes.isEmpty()) return diagnostics

        var pos = 0
        var line = 1

        // 跳过 UTF-8 BOM (EF BB BF)
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            pos = 3
        }

        val preambleBytes = ByteBuilder()
        var capturingPreamble = true
        var seenHeaderEnd = false
        var seenAnyRecord = false
        var recordCount = 0

        val currentFields = ArrayList<AdiField>()
        val currentFieldNames = HashSet<String>()

        while (pos < bytes.size) {
            // 扫描直到下一个 '<'
            val nextLt = indexOfByte(bytes, '<'.code.toByte(), pos)
            if (nextLt == -1) {
                if (capturingPreamble) {
                    preambleBytes.append(bytes, pos, bytes.size)
                }
                line += countNewlines(bytes, pos, bytes.size)
                pos = bytes.size
                break
            }

            if (capturingPreamble && nextLt > pos) {
                preambleBytes.append(bytes, pos, nextLt)
            }
            line += countNewlines(bytes, pos, nextLt)
            pos = nextLt

            val tagStart = pos
            val tagLine = line
            val tagEnd = indexOfByte(bytes, '>'.code.toByte(), pos + 1)
            if (tagEnd == -1) {
                diagnostics += AdiDiagnostic(
                    severity = AdiDiagnosticSeverity.WARNING,
                    code = AdiDiagnosticCode.UNTERMINATED_TAG,
                    byteOffset = tagStart,
                    line = tagLine,
                    recordIndex = if (seenHeaderEnd || seenAnyRecord) recordCount else null,
                )
                break
            }

            // NOTE: 若 '<' 与 '>' 之间出现另一个 '<'，说明前者并非标签起点；仅消费到下一个 '<'，防止吞掉紧随其后的合法标签。
            val innerLt = indexOfByte(bytes, '<'.code.toByte(), tagStart + 1)
            if (innerLt != -1 && innerLt < tagEnd) {
                if (capturingPreamble && currentFields.isEmpty()) {
                    preambleBytes.append(bytes, tagStart, innerLt)
                } else {
                    diagnostics += AdiDiagnostic(
                        severity = AdiDiagnosticSeverity.WARNING,
                        code = AdiDiagnosticCode.INVALID_TAG,
                        byteOffset = tagStart,
                        line = tagLine,
                        recordIndex = if (seenHeaderEnd || seenAnyRecord) recordCount else null,
                        detail = decodeIso88591(bytes, tagStart, innerLt).take(64),
                    )
                }
                line += countNewlines(bytes, tagStart, innerLt)
                pos = innerLt
                continue
            }

            val parsedTag = parseTagToken(bytes, tagStart + 1, tagEnd)
            val afterTag = tagEnd + 1
            val tagLines = countNewlines(bytes, tagStart, afterTag)

            when (parsedTag) {
                ParsedTag.Eoh -> {
                    line += tagLines
                    pos = afterTag
                    if (!seenHeaderEnd && !seenAnyRecord) {
                        val header = AdiHeader(
                            preamble = decodeTextWithFallback(
                                bytes = preambleBytes.toByteArray(),
                                offset = 0,
                                line = 1,
                                recordIndex = null,
                                fieldName = null,
                                diagnostics = diagnostics,
                            ).trim(),
                            fields = currentFields.toList(),
                        )
                        currentFields.clear()
                        currentFieldNames.clear()
                        capturingPreamble = false
                        seenHeaderEnd = true
                        onHeader(header)
                    } else {
                        diagnostics += AdiDiagnostic(
                            severity = AdiDiagnosticSeverity.WARNING,
                            code = AdiDiagnosticCode.UNEXPECTED_EOH,
                            byteOffset = tagStart,
                            line = tagLine,
                            recordIndex = recordCount,
                        )
                    }
                }

                ParsedTag.Eor -> {
                    line += tagLines
                    pos = afterTag
                    capturingPreamble = false
                    if (currentFields.isNotEmpty()) {
                        val record = AdiRecord(currentFields.toList())
                        currentFields.clear()
                        currentFieldNames.clear()
                        seenAnyRecord = true
                        recordCount++
                        onRecord(record)
                    }
                }

                is ParsedTag.Field -> {
                    capturingPreamble = false
                    line += tagLines
                    val valueStart = afterTag
                    val currentRecIdx = if (seenHeaderEnd || seenAnyRecord) recordCount else null
                    val slice = extractFieldValue(
                        bytes = bytes,
                        valueStart = valueStart,
                        declaredLength = parsedTag.length,
                        line = line,
                        recordIndex = currentRecIdx,
                        fieldName = parsedTag.name,
                        diagnostics = diagnostics,
                    )
                    line += countNewlines(bytes, valueStart, slice.nextPos)
                    pos = slice.nextPos

                    if (!currentFieldNames.add(parsedTag.name)) {
                        diagnostics += AdiDiagnostic(
                            severity = AdiDiagnosticSeverity.INFO,
                            code = AdiDiagnosticCode.DUPLICATE_FIELD,
                            byteOffset = tagStart,
                            line = tagLine,
                            recordIndex = currentRecIdx,
                            fieldName = parsedTag.name,
                        )
                    }
                    currentFields += AdiField(
                        name = parsedTag.name,
                        value = slice.value,
                        dataType = parsedTag.dataType,
                    )
                }

                ParsedTag.Invalid -> {
                    // NOTE: 文件头说明文字里偶尔包含 `<email>` 或 `<Tool>` 等尖括号文本，未出现任何字段前原样归入 preamble。
                    if (capturingPreamble && currentFields.isEmpty()) {
                        preambleBytes.append(bytes, tagStart, afterTag)
                    } else {
                        diagnostics += AdiDiagnostic(
                            severity = AdiDiagnosticSeverity.WARNING,
                            code = AdiDiagnosticCode.INVALID_TAG,
                            byteOffset = tagStart,
                            line = tagLine,
                            recordIndex = if (seenHeaderEnd || seenAnyRecord) recordCount else null,
                            detail = decodeIso88591(bytes, tagStart, afterTag).take(64),
                        )
                    }
                    line += tagLines
                    pos = afterTag
                }
            }
        }

        if (currentFields.isNotEmpty()) {
            diagnostics += AdiDiagnostic(
                severity = AdiDiagnosticSeverity.WARNING,
                code = AdiDiagnosticCode.UNTERMINATED_RECORD,
                byteOffset = pos,
                line = line,
                recordIndex = recordCount,
            )
            if (options.includeUnterminatedRecord) {
                onRecord(AdiRecord(currentFields.toList()))
            }
        } else if (!seenHeaderEnd && !seenAnyRecord && preambleBytes.isNotBlankAscii()) {
            diagnostics += AdiDiagnostic(
                severity = AdiDiagnosticSeverity.WARNING,
                code = AdiDiagnosticCode.MISSING_HEADER_END,
                byteOffset = 0,
                line = 1,
            )
        }

        return diagnostics
    }

    /** 仅解析紧凑内部字段序列（用于从数据库 `extra_adif` 无损还原扩展字段）。 */
    internal fun parseFieldSequence(text: String): List<AdiField> {
        if (text.isEmpty()) return emptyList()
        val bytes = text.encodeToByteArray()
        val fields = ArrayList<AdiField>()
        var pos = 0
        while (pos < bytes.size) {
            val lt = indexOfByte(bytes, '<'.code.toByte(), pos)
            if (lt == -1) break
            val gt = indexOfByte(bytes, '>'.code.toByte(), lt + 1)
            if (gt == -1) break
            when (val tag = parseTagToken(bytes, lt + 1, gt)) {
                is ParsedTag.Field -> {
                    val valueStart = gt + 1
                    val valueEnd = valueStart + minOf(tag.length, bytes.size - valueStart)
                    val value = bytes.decodeToString(valueStart, valueEnd)
                    fields += AdiField(name = tag.name, value = value, dataType = tag.dataType)
                    pos = valueEnd
                }
                else -> pos = gt + 1
            }
        }
        return fields
    }

    private sealed interface ParsedTag {
        data object Eoh : ParsedTag
        data object Eor : ParsedTag
        data class Field(val name: String, val length: Int, val dataType: String?) : ParsedTag
        data object Invalid : ParsedTag
    }

    private data class ExtractedValue(
        val value: String,
        val nextPos: Int,
    )

    private fun parseTagToken(bytes: ByteArray, start: Int, end: Int): ParsedTag {
        if (end <= start) return ParsedTag.Invalid
        // 标签内部必须是单行 ASCII（不含 '<'）
        for (i in start until end) {
            val b = bytes[i].toInt() and 0xFF
            if (b >= 0x80 || b == '<'.code || b == '\r'.code || b == '\n'.code) {
                return ParsedTag.Invalid
            }
        }
        val raw = decodeIso88591(bytes, start, end).trim()
        if (raw.isEmpty()) return ParsedTag.Invalid

        if (raw.equals("EOH", ignoreCase = true)) return ParsedTag.Eoh
        if (raw.equals("EOR", ignoreCase = true)) return ParsedTag.Eor

        val colon1 = raw.indexOf(':')
        if (colon1 <= 0) return ParsedTag.Invalid
        val name = raw.substring(0, colon1).trim().uppercase()
        if (!AdiField.isValidName(name)) return ParsedTag.Invalid

        val colon2 = raw.indexOf(':', colon1 + 1)
        val lengthPart: String
        val typePart: String?
        if (colon2 == -1) {
            lengthPart = raw.substring(colon1 + 1).trim()
            typePart = null
        } else {
            // 不允许出现第三个冒号
            if (raw.indexOf(':', colon2 + 1) != -1) return ParsedTag.Invalid
            lengthPart = raw.substring(colon1 + 1, colon2).trim()
            typePart = raw.substring(colon2 + 1).trim().uppercase().ifEmpty { null }
            if (typePart != null && !AdiField.isValidDataType(typePart)) {
                return ParsedTag.Invalid
            }
        }

        if (lengthPart.isEmpty() || !lengthPart.all { it in '0'..'9' }) return ParsedTag.Invalid
        val length = lengthPart.toIntOrNull() ?: return ParsedTag.Invalid
        return ParsedTag.Field(name = name, length = length, dataType = typePart)
    }

    private fun extractFieldValue(
        bytes: ByteArray,
        valueStart: Int,
        declaredLength: Int,
        line: Int,
        recordIndex: Int?,
        fieldName: String,
        diagnostics: MutableList<AdiDiagnostic>,
    ): ExtractedValue {
        if (declaredLength == 0) return ExtractedValue("", valueStart)

        // NOTE: 先用剩余字节数约束长度，避免畸形字段的结束位置溢出 Int。
        val remaining = bytes.size - valueStart
        val inBounds = declaredLength <= remaining
        val byteEnd = valueStart + minOf(declaredLength, remaining)

        // 快路径：标准纯 ASCII 值无字节/字符长度歧义
        if (inBounds && isPureAscii(bytes, valueStart, byteEnd)) {
            return ExtractedValue(decodeIso88591(bytes, valueStart, byteEnd), byteEnd)
        }

        if (inBounds) {
            val byteValidUtf8 = isValidUtf8(bytes, valueStart, byteEnd)
            val byteAtTagBoundary = looksLikeAdifTagAfterWhitespace(bytes, byteEnd)
            if (byteValidUtf8 && byteAtTagBoundary) {
                return ExtractedValue(bytes.decodeToString(valueStart, byteEnd), byteEnd)
            }

            // NOTE: 部分按字符数计数的移动端日志会写出 `<QTH_INTL:2>杭州`，字节切分将落入多字节 UTF-8 中间或非标签边界。
            val charEnd = advanceUtf8CodeUnits(bytes, valueStart, declaredLength)
            if (charEnd != null && charEnd > byteEnd && looksLikeAdifTagAfterWhitespace(bytes, charEnd)) {
                diagnostics += AdiDiagnostic(
                    severity = AdiDiagnosticSeverity.WARNING,
                    code = AdiDiagnosticCode.UTF8_CHAR_LENGTH_FALLBACK,
                    byteOffset = valueStart,
                    line = line,
                    recordIndex = recordIndex,
                    fieldName = fieldName,
                )
                return ExtractedValue(bytes.decodeToString(valueStart, charEnd), charEnd)
            }

            val text = if (byteValidUtf8) {
                bytes.decodeToString(valueStart, byteEnd)
            } else {
                diagnostics += AdiDiagnostic(
                    severity = AdiDiagnosticSeverity.WARNING,
                    code = AdiDiagnosticCode.INVALID_ENCODING_FALLBACK,
                    byteOffset = valueStart,
                    line = line,
                    recordIndex = recordIndex,
                    fieldName = fieldName,
                )
                decodeIso88591(bytes, valueStart, byteEnd)
            }
            return ExtractedValue(text, byteEnd)
        }

        // 文件被截断，剩余字节不足 declaredLength
        diagnostics += AdiDiagnostic(
            severity = AdiDiagnosticSeverity.WARNING,
            code = AdiDiagnosticCode.TRUNCATED_VALUE,
            byteOffset = valueStart,
            line = line,
            recordIndex = recordIndex,
            fieldName = fieldName,
            detail = "declared=$declaredLength, available=${bytes.size - valueStart}",
        )
        val clampedEnd = bytes.size
        val text = decodeTextWithFallback(
            bytes = bytes.copyOfRange(valueStart, clampedEnd),
            offset = valueStart,
            line = line,
            recordIndex = recordIndex,
            fieldName = fieldName,
            diagnostics = diagnostics,
        )
        return ExtractedValue(text, clampedEnd)
    }

    private fun looksLikeAdifTagAfterWhitespace(bytes: ByteArray, start: Int): Boolean {
        var i = start
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b == ' '.code || b == '\t'.code || b == '\r'.code || b == '\n'.code) {
                i++
            } else {
                break
            }
        }
        if (i == bytes.size) return true
        if (bytes[i] != '<'.code.toByte()) return false
        val gt = indexOfByte(bytes, '>'.code.toByte(), i + 1)
        if (gt == -1) return false
        return parseTagToken(bytes, i + 1, gt) != ParsedTag.Invalid
    }

    /** 按 UTF-16 码元数（与 Java/Kotlin `String.length` 一致）推进 UTF-8 字节流；遇到非法 UTF-8 返回 null。 */
    private fun advanceUtf8CodeUnits(bytes: ByteArray, start: Int, targetUnits: Int): Int? {
        var i = start
        var units = 0
        while (units < targetUnits) {
            if (i >= bytes.size) return null
            val b0 = bytes[i].toInt() and 0xFF
            when {
                b0 < 0x80 -> {
                    i += 1
                    units += 1
                }
                b0 in 0xC2..0xDF -> {
                    if (i + 1 >= bytes.size || !isUtf8Continuation(bytes[i + 1])) return null
                    i += 2
                    units += 1
                }
                b0 in 0xE0..0xEF -> {
                    if (i + 2 >= bytes.size) return null
                    val b1 = bytes[i + 1].toInt() and 0xFF
                    val b2 = bytes[i + 2].toInt() and 0xFF
                    if (!isValid3ByteUtf8(b0, b1, b2)) return null
                    i += 3
                    units += 1
                }
                b0 in 0xF0..0xF4 -> {
                    if (i + 3 >= bytes.size) return null
                    val b1 = bytes[i + 1].toInt() and 0xFF
                    val b2 = bytes[i + 2].toInt() and 0xFF
                    val b3 = bytes[i + 3].toInt() and 0xFF
                    if (!isValid4ByteUtf8(b0, b1, b2, b3)) return null
                    i += 4
                    units += 2
                }
                else -> return null
            }
        }
        return if (units == targetUnits) i else null
    }

    private fun decodeTextWithFallback(
        bytes: ByteArray,
        offset: Int,
        line: Int,
        recordIndex: Int?,
        fieldName: String?,
        diagnostics: MutableList<AdiDiagnostic>,
    ): String {
        if (bytes.isEmpty()) return ""
        if (isValidUtf8(bytes, 0, bytes.size)) {
            return bytes.decodeToString()
        }
        diagnostics += AdiDiagnostic(
            severity = AdiDiagnosticSeverity.WARNING,
            code = AdiDiagnosticCode.INVALID_ENCODING_FALLBACK,
            byteOffset = offset,
            line = line,
            recordIndex = recordIndex,
            fieldName = fieldName,
        )
        return decodeIso88591(bytes, 0, bytes.size)
    }

    private fun isPureAscii(bytes: ByteArray, start: Int, end: Int): Boolean {
        for (i in start until end) {
            if ((bytes[i].toInt() and 0x80) != 0) return false
        }
        return true
    }

    private fun isValidUtf8(bytes: ByteArray, start: Int, end: Int): Boolean {
        var i = start
        while (i < end) {
            val b0 = bytes[i].toInt() and 0xFF
            when {
                b0 < 0x80 -> i += 1
                b0 in 0xC2..0xDF -> {
                    if (i + 1 >= end || !isUtf8Continuation(bytes[i + 1])) return false
                    i += 2
                }
                b0 in 0xE0..0xEF -> {
                    if (i + 2 >= end) return false
                    val b1 = bytes[i + 1].toInt() and 0xFF
                    val b2 = bytes[i + 2].toInt() and 0xFF
                    if (!isValid3ByteUtf8(b0, b1, b2)) return false
                    i += 3
                }
                b0 in 0xF0..0xF4 -> {
                    if (i + 3 >= end) return false
                    val b1 = bytes[i + 1].toInt() and 0xFF
                    val b2 = bytes[i + 2].toInt() and 0xFF
                    val b3 = bytes[i + 3].toInt() and 0xFF
                    if (!isValid4ByteUtf8(b0, b1, b2, b3)) return false
                    i += 4
                }
                else -> return false
            }
        }
        return true
    }

    private fun isUtf8Continuation(b: Byte): Boolean = (b.toInt() and 0xC0) == 0x80

    private fun isValid3ByteUtf8(b0: Int, b1: Int, b2: Int): Boolean {
        if ((b1 and 0xC0) != 0x80 || (b2 and 0xC0) != 0x80) return false
        if (b0 == 0xE0 && b1 < 0xA0) return false
        if (b0 == 0xED && b1 >= 0xA0) return false // UTF-16 代理项区非法
        return true
    }

    private fun isValid4ByteUtf8(b0: Int, b1: Int, b2: Int, b3: Int): Boolean {
        if ((b1 and 0xC0) != 0x80 || (b2 and 0xC0) != 0x80 || (b3 and 0xC0) != 0x80) return false
        if (b0 == 0xF0 && b1 < 0x90) return false
        if (b0 == 0xF4 && b1 >= 0x90) return false
        return true
    }

    private fun decodeIso88591(bytes: ByteArray, start: Int, end: Int): String {
        val chars = CharArray(end - start)
        for (i in chars.indices) {
            chars[i] = (bytes[start + i].toInt() and 0xFF).toChar()
        }
        return chars.concatToString()
    }

    private fun indexOfByte(bytes: ByteArray, target: Byte, fromIndex: Int): Int {
        for (i in fromIndex until bytes.size) {
            if (bytes[i] == target) return i
        }
        return -1
    }

    private fun countNewlines(bytes: ByteArray, start: Int, end: Int): Int {
        var count = 0
        for (i in start until end) {
            if (bytes[i] == '\n'.code.toByte()) count++
        }
        return count
    }

    private class ByteBuilder {
        private var buffer = ByteArray(128)
        private var size = 0

        fun append(source: ByteArray, start: Int, end: Int) {
            val len = end - start
            if (len <= 0) return
            ensureCapacity(size + len)
            source.copyInto(buffer, destinationOffset = size, startIndex = start, endIndex = end)
            size += len
        }

        fun isNotBlankAscii(): Boolean {
            for (i in 0 until size) {
                val b = buffer[i].toInt() and 0xFF
                if (b != ' '.code && b != '\t'.code && b != '\r'.code && b != '\n'.code) return true
            }
            return false
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)

        private fun ensureCapacity(minCap: Int) {
            if (minCap <= buffer.size) return
            var next = buffer.size * 2
            while (next < minCap) next *= 2
            buffer = buffer.copyOf(next)
        }
    }
}
