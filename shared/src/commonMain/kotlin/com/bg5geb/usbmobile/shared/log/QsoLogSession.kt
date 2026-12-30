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

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.bg5geb.usbmobile.shared.bridge.Subscription
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.time.Clock

/** 通联日志会话状态，供 Android Compose 与 iOS SwiftUI 共用订阅。 */
data class QsoLogState(
    val ready: Boolean = false,
    /** 每次写入/修改/删除/导入成功后递增，界面可据此刷新当前分页列表。 */
    val revision: Long = 0L,
    val stats: QsoStats = QsoStats(),
    val workedIndex: QsoWorkedIndex = QsoWorkedIndex.EMPTY,
)

/**
 * 跨平台通联日志内核会话。
 *
 * - 统一使用单个本地 SQLite 数据库持久保存全部通联日志（不做多日志本拆分）；
 * - 所有 SQLite 读写经由单线程调度器串行执行，避免多线程竞争与 `SQLITE_BUSY`；
 * - 维护内存 B4（已通联）快照索引 [QsoLogState.workedIndex]，供解码页 O(1) 同步查询；
 * - 提供 `.adi` 预检/导入（自动去重 + 台站呼号不匹配警告且不拒绝）以及全量 `.adi` 导出。
 */
class QsoLogSession internal constructor(
    private val store: QsoSqliteStore,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : AutoCloseable {

    constructor(databasePath: String) : this(
        store = QsoSqliteStore(databasePath = databasePath, driver = BundledSQLiteDriver()),
    )

    internal constructor(
        databasePath: String,
        driver: SQLiteDriver,
        dbDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
        clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    ) : this(
        store = QsoSqliteStore(databasePath = databasePath, driver = driver),
        dbDispatcher = dbDispatcher,
        clock = clock,
    )

    private val scope = CoroutineScope(SupervisorJob() + dbDispatcher)
    private val mutableState = MutableStateFlow(QsoLogState())

    @Volatile
    private var closed = false

    val state = mutableState.asStateFlow()
    val currentState: QsoLogState get() = state.value

    /** 在主线程向原生界面交付日志状态变化，停止观察时调用 [Subscription.cancel]。 */
    fun observe(observer: (QsoLogState) -> Unit): Subscription =
        Subscription(scope.launch(Dispatchers.Main.immediate) { state.collect(observer) })

    /** 打开数据库、执行 Schema 初始化并加载统计与 B4 索引（重复调用幂等）。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun initialize(): QsoLogState = runDb {
        store.open()
        refreshState(bumpRevision = false)
    }

    /** 校验并写入单条新通联记录，返回包含自增 ID 与 UUID 的已持久化记录。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun logQso(record: QsoRecord): QsoRecord {
        val errors = QsoValidation.validate(record)
        if (errors.isNotEmpty()) {
            throw QsoLogException(
                code = QsoLogErrorCode.VALIDATION_FAILED,
                validationErrors = errors,
                message = "Invalid QSO record: ${errors.joinToString()}",
            )
        }
        return runDb {
            store.open()
            val saved = store.insert(record, clock())
            refreshState(bumpRevision = true)
            saved
        }
    }

    /** 校验并更新既有通联记录（按 [QsoRecord.id] 匹配）；记录不存在时抛出 [QsoLogErrorCode.NOT_FOUND]。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun updateQso(record: QsoRecord): QsoRecord {
        val errors = QsoValidation.validate(record)
        if (errors.isNotEmpty()) {
            throw QsoLogException(
                code = QsoLogErrorCode.VALIDATION_FAILED,
                validationErrors = errors,
                message = "Invalid QSO record: ${errors.joinToString()}",
            )
        }
        return runDb {
            store.open()
            val updated = store.update(record, clock())
                ?: throw QsoLogException(QsoLogErrorCode.NOT_FOUND, message = "QSO not found: id=${record.id}")
            refreshState(bumpRevision = true)
            updated
        }
    }

    /** 按主键删除单条通联记录；存在并删除返回 true。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun deleteQso(id: Long): Boolean = runDb {
        store.open()
        val deleted = store.deleteById(id)
        if (deleted) refreshState(bumpRevision = true)
        deleted
    }

    /** 按主键批量删除通联记录，返回实际删除条数。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun deleteQsos(ids: Collection<Long>): Int = runDb {
        store.open()
        val deleted = store.deleteByIds(ids)
        if (deleted > 0) refreshState(bumpRevision = true)
        deleted
    }

    /** 清空全部通联记录，返回被删除的记录条数。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun clearAll(): Int = runDb {
        store.open()
        val deleted = store.clearAll()
        if (deleted > 0) refreshState(bumpRevision = true)
        deleted
    }

    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun getById(id: Long): QsoRecord? = runDb {
        store.open()
        store.getById(id)
    }

    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun getByUuid(uuid: String): QsoRecord? = runDb {
        store.open()
        store.getByUuid(uuid)
    }

    /** 分页检索本地通联日志（按筛选条件与排序规则走 SQLite 索引查询）。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun query(
        filter: QsoFilter = QsoFilter(),
        offset: Int = 0,
        limit: Int = 50,
    ): QsoPage = runDb {
        store.open()
        store.query(filter, offset, limit)
    }

    /** 查找数据库中与 [candidate] 构成重复的既有记录。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun findDuplicates(
        candidate: QsoRecord,
        rule: DuplicateMatchRule = DuplicateMatchRule(),
    ): List<QsoRecord> = runDb {
        store.open()
        store.findDuplicateCandidates(candidate.normalized(), rule)
    }

    /** O(1) 同步查询呼号与网格的历史通联（B4）状态，可直接用于界面线程渲染。 */
    fun checkWorked(
        callsign: String,
        band: String = "",
        mode: String = "",
        submode: String = "",
        gridsquare: String = "",
        matchBaseCallsign: Boolean = false,
    ): WorkedStatus = currentState.workedIndex.check(
        callsign = callsign,
        band = band,
        mode = mode,
        submode = submode,
        gridsquare = gridsquare,
        matchBaseCallsign = matchBaseCallsign,
    )

    /**
     * O(1) 同步查询单条 FT8 解码报文的 B4 与新网格状态。
     *
     * TODO: 接入电台频率内核后，[band] 应取自 `RigFrequencyState.effectiveBandName`（由电台实测频率推导，
     * 仅在无频控或控制失败时回退至手动选频），不要直接用 `selectedFreqHz` 推导波段。
     */
    fun checkFt8Worked(
        message: Ft8Message,
        band: String = "",
        mode: String = "FT8",
        matchBaseCallsign: Boolean = false,
    ): WorkedStatus = currentState.workedIndex.checkFt8Message(
        message = message,
        band = band,
        mode = mode,
        matchBaseCallsign = matchBaseCallsign,
    )

    /**
     * 为系统文件选择器预检所选日志。调用方将 [bytes] 交给待确认对象持有，之后不得修改。
     */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun prepareAdiImport(bytes: ByteArray, expectedStationCallsign: String): PendingAdiImport {
        val options = AdiImportOptions(expectedStationCallsign = expectedStationCallsign)
        return PendingAdiImport(this, bytes, options, inspectAdiBytes(bytes, options))
    }

    /**
     * 导入前预检 `.adi` 字节流（不修改数据库）：
     * 统计将新增条数、将自动跳过的重复条数（含库内重复与文件内重复）以及台站呼号不匹配警告。
     */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun inspectAdiBytes(
        bytes: ByteArray,
        options: AdiImportOptions = AdiImportOptions(),
    ): AdiImportPreview = runDb {
        if (bytes.size > AdiImportOptions.MAX_IMPORT_BYTES) throw QsoLogException(QsoLogErrorCode.IO_ERROR)
        store.open()
        val summary = store.analyzeAndOptionallyImport(
            bytes = bytes,
            options = options,
            nowUtcMillis = clock(),
            commit = false,
        )
        AdiImportPreview(
            header = summary.header,
            totalRecordsRead = summary.totalRecordsRead,
            newRecordsCount = summary.acceptedCount,
            duplicateExistingCount = summary.duplicateExistingCount,
            duplicateInFileCount = summary.duplicateInFileCount,
            invalidCount = summary.invalidCount,
            stationCallsignMismatchCount = summary.stationCallsignMismatchCount,
            stationCallsignMissingCount = summary.stationCallsignMissingCount,
            mismatchedStationCallsigns = summary.mismatchedStationCallsigns,
            diagnostics = summary.diagnostics,
        )
    }

    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun inspectAdiText(
        text: String,
        options: AdiImportOptions = AdiImportOptions(),
    ): AdiImportPreview = inspectAdiBytes(text.encodeToByteArray(), options)

    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun inspectAdiFile(
        path: String,
        options: AdiImportOptions = AdiImportOptions(),
    ): AdiImportPreview {
        val bytes = readFileSafely(path)
        return inspectAdiBytes(bytes, options)
    }

    /**
     * 导入 `.adi` 字节流至统一 SQLite 日志库：
     * - 自动识别并跳过与库内已有条目或文件内先前条目重复的 QSO；
     * - 若配置了 [AdiImportOptions.expectedStationCallsign]，对台站呼号不匹配的记录输出警告统计与诊断，但不拒绝导入。
     */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun importAdiBytes(
        bytes: ByteArray,
        options: AdiImportOptions = AdiImportOptions(),
    ): AdiImportResult = runDb {
        if (bytes.size > AdiImportOptions.MAX_IMPORT_BYTES) throw QsoLogException(QsoLogErrorCode.IO_ERROR)
        store.open()
        val summary = store.analyzeAndOptionallyImport(
            bytes = bytes,
            options = options,
            nowUtcMillis = clock(),
            commit = true,
        )
        if (summary.acceptedCount > 0) {
            refreshState(bumpRevision = true)
        } else if (!mutableState.value.ready) {
            refreshState(bumpRevision = false)
        }
        AdiImportResult(
            header = summary.header,
            totalRecordsRead = summary.totalRecordsRead,
            importedCount = summary.acceptedCount,
            duplicateExistingCount = summary.duplicateExistingCount,
            duplicateInFileCount = summary.duplicateInFileCount,
            invalidCount = summary.invalidCount,
            stationCallsignMismatchCount = summary.stationCallsignMismatchCount,
            stationCallsignMissingCount = summary.stationCallsignMissingCount,
            mismatchedStationCallsigns = summary.mismatchedStationCallsigns,
            diagnostics = summary.diagnostics,
        )
    }

    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun importAdiText(
        text: String,
        options: AdiImportOptions = AdiImportOptions(),
    ): AdiImportResult = importAdiBytes(text.encodeToByteArray(), options)

    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun importAdiFile(
        path: String,
        options: AdiImportOptions = AdiImportOptions(),
    ): AdiImportResult {
        val bytes = readFileSafely(path)
        return importAdiBytes(bytes, options)
    }

    /** 在选择保存位置前生成完整快照，以便空日志或读取失败时不创建文件。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun prepareAdiExport(): AdiExport = exportAdiInternal(AdiWriteOptions.DEFAULT)

    /** 将数据库中的全部通联日志按时间正序全量导出为 ADIF 3.1.5 文本。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun exportAdiText(
        options: AdiWriteOptions = AdiWriteOptions(),
    ): String = exportAdiInternal(options).text

    /** 将数据库中的全部通联日志按时间正序全量导出为 ADIF 3.1.5 UTF-8 字节数组。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun exportAdiBytes(
        options: AdiWriteOptions = AdiWriteOptions(),
    ): ByteArray = exportAdiInternal(options).text.encodeToByteArray()

    /** 将数据库中的全部通联日志按时间正序原子写出至目标 `.adi` 文件路径。 */
    @Throws(QsoLogException::class, CancellationException::class)
    suspend fun exportAdiFile(
        path: String,
        options: AdiWriteOptions = AdiWriteOptions(),
    ): AdiExportResult {
        val export = exportAdiInternal(options)
        val bytes = export.text.encodeToByteArray()
        writeFileSafely(path, bytes)
        return AdiExportResult(recordCount = export.recordCount, byteCount = bytes.size)
    }

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        // NOTE: 在串行数据库调度器上关闭底层连接，避免与尚未退出的最后一次查询竞态。
        CoroutineScope(dbDispatcher).launch {
            try {
                store.close()
            } catch (_: Throwable) {
                // 关闭阶段忽略底层异常
            }
        }
    }

    /** 供测试确定性等待底层 SQLite 连接关闭完成。 */
    internal suspend fun closeAndJoin() {
        if (!closed) {
            closed = true
            scope.cancel()
        }
        withContext(dbDispatcher) {
            try {
                store.close()
            } catch (_: Throwable) {
                // 关闭阶段忽略底层异常
            }
        }
    }

    private suspend fun exportAdiInternal(options: AdiWriteOptions): AdiExport = runDb {
        store.open()
        val created = options.createdTimestampUtcMillis ?: clock()
        val effectiveOptions = options.copy(createdTimestampUtcMillis = created)
        val sb = StringBuilder(1024)
        if (effectiveOptions.includeHeader) {
            AdiWriter.appendHeader(sb, AdiWriter.defaultHeader(effectiveOptions), effectiveOptions)
        }
        val count = store.forEachAllChronological { qso ->
            val adiRecord = QsoAdifMapper.toAdiRecord(qso, effectiveOptions)
            AdiWriter.appendRecord(sb, adiRecord, effectiveOptions)
        }
        AdiExport(sb.toString(), count, created)
    }

    private fun refreshState(bumpRevision: Boolean): QsoLogState {
        val stats = store.loadStats()
        val worked = store.loadWorkedIndex()
        var snapshot = QsoLogState()
        mutableState.update { prev ->
            snapshot = prev.copy(
                ready = true,
                revision = if (bumpRevision) prev.revision + 1L else prev.revision,
                stats = stats,
                workedIndex = worked,
            )
            snapshot
        }
        return snapshot
    }

    private suspend fun readFileSafely(path: String): ByteArray = withContext(dbDispatcher) {
        if (closed) throw QsoLogException(QsoLogErrorCode.CLOSED, message = "QSO log session is closed")
        try {
            PlatformLogFiles.readBytes(path, AdiImportOptions.MAX_IMPORT_BYTES)
        } catch (e: QsoLogException) {
            throw e
        } catch (t: Throwable) {
            throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "Failed to read file: $path", cause = t)
        }
    }

    private suspend fun writeFileSafely(path: String, bytes: ByteArray) = withContext(dbDispatcher) {
        if (closed) throw QsoLogException(QsoLogErrorCode.CLOSED, message = "QSO log session is closed")
        try {
            PlatformLogFiles.writeBytesAtomic(path, bytes)
        } catch (e: QsoLogException) {
            throw e
        } catch (t: Throwable) {
            throw QsoLogException(QsoLogErrorCode.IO_ERROR, message = "Failed to write file: $path", cause = t)
        }
    }

    private suspend fun <T> runDb(block: () -> T): T {
        if (closed) throw QsoLogException(QsoLogErrorCode.CLOSED, message = "QSO log session is closed")
        return withContext(dbDispatcher) {
            if (closed) throw QsoLogException(QsoLogErrorCode.CLOSED, message = "QSO log session is closed")
            try {
                block()
            } catch (e: QsoLogException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                throw QsoLogException(QsoLogErrorCode.STORAGE_ERROR, message = t.message ?: "SQLite error", cause = t)
            }
        }
    }
}
