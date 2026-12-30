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

import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QsoLogSessionTest {
    private fun newMemorySession(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        nowMillis: () -> Long = { 1_798_500_000_000L },
    ): QsoLogSession = QsoLogSession(
        store = QsoSqliteStore(QsoSqliteStore.IN_MEMORY_PATH),
        dbDispatcher = dispatcher,
        clock = nowMillis,
    )

    @Test
    fun crudValidationPaginationAndFilteringWorkEndToEnd() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var clockMs = AdifDateTime.toEpochMillis("20261229", "100000")!!
        val session = newMemorySession(dispatcher) { clockMs }

        try {
            val initState = session.initialize()
            assertTrue(initState.ready)
            assertEquals(0L, initState.revision)
            assertEquals(0, initState.stats.totalQsos)

            // 校验非法记录（含非法扩展字段名）会被拒绝
            val validationEx = assertFailsWith<QsoLogException> {
                session.logQso(
                    QsoRecord(
                        callsign = "",
                        qsoStartUtcMillis = clockMs,
                        qsoEndUtcMillis = clockMs - 5_000L,
                        mode = "",
                        gridsquare = "ZZ99",
                        txPowerWatts = -5.0,
                        extraFields = listOf(AdiField("BAD NAME", "value")),
                    )
                )
            }
            assertEquals(QsoLogErrorCode.VALIDATION_FAILED, validationEx.code)
            assertTrue(QsoValidationError.EMPTY_CALLSIGN in validationEx.validationErrors)
            assertTrue(QsoValidationError.END_BEFORE_START in validationEx.validationErrors)
            assertTrue(QsoValidationError.EMPTY_MODE in validationEx.validationErrors)
            assertTrue(QsoValidationError.INVALID_GRIDSQUARE in validationEx.validationErrors)
            assertTrue(QsoValidationError.INVALID_TX_POWER in validationEx.validationErrors)
            assertTrue(QsoValidationError.INVALID_EXTRA_FIELD in validationEx.validationErrors)

            // 使用 FT8 草稿构建器与通用构建器写入 3 条记录
            val q1 = session.logQso(
                QsoDraftBuilder.forFt8(
                    remoteCallsign = "ja1abc",
                    qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "100000")!!,
                    qsoEndUtcMillis = AdifDateTime.toEpochMillis("20261229", "100115")!!,
                    ownCallsign = "bg5geb",
                    myGrid = "om89xb",
                    remoteGrid = "pm95vq",
                    rstSentDb = -12,
                    rstRcvdDb = 3,
                    dialFreqHz = 14_074_000L,
                    audioOffsetHz = 1500,
                    radioName = RadioName.G90S,
                    txPowerWatts = 20.0,
                    comment = "杭州 100% 信号",
                ).copy(extraFields = listOf(AdiField("LOTW_QSL_SENT", "Y")))
            )
            assertTrue(q1.id > 0L)
            assertTrue(q1.uuid.isNotBlank())
            assertEquals("JA1ABC", q1.callsign)
            assertEquals(14_075_500L, q1.freqHz)
            assertEquals("20m", q1.effectiveBand)
            assertEquals("-12", q1.rstSent)
            assertEquals("+03", q1.rstRcvd)
            assertEquals("G90S", q1.myRig)

            clockMs += 60_000L
            val q2 = session.logQso(
                QsoDraftBuilder.forMode(
                    remoteCallsign = "BV2/BG5GEB/P",
                    mode = "USB",
                    qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "110000")!!,
                    freqHz = 7_055_000L,
                    rstSent = "59",
                    rstRcvd = "59",
                    remoteGrid = "PL05",
                    ownCallsign = "BG5GEB",
                    comment = "POTA CN-0001",
                ).copy(potaRef = "CN-0001", qth = "台北")
            )
            assertEquals("SSB", q2.mode)
            assertEquals("USB", q2.submode)
            assertEquals("40m", q2.effectiveBand)

            clockMs += 60_000L
            val q3 = session.logQso(
                QsoDraftBuilder.forMode(
                    remoteCallsign = "W1AW",
                    mode = "FT4",
                    qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "120000")!!,
                    freqHz = 21_140_000L,
                    rstSent = "-05",
                    rstRcvd = "-01",
                    remoteGrid = "FN31pr",
                    ownCallsign = "BG5GEB",
                )
            )
            assertEquals("MFSK", q3.mode)
            assertEquals("FT4", q3.submode)
            assertEquals("15m", q3.effectiveBand)

            // 统计与版本号
            val state = session.currentState
            assertEquals(3L, state.revision)
            assertEquals(3, state.stats.totalQsos)
            assertEquals(3, state.stats.uniqueCallsigns)
            assertEquals(3, state.stats.uniqueGrids4)
            assertEquals(1, state.stats.countByBand["20m"])
            assertEquals(1, state.stats.countByMode["FT4"])

            // 分页与排序
            val page1 = session.query(QsoFilter(sortOrder = QsoSortOrder.NEWEST_FIRST), offset = 0, limit = 2)
            assertEquals(3, page1.totalCount)
            assertEquals(listOf("W1AW", "BV2/BG5GEB/P"), page1.items.map { it.callsign })
            assertTrue(page1.hasMore)

            val page2 = session.query(QsoFilter(sortOrder = QsoSortOrder.NEWEST_FIRST), offset = 2, limit = 2)
            assertEquals(listOf("JA1ABC"), page2.items.map { it.callsign })
            assertFalse(page2.hasMore)

            val byFreq = session.query(QsoFilter(sortOrder = QsoSortOrder.FREQ_ASC), offset = 0, limit = 10)
            assertEquals(listOf("BV2/BG5GEB/P", "JA1ABC", "W1AW"), byFreq.items.map { it.callsign })

            // 关键词检索（含 SQL LIKE 通配符 % 转义、中文备注、POTA 参考号）
            val percentSearch = session.query(QsoFilter(searchQuery = "100%"))
            assertEquals(listOf("JA1ABC"), percentSearch.items.map { it.callsign })
            val zhSearch = session.query(QsoFilter(searchQuery = "台北"))
            assertEquals(listOf("BV2/BG5GEB/P"), zhSearch.items.map { it.callsign })

            // 模式筛选同时支持父模式（SSB -> USB）和子模式（FT4）
            assertEquals(1, session.query(QsoFilter(mode = "SSB")).totalCount)
            assertEquals(1, session.query(QsoFilter(mode = "USB")).totalCount)
            assertEquals(1, session.query(QsoFilter(mode = "FT4")).totalCount)

            // 更新并保持 UUID 与创建时间不变
            clockMs += 60_000L
            val updated = session.updateQso(q1.copy(comment = "更新后备注", qth = "东京"))
            assertEquals(q1.uuid, updated.uuid)
            assertEquals(q1.createdAtUtcMillis, updated.createdAtUtcMillis)
            assertTrue(updated.updatedAtUtcMillis > q1.updatedAtUtcMillis)
            assertEquals("东京", session.getByUuid(q1.uuid)?.qth)
            assertEquals("Y", session.getById(q1.id)?.extraField("LOTW_QSL_SENT"))

            // 更新不存在的 ID 抛出 NOT_FOUND
            val notFoundEx = assertFailsWith<QsoLogException> {
                session.updateQso(q1.copy(id = 99999L))
            }
            assertEquals(QsoLogErrorCode.NOT_FOUND, notFoundEx.code)

            // 删除单条与清空
            assertTrue(session.deleteQso(q3.id))
            assertNull(session.getById(q3.id))
            assertEquals(2, session.currentState.stats.totalQsos)

            assertEquals(2, session.clearAll())
            assertEquals(0, session.currentState.stats.totalQsos)
        } finally {
            session.closeAndJoin()
        }
    }

    @Test
    fun workedIndexAndFt8B4DetectionWorkSynchronously() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = newMemorySession(dispatcher)

        try {
            session.logQso(
                QsoDraftBuilder.forFt8(
                    remoteCallsign = "JA1ABC",
                    qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "100000")!!,
                    dialFreqHz = 14_074_000L,
                    remoteGrid = "PM95vq",
                )
            )
            session.logQso(
                QsoDraftBuilder.forFt8(
                    remoteCallsign = "BV2/BG5GEB/P",
                    qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "100500")!!,
                    dialFreqHz = 7_074_000L,
                    remoteGrid = "PL05",
                )
            )

            // 同波段同模式 -> B4
            val b4 = session.checkWorked("JA1ABC", band = "20m", mode = "FT8", gridsquare = "PM95aa")
            assertTrue(b4.isB4)
            assertTrue(b4.workedCallsign)
            assertTrue(b4.workedOnBand)
            assertTrue(b4.workedGrid4)
            assertTrue(b4.workedGrid4OnBandAndMode)
            assertFalse(b4.isNewCallsign)
            assertFalse(b4.isNewGrid)

            // 同呼号换波段 -> 非 B4，但已通联过该呼号
            val newBand = session.checkWorked("JA1ABC", band = "40m", mode = "FT8", gridsquare = "PM95")
            assertTrue(newBand.workedCallsign)
            assertFalse(newBand.workedOnBand)
            assertFalse(newBand.isB4)
            assertTrue(newBand.isNewBandForCallsign)
            assertTrue(newBand.workedGrid4)
            assertTrue(newBand.isNewGridOnBand)

            // 同呼号同波段换模式 -> 非 B4
            val newMode = session.checkWorked("JA1ABC", band = "20m", mode = "FT4")
            assertTrue(newMode.workedOnBand)
            assertFalse(newMode.isB4)

            // 复合呼号基础呼号匹配
            assertFalse(session.checkWorked("BG5GEB", band = "40m", mode = "FT8", matchBaseCallsign = false).isB4)
            assertTrue(session.checkWorked("BG5GEB", band = "40m", mode = "FT8", matchBaseCallsign = true).isB4)

            // 直接检查 Ft8Message（含正常呼号、未解析哈希与自由文本）
            val msgWorked = Ft8Message(callsignFrom = "JA1ABC", callsignTo = "CQ", maidenGrid = "PM95")
            val msgNew = Ft8Message(callsignFrom = "VK2XYZ", callsignTo = "CQ", maidenGrid = "QF56")
            val msgUnresolved = Ft8Message(callsignFrom = "<...>", callsignTo = "CQ")
            val msgFreeText = Ft8Message(i3 = 0, n3 = 0, extraInfo = "TNX 73 ALL")
            assertTrue(session.checkFt8Worked(msgWorked, band = "20m").isB4)
            val newStatus = session.checkFt8Worked(msgNew, band = "20m")
            assertTrue(newStatus.isNewCallsign)
            assertTrue(newStatus.isNewGrid)
            assertFalse(newStatus.isB4)

            // 未解析哈希与自由文本不应误报新呼号/新波段
            val unresolvedStatus = session.checkFt8Worked(msgUnresolved, band = "20m")
            assertFalse(unresolvedStatus.hasValidCallsign)
            assertFalse(unresolvedStatus.isNewCallsign)
            assertFalse(unresolvedStatus.isNewBandForCallsign)
            val freeTextStatus = session.checkFt8Worked(msgFreeText, band = "20m")
            assertFalse(freeTextStatus.isNewCallsign)
            assertFalse(freeTextStatus.isNewBandForCallsign)

            // 未配置波段（band 为空）时不应误报新波段呼号或新波段网格
            val noBandStatus = session.checkWorked("JA1ABC", band = "", mode = "FT8", gridsquare = "PM95")
            assertTrue(noBandStatus.workedCallsign)
            assertTrue(noBandStatus.workedGrid4)
            assertFalse(noBandStatus.hasBand)
            assertFalse(noBandStatus.isNewBandForCallsign)
            assertFalse(noBandStatus.isNewGridOnBand)
        } finally {
            session.closeAndJoin()
        }
    }

    @Test
    fun previewAndImportRejectCallsignsThatNormalizeToEmpty() = runTest {
        val session = newMemorySession(StandardTestDispatcher(testScheduler))
        try {
            val fields = "<QSO_DATE:8>20261229<TIME_ON:6>120000<MODE:3>FT8<EOR>"
            val text = "<CALL:3>< >$fields<CALL:8>BG5GEB/P$fields"
            val preview = session.inspectAdiText(text)
            assertEquals(1, preview.newRecordsCount)
            assertEquals(1, preview.invalidCount)
            assertTrue(preview.diagnostics.any { it.code == AdiDiagnosticCode.MISSING_CALLSIGN })
            val result = session.importAdiText(text)
            assertEquals(1, result.importedCount)
            assertEquals(1, result.invalidCount)
            assertEquals("BG5GEB/P", AdiReader.parse(session.exportAdiText()).records.single().get("CALL"))
        } finally {
            session.closeAndJoin()
        }
    }

    @Test
    fun importAutoDeduplicatesAndWarnsWithoutRejectingStationCallsignMismatch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = newMemorySession(dispatcher)

        try {
            // 先预置一条已有记录：JA1ABC 20m FT8 12:00:00
            session.logQso(
                QsoDraftBuilder.forFt8(
                    remoteCallsign = "JA1ABC",
                    qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "120000")!!,
                    ownCallsign = "BG5GEB",
                    dialFreqHz = 14_074_000L,
                )
            )

            val incomingAdi = """
                <ADIF_VER:5>3.1.5
                <EOH>
                1. 与库内已有记录时间差 30 秒：应判定为库内重复自动跳过
                <CALL:6>JA1ABC<QSO_DATE:8>20261229<TIME_ON:6>120030<BAND:3>20m<MODE:3>FT8<STATION_CALLSIGN:6>BG5GEB<EOR>
                2. 匹配本台呼号的新记录
                <CALL:4>W1AW<QSO_DATE:8>20261229<TIME_ON:6>121000<BAND:3>20m<MODE:3>FT8<STATION_CALLSIGN:6>BG5GEB<EOR>
                3. 文件内自重复（同 W1AW，时间差 45 秒，HHMM 精度）：应判定为文件内重复自动跳过
                <CALL:4>W1AW<QSO_DATE:8>20261229<TIME_ON:4>1210<BAND:3>20m<MODE:3>FT8<STATION_CALLSIGN:6>BG5GEB<EOR>
                4. 台站呼号不匹配（BA1AA）：应警告但仍然导入
                <CALL:5>DL1AB<QSO_DATE:8>20261229<TIME_ON:6>122000<BAND:3>40m<MODE:3>FT4<STATION_CALLSIGN:5>BA1AA<EOR>
                5. 省略 STATION_CALLSIGN，回退 OPERATOR 仍不匹配（BD7XYZ）：应警告但仍然导入
                <CALL:6>VK2XYZ<QSO_DATE:8>20261229<TIME_ON:6>123000<BAND:3>15m<MODE:3>USB<OPERATOR:6>BD7XYZ<EOR>
                6. 既无 STATION_CALLSIGN 也无 OPERATOR：记录缺失警告且仍然导入
                <CALL:6>BH4AAA<QSO_DATE:8>20261229<TIME_ON:6>124000<BAND:3>20m<MODE:2>CW<EOR>
                7. 缺少 CALL 的非法记录：跳过并计入 invalidCount
                <QSO_DATE:8>20261229<TIME_ON:6>125000<BAND:3>20m<MODE:3>FT8<EOR>
            """.trimIndent()

            val options = AdiImportOptions(expectedStationCallsign = "bg5geb")

            // 导入前预检：不写入数据库
            val preview = session.inspectAdiText(incomingAdi, options)
            assertEquals(7, preview.totalRecordsRead)
            assertEquals(4, preview.newRecordsCount)
            assertEquals(1, preview.duplicateExistingCount)
            assertEquals(1, preview.duplicateInFileCount)
            assertEquals(2, preview.totalDuplicateCount)
            assertEquals(1, preview.invalidCount)
            assertTrue(preview.hasStationCallsignWarning)
            assertEquals(2, preview.stationCallsignMismatchCount)
            assertEquals(1, preview.stationCallsignMissingCount)
            assertEquals(setOf("BA1AA", "BD7XYZ"), preview.mismatchedStationCallsigns)
            assertEquals(1, session.currentState.stats.totalQsos) // 预检未修改数据库

            // 正式导入：结果与预检完全一致，且不匹配的记录也全部入库
            val result = session.importAdiText(incomingAdi, options)
            assertEquals(7, result.totalRecordsRead)
            assertEquals(4, result.importedCount)
            assertEquals(1, result.duplicateExistingCount)
            assertEquals(1, result.duplicateInFileCount)
            assertEquals(1, result.invalidCount)
            assertTrue(result.hasStationCallsignWarning)
            assertEquals(2, result.stationCallsignMismatchCount)
            assertEquals(1, result.stationCallsignMissingCount)
            assertEquals(setOf("BA1AA", "BD7XYZ"), result.mismatchedStationCallsigns)
            assertTrue(result.diagnostics.any { it.code == AdiDiagnosticCode.STATION_CALLSIGN_MISMATCH && it.detail == "BA1AA" })
            assertTrue(result.diagnostics.any { it.code == AdiDiagnosticCode.STATION_CALLSIGN_MISMATCH && it.detail == "BD7XYZ" })
            assertTrue(result.diagnostics.any { it.code == AdiDiagnosticCode.STATION_CALLSIGN_MISSING })
            assertTrue(result.diagnostics.any { it.code == AdiDiagnosticCode.MISSING_CALLSIGN })
            assertFalse(result.diagnostics.any { it.code == AdiDiagnosticCode.INVALID_TAG })

            assertEquals(5, session.currentState.stats.totalQsos)
            val all = session.query(QsoFilter(sortOrder = QsoSortOrder.OLDEST_FIRST), limit = 20).items
            assertEquals(listOf("JA1ABC", "W1AW", "DL1AB", "VK2XYZ", "BH4AAA"), all.map { it.callsign })

            // 再次导入同一文件：全部 6 条合法记录都被自动去重跳过，新增 0 条
            val secondImport = session.importAdiText(incomingAdi, options)
            assertEquals(0, secondImport.importedCount)
            assertEquals(6, secondImport.duplicateExistingCount)
            assertEquals(0, secondImport.duplicateInFileCount)
            assertEquals(1, secondImport.invalidCount)
            assertEquals(5, session.currentState.stats.totalQsos)
        } finally {
            session.closeAndJoin()
        }
    }

    @Test
    fun documentImportWaitsForConfirmationAndRechecksDuplicatesBeforeExport() = runTest {
        val session = newMemorySession(StandardTestDispatcher(testScheduler)) {
            AdifDateTime.toEpochMillis("20261229", "131500")!!
        }
        try {
            assertFalse(session.prepareAdiImport("not ADIF".encodeToByteArray(), "").hasRecords)
            val first = "<CALL:4>W1AW<QSO_DATE:8>20261229<TIME_ON:6>120000<MODE:3>FT8<EOR>"
            val second = "<CALL:5>DL1AB<QSO_DATE:8>20261229<TIME_ON:6>130000<MODE:2>CW<STATION_CALLSIGN:5>BA1AA<EOR>"
            val file = "$first$second$first<MODE:2>CW<EOR>".encodeToByteArray()
            val pending = session.prepareAdiImport(file, "bg5geb")
            assertEquals(2, pending.newRecordsCount)
            assertEquals(1, pending.totalDuplicateCount)
            assertEquals(1, pending.invalidCount)
            assertEquals(1, pending.stationCallsignMismatchCount)
            assertEquals(1, pending.stationCallsignMissingCount)
            assertEquals(0, session.prepareAdiExport().recordCount)

            session.importAdiText(first)
            val result = pending.confirm()
            assertEquals(1, result.importedCount)
            assertEquals(1, result.stationCallsignMismatchCount)

            val export = session.prepareAdiExport()
            assertEquals("USB-20261229-131500", export.fileStem)
            assertEquals("USB-20261229-131500.adi", export.fileName)
            assertEquals(2, export.recordCount)
            val doc = AdiReader.parse(export.text)
            assertEquals("20261229 131500", doc.header?.createdTimestamp)
            assertEquals(listOf("W1AW", "DL1AB"), doc.records.map { it.get("CALL") })
            val reimport = session.prepareAdiImport(export.text.encodeToByteArray(), "")
            assertTrue(reimport.hasRecords)
            assertEquals(0, reimport.newRecordsCount)
            assertEquals(2, reimport.totalDuplicateCount)
        } finally {
            session.closeAndJoin()
        }
    }

    @Test
    fun pathReaderAllowsExactlyTheLimitAndRejectsLargerFiles() {
        val path = PlatformLogFiles.createTempPath("bounded", ".adi")
        try {
            val bytes = ByteArray(16_385) { it.toByte() }
            PlatformLogFiles.writeBytesAtomic(path, bytes)
            assertTrue(bytes.contentEquals(PlatformLogFiles.readBytes(path, bytes.size)))
            val error = assertFailsWith<QsoLogException> { PlatformLogFiles.readBytes(path, bytes.size - 1) }
            assertEquals(QsoLogErrorCode.IO_ERROR, error.code)
            PlatformLogFiles.writeBytesAtomic(path, byteArrayOf())
            assertTrue(PlatformLogFiles.readBytes(path, 0).isEmpty())
        } finally {
            PlatformLogFiles.delete(path)
        }
    }

    @Test
    fun fullAdiFileExportAndSqlitePersistenceAcrossReopen() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dbPath = PlatformLogFiles.createTempPath("qso-log-test", ".db")
        val adiPath = PlatformLogFiles.createTempPath("qso-export-test", ".adi")
        val dbPath2 = PlatformLogFiles.createTempPath("qso-reimport-test", ".db")

        try {
            var exportedJa1Uuid = ""
            val session1 = QsoLogSession(
                store = QsoSqliteStore(dbPath),
                dbDispatcher = dispatcher,
                clock = { AdifDateTime.toEpochMillis("20261229", "180000")!! },
            )
            try {
                val savedJa1 = session1.logQso(
                    QsoDraftBuilder.forFt8(
                        remoteCallsign = "JA1ABC",
                        qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "150000")!!,
                        ownCallsign = "BG5GEB",
                        myGrid = "OM89xb",
                        remoteGrid = "PM95vq",
                        rstSentDb = -10,
                        rstRcvdDb = -4,
                        dialFreqHz = 14_074_000L,
                        audioOffsetHz = 1200,
                        comment = "测试中文备注",
                    ).copy(
                        qth = "东京",
                        extraFields = listOf(AdiField("LOTW_QSL_RCVD", "Y"), AdiField("MY_CNTY", "ZJ,HZ")),
                    )
                )
                exportedJa1Uuid = savedJa1.uuid
                session1.logQso(
                    QsoDraftBuilder.forMode(
                        remoteCallsign = "K1JT",
                        mode = "FT4",
                        qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "140000")!!,
                        freqHz = 7_047_500L,
                        ownCallsign = "BG5GEB",
                    )
                )
            } finally {
                session1.closeAndJoin()
            }

            // 重新打开同一 SQLite 文件，验证持久化数据完整恢复并全量导出至 .adi 文件
            val sessionReopened = QsoLogSession(
                store = QsoSqliteStore(dbPath),
                dbDispatcher = dispatcher,
                clock = { AdifDateTime.toEpochMillis("20261229", "190000")!! },
            )
            try {
                val state = sessionReopened.initialize()
                assertEquals(2, state.stats.totalQsos)
                assertTrue(sessionReopened.checkWorked("JA1ABC", band = "20m", mode = "FT8").isB4)

                val exportResult = sessionReopened.exportAdiFile(adiPath)
                assertEquals(2, exportResult.recordCount)
                assertTrue(exportResult.byteCount > 0)
                assertTrue(PlatformLogFiles.exists(adiPath))
            } finally {
                sessionReopened.closeAndJoin()
            }

            // 将导出的 .adi 文件导入全新 SQLite 库，验证顺序（按时间正序导出）与全字段无损
            val session2 = QsoLogSession(
                store = QsoSqliteStore(dbPath2),
                dbDispatcher = dispatcher,
            )
            try {
                val imported = session2.importAdiFile(adiPath, AdiImportOptions(expectedStationCallsign = "BG5GEB"))
                assertEquals(2, imported.importedCount)
                assertEquals(0, imported.totalDuplicateCount)
                assertFalse(imported.hasStationCallsignWarning)

                val rows = session2.query(QsoFilter(sortOrder = QsoSortOrder.OLDEST_FIRST), limit = 10).items
                assertEquals(listOf("K1JT", "JA1ABC"), rows.map { it.callsign })
                assertEquals("MFSK", rows[0].mode)
                assertEquals("FT4", rows[0].submode)
                assertEquals(exportedJa1Uuid, rows[1].uuid)
                assertEquals("东京", rows[1].qth)
                assertEquals("测试中文备注", rows[1].comment)
                assertEquals("Y", rows[1].extraField("LOTW_QSL_RCVD"))
                assertEquals("ZJ,HZ", rows[1].extraField("MY_CNTY"))

                // 修改时间后再次导入原备份，仍可通过 APP_USBMOBILE_UUID 精确去重
                session2.updateQso(rows[1].copy(qsoStartUtcMillis = rows[1].qsoStartUtcMillis + 600_000L))
                val reimport = session2.importAdiFile(adiPath, AdiImportOptions.DEFAULT)
                assertEquals(0, reimport.importedCount)
                assertEquals(2, reimport.duplicateExistingCount)
            } finally {
                session2.closeAndJoin()
            }
        } finally {
            PlatformLogFiles.delete(dbPath)
            PlatformLogFiles.delete("$dbPath-wal")
            PlatformLogFiles.delete("$dbPath-shm")
            PlatformLogFiles.delete(dbPath2)
            PlatformLogFiles.delete("$dbPath2-wal")
            PlatformLogFiles.delete("$dbPath2-shm")
            PlatformLogFiles.delete(adiPath)
        }
    }

    @Test
    fun handlesLargeBatchImportPaginationAndFullExport() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = newMemorySession(dispatcher)

        try {
            val baseUtc = AdifDateTime.toEpochMillis("20260101", "000000")!!
            val totalRecords = 1200
            val sb = StringBuilder(totalRecords * 120)
            sb.append("<ADIF_VER:5>3.1.5<EOH>\n")
            for (i in 0 until totalRecords) {
                val utc = baseUtc + i * 120_000L
                val call = "JA${(i % 9) + 1}A${(i / 26 % 26 + 'A'.code).toChar()}${(i % 26 + 'A'.code).toChar()}"
                val date = AdifDateTime.formatDate(utc)
                val time = AdifDateTime.formatTime(utc)
                sb.append("<CALL:${call.length}>$call<QSO_DATE:8>$date<TIME_ON:6>$time<BAND:3>20m<MODE:3>FT8<STATION_CALLSIGN:6>BG5GEB<EOR>\n")
            }

            val importRes = session.importAdiText(sb.toString(), AdiImportOptions(expectedStationCallsign = "BG5GEB"))
            assertEquals(totalRecords, importRes.importedCount)
            assertEquals(0, importRes.totalDuplicateCount)
            assertEquals(totalRecords, session.currentState.stats.totalQsos)

            // 验证跨页分页拉取与全量键集游标导出（超过 500 条单批导出窗口）
            val pageMid = session.query(QsoFilter(sortOrder = QsoSortOrder.OLDEST_FIRST), offset = 500, limit = 100)
            assertEquals(100, pageMid.items.size)
            assertEquals(totalRecords, pageMid.totalCount)
            assertTrue(pageMid.hasMore)

            val exportedText = session.exportAdiText()
            val reparsed = AdiReader.parse(exportedText)
            assertEquals(totalRecords, reparsed.records.size)
        } finally {
            session.closeAndJoin()
        }
    }

    @Test
    fun supportsBatchDeleteFindDuplicatesAndClosedSessionGuard() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = newMemorySession(dispatcher)

        val q1 = session.logQso(
            QsoDraftBuilder.forMode(
                remoteCallsign = "BG5GEB",
                mode = "SSB",
                submode = "USB",
                qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "080000")!!,
                freqHz = 14_270_000L,
            )
        )
        val q2 = session.logQso(
            QsoDraftBuilder.forMode(
                remoteCallsign = "BA1AA",
                mode = "CW",
                qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "080500")!!,
                freqHz = 7_020_000L,
            )
        )

        // 无子模式的 SSB 在 30 秒误差内应与 SSB/USB 命中重复
        val dupes = session.findDuplicates(
            QsoRecord(
                callsign = "BG5GEB",
                qsoStartUtcMillis = AdifDateTime.toEpochMillis("20261229", "080030")!!,
                band = "20m",
                mode = "SSB",
            )
        )
        assertEquals(listOf(q1.id), dupes.map { it.id })

        // 未配置本台呼号时不产生台站呼号不匹配警告
        val noStationCheck = session.importAdiText(
            "<CALL:5>BH4BB<QSO_DATE:8>20261229<TIME_ON:6>090000<BAND:3>20m<MODE:3>FT8<STATION_CALLSIGN:5>BA1AA<EOR>",
            AdiImportOptions(expectedStationCallsign = ""),
        )
        assertEquals(1, noStationCheck.importedCount)
        assertFalse(noStationCheck.hasStationCallsignWarning)
        assertEquals(0, noStationCheck.stationCallsignMissingCount)

        // 批量删除
        assertEquals(2, session.deleteQsos(listOf(q1.id, q2.id, 999_999L)))
        assertEquals(1, session.currentState.stats.totalQsos)

        // 关闭后再调用抛出 CLOSED
        session.closeAndJoin()
        val closedEx = assertFailsWith<QsoLogException> {
            session.query()
        }
        assertEquals(QsoLogErrorCode.CLOSED, closedEx.code)
    }

    @Test
    fun excludesDxccZeroFromStatsAndPrunesStaleAsciiTwinsOnEdit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = newMemorySession(dispatcher)

        try {
            // DXCC=0（ADIF None，如海事/航空移动台）不应计入 uniqueDxcc
            session.logQso(
                QsoDraftBuilder.minimal("BG5GEB/MM", "CW", AdifDateTime.toEpochMillis("20261229", "090000")!!)
                    .copy(dxcc = 0)
            )
            session.logQso(
                QsoDraftBuilder.minimal("JA1ABC", "FT8", AdifDateTime.toEpochMillis("20261229", "090500")!!)
                    .copy(dxcc = 339)
            )
            assertEquals(1, session.currentState.stats.uniqueDxcc)

            // 导入含 NAME + NAME_INTL 伴生对的记录，修改 name 为另一中文名后旧 ASCII 伴生值不再残留
            val adi = "<CALL:6>BH4XYZ<QSO_DATE:8>20261229<TIME_ON:6>091000<MODE:3>FT8<NAME:4>Taro<NAME_INTL:6>太郎<EOR>"
            val imp = session.importAdiText(adi, AdiImportOptions.DEFAULT)
            assertEquals(1, imp.importedCount)
            val saved = session.query(QsoFilter(callsign = "BH4XYZ")).items.single()
            assertEquals("太郎", saved.name)
            assertEquals("Taro", saved.extraField("NAME"))

            val edited = session.updateQso(saved.copy(name = "花子"))
            assertNull(edited.extraField("NAME"))
            val exported = session.exportAdiText(AdiWriteOptions.DEFAULT)
            assertTrue(exported.contains("<NAME_INTL:6>花子"))
            assertFalse(exported.contains("<NAME:4>Taro"))

            // 确认默认静态常量与 QsoFilter.ALL 正常工作
            assertEquals(3, session.query(QsoFilter.ALL).totalCount)
            assertEquals(AdiReadOptions(), AdiReadOptions.DEFAULT)
            assertEquals(DuplicateMatchRule(), DuplicateMatchRule.DEFAULT)
        } finally {
            session.closeAndJoin()
        }
    }
}
