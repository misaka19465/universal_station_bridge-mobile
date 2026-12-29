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

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** 返回 Android 应用私有数据库目录下统一通联日志 SQLite 文件的默认路径。 */
fun defaultAndroidLogDatabasePath(context: Context, fileName: String = DEFAULT_LOG_DB_NAME): String =
    context.getDatabasePath(fileName).absolutePath

internal actual fun generateQsoUuid(): String = UUID.randomUUID().toString()

internal actual fun platformReadFileBytes(path: String): ByteArray = File(path).readBytes()

internal actual fun platformWriteFileBytesAtomic(path: String, bytes: ByteArray) {
    val target = File(path)
    val parent = target.parentFile
    if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
        throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "Failed to create directory: ${parent.path}")
    }
    val tmp = File(parent ?: File("."), ".${target.name}.${UUID.randomUUID()}.tmp")
    try {
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            try {
                out.fd.sync()
            } catch (_: Throwable) {
                // 部分文件系统不支持 fsync，忽略即可
            }
        }
        if (!tmp.renameTo(target)) {
            // NOTE: 部分 Android 存储卷不支持覆盖式 rename，先删除旧目标再尝试重命名。
            if (target.exists() && !target.delete()) {
                throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "Failed to replace target file: $path")
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    } catch (t: Throwable) {
        tmp.delete()
        if (t is QsoLogException) throw t
        throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "Failed to write file: $path", cause = t)
    }
}

internal actual fun platformFileExists(path: String): Boolean = File(path).exists()

internal actual fun platformDeleteFile(path: String): Boolean = File(path).delete()

internal actual fun platformEnsureParentDirectory(path: String) {
    val parent = File(path).parentFile ?: return
    if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
        throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "Failed to create directory: ${parent.path}")
    }
}

internal actual fun platformCreateTempPath(prefix: String, suffix: String): String {
    val dir = File(System.getProperty("java.io.tmpdir") ?: "/tmp")
    if (!dir.exists()) dir.mkdirs()
    return File(dir, "$prefix-${UUID.randomUUID()}$suffix").absolutePath
}
