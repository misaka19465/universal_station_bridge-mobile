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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdiCodecTest {
    @Test
    fun oversizedFieldLengthUsesOnlyAvailableBytes() {
        val raw = "<COMMENT:${Int.MAX_VALUE}>abc"
        val doc = AdiReader.parse(raw)
        assertTrue(doc.diagnostics.any { it.code == AdiDiagnosticCode.TRUNCATED_VALUE })
        assertEquals("abc", AdiReader.parseFieldSequence(raw).single().value)
        assertEquals("abc", AdiReader.parse("<COMMENT:3>abc<EOR>").records.single().get("COMMENT"))
    }

    @Test
    fun parsesStandardHeaderAndRecordsIncludingEmbeddedTagsAndComments() {
        val raw = """
            Exported by <MyTool> for BG5GEB
            <ADIF_VER:5>3.1.5
            <PROGRAMID:6>WSJT-X
            <PROGRAMVERSION:5>2.7.0
            <EOH>
            random comment between records
            <call:6>ja1abc <qso_date:8:D>20261229 <time_on:6:T>123456 <freq:7:N>14.0755 <mode:3>FT8 <comment:15>say <EOR> hello <eor>
            <CALL:4>W1AW <QSO_DATE:8>20261229 <TIME_ON:4>1300 <MODE:4>MFSK <SUBMODE:3>FT4 <NOTES:11>line1
            line2<EOR>
        """.trimIndent()

        val doc = AdiReader.parse(raw)
        assertNotNull(doc.header)
        assertEquals("Exported by <MyTool> for BG5GEB", doc.header.preamble)
        assertEquals("3.1.5", doc.header.adifVersion)
        assertEquals("WSJT-X", doc.header.programId)
        assertEquals(2, doc.records.size)
        assertTrue(doc.diagnostics.isEmpty(), "Unexpected diagnostics: ${doc.diagnostics}")

        val r0 = doc.records[0]
        assertEquals("ja1abc", r0.get("CALL"))
        assertEquals("D", r0.getAll("QSO_DATE").single().dataType)
        assertEquals("say <EOR> hello", r0.get("COMMENT"))

        val r1 = doc.records[1]
        assertEquals("W1AW", r1.get("CALL"))
        assertEquals("line1\nline2", r1.get("NOTES"))
    }

    @Test
    fun parsesHeaderlessFileAndUtf8Bom() {
        val body = "<CALL:6>BH4XYZ<QSO_DATE:8>20261229<TIME_ON:6>080000<MODE:3>FT8<EOR>"
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body.encodeToByteArray()

        val doc = AdiReader.parse(withBom)
        assertNull(doc.header)
        assertEquals(1, doc.records.size)
        assertEquals("BH4XYZ", doc.records[0].get("CALL"))
        assertTrue(doc.diagnostics.isEmpty())
    }

    @Test
    fun handlesBothUtf8ByteCountAndLegacyCharCountCjkFields() {
        // 标准 UTF-8 字节计数："杭州" = 6 bytes
        val standardUtf8 = "<CALL:6>BG5GEB<QSO_DATE:8>20261229<TIME_ON:6>090000<MODE:3>FT8<QTH_INTL:6>杭州<EOR>"
        val docStd = AdiReader.parse(standardUtf8)
        assertEquals("杭州", docStd.records.single().get("QTH_INTL"))
        assertTrue(docStd.diagnostics.isEmpty())

        // 第三方移动端字符数计数："杭州" = 2 chars（实际 6 UTF-8 bytes）
        val charCounted = "<CALL:6>BG5GEB<QSO_DATE:8>20261229<TIME_ON:6>090000<MODE:3>FT8<QTH_INTL:2>杭州<COMMENT_INTL:4>通联愉快<EOR>"
        val docChar = AdiReader.parse(charCounted)
        assertEquals(1, docChar.records.size)
        assertEquals("杭州", docChar.records[0].get("QTH_INTL"))
        assertEquals("通联愉快", docChar.records[0].get("COMMENT_INTL"))
        assertTrue(docChar.diagnostics.any { it.code == AdiDiagnosticCode.UTF8_CHAR_LENGTH_FALLBACK })
    }

    @Test
    fun fallsBackToIso88591ForLegacyNonUtf8Bytes() {
        // "Müller" in ISO-8859-1: M, 0xFC, l, l, e, r (6 bytes)
        val prefix = "<CALL:5>DL1AB<QSO_DATE:8>20261229<TIME_ON:6>100000<MODE:2>CW<NAME:6>".encodeToByteArray()
        val latin1Name = byteArrayOf('M'.code.toByte(), 0xFC.toByte(), 'l'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(), 'r'.code.toByte())
        val suffix = "<EOR>".encodeToByteArray()
        val doc = AdiReader.parse(prefix + latin1Name + suffix)
        assertEquals(1, doc.records.size)
        assertEquals("Müller", doc.records[0].get("NAME"))
        assertTrue(doc.diagnostics.any { it.code == AdiDiagnosticCode.INVALID_ENCODING_FALLBACK })
    }

    @Test
    fun reportsMalformedAndUnterminatedRecordsGracefully() {
        val raw = "<CALL:6>JA1ABC<QSO_DATE:8>20261229<TIME_ON:6>120000<COMMENT:20>short"
        val docDefault = AdiReader.parse(raw)
        assertEquals(0, docDefault.records.size)
        assertTrue(docDefault.diagnostics.any { it.code == AdiDiagnosticCode.TRUNCATED_VALUE })
        assertTrue(docDefault.diagnostics.any { it.code == AdiDiagnosticCode.UNTERMINATED_RECORD })

        val docInclude = AdiReader.parse(raw, AdiReadOptions(includeUnterminatedRecord = true))
        assertEquals(1, docInclude.records.size)
        assertEquals("short", docInclude.records[0].get("COMMENT"))
    }

    @Test
    fun losslessRoundTripPreservesExtraTagsIntlTwinsAndMidnightTimeOff() {
        val input = """
            <ADIF_VER:5>3.1.5
            <EOH>
            <CALL:6>JA1ABC
            <QSO_DATE:8>20261229
            <TIME_ON:6>235930
            <TIME_OFF:6>000115
            <FREQ:7>14.0755
            <MODE:3>FT4
            <RST_SENT:3>-08
            <RST_RCVD:3>+02
            <GRIDSQUARE:6>PM95vq
            <MY_GRIDSQUARE:6>OM89xb
            <STATION_CALLSIGN:6>BG5GEB
            <OPERATOR:6>BG5GEB
            <TX_PWR:3>25W
            <NAME:4>Taro
            <NAME_INTL:6>太郎
            <QTH_INTL:6>东京
            <COMMENT_INTL:12>通联愉快
            <LOTW_QSL_RCVD:1>Y
            <APP_EQSL_AG:1>Y
            <USERDEF1:5:S>hello
            <EOR>
        """.trimIndent()

        val doc = AdiReader.parse(input)
        val mapDiags = mutableListOf<AdiDiagnostic>()
        val qso = QsoAdifMapper.fromAdiRecord(doc.records.single(), 0, mapDiags)
        assertNotNull(qso)
        assertTrue(mapDiags.isEmpty())

        assertEquals("JA1ABC", qso.callsign)
        assertEquals("20261229", qso.qsoDate)
        assertEquals("235930", qso.timeOn)
        // 跨午夜自动顺延至次日 20261230 000115
        assertEquals("20261230", qso.qsoDateOff)
        assertEquals("000115", qso.timeOff)
        assertEquals(14_075_500L, qso.freqHz)
        assertEquals("20m", qso.effectiveBand)
        assertEquals("MFSK", qso.mode)
        assertEquals("FT4", qso.submode)
        assertEquals(25.0, qso.txPowerWatts)
        assertEquals("太郎", qso.name)
        assertEquals("Taro", qso.extraField("NAME"))
        assertEquals("东京", qso.qth)
        assertEquals("通联愉快", qso.comment)
        assertEquals("Y", qso.extraField("LOTW_QSL_RCVD"))
        assertEquals("Y", qso.extraField("APP_EQSL_AG"))
        assertEquals("hello", qso.extraField("USERDEF1"))

        val writeOptions = AdiWriteOptions(
            createdTimestampUtcMillis = AdifDateTime.toEpochMillis("20261230", "010203"),
        )
        val exported = AdiWriter.writeString(
            AdiDocument(records = listOf(QsoAdifMapper.toAdiRecord(qso, writeOptions))),
            writeOptions,
        )
        assertTrue(exported.contains("<ADIF_VER:5>3.1.5"))
        assertTrue(exported.contains("<PROGRAMID:10>USB Mobile"))
        assertTrue(exported.contains("<PROGRAMVERSION:${AppVersion.prefix.length}>${AppVersion.prefix}"))
        assertTrue(exported.contains("<CREATED_TIMESTAMP:15>20261230 010203"))
        assertTrue(exported.contains("<MODE:4>MFSK"))
        assertTrue(exported.contains("<SUBMODE:3>FT4"))
        assertTrue(exported.contains("<NAME_INTL:6>太郎"))
        assertTrue(exported.contains("<NAME:4>Taro"))
        assertTrue(exported.contains("<USERDEF1:5:S>hello"))

        // 再次解析导出文本，所有业务与扩展字段完全无损
        val reparsedDoc = AdiReader.parse(exported)
        assertEquals(1, reparsedDoc.records.size)
        val reparsedQso = QsoAdifMapper.fromAdiRecord(reparsedDoc.records.single())
        assertEquals(qso, reparsedQso)
    }

    @Test
    fun strayLessThanDoesNotSwallowFollowingValidTags() {
        val raw = """
            Generated with SNR < -10 dB
            <ADIF_VER:5>3.1.5
            <EOH>
            note: power < 5W and a < b
            <CALL:6>JA1ABC<QSO_DATE:8>20261229<TIME_ON:6>120000<MODE:3>FT8<EOR>
        """.trimIndent()

        val doc = AdiReader.parse(raw)
        assertNotNull(doc.header)
        assertEquals("Generated with SNR < -10 dB", doc.header.preamble)
        assertEquals("3.1.5", doc.header.adifVersion)
        assertEquals(1, doc.records.size)
        assertEquals("JA1ABC", doc.records.single().get("CALL"))
        assertTrue(doc.diagnostics.all { it.code == AdiDiagnosticCode.INVALID_TAG })
    }

    @Test
    fun timeOffWithoutDateOffDoesNotMisrolloverShortTruncation() {
        // TIME_ON=123445，TIME_OFF=1234（HHMM 截断早 45 秒）不应误加 24 小时
        val truncatedDoc = AdiReader.parse(
            "<CALL:6>JA1ABC<QSO_DATE:8>20261229<TIME_ON:6>123445<TIME_OFF:4>1234<MODE:3>FT8<EOR>"
        )
        val qsoTrunc = QsoAdifMapper.fromAdiRecord(truncatedDoc.records.single())
        assertNotNull(qsoTrunc)
        assertNull(qsoTrunc.qsoEndUtcMillis)

        // 小幅倒挂（早 15 秒）同样不顺延至次日
        val skewedDoc = AdiReader.parse(
            "<CALL:6>JA1ABC<QSO_DATE:8>20261229<TIME_ON:6>123445<TIME_OFF:6>123430<MODE:3>FT8<EOR>"
        )
        val qsoSkewed = QsoAdifMapper.fromAdiRecord(skewedDoc.records.single())
        assertNotNull(qsoSkewed)
        assertNull(qsoSkewed.qsoEndUtcMillis)
    }

    @Test
    fun roundTripsAppUuidCountryIntlAndEnforcesHeaderAndFieldSyntax() {
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        val raw = """
            <ADIF_VER:5>3.1.5
            <EOH>
            <CALL:6>JA1ABC
            <QSO_DATE:8>20261229
            <TIME_ON:6>120000
            <MODE:3>FT8
            <COUNTRY:5>Japan
            <COUNTRY_INTL:6>日本
            <APP_USBMOBILE_UUID:36>$uuid
            <EOR>
        """.trimIndent()

        val qso = QsoAdifMapper.fromAdiRecord(AdiReader.parse(raw).records.single())
        assertNotNull(qso)
        assertEquals(uuid, qso.uuid)
        assertEquals("日本", qso.country)
        assertEquals("Japan", qso.extraField("COUNTRY"))

        // 默认导出保留 APP_USBMOBILE_UUID 与 COUNTRY_INTL / COUNTRY
        val exportedWithUuid = AdiWriter.writeString(
            AdiDocument(records = listOf(QsoAdifMapper.toAdiRecord(qso, AdiWriteOptions.DEFAULT))),
            AdiWriteOptions.DEFAULT,
        )
        assertTrue(exportedWithUuid.contains("<APP_USBMOBILE_UUID:36>$uuid"))
        assertTrue(exportedWithUuid.contains("<COUNTRY_INTL:6>日本"))
        assertTrue(exportedWithUuid.contains("<COUNTRY:5>Japan"))
        assertEquals(qso, QsoAdifMapper.fromAdiRecord(AdiReader.parse(exportedWithUuid).records.single()))

        // 关闭 includeAppUuid 时不写出 APP_USBMOBILE_UUID
        val noUuidOpts = AdiWriteOptions(includeAppUuid = false)
        val exportedNoUuid = AdiWriter.writeString(
            AdiDocument(records = listOf(QsoAdifMapper.toAdiRecord(qso, noUuidOpts))),
            noUuidOpts,
        )
        assertFalse(exportedNoUuid.contains("APP_USBMOBILE_UUID"))

        // 清空主字段时不复活伴生 ASCII 字段
        val clearedAdi = QsoAdifMapper.toAdiRecord(qso.copy(country = ""), AdiWriteOptions.DEFAULT)
        assertNull(clearedAdi.get("COUNTRY"))
        assertNull(clearedAdi.get("COUNTRY_INTL"))

        // 空 preamble 或 '<' 开头 preamble 的文件头首字符不得为 '<'
        val emptyPreambleText = AdiWriter.writeString(
            AdiDocument(records = listOf(clearedAdi)),
            AdiWriteOptions(preamble = ""),
        )
        assertFalse(emptyPreambleText.startsWith("<"))
        assertNotNull(AdiReader.parse(emptyPreambleText).header)

        val ltPreambleText = AdiWriter.writeString(
            AdiDocument(records = listOf(clearedAdi)),
            AdiWriteOptions(preamble = "<MyHeader>"),
        )
        assertFalse(ltPreambleText.startsWith("<"))
        assertEquals("<MyHeader>", AdiReader.parse(ltPreambleText).header?.preamble)

        // 非法字段名与数据类型会被 AdiWriter 拒绝
        assertFailsWith<IllegalArgumentException> {
            AdiWriter.appendField(StringBuilder(), AdiField("BAD NAME", "val"))
        }
        assertFailsWith<IllegalArgumentException> {
            AdiWriter.appendField(StringBuilder(), AdiField("USERDEF1", "val", dataType = "BAD:TYPE"))
        }
    }
}
