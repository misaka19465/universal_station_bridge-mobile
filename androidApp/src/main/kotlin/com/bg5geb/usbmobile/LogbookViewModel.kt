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

package com.bg5geb.usbmobile

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bg5geb.usbmobile.shared.log.AdiExport
import com.bg5geb.usbmobile.shared.log.AdiImportOptions
import com.bg5geb.usbmobile.shared.log.PendingAdiImport
import com.bg5geb.usbmobile.shared.log.QsoLogSession
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.log.defaultAndroidLogDatabasePath
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface LogbookState {
    data object Idle : LogbookState
    data class Busy(val action: Int) : LogbookState
    data class Preview(val pending: PendingAdiImport) : LogbookState
    data class Export(val file: AdiExport, val pickerOpen: Boolean = false) : LogbookState
    data class Notice(val message: Int, val count: Int? = null) : LogbookState
}

internal fun isAdiFileName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in setOf("adi", "adif")

internal fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
    val buffer = ByteArrayOutputStream()
    val chunk = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val read = input.read(chunk)
        if (read <= 0) break
        total += read
        if (total > maxBytes) throw IOException("ADIF file exceeds import limit")
        buffer.write(chunk, 0, read)
    }
    return buffer.toByteArray()
}

internal class LogbookViewModel(application: Application) : AndroidViewModel(application) {
    private val resolver = application.contentResolver
    private val session = QsoLogSession(defaultAndroidLogDatabasePath(application))

    var state by mutableStateOf<LogbookState>(LogbookState.Idle)
        private set
    var workedIndex by mutableStateOf<QsoWorkedIndex?>(null)
        private set
    var recordCount by mutableStateOf<Int?>(null)
        private set

    init {
        viewModelScope.launch {
            session.state.collect { logState ->
                if (logState.ready) {
                    recordCount = logState.stats.totalQsos
                    workedIndex = logState.workedIndex
                }
            }
        }
        refreshCount()
    }

    fun refreshCount() {
        viewModelScope.launch {
            try {
                val current = session.currentState
                recordCount = if (current.ready) current.stats.totalQsos else session.initialize().stats.totalQsos
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 静默忽略被动刷新失败，实际导入导出时再报告错误。
            }
        }
    }

    fun inspect(uri: Uri, callsign: String) = transfer(R.string.import_log) {
        val bytes = withContext(Dispatchers.IO) {
            // NOTE: 各文件提供程序对 ADIF 的 MIME 类型标注不统一，选取后再检查文件名与大小上限。
            var name: String? = null
            var declaredSize: Long? = null
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    val nameCol = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameCol >= 0 && !it.isNull(nameCol)) name = it.getString(nameCol)
                    val sizeCol = it.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeCol >= 0 && !it.isNull(sizeCol)) declaredSize = it.getLong(sizeCol)
                }
            }
            if (name != null && !isAdiFileName(name)) {
                return@withContext null
            }
            if (declaredSize != null && declaredSize > AdiImportOptions.MAX_IMPORT_BYTES) {
                throw IOException("ADIF file exceeds import limit")
            }
            checkNotNull(resolver.openInputStream(uri)).use { readBounded(it, AdiImportOptions.MAX_IMPORT_BYTES) }
        } ?: return@transfer LogbookState.Notice(R.string.log_invalid_file)
        val pending = session.prepareAdiImport(bytes, callsign)
        if (pending.hasRecords) LogbookState.Preview(pending) else LogbookState.Notice(R.string.log_invalid_file)
    }

    fun confirmImport() {
        val pending = (state as? LogbookState.Preview)?.pending ?: return
        transfer(R.string.import_log) {
            val result = pending.confirm()
            LogbookState.Notice(R.string.log_import_done, result.importedCount)
        }
    }

    fun prepareExport() = transfer(R.string.export_log) {
        val file = session.prepareAdiExport()
        recordCount = file.recordCount
        if (file.recordCount == 0) LogbookState.Notice(R.string.log_empty) else LogbookState.Export(file)
    }

    fun openingDestination(export: LogbookState.Export) {
        state = export.copy(pickerOpen = true)
    }

    fun save(uri: Uri?) {
        if (uri == null) return dismiss()
        val prepared = (state as? LogbookState.Export)?.file
        transfer(R.string.export_log) {
            // NOTE: 选择保存位置期间进程可能被回收。系统会恢复目标 URI，但不会恢复内存中的导出快照。
            val file = prepared ?: session.prepareAdiExport()
            if (file.recordCount == 0) return@transfer LogbookState.Notice(R.string.log_empty)
            withContext(Dispatchers.IO) {
                openExportStream(uri).bufferedWriter().use { it.write(file.text) }
            }
            LogbookState.Notice(R.string.log_export_done, file.recordCount)
        }
    }

    fun dismiss() {
        state = LogbookState.Idle
    }

    fun failed(action: Int) {
        state = LogbookState.Notice(
            if (action == R.string.import_log) R.string.log_import_failed else R.string.log_export_failed,
        )
    }

    private fun openExportStream(uri: Uri): OutputStream {
        // NOTE: Android 10+ 覆盖写入需用 "wt" 截断旧内容；部分第三方文档提供程序仅支持 "w"，按需回退。
        val stream = try {
            resolver.openOutputStream(uri, "wt")
        } catch (_: IllegalArgumentException) {
            resolver.openOutputStream(uri, "w")
        } catch (_: FileNotFoundException) {
            resolver.openOutputStream(uri, "w")
        } catch (_: UnsupportedOperationException) {
            resolver.openOutputStream(uri, "w")
        }
        return checkNotNull(stream)
    }

    private fun transfer(action: Int, work: suspend () -> LogbookState) {
        if (state is LogbookState.Busy) return
        state = LogbookState.Busy(action)
        viewModelScope.launch {
            try {
                state = work()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed(action)
            }
        }
    }

    override fun onCleared() {
        session.close()
    }
}
