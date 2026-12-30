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

package com.bg5geb.usbmobile.shared.radio

import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.log.AdifBand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Ft8FrequenciesTest {
    @Test
    fun dialListCoversJtdxFrequenciesWithOnePrimaryPerSupportedBand() {
        val rig = RigFrequencyState(radioName = RadioName.IC7000)
        val options = rig.ft8DialOptions
        assertEquals(
            listOf(1810, 1840, 3567, 3573, 3585, 5126, 5357, 5362, 7056, 7071, 7074, 7080,
                10131, 10133, 10136, 10143, 14071, 14074, 14090, 18095, 18100, 21074, 21091,
                24911, 24915, 28074, 28095, 50310, 50313, 50323, 144174, 432174).map { it * 1000L },
            options.map { it.freqHz },
        )
        for ((_, entries) in options.groupBy { it.band }) {
            assertEquals(1, entries.count { '*' in it.pickerMhz })
        }
        assertEquals(" *14.074\u00A0000", Ft8Frequencies.defaultFrequency.pickerMhz)
        assertEquals("*432.174\u00A0000", options.last().pickerMhz)
        val hf = rig.copy(radioName = RadioName.G90S)
        assertEquals(options.filter { it.segment == BandSegment.HF }, hf.ft8DialOptions)
    }

    @Test
    fun manualFrequencyUsesKhzAndPreservesWholeHz() {
        val rig = RigFrequencyState(radioName = RadioName.IC7000)
        assertEquals(Ft8Frequencies.defaultFrequency, rig.parseFrequencyKhz("14074"))
        assertEquals("7.074", rig.parseFrequencyKhz("7074")?.displayMhz)
        assertEquals(432_174_000L, rig.parseFrequencyKhz("432174")?.freqHz)
        assertEquals(14_074_250L, rig.parseFrequencyKhz(" 14074,25 ")?.freqHz)
        assertEquals(14_074_001L, rig.parseFrequencyKhz("14074.001")?.freqHz)
        assertNull(rig.copy(radioName = RadioName.G90S).parseFrequencyKhz("50313"))
        for (invalid in listOf("", "14.074", "14074000", "14074.", "14074.0001", "14074..2",
            "-14074", "14074kHz", "9223372036854775808")) {
            assertNull(rig.parseFrequencyKhz(invalid), invalid)
        }
    }

    @Test
    fun dialTracksReadbackWithoutReintroducingRegionalPresets() {
        val rig = RigFrequencyState(radioName = RadioName.IC7000,
            effectiveFreqHz = 14_074_250L, selectedFreqHz = 7_074_000L, source = FrequencySource.RIG)
        assertEquals("14.07425", rig.effectiveFreqMhzString)
        assertTrue(rig.isCurrentFrequency(14_074_250L))
        assertFalse(rig.isCurrentFrequency(7_074_000L))
        assertEquals(33, rig.ft8DialOptions.size)
        assertEquals("  14.074\u00A0250", rig.ft8DialOptions.single { it.freqHz == 14_074_250L }.pickerMhz)
        assertFalse(rig.copy(source = FrequencySource.MANUAL_FALLBACK).isCurrentFrequency(14_074_250L))
        for (ja in Ft8Frequencies.all.filter { it.usage == Ft8FrequencyUsage.REGIONAL_JA }) {
            assertFalse(ja in rig.copy(effectiveFreqHz = ja.freqHz).ft8DialOptions)
        }
    }

    @Test
    fun catalogIsSortedUniqueValidAndHasExactlyOnePrimaryPerBand() {
        val all = Ft8Frequencies.all
        assertTrue(all.isNotEmpty())

        // 严格升序且无重复频率，每条频率都落在其标注的 ADIF 标准波段内。
        for (i in all.indices) {
            val entry = all[i]
            assertTrue(entry.freqHz > 0L)
            assertEquals(entry.band, AdifBand.fromFreqHz(entry.freqHz), "Band mismatch for ${entry.freqHz}")
            if (i > 0) {
                assertTrue(entry.freqHz > all[i - 1].freqHz, "Frequencies must be strictly ascending")
            }
        }

        // 每个波段有且仅有一条 primary = true 的主频。
        val grouped = all.groupBy { it.band }
        for ((band, entries) in grouped) {
            val primaries = entries.filter { it.primary }
            assertEquals(1, primaries.size, "Expected exactly 1 primary frequency for ${band.adifName}")
            assertEquals(primaries.single(), Ft8Frequencies.primaryForBand(band))
        }
    }

    @Test
    fun standardPrimaryAndSecondaryFrequenciesMatchAmateurConventions() {
        val expectedPrimaries = mapOf(
            AdifBand.BAND_160M to 1_840_000L,
            AdifBand.BAND_80M to 3_573_000L,
            AdifBand.BAND_60M to 5_357_000L,
            AdifBand.BAND_40M to 7_074_000L,
            AdifBand.BAND_30M to 10_136_000L,
            AdifBand.BAND_20M to 14_074_000L,
            AdifBand.BAND_17M to 18_100_000L,
            AdifBand.BAND_15M to 21_074_000L,
            AdifBand.BAND_12M to 24_915_000L,
            AdifBand.BAND_10M to 28_074_000L,
            AdifBand.BAND_6M to 50_313_000L,
            AdifBand.BAND_2M to 144_174_000L,
            AdifBand.BAND_70CM to 432_174_000L,
        )
        for ((band, freqHz) in expectedPrimaries) {
            val entry = assertNotNull(Ft8Frequencies.primaryForBand(band))
            assertEquals(freqHz, entry.freqHz)
            assertTrue(entry.primary)
            assertEquals(entry, Ft8Frequencies.findByFreqHz(freqHz))
        }

        // 校验常见区域/DX 辅助频点存在且不误标为主频。
        val secondaries = listOf(1_908_000L, 3_531_000L, 7_041_000L, 7_071_000L, 14_071_000L, 50_323_000L, 144_460_000L, 430_510_000L, 432_065_000L)
        for (freqHz in secondaries) {
            val entry = assertNotNull(Ft8Frequencies.findByFreqHz(freqHz), "Missing secondary FT8 freq $freqHz")
            assertFalse(entry.primary, "Secondary FT8 freq $freqHz must not be marked primary")
        }

        assertEquals("14.074", Ft8Frequencies.defaultFrequency.displayMhz)
        assertEquals("0.4742", assertNotNull(Ft8Frequencies.findByFreqHz(474_200L)).displayMhz)
    }

    @Test
    fun modelFilteringShowsAndHidesHf6m2m70cmCorrectly() {
        // 仅短波机型：隐藏 6m / 2m / 70cm。
        for (hfOnly in listOf(
            RadioName.IC707, RadioName.IC725, RadioName.IC718, RadioName.IC735,
            RadioName.DIRECT, RadioName.ADAPTER, RadioName.TS440S, RadioName.TS450S,
            RadioName.G90S, RadioName.G106C, RadioName.G1M,
        )) {
            val list = Ft8Frequencies.forModel(hfOnly)
            assertTrue(list.isNotEmpty())
            assertTrue(list.all { it.segment == BandSegment.HF }, "HF-only model $hfOnly leaked non-HF entries")
            assertEquals(10, Ft8Frequencies.forModel(hfOnly, primaryOnly = true).size)
        }

        // 短波 + 6m 机型：显示短波与 6m，隐藏 2m / 70cm。
        for (hf6m in listOf(RadioName.FT450D, RadioName.TS480SAT, RadioName.FT891, RadioName.X5105)) {
            val segments = Ft8Frequencies.forModel(hf6m).map { it.segment }.toSet()
            assertEquals(setOf(BandSegment.HF, BandSegment.BAND_6M), segments, "Unexpected segments for $hf6m")
            assertEquals(11, Ft8Frequencies.forModel(hf6m, primaryOnly = true).size)
        }

        // 全波段机型及 AUX / UNKNOWN：默认覆盖短波 / 6m / 2m / 70cm。
        for (allBand in listOf(RadioName.FT817ND, RadioName.FT857D, RadioName.IC7000, RadioName.AUX, RadioName.UNKNOWN)) {
            val segments = Ft8Frequencies.forModel(allBand).map { it.segment }.toSet()
            assertEquals(Ft8Frequencies.standardSegments, segments, "Unexpected segments for $allBand")
            assertEquals(13, Ft8Frequencies.forModel(allBand, primaryOnly = true).size)
        }

        // includeOther = true 时包含 630m / 4m / 1.25m / 23cm 等扩展波段。
        val withOther = Ft8Frequencies.forModel(RadioName.AUX, includeOther = true)
        assertTrue(withOther.any { it.band == AdifBand.BAND_630M })
        assertTrue(withOther.any { it.band == AdifBand.BAND_4M })
        assertTrue(withOther.any { it.band == AdifBand.BAND_23CM })
    }
}
