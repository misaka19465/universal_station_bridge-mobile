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

package com.bg5geb.usbmobile.shared.ft8

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class Ft8MessageCodecTest {
    private val dsp = requireNotNull(PlatformFt8Dsp.current())
    private val standard = Ft8Message(callsignTo = "K1ABC", callsignFrom = "BG5GEB")
    private val cq = standard.copy(callsignTo = "CQ", extraInfo = "PM01")

    @Test
    fun textAndStructuredEncodersProduceIdenticalPayloads() {
        val cases = listOf(
            cq.copy(modifier = "POTA"), cq.copy(modifier = "DX"), cq.copy(modifier = "003"),
            cq.copy(callsignFrom = "3DA0XYZ"), cq.copy(callsignFrom = "3XA0XYZ"),
            cq.copy(callsignFrom = "SV8/DM5HF", extraInfo = ""),
            standard.copy(callsignTo = "SV8/DM5HF", extraInfo = "FN31"),
            standard.copy(callsignFrom = "SV8/DM5HF", extraInfo = "RR73"),
            standard.copy(callsignFrom = "BG5GEB/P", extraInfo = "R PM01"),
            standard.copy(callsignTo = "K1ABC/R", callsignFrom = "BG5GEB/R", extraInfo = "R FN31"),
            Ft8Message(i3 = 0, extraInfo = "HELLO WORLD"),
            Ft8Message(i3 = 0, extraInfo = "TNX 73 DE GEB"),
        )
        val expected = listOf(
            "004feef2d14b279b8a48",
            "000046f2d14b279b8a48",
            "00000062d14b279b8a48",
            "000000211ba6119b8a48",
            "00000025f28bc89b8a48",
            "2b6001d8208eeaa1f060",
            "02a57572d14b278a16c8",
            "b23001d8208eeaa1f120",
            "09bde352d14b27fb8a50",
            "09bde35ad14b27ea16c8",
            "0008b56981b9b1502400",
            "63edce93451b4b00ac00",
        )
        for ((index, message) in cases.withIndex()) {
            val text = message.formattedText()
            val payload = assertNotNull(Ft8MessagePacker.packPayload(message, dsp), text)
            assertEquals(expected[index], payload.toHexString(), text)
            assertContentEquals(payload, assertNotNull(dsp.pack77(text), text), text)
        }
        for (db in -50..50) {
            val report = if (db >= 0) "+$db" else db.toString()
            for (extra in listOf(report, "R$report")) {
                val message = standard.copy(extraInfo = extra)
                val payload = assertNotNull(Ft8MessagePacker.packPayload(message, dsp))
                val field = ((payload[7].toInt() and 63) shl 10) or
                    ((payload[8].toInt() and 255) shl 2) or ((payload[9].toInt() and 255) ushr 6)
                assertEquals(Ft8MessagePacker.packR1G15(extra), field, extra)
                assertContentEquals(payload, dsp.pack77(message.formattedText()), extra)
            }
        }
    }

    @Test
    fun refusesLossyOrMalformedMessages() {
        val invalid = listOf(
            standard.copy(callsignTo = "K1ABC/R", callsignFrom = "BG5GEB/P", extraInfo = "RR73"),
            standard.copy(callsignTo = "K1ABC/P", callsignFrom = "BG5GEB/R", extraInfo = "73"),
            standard.copy(extraInfo = "-51"), standard.copy(extraInfo = "R+51"),
            standard.copy(extraInfo = "R"), standard.copy(extraInfo = "R PM01 EXTRA"),
            cq.copy(callsignFrom = "AB1CDE/XYZ12"), cq.copy(callsignFrom = "SV8/DM5HF"),
            cq.copy(extraInfo = "PM01 EXTRA"), cq.copy(extraInfo = "NOTAGRID"),
        )
        for (message in invalid) {
            val text = message.formattedText()
            assertNull(Ft8MessagePacker.packPayload(message, dsp), text)
            assertNull(dsp.pack77(text), text)
        }
        assertNull(Ft8MessagePacker.packPayload(cq.copy(modifier = "ABCDE"), dsp))
        assertNull(dsp.pack77("CQ ABCDE BG5GEB PM01"))
        for (text in listOf("", " ", "ABCDEFGHIJKLMN", "BAD!", "ABC\u0000DEF")) {
            assertNull(Ft8MessagePacker.packPayload(Ft8Message(i3 = 0, extraInfo = text), dsp))
            assertNull(dsp.pack77(text))
            assertNull(dsp.packFreeText(text))
        }
    }

    @Test
    fun decodesReportAndAcknowledgedGridFromWaveform() {
        Ft8SlotDecoder(dsp).use { decoder ->
            for (report in listOf("-31", "-32", "-30", "R-50", "+50")) {
                val message = standard.copy(extraInfo = report)
                val decoded = decoder.decode(assertNotNull(Ft8MessagePacker.packPayload(message, dsp)))
                assertEquals(message.formattedText(), decoded.formattedText())
                assertEquals(report.removePrefix("R").toInt(), decoded.report)
                assertEquals(if (report.startsWith('R')) 1 else 0, decoded.rFlag)
            }
            val portable = standard.copy(callsignFrom = "BG5GEB/P", extraInfo = "R PM01")
            val decoded = decoder.decode(assertNotNull(Ft8MessagePacker.packPayload(portable, dsp)))
            assertEquals(portable.formattedText(), decoded.formattedText())
            assertEquals("PM01", decoded.maidenGrid)
            assertEquals(1, decoded.rFlag)
            assertEquals(Ft8Constants.REPORT_NONE, decoded.report)
        }
    }

    @Test
    fun fieldDayUsesOneBasedSectionAndBothTransmitterRanges() {
        val fd = standard.copy(i3 = 0, n3 = 3, arrlClass = "A", arrlRac = "EMA")
        Ft8SlotDecoder(dsp).use { decoder ->
            for (count in listOf(1, 16, 17, 32)) {
                val message = fd.copy(n3 = if (count <= 16) 3 else 4, euSerial = count)
                val payload = assertNotNull(Ft8MessagePacker.packPayload(message, dsp))
                assertEquals(11, (payload[8].toInt() and 0xff) ushr 1)
                val decoded = decoder.decode(payload)
                assertEquals(message.n3, decoded.n3)
                assertEquals(message.formattedText(), decoded.formattedText())
            }
        }
        assertNull(Ft8MessagePacker.packPayload(fd.copy(euSerial = 17), dsp))
        assertNull(Ft8MessagePacker.packPayload(fd.copy(n3 = 4, euSerial = 33), dsp))
        assertNull(Ft8MessagePacker.packPayload(fd.copy(euSerial = 1, arrlRac = "XXX"), dsp))
    }

    @Test
    fun retainsTelemetrySubtypeAndAllHexDigits() {
        val payload = byteArrayOf(0x23, 0x45, 0x67, 0x01, 0x12, 0x78, 0x34, 0x15, 0x5b, 0x40)
        Ft8SlotDecoder(dsp).use { decoder ->
            val decoded = decoder.decode(payload)
            assertEquals(0, decoded.i3)
            assertEquals(5, decoded.n3)
            assertEquals("11A2B380893C1A0AAD", decoded.formattedText())
        }
    }

    private fun Ft8SlotDecoder.decode(payload: ByteArray): Ft8Message {
        val slot = FloatArray(180_000)
        dsp.synthGfsk(dsp.encodeTones(payload), 1500f, Ft8Constants.SAMPLE_RATE).copyInto(slot, 6000)
        return decodeSlot(slot, 0L, Ft8DecodeDepth.FAST).messages.single { it.payload.contentEquals(payload) }
    }
}
