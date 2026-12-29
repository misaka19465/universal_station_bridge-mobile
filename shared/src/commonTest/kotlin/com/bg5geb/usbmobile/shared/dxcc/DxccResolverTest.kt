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

package com.bg5geb.usbmobile.shared.dxcc

import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DxccResolverTest {

    @Test
    fun tableContainsAll340CurrentArrlEntitiesWithValidMetadata() {
        val entities = DxccResolver.entities
        assertEquals(340, entities.size)
        assertEquals(340, entities.map { it.code }.toSet().size)

        val validContinents = setOf("AF", "AN", "AS", "EU", "NA", "OC", "SA")
        for (entity in entities) {
            assertTrue(entity.code in 1..522, "Invalid code: ${entity.code}")
            assertTrue(entity.primaryPrefix.isNotBlank(), "Blank primaryPrefix for ${entity.code}")
            assertTrue(entity.continent in validContinents, "Invalid continent ${entity.continent} for ${entity.code}")
            assertTrue(entity.cqZone in 1..40, "Invalid CQ zone ${entity.cqZone} for ${entity.code}")
            assertTrue(entity.ituZone in 1..90, "Invalid ITU zone ${entity.ituZone} for ${entity.code}")
            assertEquals("dxcc_${entity.code}", entity.localizationKey)
            assertEquals(entity, DxccResolver.byCode(entity.code))

            // Every entity's primary prefix should resolve back to that entity when used in a callsign.
            val sampleCall = when {
                '/' in entity.primaryPrefix -> entity.primaryPrefix
                entity.primaryPrefix == "KG4" -> "KG4AA"
                entity.primaryPrefix.last().isDigit() -> "${entity.primaryPrefix}AA"
                entity.primaryPrefix.any { it.isDigit() } && entity.primaryPrefix.any { it.isLetter() } ->
                    if (entity.primaryPrefix.length >= 3 && entity.primaryPrefix.last().isLetter()) {
                        entity.primaryPrefix
                    } else {
                        "${entity.primaryPrefix}1AA"
                    }
                else -> "${entity.primaryPrefix}1AA"
            }
            val resolved = DxccResolver.lookup(sampleCall)
            assertEquals(
                entity.code,
                resolved?.code,
                "Primary prefix ${entity.primaryPrefix} via $sampleCall resolved to ${resolved?.code} (${resolved?.primaryPrefix}) instead of ${entity.code}",
            )
        }
    }

    @Test
    fun resolvesMajorAsiaPacificAndChinaRegionPrefixesAccurately() {
        val cases = listOf(
            "BG5GEB" to 318,
            "BY1ABC" to 318,
            "B1Z" to 318,
            "B4T" to 318,
            "3H1ABC" to 318,
            "XS0ABC" to 318,
            "VR2ABC" to 321,
            "XX9ABC" to 152,
            "BV2ABC" to 386,
            "BM2ABC" to 386,
            "BX2ABC" to 386,
            "BV9P" to 505,
            "BS7H" to 506,
            "BV9S" to 247,
            "1S0X" to 247,
            "9M0S" to 247,
            "JA1ABC" to 339,
            "7K1ABC" to 339,
            "8J1RL" to 339,
            "8N1JARL" to 339,
            "JD1BMH" to 192,
            "JD1/M" to 177,
            "HL1ABC" to 137,
            "DS1ABC" to 137,
            "6K2ABC" to 137,
            "P5/4L4FN" to 344,
            "YB0ABC" to 327,
            "YC1ABC" to 327,
            "7A1ABC" to 327,
            "8A1ABC" to 327,
            "DU1ABC" to 375,
            "4F1ABC" to 375,
            "HS0ABC" to 387,
            "E20ABC" to 387,
            "9V1YC" to 381,
            "9M2ABC" to 299,
            "9W2ABC" to 299,
            "9M6ABC" to 46,
            "9W8ABC" to 46,
            "3W1ABC" to 293,
            "XV1ABC" to 293,
            "VU2ABC" to 324,
            "VU4ABC" to 11,
            "VU7ABC" to 142,
            "VK2DEF" to 150,
            "AX2ABC" to 150,
            "VK9X/BG5GEB" to 35,
            "VK9N" to 189,
            "VK9L" to 147,
            "VK9C" to 38,
            "VK0M" to 153,
            "VK0MQ" to 153,
            "VK0H" to 111,
            "VK0AI" to 13,
            "VK0LD" to 13,
            "ZL1ABC" to 170,
            "ZL7ABC" to 34,
            "ZL8ABC" to 133,
            "ZL9ABC" to 16,
        )
        for ((call, expectedCode) in cases) {
            val entity = DxccResolver.lookup(call)
            assertEquals(expectedCode, entity?.code, "Failed for $call -> ${entity?.primaryPrefix}")
        }
        assertEquals("AS", DxccResolver.byCode(390)?.continent)
    }

    @Test
    fun resolvesAmericasEuropeRussiaAndUkSubEntitiesAccurately() {
        val cases = listOf(
            // US and possessions
            "K1XYZ" to 291,
            "W1AW" to 291,
            "N0ABC" to 291,
            "AA1AA" to 291,
            "KL7ABC" to 6,
            "AL7ABC" to 6,
            "KH6ABC" to 110,
            "WH6ABC" to 110,
            "KH7K" to 138,
            "KP4ABC" to 202,
            "NP4ABC" to 202,
            "KP2ABC" to 285,
            "KH2ABC" to 103,
            "KH0ABC" to 166,
            "KH8ABC" to 9,
            "KH8SB" to 9,
            "KH8/S" to 515,
            "W1AW/KH8/S" to 515,
            "KG4AA" to 105,
            "KG4/W1AW" to 105,
            "W1AW/KG4" to 105,
            "KG4ABC" to 291,
            "KG4A" to 291,
            "KC4ABC" to 291,
            "KC4TVZ" to 291,
            "KC4D" to 291,
            "KC4US" to 291,
            "KC4AAG" to 291,
            "KC4AAA" to 13,
            "KC4AAC" to 13,
            "KC4AAF" to 13,
            "KC4USV" to 13,
            "KC4/KL5SE" to 13,
            "KL5SE/KC4" to 13,
            // Canada
            "VE3ABC" to 1,
            "VA7ABC" to 1,
            "VO1ABC" to 1,
            "CG3ABC" to 1,
            "CY0S" to 211,
            "CY9C" to 252,
            // UK & Crown Dependencies
            "G3ABC" to 223,
            "M0ABC" to 223,
            "2E0ABC" to 223,
            "GM0ABC" to 279,
            "MM0ABC" to 279,
            "2M0ABC" to 279,
            "GW0ABC" to 294,
            "2W0ABC" to 294,
            "GI0ABC" to 265,
            "2I0ABC" to 265,
            "GD0ABC" to 114,
            "2D0ABC" to 114,
            "GJ0ABC" to 122,
            "2J0ABC" to 122,
            "GU0ABC" to 106,
            "2U0ABC" to 106,
            // Russia (EU, AS, Kaliningrad, Franz Josef Land)
            "UA1ABC" to 54,
            "UA3ABC" to 54,
            "RA3XYZ" to 54,
            "R2AA" to 54,
            "RA2A" to 54,
            "RN3ABC" to 54,
            "U3DI" to 54,
            "UA2FB" to 126,
            "RA2FA" to 126,
            "R2FA" to 126,
            "R2KA" to 126,
            "RN2FA" to 126,
            "UA9ABC" to 15,
            "UA0ABC" to 15,
            "RA9ABC" to 15,
            "RU0LL" to 15,
            "R9ABC" to 15,
            "R0ABC" to 15,
            "U9AA" to 15,
            "R1FJ" to 61,
            "RI1F" to 61,
            "RI1FJ" to 61,
            // Europe island & special entities
            "DL1ABC" to 230,
            "DP1ABC" to 230,
            "DP0GVN" to 13,
            "DP1POL" to 13,
            "F5ABC" to 227,
            "TM0ABC" to 227,
            "TK5ABC" to 214,
            "I1ABC" to 248,
            "IT9ABC" to 248,
            "IS0ABC" to 225,
            "IM0ABC" to 225,
            "EA1ABC" to 281,
            "EA6ABC" to 21,
            "EA8ABC" to 29,
            "EA9ABC" to 32,
            "CT1ABC" to 272,
            "CT3ABC" to 256,
            "CU2ABC" to 149,
            "CT8ABC" to 149,
            "CR1ABC" to 149,
            "CR2X" to 149,
            "CQ1ABC" to 149,
            "CQ2ABC" to 149,
            "TA1ABC" to 390,
            "TA2ABC" to 390,
            "OH1ABC" to 224,
            "OH0Z" to 5,
            "OJ0A" to 167,
            "SV1ABC" to 236,
            "SV5ABC" to 45,
            "SV9ABC" to 40,
            "SV2RSG/A" to 180,
            "HB9ABC" to 287,
            "HB0ABC" to 251,
            "4U1UN" to 289,
            "4U1ITU" to 117,
            "4U1VIC" to 206,
            "EM100W" to 288,
            // South America & Antarctica & Rare DX
            "PY1ABC" to 108,
            "PY0F" to 56,
            "PY0S" to 253,
            "PY0T" to 273,
            "CE1ABC" to 112,
            "CE0Y" to 47,
            "CE0X" to 217,
            "CE0Z" to 125,
            "LU1ABC" to 100,
            "3Y0J" to 24,
            "3Y0J/P" to 24,
            "3Y/P" to 199,
            "FT5W" to 41,
            "FT5X" to 131,
            "FT5Z" to 10,
            "FO5ABC/M" to 175,
            "FO/M" to 509,
            "FO/A" to 508,
            "FO/C" to 36,
            "3D2ABC" to 176,
            "3D2/R" to 460,
            "3D2/C" to 489,
            "VP8ABC" to 141,
            "VP8/G" to 235,
            "VP6ABC" to 172,
            "VP6/D" to 513,
            "PJ2T" to 517,
            "PJ4A" to 520,
            "PJ5A" to 519,
            "PJ7A" to 518,
            "Z61ABC" to 522,
            "Z81D" to 521,
        )
        for ((call, expectedCode) in cases) {
            val entity = DxccResolver.lookup(call)
            assertEquals(expectedCode, entity?.code, "Failed for $call -> ${entity?.primaryPrefix}")
        }
        assertEquals("AS", DxccResolver.byCode(390)?.continent)
    }

    @Test
    fun handlesCompoundPortableAndInvalidCallsignsCorrectly() {
        // Portable prefix before/after callsign
        assertEquals(386, DxccResolver.lookup("BV2/BG5GEB")?.code)
        assertEquals(386, DxccResolver.lookup("BV2/BG5GEB/P")?.code)
        assertEquals(110, DxccResolver.lookup("BG5GEB/KH6")?.code)
        assertEquals(12, DxccResolver.lookup("W1AW/VP2E")?.code)
        assertEquals(12, DxccResolver.lookup("VP2E/W1AW")?.code)
        assertEquals(29, DxccResolver.lookup("EA8/DL1ABC/M")?.code)
        assertEquals(227, DxccResolver.lookup("F/G3ABC")?.code)
        assertEquals(230, DxccResolver.lookup("DL/BG5GEB")?.code)
        assertEquals(251, DxccResolver.lookup("HB0/DL1ABC/P")?.code)
        assertEquals(150, DxccResolver.lookup("JA1ABC/VK2")?.code)

        // Operating suffixes that do not change DXCC
        assertEquals(339, DxccResolver.lookup("JA1ABC/P")?.code)
        assertEquals(318, DxccResolver.lookup("BG5GEB/QRP")?.code)
        assertEquals(230, DxccResolver.lookup("DL1ABC/A")?.code)
        assertEquals(223, DxccResolver.lookup("G3ABC/M")?.code)
        assertEquals(339, DxccResolver.lookup("<ja1abc>")?.code)

        // Single-digit call-area portable suffixes
        assertEquals(5, DxccResolver.lookup("OH1ABC/0")?.code)
        assertEquals(5, DxccResolver.lookup("OH1ABC/0/P")?.code)
        assertEquals(40, DxccResolver.lookup("SV1ABC/9")?.code)
        assertEquals(45, DxccResolver.lookup("SV1ABC/5")?.code)
        assertEquals(15, DxccResolver.lookup("UA1ABC/9")?.code)
        assertEquals(54, DxccResolver.lookup("UA9ABC/3")?.code)
        assertEquals(46, DxccResolver.lookup("9M2ABC/6")?.code)
        assertEquals(29, DxccResolver.lookup("EA1ABC/8")?.code)
        assertEquals(149, DxccResolver.lookup("CT1ABC/8")?.code)
        // US / FCC callsigns with single-digit /0../9 indicate continental US call area (291)
        assertEquals(291, DxccResolver.lookup("W1AW/6")?.code)
        assertEquals(291, DxccResolver.lookup("KG4ABC/4")?.code)
        assertEquals(291, DxccResolver.lookup("KG4AA/4")?.code)
        assertEquals(291, DxccResolver.lookup("KC4ABC/4")?.code)
        assertEquals(291, DxccResolver.lookup("KH6ABC/4")?.code)
        assertEquals(291, DxccResolver.lookup("KH6ABC/1")?.code)
        assertEquals(291, DxccResolver.lookup("KP4ABC/2")?.code)
        assertEquals(291, DxccResolver.lookup("KL7ABC/6")?.code)

        // Maritime / Aeronautical mobile and non-callsigns return null
        assertNull(DxccResolver.lookup("W1AW/MM"))
        assertNull(DxccResolver.lookup("BG5GEB/AM"))
        assertNull(DxccResolver.lookup("G3ABC/P/MM"))
        assertNull(DxccResolver.lookup(""))
        assertNull(DxccResolver.lookup("   "))
        assertNull(DxccResolver.lookup("<...>"))
        assertNull(DxccResolver.lookup("CQ"))
        assertNull(DxccResolver.lookup("RR73"))
        assertNull(DxccResolver.lookup("R73"))
        assertNull(DxccResolver.lookup("73"))
        assertNull(DxccResolver.lookup("PM95"))
        assertNull(DxccResolver.lookup("OM89"))
        assertNull(DxccResolver.lookup("QTH1"))
    }

    @Test
    fun resolvesFt8MessagesToLanguageAgnosticEntities() {
        val cqJapan = Ft8Message(
            callsignTo = "CQ",
            callsignFrom = "JA1ABC",
            extraInfo = "PM95",
        )
        val jp = DxccResolver.lookupFt8Message(cqJapan)
        assertNotNull(jp)
        assertEquals(339, jp.code)
        assertEquals("JA", jp.primaryPrefix)
        assertEquals("dxcc_339", jp.localizationKey)

        val toMeUsa = Ft8Message(
            callsignTo = "BG5GEB",
            callsignFrom = "K1XYZ",
            extraInfo = "-10",
        )
        val us = DxccResolver.lookupFt8Message(toMeUsa)
        assertNotNull(us)
        assertEquals(291, us.code)
        assertEquals("K", us.primaryPrefix)
        assertEquals("dxcc_291", us.localizationKey)

        val freeText = Ft8Message(i3 = 0, n3 = 0, extraInfo = "TNX 73 GL")
        assertNull(DxccResolver.lookupFt8Message(freeText))

        val unresolvedFox = Ft8Message(
            i3 = 0,
            n3 = 1,
            callsignTo = "W1AW",
            dxCallTo2 = "BG5GEB",
            report = -7,
        )
        assertNull(DxccResolver.lookupFt8Message(unresolvedFox))
    }
}
