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

import kotlinx.io.Buffer
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

/** 生成 RFC 4122 小写 UUIDv4 字符串，用于唯一标识本地与导出 QSO 记录。 */
internal expect fun generateQsoUuid(): String

internal expect fun platformWriteFileBytesAtomic(path: String, bytes: ByteArray)

internal expect fun platformFileExists(path: String): Boolean

internal expect fun platformDeleteFile(path: String): Boolean

internal expect fun platformEnsureParentDirectory(path: String)

internal expect fun platformCreateTempPath(prefix: String, suffix: String): String

/**
 * 跨平台文件读写门面，供 `.adi` 导入导出与 SQLite 路径准备共用。
 */
internal object PlatformLogFiles {
    fun readBytes(path: String, maxBytes: Int): ByteArray {
        val file = Path(path)
        if ((SystemFileSystem.metadataOrNull(file)?.size ?: 0L) > maxBytes) {
            throw QsoLogException(QsoLogErrorCode.IO_ERROR)
        }
        SystemFileSystem.source(file).use { source ->
            // NOTE: 文件长度可能在检查后变化。最多探测到上限后一字节，只有确认 EOF 才交付完整快照。
            val buffer = Buffer()
            while (buffer.size <= maxBytes) {
                val count = source.readAtMostTo(buffer, maxBytes + 1L - buffer.size)
                if (count < 0) return buffer.readByteArray()
            }
            throw QsoLogException(QsoLogErrorCode.IO_ERROR)
        }
    }

    /** 通过同目录临时文件原子替换写入目标路径，避免异常中断造成 `.adi` 文件损坏。 */
    fun writeBytesAtomic(path: String, bytes: ByteArray) = platformWriteFileBytesAtomic(path, bytes)

    fun exists(path: String): Boolean = platformFileExists(path)

    fun delete(path: String): Boolean = platformDeleteFile(path)

    fun ensureParentDirectory(path: String) = platformEnsureParentDirectory(path)

    /** 创建唯一临时文件路径（仅用于跨平台测试，调用方负责清理）。 */
    fun createTempPath(prefix: String, suffix: String): String = platformCreateTempPath(prefix, suffix)
}
