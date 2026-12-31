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

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL

/** 默认统一通联日志 SQLite 文件名。 */
const val DEFAULT_LOG_DB_NAME = "qso_log.db"

/**
 * 统一通联日志 SQLite 存储引擎。
 *
 * 所有日志统一保存于单表 `qso_records`，通过索引支撑数万条以上日志的分页筛选、
 * 统计汇总、B4 索引构建、导入前查重及 O(N) 键集游标全量导出。
 *
 * 线程安全约束：非线程安全，必须由单线程调度器（如 [QsoLogSession]）串行访问。
 */
internal class QsoSqliteStore(
    val databasePath: String,
    private val driver: SQLiteDriver = BundledSQLiteDriver(),
) : AutoCloseable {
    private var connection: SQLiteConnection? = null
    private var closed = false

    fun open() {
        check(!closed) { "QsoSqliteStore is closed" }
        if (connection != null) return
        if (databasePath != IN_MEMORY_PATH) {
            PlatformLogFiles.ensureParentDirectory(databasePath)
        }
        val conn = try {
            driver.open(databasePath)
        } catch (t: Throwable) {
            throw QsoLogException(
                QsoLogErrorCode.STORAGE_ERROR,
                message = "Failed to open SQLite database: $databasePath",
                cause = t,
            )
        }
        connection = conn
        try {
            configurePragmas(conn)
            migrateSchema(conn)
        } catch (t: Throwable) {
            try {
                conn.close()
            } catch (_: Throwable) {
                // 忽略清理异常，保留原始初始化错误
            }
            connection = null
            if (t is QsoLogException) throw t
            throw QsoLogException(
                QsoLogErrorCode.STORAGE_ERROR,
                message = "Failed to initialize SQLite schema",
                cause = t,
            )
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        connection?.close()
        connection = null
    }

    fun insert(record: QsoRecord, nowUtcMillis: Long): QsoRecord {
        val prepared = prepareForInsert(record, nowUtcMillis)
        return inTransaction {
            val conn = requireConnection()
            conn.prepare(INSERT_SQL).use { stmt ->
                bindInsert(stmt, prepared)
                stmt.step()
            }
            val assignedId = querySingleLong(conn, "SELECT last_insert_rowid()")
            prepared.copy(id = assignedId)
        }
    }

    fun update(record: QsoRecord, nowUtcMillis: Long): QsoRecord? {
        if (record.id <= 0L) return null
        val existing = getById(record.id) ?: return null
        val normalized = record.normalized()
        val norm = normalized.copy(
            id = existing.id,
            uuid = existing.uuid,
            extraFields = pruneStaleIntlTwins(existing, normalized),
            createdAtUtcMillis = existing.createdAtUtcMillis,
            updatedAtUtcMillis = nowUtcMillis,
        )
        return inTransaction {
            val conn = requireConnection()
            conn.prepare(UPDATE_SQL).use { stmt ->
                bindUpdate(stmt, norm)
                stmt.step()
            }
            val changed = querySingleLong(conn, "SELECT changes()")
            if (changed > 0L) norm else null
        }
    }

    fun deleteById(id: Long): Boolean {
        if (id <= 0L) return false
        return inTransaction {
            val conn = requireConnection()
            conn.prepare("DELETE FROM qso_records WHERE id = ?").use { stmt ->
                stmt.bindLong(1, id)
                stmt.step()
            }
            querySingleLong(conn, "SELECT changes()") > 0L
        }
    }

    fun deleteByIds(ids: Collection<Long>): Int {
        val validIds = ids.filter { it > 0L }.distinct()
        if (validIds.isEmpty()) return 0
        return inTransaction {
            val conn = requireConnection()
            var deleted = 0
            for (chunk in validIds.chunked(DELETE_CHUNK_SIZE)) {
                val placeholders = chunk.joinToString(",") { "?" }
                conn.prepare("DELETE FROM qso_records WHERE id IN ($placeholders)").use { stmt ->
                    chunk.forEachIndexed { idx, id -> stmt.bindLong(idx + 1, id) }
                    stmt.step()
                }
                deleted += querySingleLong(conn, "SELECT changes()").toInt()
            }
            deleted
        }
    }

    fun clearAll(): Int = inTransaction {
        val conn = requireConnection()
        conn.execSQL("DELETE FROM qso_records")
        querySingleLong(conn, "SELECT changes()").toInt()
    }

    fun getById(id: Long): QsoRecord? {
        if (id <= 0L) return null
        val conn = requireConnection()
        return conn.prepare("SELECT $SELECT_COLUMNS FROM qso_records WHERE id = ?").use { stmt ->
            stmt.bindLong(1, id)
            if (stmt.step()) readRow(stmt) else null
        }
    }

    fun getByUuid(uuid: String): QsoRecord? {
        val clean = uuid.trim()
        if (clean.isEmpty()) return null
        val conn = requireConnection()
        return conn.prepare("SELECT $SELECT_COLUMNS FROM qso_records WHERE uuid = ?").use { stmt ->
            stmt.bindText(1, clean)
            if (stmt.step()) readRow(stmt) else null
        }
    }

    fun query(filter: QsoFilter, offset: Int, limit: Int): QsoPage {
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, MAX_PAGE_SIZE)
        val conn = requireConnection()

        val where = buildWhereClause(filter)
        val countSql = "SELECT COUNT(*) FROM qso_records${where.sql}"
        val total = conn.prepare(countSql).use { stmt ->
            where.bind(stmt)
            if (stmt.step()) stmt.getInt(0) else 0
        }
        if (total == 0 || safeOffset >= total) {
            return QsoPage(items = emptyList(), totalCount = total, offset = safeOffset, limit = safeLimit)
        }

        val orderBy = when (filter.sortOrder) {
            QsoSortOrder.NEWEST_FIRST -> "qso_start_utc_ms DESC, id DESC"
            QsoSortOrder.OLDEST_FIRST -> "qso_start_utc_ms ASC, id ASC"
            QsoSortOrder.CALLSIGN_ASC -> "callsign ASC, qso_start_utc_ms DESC, id DESC"
            QsoSortOrder.FREQ_ASC -> "CASE WHEN freq_hz IS NULL THEN 1 ELSE 0 END ASC, freq_hz ASC, qso_start_utc_ms DESC, id DESC"
        }
        val querySql = "SELECT $SELECT_COLUMNS FROM qso_records${where.sql} ORDER BY $orderBy LIMIT ? OFFSET ?"
        val items = ArrayList<QsoRecord>(minOf(safeLimit, total - safeOffset))
        conn.prepare(querySql).use { stmt ->
            val nextIdx = where.bind(stmt)
            stmt.bindLong(nextIdx, safeLimit.toLong())
            stmt.bindLong(nextIdx + 1, safeOffset.toLong())
            while (stmt.step()) {
                items += readRow(stmt)
            }
        }
        return QsoPage(items = items, totalCount = total, offset = safeOffset, limit = safeLimit)
    }

    /** 按呼号和时间窗口查出潜在重复候选（命中 `idx_qso_callsign` 与 `uuid` 唯一索引）。 */
    fun findDuplicateCandidates(
        candidate: QsoRecord,
        rule: DuplicateMatchRule,
    ): List<QsoRecord> {
        val normCall = QsoCallsign.normalize(candidate.callsign)
        if (normCall.isEmpty() && candidate.uuid.isBlank()) return emptyList()
        val conn = requireConnection()
        val tol = rule.timeToleranceMillis
        val minUtc = candidate.qsoStartUtcMillis - tol
        val maxUtc = candidate.qsoStartUtcMillis + tol
        val uuid = candidate.uuid.trim()
        val results = ArrayList<QsoRecord>()
        val sql = if (uuid.isNotEmpty()) {
            "SELECT $SELECT_COLUMNS FROM qso_records WHERE uuid = ? OR (callsign = ? AND qso_start_utc_ms BETWEEN ? AND ?)"
        } else {
            "SELECT $SELECT_COLUMNS FROM qso_records WHERE callsign = ? AND qso_start_utc_ms BETWEEN ? AND ?"
        }
        conn.prepare(sql).use { stmt ->
            var i = 1
            if (uuid.isNotEmpty()) stmt.bindText(i++, uuid)
            stmt.bindText(i++, normCall)
            stmt.bindLong(i++, minUtc)
            stmt.bindLong(i, maxUtc)
            while (stmt.step()) {
                val existing = readRow(stmt)
                if (QsoDuplicateMatcher.isDuplicate(candidate, existing, rule)) {
                    results += existing
                }
            }
        }
        return results
    }

    /**
     * 结合数据库已有记录与导入文件内部去重，以单遍流式解析完成导入分析。
     * [commit] 为 false 时仅预检不写库；为 true 时在同一事务内边解析边落库。
     */
    fun analyzeAndOptionallyImport(
        bytes: ByteArray,
        options: AdiImportOptions,
        nowUtcMillis: Long,
        commit: Boolean,
    ): ImportExecutionSummary {
        val conn = requireConnection()
        val importDiagnostics = ArrayList<AdiDiagnostic>()
        val expectedStation = QsoCallsign.normalize(options.expectedStationCallsign)
        val rule = options.duplicateRule

        var header: AdiHeader? = null
        var totalRecordsRead = 0
        var acceptedCount = 0
        var dupExisting = 0
        var dupInFile = 0
        var invalidCount = 0
        var stationMismatchCount = 0
        var stationMissingCount = 0
        val mismatchedStations = LinkedHashSet<String>()

        val acceptedByCall = HashMap<String, MutableList<QsoRecord>>()
        val acceptedUuids = HashSet<String>()

        fun runStreaming(insertStmt: SQLiteStatement?, maxExistingId: Long): List<AdiDiagnostic> {
            val lookupWithUuidSql =
                "SELECT $DUPLICATE_LOOKUP_COLUMNS FROM qso_records WHERE uuid = ? OR (callsign = ? AND qso_start_utc_ms BETWEEN ? AND ?)"
            val lookupNoUuidSql =
                "SELECT $DUPLICATE_LOOKUP_COLUMNS FROM qso_records WHERE callsign = ? AND qso_start_utc_ms BETWEEN ? AND ?"

            return conn.prepare(lookupWithUuidSql).use { stmtWithUuid ->
                conn.prepare(lookupNoUuidSql).use { stmtNoUuid ->
                    AdiReader.parseStreaming(
                        bytes = bytes,
                        options = options.readOptions,
                        onHeader = { header = it },
                        onRecord = { adiRecord ->
                            val index = totalRecordsRead++
                            val parsed = QsoAdifMapper.fromAdiRecord(adiRecord, index, importDiagnostics)
                            if (parsed == null) {
                                invalidCount++
                                return@parseStreaming
                            }
                            // 清洗异常结束时间（早于开始时间时置空，不拒收合法通联）
                            val qso = if (parsed.qsoEndUtcMillis != null && parsed.qsoEndUtcMillis < parsed.qsoStartUtcMillis) {
                                parsed.copy(qsoEndUtcMillis = null)
                            } else {
                                parsed
                            }

                            // 1. 先与导入前数据库已有记录查重（利用 maxExistingId 隔离本事务新写入的行）
                            val existsInDb = maxExistingId > 0L &&
                                hasDbDuplicate(stmtWithUuid, stmtNoUuid, qso, rule, maxExistingId)
                            if (existsInDb) {
                                dupExisting++
                                importDiagnostics += AdiDiagnostic(
                                    severity = AdiDiagnosticSeverity.INFO,
                                    code = AdiDiagnosticCode.DUPLICATE_QSO_SKIPPED,
                                    recordIndex = index,
                                    detail = "existing:${qso.callsign}",
                                )
                                return@parseStreaming
                            }

                            // 2. 再与当前文件内先前已接纳记录查重
                            val existsInFile = (qso.uuid.isNotEmpty() && qso.uuid in acceptedUuids) ||
                                acceptedByCall[qso.callsign].orEmpty().any {
                                    QsoDuplicateMatcher.isDuplicate(qso, it, rule)
                                }
                            if (existsInFile) {
                                dupInFile++
                                importDiagnostics += AdiDiagnostic(
                                    severity = AdiDiagnosticSeverity.INFO,
                                    code = AdiDiagnosticCode.DUPLICATE_QSO_SKIPPED,
                                    recordIndex = index,
                                    detail = "in_file:${qso.callsign}",
                                )
                                return@parseStreaming
                            }

                            // 3. 检查台站呼号是否与本台一致：仅警告，绝不拒绝导入
                            if (expectedStation.isNotEmpty()) {
                                val recordStation = qso.stationCallsign.ifEmpty { qso.operatorCallsign }
                                if (recordStation.isEmpty()) {
                                    stationMissingCount++
                                    importDiagnostics += AdiDiagnostic(
                                        severity = AdiDiagnosticSeverity.WARNING,
                                        code = AdiDiagnosticCode.STATION_CALLSIGN_MISSING,
                                        recordIndex = index,
                                        fieldName = "STATION_CALLSIGN",
                                    )
                                } else if (recordStation != expectedStation) {
                                    stationMismatchCount++
                                    mismatchedStations += recordStation
                                    importDiagnostics += AdiDiagnostic(
                                        severity = AdiDiagnosticSeverity.WARNING,
                                        code = AdiDiagnosticCode.STATION_CALLSIGN_MISMATCH,
                                        recordIndex = index,
                                        fieldName = if (qso.stationCallsign.isNotEmpty()) "STATION_CALLSIGN" else "OPERATOR",
                                        detail = recordStation,
                                    )
                                }
                            }

                            // 仅保留查重所需的轻量字段，避免大文件导入时常驻完整 QSO 与扩展标签
                            val dedupKey = QsoRecord(
                                uuid = qso.uuid,
                                callsign = qso.callsign,
                                qsoStartUtcMillis = qso.qsoStartUtcMillis,
                                freqHz = qso.freqHz,
                                band = qso.effectiveBand,
                                mode = qso.mode,
                                submode = qso.submode,
                            )
                            acceptedByCall.getOrPut(qso.callsign) { ArrayList() }.add(dedupKey)
                            if (qso.uuid.isNotEmpty()) acceptedUuids += qso.uuid

                            if (insertStmt != null) {
                                val prepared = prepareForInsert(qso, nowUtcMillis)
                                insertStmt.reset()
                                insertStmt.clearBindings()
                                bindInsert(insertStmt, prepared)
                                insertStmt.step()
                            }
                            acceptedCount++
                        },
                    )
                }
            }
        }

        val parserDiagnostics = if (commit) {
            inTransaction {
                val maxExistingId = querySingleLong(conn, "SELECT COALESCE(MAX(id), 0) FROM qso_records")
                conn.prepare(INSERT_SQL).use { insertStmt ->
                    runStreaming(insertStmt = insertStmt, maxExistingId = maxExistingId)
                }
            }
        } else {
            val maxExistingId = querySingleLong(conn, "SELECT COALESCE(MAX(id), 0) FROM qso_records")
            runStreaming(insertStmt = null, maxExistingId = maxExistingId)
        }

        val allDiagnostics = ArrayList<AdiDiagnostic>(parserDiagnostics.size + importDiagnostics.size).apply {
            addAll(parserDiagnostics)
            addAll(importDiagnostics)
        }

        return ImportExecutionSummary(
            header = header,
            totalRecordsRead = totalRecordsRead,
            acceptedCount = acceptedCount,
            duplicateExistingCount = dupExisting,
            duplicateInFileCount = dupInFile,
            invalidCount = invalidCount,
            stationCallsignMismatchCount = stationMismatchCount,
            stationCallsignMissingCount = stationMissingCount,
            mismatchedStationCallsigns = mismatchedStations,
            diagnostics = allDiagnostics,
        )
    }

    /** 按通联时间正序（O(N) 行值键集分页）全量遍历全部记录，供全量 `.adi` 导出流式使用。 */
    fun forEachAllChronological(batchSize: Int = EXPORT_BATCH_SIZE, consumer: (QsoRecord) -> Unit): Int {
        val conn = requireConnection()
        val limit = batchSize.coerceIn(1, MAX_PAGE_SIZE)
        var total = 0
        var hasCursor = false
        var lastUtc = Long.MIN_VALUE
        var lastId = Long.MIN_VALUE

        val firstSql = "SELECT $SELECT_COLUMNS FROM qso_records ORDER BY qso_start_utc_ms ASC, id ASC LIMIT ?"
        val nextSql =
            "SELECT $SELECT_COLUMNS FROM qso_records " +
                "WHERE (qso_start_utc_ms, id) > (?, ?) " +
                "ORDER BY qso_start_utc_ms ASC, id ASC LIMIT ?"

        conn.prepare(firstSql).use { firstStmt ->
            conn.prepare(nextSql).use { nextStmt ->
                while (true) {
                    val stmt = if (!hasCursor) {
                        firstStmt.reset()
                        firstStmt.clearBindings()
                        firstStmt.bindLong(1, limit.toLong())
                        firstStmt
                    } else {
                        nextStmt.reset()
                        nextStmt.clearBindings()
                        nextStmt.bindLong(1, lastUtc)
                        nextStmt.bindLong(2, lastId)
                        nextStmt.bindLong(3, limit.toLong())
                        nextStmt
                    }

                    var batchCount = 0
                    while (stmt.step()) {
                        val row = readRow(stmt)
                        consumer(row)
                        lastUtc = row.qsoStartUtcMillis
                        lastId = row.id
                        hasCursor = true
                        batchCount++
                        total++
                    }
                    if (batchCount < limit) break
                }
            }
        }
        return total
    }

    fun loadStats(): QsoStats {
        val conn = requireConnection()
        var total = 0
        var uniqueCalls = 0
        var uniqueGrids = 0
        var uniqueDxcc = 0
        var earliest: Long? = null
        var latest: Long? = null

        val summarySql = """
            SELECT
                COUNT(*),
                COUNT(DISTINCT callsign),
                COUNT(DISTINCT NULLIF(grid4, '')),
                COUNT(DISTINCT NULLIF(dxcc, 0)),
                MIN(qso_start_utc_ms),
                MAX(qso_start_utc_ms)
            FROM qso_records
        """.trimIndent()
        conn.prepare(summarySql).use { stmt ->
            if (stmt.step()) {
                total = stmt.getInt(0)
                uniqueCalls = stmt.getInt(1)
                uniqueGrids = stmt.getInt(2)
                uniqueDxcc = stmt.getInt(3)
                earliest = if (stmt.isNull(4)) null else stmt.getLong(4)
                latest = if (stmt.isNull(5)) null else stmt.getLong(5)
            }
        }

        val byBand = LinkedHashMap<String, Int>()
        conn.prepare(
            "SELECT band, COUNT(*) FROM qso_records WHERE band != '' GROUP BY band ORDER BY COUNT(*) DESC, band ASC"
        ).use { stmt ->
            while (stmt.step()) {
                byBand[stmt.getText(0)] = stmt.getInt(1)
            }
        }

        val byMode = LinkedHashMap<String, Int>()
        conn.prepare(
            "SELECT effective_mode, COUNT(*) FROM qso_records WHERE effective_mode != '' GROUP BY effective_mode ORDER BY COUNT(*) DESC, effective_mode ASC"
        ).use { stmt ->
            while (stmt.step()) {
                byMode[stmt.getText(0)] = stmt.getInt(1)
            }
        }

        return QsoStats(
            totalQsos = total,
            uniqueCallsigns = uniqueCalls,
            uniqueGrids4 = uniqueGrids,
            uniqueDxcc = uniqueDxcc,
            countByBand = byBand,
            countByMode = byMode,
            earliestQsoUtcMillis = earliest,
            latestQsoUtcMillis = latest,
        )
    }

    fun loadWorkedIndex(): QsoWorkedIndex {
        val conn = requireConnection()
        val builder = QsoWorkedIndex.Builder()
        conn.prepare(
            "SELECT DISTINCT callsign, base_callsign, band, effective_mode, grid4, dxcc, cq_zone, itu_zone FROM qso_records"
        ).use { stmt ->
            while (stmt.step()) {
                builder.add(
                    callsign = stmt.getText(0),
                    baseCallsign = stmt.getText(1),
                    band = stmt.getText(2),
                    effectiveMode = stmt.getText(3),
                    grid4 = stmt.getText(4),
                    dxcc = stmt.getOptionalInt(5),
                    cqZone = stmt.getOptionalInt(6),
                    ituZone = stmt.getOptionalInt(7),
                )
            }
        }
        return builder.build()
    }

    private fun hasDbDuplicate(
        stmtWithUuid: SQLiteStatement,
        stmtNoUuid: SQLiteStatement,
        candidate: QsoRecord,
        rule: DuplicateMatchRule,
        maxExistingId: Long,
    ): Boolean {
        val tol = rule.timeToleranceMillis
        val minUtc = candidate.qsoStartUtcMillis - tol
        val maxUtc = candidate.qsoStartUtcMillis + tol
        val stmt = if (candidate.uuid.isNotEmpty()) {
            stmtWithUuid.reset()
            stmtWithUuid.clearBindings()
            stmtWithUuid.bindText(1, candidate.uuid)
            stmtWithUuid.bindText(2, candidate.callsign)
            stmtWithUuid.bindLong(3, minUtc)
            stmtWithUuid.bindLong(4, maxUtc)
            stmtWithUuid
        } else {
            stmtNoUuid.reset()
            stmtNoUuid.clearBindings()
            stmtNoUuid.bindText(1, candidate.callsign)
            stmtNoUuid.bindLong(2, minUtc)
            stmtNoUuid.bindLong(3, maxUtc)
            stmtNoUuid
        }
        try {
            while (stmt.step()) {
                val existing = readDuplicateRow(stmt)
                if (existing.id <= maxExistingId && QsoDuplicateMatcher.isDuplicate(candidate, existing, rule)) {
                    return true
                }
            }
            return false
        } finally {
            stmt.reset()
        }
    }

    /** 编辑记录时若主文本字段变更且调用方未显式改动扩展字段，清除对应的过期 ASCII/INTL 伴生标签。 */
    private fun pruneStaleIntlTwins(existing: QsoRecord, updated: QsoRecord): List<AdiField> {
        if (updated.extraFields.isEmpty() || updated.extraFields != existing.extraFields) {
            return updated.extraFields
        }
        val staleNames = HashSet<String>()
        if (updated.name != existing.name) { staleNames += "NAME"; staleNames += "NAME_INTL" }
        if (updated.qth != existing.qth) { staleNames += "QTH"; staleNames += "QTH_INTL" }
        if (updated.country != existing.country) { staleNames += "COUNTRY"; staleNames += "COUNTRY_INTL" }
        if (updated.myRig != existing.myRig) { staleNames += "MY_RIG"; staleNames += "MY_RIG_INTL" }
        if (updated.myAntenna != existing.myAntenna) { staleNames += "MY_ANTENNA"; staleNames += "MY_ANTENNA_INTL" }
        if (updated.rig != existing.rig) { staleNames += "RIG"; staleNames += "RIG_INTL" }
        if (updated.comment != existing.comment) { staleNames += "COMMENT"; staleNames += "COMMENT_INTL" }
        if (updated.notes != existing.notes) { staleNames += "NOTES"; staleNames += "NOTES_INTL" }
        if (staleNames.isEmpty()) return updated.extraFields
        return updated.extraFields.filterNot { it.normalizedName in staleNames }
    }

    private fun readDuplicateRow(stmt: SQLiteStatement): QsoRecord = QsoRecord(
        id = stmt.getLong(0),
        uuid = stmt.getText(1),
        callsign = stmt.getText(2),
        qsoStartUtcMillis = stmt.getLong(3),
        freqHz = stmt.getOptionalLong(4),
        band = stmt.getText(5),
        mode = stmt.getText(6),
        submode = stmt.getText(7),
    )

    private fun configurePragmas(conn: SQLiteConnection) {
        conn.prepare("PRAGMA busy_timeout = 5000").use { it.step() }
        if (databasePath != IN_MEMORY_PATH) {
            conn.prepare("PRAGMA journal_mode = WAL").use { it.step() }
            conn.execSQL("PRAGMA synchronous = NORMAL")
        }
        conn.execSQL("PRAGMA foreign_keys = ON")
    }

    private fun migrateSchema(conn: SQLiteConnection) {
        val currentVersion = querySingleLong(conn, "PRAGMA user_version").toInt()
        if (currentVersion == SCHEMA_VERSION) return
        if (currentVersion > SCHEMA_VERSION) {
            throw QsoLogException(
                QsoLogErrorCode.STORAGE_ERROR,
                message = "Unsupported QSO log database schema version: $currentVersion > $SCHEMA_VERSION",
            )
        }
        inTransaction {
            if (currentVersion == 0) {
                conn.execSQL(CREATE_TABLE_SQL)
                for (indexSql in CREATE_INDEX_SQLS) {
                    conn.execSQL(indexSql)
                }
            }
            conn.execSQL("PRAGMA user_version = $SCHEMA_VERSION")
        }
    }

    private fun requireConnection(): SQLiteConnection {
        if (closed) throw QsoLogException(QsoLogErrorCode.CLOSED, message = "QSO log store is closed")
        return connection ?: run {
            open()
            checkNotNull(connection)
        }
    }

    private inline fun <T> inTransaction(block: () -> T): T {
        val conn = requireConnection()
        conn.execSQL("BEGIN IMMEDIATE")
        try {
            val result = block()
            conn.execSQL("COMMIT")
            return result
        } catch (t: Throwable) {
            try {
                conn.execSQL("ROLLBACK")
            } catch (_: Throwable) {
                // 忽略回滚失败，保留原始事务异常
            }
            throw t
        }
    }

    private fun prepareForInsert(record: QsoRecord, nowUtcMillis: Long): QsoRecord {
        val norm = record.normalized()
        val uuid = norm.uuid.trim().ifEmpty { generateQsoUuid() }
        val createdAt = if (norm.createdAtUtcMillis > 0L) norm.createdAtUtcMillis else nowUtcMillis
        val updatedAt = if (norm.updatedAtUtcMillis > 0L) norm.updatedAtUtcMillis else nowUtcMillis
        return norm.copy(
            uuid = uuid,
            createdAtUtcMillis = createdAt,
            updatedAtUtcMillis = updatedAt,
        )
    }

    private fun bindInsert(stmt: SQLiteStatement, r: QsoRecord) {
        var i = 1
        stmt.bindText(i++, r.uuid)
        stmt.bindText(i++, r.callsign)
        stmt.bindText(i++, r.baseCallsign)
        stmt.bindLong(i++, r.qsoStartUtcMillis)
        stmt.bindOptionalLong(i++, r.qsoEndUtcMillis)
        stmt.bindText(i++, r.qsoDate)
        stmt.bindText(i++, r.timeOn)
        stmt.bindOptionalLong(i++, r.freqHz)
        stmt.bindOptionalLong(i++, r.freqRxHz)
        stmt.bindText(i++, r.effectiveBand)
        stmt.bindText(i++, r.effectiveBandRx)
        stmt.bindText(i++, r.mode)
        stmt.bindText(i++, r.submode)
        stmt.bindText(i++, r.effectiveMode)
        stmt.bindText(i++, r.rstSent)
        stmt.bindText(i++, r.rstRcvd)
        stmt.bindText(i++, r.gridsquare)
        stmt.bindText(i++, r.grid4)
        stmt.bindText(i++, r.myGridsquare)
        stmt.bindText(i++, r.stationCallsign)
        stmt.bindText(i++, r.operatorCallsign)
        stmt.bindOptionalDouble(i++, r.txPowerWatts)
        stmt.bindText(i++, r.name)
        stmt.bindText(i++, r.qth)
        stmt.bindText(i++, r.country)
        stmt.bindOptionalInt(i++, r.dxcc)
        stmt.bindOptionalInt(i++, r.cqZone)
        stmt.bindOptionalInt(i++, r.ituZone)
        stmt.bindText(i++, r.state)
        stmt.bindText(i++, r.myRig)
        stmt.bindText(i++, r.myAntenna)
        stmt.bindText(i++, r.rig)
        stmt.bindText(i++, r.comment)
        stmt.bindText(i++, r.notes)
        stmt.bindText(i++, r.potaRef)
        stmt.bindText(i++, r.myPotaRef)
        stmt.bindText(i++, r.sotaRef)
        stmt.bindText(i++, r.mySotaRef)
        stmt.bindText(i++, r.iota)
        stmt.bindText(i++, r.contestId)
        stmt.bindText(i++, r.stx)
        stmt.bindText(i++, r.srx)
        stmt.bindText(i++, r.propMode)
        stmt.bindText(i++, r.satName)
        stmt.bindText(i++, AdiWriter.encodeFieldSequence(r.extraFields))
        stmt.bindLong(i++, r.createdAtUtcMillis)
        stmt.bindLong(i, r.updatedAtUtcMillis)
    }

    private fun bindUpdate(stmt: SQLiteStatement, r: QsoRecord) {
        var i = 1
        stmt.bindText(i++, r.callsign)
        stmt.bindText(i++, r.baseCallsign)
        stmt.bindLong(i++, r.qsoStartUtcMillis)
        stmt.bindOptionalLong(i++, r.qsoEndUtcMillis)
        stmt.bindText(i++, r.qsoDate)
        stmt.bindText(i++, r.timeOn)
        stmt.bindOptionalLong(i++, r.freqHz)
        stmt.bindOptionalLong(i++, r.freqRxHz)
        stmt.bindText(i++, r.effectiveBand)
        stmt.bindText(i++, r.effectiveBandRx)
        stmt.bindText(i++, r.mode)
        stmt.bindText(i++, r.submode)
        stmt.bindText(i++, r.effectiveMode)
        stmt.bindText(i++, r.rstSent)
        stmt.bindText(i++, r.rstRcvd)
        stmt.bindText(i++, r.gridsquare)
        stmt.bindText(i++, r.grid4)
        stmt.bindText(i++, r.myGridsquare)
        stmt.bindText(i++, r.stationCallsign)
        stmt.bindText(i++, r.operatorCallsign)
        stmt.bindOptionalDouble(i++, r.txPowerWatts)
        stmt.bindText(i++, r.name)
        stmt.bindText(i++, r.qth)
        stmt.bindText(i++, r.country)
        stmt.bindOptionalInt(i++, r.dxcc)
        stmt.bindOptionalInt(i++, r.cqZone)
        stmt.bindOptionalInt(i++, r.ituZone)
        stmt.bindText(i++, r.state)
        stmt.bindText(i++, r.myRig)
        stmt.bindText(i++, r.myAntenna)
        stmt.bindText(i++, r.rig)
        stmt.bindText(i++, r.comment)
        stmt.bindText(i++, r.notes)
        stmt.bindText(i++, r.potaRef)
        stmt.bindText(i++, r.myPotaRef)
        stmt.bindText(i++, r.sotaRef)
        stmt.bindText(i++, r.mySotaRef)
        stmt.bindText(i++, r.iota)
        stmt.bindText(i++, r.contestId)
        stmt.bindText(i++, r.stx)
        stmt.bindText(i++, r.srx)
        stmt.bindText(i++, r.propMode)
        stmt.bindText(i++, r.satName)
        stmt.bindText(i++, AdiWriter.encodeFieldSequence(r.extraFields))
        stmt.bindLong(i++, r.updatedAtUtcMillis)
        stmt.bindLong(i, r.id)
    }

    private fun readRow(stmt: SQLiteStatement): QsoRecord = QsoRecord(
        id = stmt.getLong(0),
        uuid = stmt.getText(1),
        callsign = stmt.getText(2),
        qsoStartUtcMillis = stmt.getLong(3),
        qsoEndUtcMillis = stmt.getOptionalLong(4),
        freqHz = stmt.getOptionalLong(5),
        freqRxHz = stmt.getOptionalLong(6),
        band = stmt.getText(7),
        bandRx = stmt.getText(8),
        mode = stmt.getText(9),
        submode = stmt.getText(10),
        rstSent = stmt.getText(11),
        rstRcvd = stmt.getText(12),
        gridsquare = stmt.getText(13),
        myGridsquare = stmt.getText(14),
        stationCallsign = stmt.getText(15),
        operatorCallsign = stmt.getText(16),
        txPowerWatts = stmt.getOptionalDouble(17),
        name = stmt.getText(18),
        qth = stmt.getText(19),
        country = stmt.getText(20),
        dxcc = stmt.getOptionalInt(21),
        cqZone = stmt.getOptionalInt(22),
        ituZone = stmt.getOptionalInt(23),
        state = stmt.getText(24),
        myRig = stmt.getText(25),
        myAntenna = stmt.getText(26),
        rig = stmt.getText(27),
        comment = stmt.getText(28),
        notes = stmt.getText(29),
        potaRef = stmt.getText(30),
        myPotaRef = stmt.getText(31),
        sotaRef = stmt.getText(32),
        mySotaRef = stmt.getText(33),
        iota = stmt.getText(34),
        contestId = stmt.getText(35),
        stx = stmt.getText(36),
        srx = stmt.getText(37),
        propMode = stmt.getText(38),
        satName = stmt.getText(39),
        extraFields = AdiReader.parseFieldSequence(stmt.getText(40)),
        createdAtUtcMillis = stmt.getLong(41),
        updatedAtUtcMillis = stmt.getLong(42),
    )

    private class WhereClause(
        val sql: String,
        private val binders: List<(SQLiteStatement, Int) -> Unit>,
    ) {
        fun bind(stmt: SQLiteStatement): Int {
            var idx = 1
            for (binder in binders) {
                binder(stmt, idx++)
            }
            return idx
        }
    }

    private fun buildWhereClause(filter: QsoFilter): WhereClause {
        val clauses = ArrayList<String>()
        val binders = ArrayList<(SQLiteStatement, Int) -> Unit>()

        val search = filter.searchQuery.trim()
        if (search.isNotEmpty()) {
            val pattern = "%${escapeLike(search)}%"
            val cols = listOf(
                "callsign",
                "gridsquare",
                "name",
                "qth",
                "country",
                "comment",
                "notes",
                "pota_ref",
                "my_pota_ref",
                "sota_ref",
                "my_sota_ref",
                "iota",
                "contest_id",
            )
            clauses += cols.joinToString(prefix = "(", separator = " OR ", postfix = ")") {
                "$it LIKE ? ESCAPE '\\'"
            }
            repeat(cols.size) {
                binders += { stmt, idx -> stmt.bindText(idx, pattern) }
            }
        }

        val call = QsoCallsign.normalize(filter.callsign)
        if (call.isNotEmpty()) {
            clauses += "callsign = ?"
            binders += { stmt, idx -> stmt.bindText(idx, call) }
        }

        val band = AdifBand.normalize(filter.band)
        if (band.isNotEmpty()) {
            clauses += "band = ?"
            binders += { stmt, idx -> stmt.bindText(idx, band) }
        }

        val modeRaw = filter.mode?.trim()?.uppercase().orEmpty()
        if (modeRaw.isNotEmpty()) {
            val eff = AdifModeNormalizer.effectiveMode(modeRaw)
            clauses += "(mode = ? OR effective_mode = ?)"
            binders += { stmt, idx -> stmt.bindText(idx, modeRaw) }
            binders += { stmt, idx -> stmt.bindText(idx, eff) }
        }

        val station = QsoCallsign.normalize(filter.stationCallsign)
        if (station.isNotEmpty()) {
            clauses += "station_callsign = ?"
            binders += { stmt, idx -> stmt.bindText(idx, station) }
        }

        val gridPrefix = filter.gridPrefix?.trim()?.uppercase().orEmpty()
        if (gridPrefix.isNotEmpty()) {
            val pattern = "${escapeLike(gridPrefix)}%"
            clauses += "UPPER(gridsquare) LIKE ? ESCAPE '\\'"
            binders += { stmt, idx -> stmt.bindText(idx, pattern) }
        }

        filter.startUtcMillis?.let { start ->
            clauses += "qso_start_utc_ms >= ?"
            binders += { stmt, idx -> stmt.bindLong(idx, start) }
        }

        filter.endUtcMillis?.let { end ->
            clauses += "qso_start_utc_ms <= ?"
            binders += { stmt, idx -> stmt.bindLong(idx, end) }
        }

        val sql = if (clauses.isEmpty()) "" else " WHERE " + clauses.joinToString(" AND ")
        return WhereClause(sql, binders)
    }

    private fun escapeLike(value: String): String =
        value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun querySingleLong(conn: SQLiteConnection, sql: String): Long =
        conn.prepare(sql).use { stmt -> if (stmt.step()) stmt.getLong(0) else 0L }

    private fun SQLiteStatement.bindOptionalLong(index: Int, value: Long?) {
        if (value == null) bindNull(index) else bindLong(index, value)
    }

    private fun SQLiteStatement.bindOptionalInt(index: Int, value: Int?) {
        if (value == null) bindNull(index) else bindLong(index, value.toLong())
    }

    private fun SQLiteStatement.bindOptionalDouble(index: Int, value: Double?) {
        if (value == null) bindNull(index) else bindDouble(index, value)
    }

    private fun SQLiteStatement.getOptionalLong(index: Int): Long? =
        if (isNull(index)) null else getLong(index)

    private fun SQLiteStatement.getOptionalInt(index: Int): Int? =
        if (isNull(index)) null else getInt(index)

    private fun SQLiteStatement.getOptionalDouble(index: Int): Double? =
        if (isNull(index)) null else getDouble(index)

    internal data class ImportExecutionSummary(
        val header: AdiHeader?,
        val totalRecordsRead: Int,
        val acceptedCount: Int,
        val duplicateExistingCount: Int,
        val duplicateInFileCount: Int,
        val invalidCount: Int,
        val stationCallsignMismatchCount: Int,
        val stationCallsignMissingCount: Int,
        val mismatchedStationCallsigns: Set<String>,
        val diagnostics: List<AdiDiagnostic>,
    )

    companion object {
        const val IN_MEMORY_PATH = ":memory:"
        private const val SCHEMA_VERSION = 1
        private const val MAX_PAGE_SIZE = 1_000
        private const val EXPORT_BATCH_SIZE = 500
        private const val DELETE_CHUNK_SIZE = 500

        private const val DUPLICATE_LOOKUP_COLUMNS =
            "id, uuid, callsign, qso_start_utc_ms, freq_hz, band, mode, submode"

        private const val SELECT_COLUMNS = """
            id, uuid, callsign, qso_start_utc_ms, qso_end_utc_ms,
            freq_hz, freq_rx_hz, band, band_rx, mode, submode,
            rst_sent, rst_rcvd, gridsquare, my_gridsquare,
            station_callsign, operator_callsign, tx_power_watts,
            name, qth, country, dxcc, cq_zone, itu_zone, state,
            my_rig, my_antenna, rig, comment, notes,
            pota_ref, my_pota_ref, sota_ref, my_sota_ref, iota,
            contest_id, stx, srx, prop_mode, sat_name,
            extra_adif, created_at_utc_ms, updated_at_utc_ms
        """

        private const val CREATE_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS qso_records (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                uuid TEXT NOT NULL UNIQUE,
                callsign TEXT NOT NULL,
                base_callsign TEXT NOT NULL,
                qso_start_utc_ms INTEGER NOT NULL,
                qso_end_utc_ms INTEGER,
                qso_date TEXT NOT NULL,
                time_on TEXT NOT NULL,
                freq_hz INTEGER,
                freq_rx_hz INTEGER,
                band TEXT NOT NULL DEFAULT '',
                band_rx TEXT NOT NULL DEFAULT '',
                mode TEXT NOT NULL DEFAULT '',
                submode TEXT NOT NULL DEFAULT '',
                effective_mode TEXT NOT NULL DEFAULT '',
                rst_sent TEXT NOT NULL DEFAULT '',
                rst_rcvd TEXT NOT NULL DEFAULT '',
                gridsquare TEXT NOT NULL DEFAULT '',
                grid4 TEXT NOT NULL DEFAULT '',
                my_gridsquare TEXT NOT NULL DEFAULT '',
                station_callsign TEXT NOT NULL DEFAULT '',
                operator_callsign TEXT NOT NULL DEFAULT '',
                tx_power_watts REAL,
                name TEXT NOT NULL DEFAULT '',
                qth TEXT NOT NULL DEFAULT '',
                country TEXT NOT NULL DEFAULT '',
                dxcc INTEGER,
                cq_zone INTEGER,
                itu_zone INTEGER,
                state TEXT NOT NULL DEFAULT '',
                my_rig TEXT NOT NULL DEFAULT '',
                my_antenna TEXT NOT NULL DEFAULT '',
                rig TEXT NOT NULL DEFAULT '',
                comment TEXT NOT NULL DEFAULT '',
                notes TEXT NOT NULL DEFAULT '',
                pota_ref TEXT NOT NULL DEFAULT '',
                my_pota_ref TEXT NOT NULL DEFAULT '',
                sota_ref TEXT NOT NULL DEFAULT '',
                my_sota_ref TEXT NOT NULL DEFAULT '',
                iota TEXT NOT NULL DEFAULT '',
                contest_id TEXT NOT NULL DEFAULT '',
                stx TEXT NOT NULL DEFAULT '',
                srx TEXT NOT NULL DEFAULT '',
                prop_mode TEXT NOT NULL DEFAULT '',
                sat_name TEXT NOT NULL DEFAULT '',
                extra_adif TEXT NOT NULL DEFAULT '',
                created_at_utc_ms INTEGER NOT NULL,
                updated_at_utc_ms INTEGER NOT NULL
            )
        """

        private val CREATE_INDEX_SQLS = listOf(
            "CREATE INDEX IF NOT EXISTS idx_qso_time ON qso_records (qso_start_utc_ms DESC, id DESC)",
            "CREATE INDEX IF NOT EXISTS idx_qso_callsign ON qso_records (callsign, qso_start_utc_ms)",
            "CREATE INDEX IF NOT EXISTS idx_qso_base_callsign ON qso_records (base_callsign, band, effective_mode)",
            "CREATE INDEX IF NOT EXISTS idx_qso_band_mode ON qso_records (band, effective_mode, qso_start_utc_ms DESC)",
            "CREATE INDEX IF NOT EXISTS idx_qso_grid4 ON qso_records (grid4, band, effective_mode)",
            "CREATE INDEX IF NOT EXISTS idx_qso_station ON qso_records (station_callsign, qso_start_utc_ms DESC)",
        )

        private const val INSERT_SQL = """
            INSERT INTO qso_records (
                uuid, callsign, base_callsign, qso_start_utc_ms, qso_end_utc_ms,
                qso_date, time_on, freq_hz, freq_rx_hz, band, band_rx,
                mode, submode, effective_mode, rst_sent, rst_rcvd,
                gridsquare, grid4, my_gridsquare, station_callsign, operator_callsign,
                tx_power_watts, name, qth, country, dxcc, cq_zone, itu_zone, state,
                my_rig, my_antenna, rig, comment, notes,
                pota_ref, my_pota_ref, sota_ref, my_sota_ref, iota,
                contest_id, stx, srx, prop_mode, sat_name,
                extra_adif, created_at_utc_ms, updated_at_utc_ms
            ) VALUES (
                ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?,
                ?, ?, ?
            )
        """

        private const val UPDATE_SQL = """
            UPDATE qso_records SET
                callsign = ?, base_callsign = ?, qso_start_utc_ms = ?, qso_end_utc_ms = ?,
                qso_date = ?, time_on = ?, freq_hz = ?, freq_rx_hz = ?, band = ?, band_rx = ?,
                mode = ?, submode = ?, effective_mode = ?, rst_sent = ?, rst_rcvd = ?,
                gridsquare = ?, grid4 = ?, my_gridsquare = ?, station_callsign = ?, operator_callsign = ?,
                tx_power_watts = ?, name = ?, qth = ?, country = ?, dxcc = ?, cq_zone = ?, itu_zone = ?, state = ?,
                my_rig = ?, my_antenna = ?, rig = ?, comment = ?, notes = ?,
                pota_ref = ?, my_pota_ref = ?, sota_ref = ?, my_sota_ref = ?, iota = ?,
                contest_id = ?, stx = ?, srx = ?, prop_mode = ?, sat_name = ?,
                extra_adif = ?, updated_at_utc_ms = ?
            WHERE id = ?
        """
    }
}
