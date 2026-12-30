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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Ft8CoreCommonTest {
    @Test
    fun formatsAllMessageTypesLikeFt8Af() {
        val std = Ft8Message(i3 = 1, n3 = 0, callsignTo = "CQ", modifier = "POTA", callsignFrom = "BG5GEB", extraInfo = "PM01")
        assertEquals("CQ POTA BG5GEB PM01", std.formattedText())
        assertTrue(std.isCq)
        assertEquals("", std.plainCallsignTo)
        assertEquals("BG5GEB", std.plainCallsignFrom)

        val free = Ft8Message(i3 = 0, n3 = 0, extraInfo = "tnx 73 de geb")
        assertEquals("TNX 73 DE GEB", free.formattedText())
        assertFalse(free.isJunkDecode)

        val fd = Ft8Message(
            i3 = 0, n3 = 3, callsignTo = "W1AW", callsignFrom = "K1ABC",
            rFlag = 1, euSerial = 2, arrlClass = "A", arrlRac = "EMA",
        )
        assertEquals("W1AW K1ABC R 2A EMA", fd.formattedText())

        val map = Ft8CallsignHashMap()
        map.addCallsign("KH1/KH7Z", hash10 = 42L)
        val dx = Ft8Message(
            i3 = 0, n3 = 1, callsignTo = "K1ABC", dxCallTo2 = "W9XYZ",
            callFromHash10 = 42L, report = -12,
        )
        assertEquals("K1ABC RR73; W9XYZ <KH1/KH7Z> -12", dx.formattedText(map))

        val rtty = Ft8Message(
            i3 = 3, n3 = 0, callsignTo = "W9XYZ", callsignFrom = "K1ABC",
            rttyTu = 1, rFlag = 1, report = 579, rttyState = "MA",
        )
        assertEquals("TU; W9XYZ K1ABC R 579 MA", rtty.formattedText())

        val wwrof = Ft8Message(
            i3 = 5, n3 = 0, callsignTo = "W9XYZ", callsignFrom = "K1ABC",
            rttyTu = 1, rFlag = 1, report = -7, maidenGrid = "FN",
        )
        assertEquals("TU; W9XYZ K1ABC R-7 FN", wwrof.formattedText())
    }

    @Test
    fun filtersJunkAndOwnTxEchoesFromMeanDt() {
        val good = Ft8Message(i3 = 1, callsignTo = "BG5GEB", callsignFrom = "JA1XYZ", extraInfo = "-10", timeSec = 0.2f)
        val echo = Ft8Message(i3 = 1, callsignTo = "JA1XYZ", callsignFrom = "<BG5GEB>", extraInfo = "R-08", timeSec = 1.4f)
        val junk = Ft8Message(i3 = 1, callsignTo = "CQ", callsignFrom = ".<. >", extraInfo = "PM01", timeSec = -2.0f)

        val result = Ft8EchoFilter.filter(listOf(good, echo, junk), ownCallsign = "BG5GEB")
        assertEquals(1, result.kept.size)
        assertEquals("JA1XYZ", result.kept[0].callsignFrom)
        assertEquals(1, result.echoes.size)
        assertTrue(result.echoes[0].isOwnEcho)
        assertEquals(1, result.junkCount)
        assertTrue(result.replyToMePresent)
        assertEquals(0.2f, result.meanTimeOffsetSec, 0.001f)
    }

    @Test
    fun echoAndReplyRequireTheFullCallsign() {
        assertTrue(Ft8EchoFilter.matchesOwnCallsign(" <bg5geb/p> ", "BG5GEB/P"))
        assertFalse(Ft8EchoFilter.matchesOwnCallsign("<...>", "..."))
        assertFalse(Ft8EchoFilter.matchesOwnCallsign("VP2E/JA1ABC", "VP2E/BG5GEB"))
        assertFalse(Ft8EchoFilter.matchesOwnCallsign("BG5GEB/M", "BG5GEB/P"))
        val portable = Ft8Message(i3 = 2, callsignFrom = "BG5GEB/P", callsignTo = "JA1XYZ")
        val reply = Ft8Message(i3 = 4, callsignFrom = "JA1XYZ", callsignTo = "<JA/BG5GEB>")
        val filtered = Ft8EchoFilter.filter(listOf(portable, reply), "BG5GEB")
        assertEquals(listOf(portable, reply), filtered.kept)
        assertTrue(filtered.echoes.isEmpty())
        assertFalse(filtered.replyToMePresent)
    }

    @Test
    fun resolvesWidestCallsignHashFirst() {
        val map = Ft8CallsignHashMap()
        map.addCallsign("CALL10", hash10 = 42)
        map.addCallsign("CALL12", hash12 = 42)
        map.addCallsign("CALL22", hash22 = 42)
        map.addCallsign("IGNORED", hash10 = 0)
        map.addCallsign("CQ", hash10 = 99)
        assertEquals("<CALL22>", map.resolve(hash22 = 42, hash12 = 42, hash10 = 42))
        assertEquals("<CALL12>", map.resolve(hash12 = 42, hash10 = 42))
        assertEquals("<CALL10>", map.resolve(hash10 = 42))
        assertEquals("<...>", map.resolve(hash10 = 99))
        map.clear()
        assertEquals("<...>", map.resolve(hash22 = 42, hash12 = 42, hash10 = 42))
    }

    @Test
    fun packsExtendedReportsWithoutOverlappingReservedCodes() {
        val base = Ft8MessagePacker.MAXGRID4 + 35
        assertEquals(base + 51, Ft8MessagePacker.packR1G15("-50"))
        assertEquals(base + 70, Ft8MessagePacker.packR1G15("-31"))
        assertEquals(base - 30, Ft8MessagePacker.packR1G15("-30"))
        assertEquals((base + 69) or 0x8000, Ft8MessagePacker.packR1G15("R-32"))
        assertEquals(base + 50, Ft8MessagePacker.packR1G15("+50"))
        assertEquals(0x8000, Ft8MessagePacker.packR1G15("R AA00"))
        assertEquals(32399, Ft8MessagePacker.packR1G15("RR99"))
        for (extra in listOf("-51", "R+51", "+100", "R", "R+", "123", "R SS00", "FN31 EXTRA", "BAD")) {
            assertNull(Ft8MessagePacker.packR1G15(extra), extra)
        }
    }

    @Test
    fun classifiesAndFormatsCallsignsAndGridFields() {
        assertTrue(Ft8MessagePacker.isStandardCallsign("BG5GEB"))
        assertTrue(Ft8MessagePacker.isStandardCallsign("BG5GEB/P"))
        assertTrue(Ft8MessagePacker.isStandardCallsign("W1AW/R"))
        assertFalse(Ft8MessagePacker.isStandardCallsign("SV8/DM5HF"))
        assertEquals("3D0XYZ", Ft8MessagePacker.formatCallsign6("3DA0XYZ"))
        assertEquals("QA0XYZ", Ft8MessagePacker.formatCallsign6("3XA0XYZ"))
        assertEquals(" W1AW ", Ft8MessagePacker.formatCallsign6("W1AW"))

        assertEquals(Ft8MessagePacker.MAXGRID4 + 1, Ft8MessagePacker.packR1G15(""))
        assertEquals(Ft8MessagePacker.MAXGRID4 + 2, Ft8MessagePacker.packR1G15("RRR"))
        assertEquals(Ft8MessagePacker.MAXGRID4 + 3, Ft8MessagePacker.packR1G15("RR73"))
        assertEquals(Ft8MessagePacker.MAXGRID4 + 4, Ft8MessagePacker.packR1G15("73"))
        assertEquals(Ft8MessagePacker.MAXGRID4 + 25, Ft8MessagePacker.packR1G15("-10"))
        assertEquals((Ft8MessagePacker.MAXGRID4 + 25) or 0x8000, Ft8MessagePacker.packR1G15("R-10"))
    }
}
