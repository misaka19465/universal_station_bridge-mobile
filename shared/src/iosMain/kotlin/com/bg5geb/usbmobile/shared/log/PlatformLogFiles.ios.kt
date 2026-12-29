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

@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.bg5geb.usbmobile.shared.log

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.memcpy

/** 在各个窗口间共用一个日志会话。调用方在外部完成安全作用域与文件协调读取后直接交付字节数据。 */
object IosLogbook {
    private val session by lazy { QsoLogSession(defaultIosLogDatabasePath()) }

    val maxImportBytes: Int get() = AdiImportOptions.MAX_IMPORT_BYTES

    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun loadRecordCount(): Int = withContext(Dispatchers.Default) {
        val current = session.currentState
        if (current.ready) current.stats.totalQsos else session.initialize().stats.totalQsos
    }

    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun prepareImport(data: NSData, callsign: String): PendingAdiImport = withContext(Dispatchers.Default) {
        session.prepareAdiImport(nsDataToByteArray(data, maxBytes = AdiImportOptions.MAX_IMPORT_BYTES), callsign)
    }

    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun prepareExport(): AdiExport = withContext(Dispatchers.Default) {
        session.prepareAdiExport()
    }
}

/** 返回 iOS Application Support 目录下默认通联日志 SQLite 文件路径（零参重载便于 Swift 直接调用）。 */
@Throws(QsoLogException::class)
fun defaultIosLogDatabasePath(): String = defaultIosLogDatabasePath(DEFAULT_LOG_DB_NAME)

/** 返回 iOS Application Support 目录下指定文件名的通联日志 SQLite 路径。 */
@Throws(QsoLogException::class)
fun defaultIosLogDatabasePath(fileName: String): String {
    val fm = NSFileManager.defaultManager
    val baseDir = fm.URLForDirectory(
        directory = NSApplicationSupportDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null,
    )?.path ?: throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "Application Support unavailable")
    val cleanBase = baseDir.trimEnd('/')
    val fullPath = "$cleanBase/$fileName"
    platformEnsureParentDirectory(fullPath)
    return fullPath
}

internal actual fun generateQsoUuid(): String = NSUUID().UUIDString.lowercase()

internal actual fun platformReadFileBytes(path: String): ByteArray {
    val data = NSData.dataWithContentsOfFile(path)
        ?: throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "Failed to read file: $path")
    return nsDataToByteArray(data, source = path)
}

private fun nsDataToByteArray(data: NSData, maxBytes: Int? = null, source: String? = null): ByteArray {
    val byteCount = data.length
    if (byteCount == 0UL) return ByteArray(0)
    val limit = (maxBytes ?: Int.MAX_VALUE).toULong()
    if (byteCount > limit) {
        val label = source?.let { ": $it" }.orEmpty()
        throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "File too large to read$label ($byteCount bytes)")
    }
    val out = ByteArray(byteCount.toInt())
    val src = data.bytes ?: return ByteArray(0)
    out.usePinned { pinned ->
        memcpy(pinned.addressOf(0), src, byteCount)
    }
    return out
}

internal actual fun platformWriteFileBytesAtomic(path: String, bytes: ByteArray) {
    platformEnsureParentDirectory(path)
    val nsData = if (bytes.isEmpty()) {
        NSData()
    } else {
        bytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
        }
    }
    if (!nsData.writeToFile(path = path, atomically = true)) {
        throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "Failed to write file: $path")
    }
}

internal actual fun platformFileExists(path: String): Boolean =
    NSFileManager.defaultManager.fileExistsAtPath(path)

internal actual fun platformDeleteFile(path: String): Boolean =
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)

internal actual fun platformEnsureParentDirectory(path: String) {
    val normalized = path.trimEnd('/')
    val slash = normalized.lastIndexOf('/')
    if (slash <= 0) return
    val parent = normalized.substring(0, slash)
    val fm = NSFileManager.defaultManager
    if (fm.fileExistsAtPath(parent)) return
    memScoped {
        val errPtr = alloc<ObjCObjectVar<NSError?>>()
        val ok = fm.createDirectoryAtPath(
            path = parent,
            withIntermediateDirectories = true,
            attributes = null,
            error = errPtr.ptr,
        )
        if (!ok && !fm.fileExistsAtPath(parent)) {
            throw QsoLogException(
                QsoLogErrorCode.IO_ERROR,
                message = "Failed to create directory: $parent (${errPtr.value?.localizedDescription.orEmpty()})",
            )
        }
    }
}

internal actual fun platformCreateTempPath(prefix: String, suffix: String): String {
    val tmp = NSTemporaryDirectory().trimEnd('/')
    return "$tmp/$prefix-${NSUUID().UUIDString.lowercase()}$suffix"
}
