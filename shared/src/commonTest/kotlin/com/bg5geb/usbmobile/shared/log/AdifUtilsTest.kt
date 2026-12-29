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

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdifUtilsTest {
    @Test
    fun bandLookupAndParsingMatchAdifSpec() {
        assertEquals(AdifBand.BAND_20M, AdifBand.parse("20M"))
        assertEquals(AdifBand.BAND_70CM, AdifBand.parse(" 70cm "))
        assertEquals(AdifBand.BAND_1_25M, AdifBand.parse("1.25M"))
        assertNull(AdifBand.parse(""))
        assertNull(AdifBand.parse("unknown"))

        assertEquals(AdifBand.BAND_160M, AdifBand.fromFreqHz(1_840_000L))
        assertEquals(AdifBand.BAND_60M, AdifBand.fromFreqHz(5_357_000L))
        assertEquals(AdifBand.BAND_40M, AdifBand.fromFreqHz(7_074_000L))
        assertEquals(AdifBand.BAND_20M, AdifBand.fromFreqHz(14_075_500L))
        assertEquals(AdifBand.BAND_6M, AdifBand.fromFreqHz(54_000_000L))
        assertEquals(AdifBand.BAND_5M, AdifBand.fromFreqHz(54_000_001L))
        assertEquals(AdifBand.BAND_2M, AdifBand.fromFreqHz(144_174_000L))
        assertEquals(AdifBand.BAND_70CM, AdifBand.fromFreqHz(432_100_000L))
        assertNull(AdifBand.fromFreqHz(10_000_000L)) // WWV, 业余波段外
        assertNull(AdifBand.fromFreqHz(0L))
        assertNull(AdifBand.fromFreqHz(-1L))
    }

    @Test
    fun frequencyConversionIsExactWithoutFloatingPointDrift() {
        assertEquals(14_074_000L, AdifFrequency.parseMhzToHz("14.074"))
        assertEquals(14_075_500L, AdifFrequency.parseMhzToHz("14.0755"))
        assertEquals(7_074_125L, AdifFrequency.parseMhzToHz("7.074125"))
        assertEquals(136_000L, AdifFrequency.parseMhzToHz("0.136"))
        assertEquals(14_074_001L, AdifFrequency.parseMhzToHz("14.0740005")) // 亚赫兹四舍五入
        assertEquals(14_074_000L, AdifFrequency.parseMhzToHz("14.0740004"))
        assertEquals(14_000_000L, AdifFrequency.parseMhzToHz("14"))
        assertNull(AdifFrequency.parseMhzToHz(""))
        assertNull(AdifFrequency.parseMhzToHz("-7.074"))
        assertNull(AdifFrequency.parseMhzToHz("14.074.1"))
        assertNull(AdifFrequency.parseMhzToHz("14.074MHz"))

        assertEquals("14.074", AdifFrequency.formatHzToMhz(14_074_000L))
        assertEquals("14.0755", AdifFrequency.formatHzToMhz(14_075_500L))
        assertEquals("7.074125", AdifFrequency.formatHzToMhz(7_074_125L))
        assertEquals("0.136", AdifFrequency.formatHzToMhz(136_000L))
        assertEquals("14.074000", AdifFrequency.formatHzToMhz(14_074_000L, minFractionDigits = 6))
    }

    @Test
    fun modeNormalizerHandlesAdifModesAndSubmodes() {
        assertEquals(AdifModePair("FT8", ""), AdifModeNormalizer.normalize("ft8"))
        assertEquals(AdifModePair("MFSK", "FT4"), AdifModeNormalizer.normalize("ft4"))
        assertEquals(AdifModePair("MFSK", "FT4"), AdifModeNormalizer.normalize("MFSK", "FT4"))
        assertEquals(AdifModePair("MFSK", "FT4"), AdifModeNormalizer.normalize("FT4", "FT4"))
        assertEquals(AdifModePair("MFSK", "JS8"), AdifModeNormalizer.normalize("JS8"))
        assertEquals(AdifModePair("SSB", "USB"), AdifModeNormalizer.normalize("usb"))
        assertEquals(AdifModePair("SSB", "LSB"), AdifModeNormalizer.normalize("LSB"))
        assertEquals(AdifModePair("PSK", "PSK31"), AdifModeNormalizer.normalize("psk31"))
        assertEquals(AdifModePair("CW", ""), AdifModeNormalizer.normalize("cw"))
        assertEquals(AdifModePair("FT2", ""), AdifModeNormalizer.normalize("ft2"))

        assertEquals("FT4", AdifModeNormalizer.effectiveMode("MFSK", "FT4"))
        assertEquals("FT4", AdifModeNormalizer.effectiveMode("FT4"))
        assertEquals("USB", AdifModeNormalizer.effectiveMode("SSB", "USB"))
        assertEquals("FT8", AdifModeNormalizer.effectiveMode("FT8"))
    }

    @Test
    fun utcDateTimeHandlesLeapYearsAndExactRoundTrips() {
        assertTrue(AdifDateTime.isValidDate("20000229"))
        assertTrue(AdifDateTime.isValidDate("20240229"))
        assertFalse(AdifDateTime.isValidDate("20250229"))
        assertFalse(AdifDateTime.isValidDate("21000229"))
        assertFalse(AdifDateTime.isValidDate("20261301"))
        assertFalse(AdifDateTime.isValidDate("20260431"))

        assertTrue(AdifDateTime.isValidTime("000000"))
        assertTrue(AdifDateTime.isValidTime("235959"))
        assertTrue(AdifDateTime.isValidTime("1234"))
        assertFalse(AdifDateTime.isValidTime("240000"))
        assertFalse(AdifDateTime.isValidTime("126000"))
        assertFalse(AdifDateTime.isValidTime("12345"))

        assertEquals(0L, AdifDateTime.toEpochMillis("19700101", "000000"))
        val t1 = AdifDateTime.toEpochMillis("20261229", "123456")
        assertNotNull(t1)
        assertEquals("20261229", AdifDateTime.formatDate(t1))
        assertEquals("123456", AdifDateTime.formatTime(t1))
        assertEquals("20261229 123456", AdifDateTime.formatCreatedTimestamp(t1))

        val tShort = AdifDateTime.toEpochMillis("20240229", "2359")
        assertNotNull(tShort)
        assertEquals("20240229", AdifDateTime.formatDate(tShort))
        assertEquals("235900", AdifDateTime.formatTime(tShort))
    }

    @Test
    fun maidenheadGridValidationCoordinatesDistanceAndBearing() {
        assertTrue(MaidenheadGrid.isValid("PM00"))
        assertTrue(MaidenheadGrid.isValid("pm00ab"))
        assertTrue(MaidenheadGrid.isValid("OM89xb12"))
        assertTrue(MaidenheadGrid.isValid("IO91wm34ab"))
        assertFalse(MaidenheadGrid.isValid(""))
        assertFalse(MaidenheadGrid.isValid("S000")) // 超出 A..R
        assertFalse(MaidenheadGrid.isValid("PM00yz")) // 超出 A..X
        assertFalse(MaidenheadGrid.isValid("PM0"))

        assertEquals("PM00ab", MaidenheadGrid.normalize("pm00AB"))
        assertEquals("PM00", MaidenheadGrid.grid4("pm00ab12"))
        assertEquals("", MaidenheadGrid.grid4("bad"))

        val pt = MaidenheadGrid.toLatLon("PM00fg")
        assertNotNull(pt)
        assertEquals("PM00fg", MaidenheadGrid.fromLatLon(pt.latitude, pt.longitude, precision = 6))

        // 杭州 PM00 到东京 PM95 约 1800 km，方位角大致偏东北东（~70°）
        val dist = MaidenheadGrid.distanceKm("PM00", "PM95")
        val bearing = MaidenheadGrid.bearingDegrees("PM00", "PM95")
        assertNotNull(dist)
        assertNotNull(bearing)
        assertTrue(dist in 1650.0..1950.0, "Unexpected distance: $dist")
        assertTrue(bearing in 60.0..85.0, "Unexpected bearing: $bearing")

        // 同网格距离为 0
        val zeroDist = MaidenheadGrid.distanceKm("PM00", "PM00")
        assertNotNull(zeroDist)
        assertTrue(abs(zeroDist) < 1e-6)
    }

    @Test
    fun callsignBaseExtractionHandlesCompoundCallsigns() {
        assertEquals("BG5GEB", QsoCallsign.baseCallsign("bg5geb"))
        assertEquals("BG5GEB", QsoCallsign.baseCallsign("BG5GEB/P"))
        assertEquals("BG5GEB", QsoCallsign.baseCallsign("BV2/BG5GEB"))
        assertEquals("BG5GEB", QsoCallsign.baseCallsign("EA8/BG5GEB/M"))
        assertEquals("BG5GEB", QsoCallsign.baseCallsign("VP2E/BG5GEB"))
        assertEquals("BG5GEB", QsoCallsign.baseCallsign("VK9X/BG5GEB/P"))
        assertEquals("JA1ABC", QsoCallsign.baseCallsign("KH8S/JA1ABC"))
        assertEquals("W1AW", QsoCallsign.baseCallsign("C6A/W1AW"))
        assertEquals("W1AW", QsoCallsign.baseCallsign("W1AW/KH6"))
        assertEquals("W1AW", QsoCallsign.baseCallsign("W1AW/VP2E"))
        assertEquals("W1AW", QsoCallsign.baseCallsign("<W1AW/7>"))
        assertEquals("W1AW", QsoCallsign.normalize("< w1aw >"))
    }
}
