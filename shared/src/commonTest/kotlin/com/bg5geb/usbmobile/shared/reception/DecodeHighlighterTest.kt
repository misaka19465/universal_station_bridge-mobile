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

package com.bg5geb.usbmobile.shared.reception

import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.log.AdifBand
import com.bg5geb.usbmobile.shared.log.QsoLogSession
import com.bg5geb.usbmobile.shared.log.QsoSqliteStore
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.radio.FrequencyRecord
import com.bg5geb.usbmobile.shared.radio.FrequencyRecordReason
import com.bg5geb.usbmobile.shared.radio.FrequencySource
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.DecodeColorRule.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DecodeHighlighterTest {
    private val defaults = DecodeColors("")
    private val cq = Ft8Message(callsignFrom = "JA1ABC", callsignTo = "CQ", maidenGrid = "PM95")
    private val addressed = cq.copy(callsignTo = "<BG5GEB>", extraInfo = "-06", maidenGrid = "")
    private val on20m = RigFrequencyState(effectiveFreqHz = 14_074_000L, selectedFreqHz = 7_074_000L)

    private fun highlighter(
        palette: DecodeColors = defaults,
        index: QsoWorkedIndex? = QsoWorkedIndex.EMPTY,
        rig: RigFrequencyState = on20m,
        mode: String = "FT8",
        dark: Boolean = false,
    ) = DecodeHighlighter(palette, dark, " bg5geb ", index, rig, mode)

    private fun DecodeHighlighter.paint(message: Ft8Message, slot: Long = 15_000L) = ft8(message, slot, null)

    @Test
    fun jtdxDefaultsAndThemeOverridesRoundTripIndependently() {
        assertEquals(
            setOf(MY_CALL, CQ, NEW_DXCC, BAND_DXCC, NEW_CALL, BAND_CALL),
            DecodeColorRule.entries.filter(defaults::enabled).toSet(),
        )
        assertTrue(defaults.signOffAsCq)
        assertTrue(defaults.strikeWorked)
        assertTrue(defaults.markStandard)
        assertFalse(defaults.invertColors)
        assertEquals(0xFF0000, defaults.rgb(MY_CALL, false))
        assertEquals(0xBF0000, defaults.rgb(MY_CALL, true))
        assertEquals(0x00FF00, defaults.rgb(WORKED, false))
        assertEquals(0x00BF00, defaults.rgb(WORKED, true))
        val groups = listOf(MY_CALL, CQ, STANDARD, WORKED) + DecodeColorGroups.global + DecodeColorGroups.band
        assertEquals(DecodeColorRule.entries.toList(), groups)
        for (rule in groups) {
            val custom = defaults.withEnabled(rule, !defaults.enabled(rule))
                .withRgb(rule, false, 0x000012).withRgb(rule, true, 0xABCDEF)
                .withStrikeWorked(false).withMarkStandard(false).withInvertColors(true)
            val stored = DecodeColors(custom.encoded)
            assertEquals(!defaults.enabled(rule), stored.enabled(rule))
            assertEquals(0x12, stored.rgb(rule, false))
            assertEquals(0xABCDEF, stored.rgb(rule, true))
            assertFalse(stored.strikeWorked)
            assertFalse(stored.markStandard)
            assertTrue(stored.invertColors)
            assertEquals(rule.darkRgb, stored.withRgb(rule, true, rule.darkRgb).rgb(rule, true))
        }
        val corrupt = DecodeColors("irrelevant\nCQ=maybe\nCQ.light=ffffff0\nMY_CALL.dark=-1")
        assertTrue(corrupt.enabled(CQ))
        assertEquals(0, corrupt.rgb(CQ, false))
        assertEquals(0xBF0000, corrupt.rgb(MY_CALL, true))
    }

    @Test
    fun myCallIncludesSecondRecipientAndHasPriorityOverCqAndSignOff() {
        val normal = highlighter()
        assertEquals(0xFF0000, normal.paint(addressed).textRgb)
        assertEquals(0xFF0000, normal.paint(addressed.copy(extraInfo = "RR73")).textRgb)
        assertEquals(0xFF0000, normal.paint(cq.copy(callsignFrom = "BG5GEB")).textRgb)
        val fox = Ft8Message(i3 = 0, n3 = 1, callsignTo = "K1XYZ", dxCallTo2 = "BG5GEB")
        assertEquals(0xFF0000, normal.paint(fox).textRgb)
        assertNull(normal.paint(fox).backgroundRgb)
        assertNull(normal.paint(addressed.copy(callsignTo = "BG5GEB/P")).textRgb)
        assertNull(highlighter(defaults.withEnabled(MY_CALL, false)).paint(addressed).textRgb)
        assertEquals(0xBF0000, highlighter(dark = true).paint(addressed).textRgb)
        assertEquals(0xFF0000, highlighter(index = null).paint(addressed).textRgb)
        assertNull(highlighter(index = null).paint(cq).backgroundRgb)
    }

    @Test
    fun fullHighlightKeepsBothColorsEvenWhenContrastIsLow() {
        for (dark in listOf(false, true)) {
            val mine = highlighter(dark = dark).paint(addressed)
            assertEquals(MY_CALL.defaultRgb(dark), mine.textRgb)
            assertEquals(NEW_DXCC.defaultRgb(dark), mine.backgroundRgb)
            assertNull(mine.markerRgb)
            val inverse = highlighter(defaults.withInvertColors(true), dark = dark).paint(addressed)
            assertEquals(mine.textRgb, inverse.backgroundRgb)
            assertEquals(mine.backgroundRgb, inverse.textRgb)
            assertNull(inverse.markerRgb)
        }
    }

    @Test
    fun signOffSharesCqColorsAndCanRevertToStandardHighlighting() {
        val colors = defaults.withRgb(CQ, false, 0x123456).withRgb(STANDARD, false, 0x765432)
        val separate = DecodeColors(colors.withSignOffAsCq(false).encoded)
        assertFalse(separate.signOffAsCq)
        assertEquals(0x123456, highlighter(separate).paint(cq).textRgb)
        for (ending in listOf("73", "RR73")) {
            val message = addressed.copy(callsignTo = "W1AW", extraInfo = ending)
            assertEquals(highlighter(colors).paint(cq), highlighter(colors).paint(message))
            assertNull(highlighter(colors.withEnabled(CQ, false)).paint(message).textRgb)
            assertEquals(0xC000C0, highlighter(separate).paint(message).markerRgb)
            val full = separate.withEnabled(STANDARD, true)
            assertEquals(0x765432, highlighter(full).paint(message).textRgb)
            assertEquals(0xFF0000, highlighter(full).paint(addressed.copy(extraInfo = ending)).textRgb)
            val item = TextDecodeItem(0, "W1AW JA1ABC $ending", callsignFrom = "JA1ABC")
            assertEquals(0x123456, highlighter(colors).text(item).textRgb)
            assertEquals(0x765432, highlighter(full).text(item).textRgb)
        }
    }

    @Test
    fun markerAndFullHighlightCanBothBeOffButCannotBothBeOn() {
        val full = DecodeColors(defaults.withEnabled(STANDARD, true).encoded)
        assertTrue(full.enabled(STANDARD))
        assertFalse(full.markStandard)
        val none = full.withEnabled(STANDARD, false)
        assertFalse(none.markStandard)
        assertFalse(none.enabled(STANDARD))
        val marker = DecodeColors(full.withMarkStandard(true).encoded)
        assertTrue(marker.markStandard)
        assertFalse(marker.enabled(STANDARD))
        assertEquals("", marker.encoded)
    }

    @Test
    fun ordinaryMessagesUseEndMarkersAndNoPhantomCallOrGrid() {
        val ordinary = addressed.copy(callsignTo = "W1AW")
        val normal = highlighter()
        assertEquals(0xC000C0, normal.paint(ordinary).markerRgb)
        assertNull(normal.paint(ordinary).backgroundRgb)
        assertNull(highlighter(defaults.withMarkStandard(false)).paint(ordinary).markerRgb)
        val full = highlighter(defaults.withEnabled(STANDARD, true)).paint(ordinary)
        assertEquals(0x707070, full.textRgb)
        assertEquals(0xC000C0, full.backgroundRgb)
        assertNull(full.markerRgb)
        assertNull(normal.paint(cq.copy(callsignFrom = "<...>")).backgroundRgb)
        assertNull(normal.paint(cq.copy(callsignFrom = "RR73")).backgroundRgb)
        assertNull(normal.paint(cq.copy(callsignFrom = "PM95")).backgroundRgb)
        assertEquals(DecodeHighlight(null), normal.paint(Ft8Message(i3 = 0, n3 = 0, extraInfo = "TNX 73")))
        val rr73 = highlighter(defaults.withEnabled(NEW_GRID, true).withEnabled(NEW_DXCC, false))
            .paint(ordinary.copy(extraInfo = "RR73"))
        assertEquals(0, rr73.textRgb)
        assertEquals(0xA0A030, rr73.backgroundRgb)
        val inverse = highlighter(defaults.withInvertColors(true), dark = true).paint(cq)
        assertEquals(0x800080, inverse.textRgb)
        assertEquals(0xE6DCD2, inverse.backgroundRgb)
    }

    @Test
    fun logImportAndBandHistoryDriveB4AndNewStatus() = runTest {
        val log = QsoLogSession(QsoSqliteStore(QsoSqliteStore.IN_MEMORY_PATH), StandardTestDispatcher(testScheduler))
        try {
            val empty = log.initialize().workedIndex
            val imported = log.importAdiText("""
                <CALL:6>JA1ABC<QSO_DATE:8>20261230<TIME_ON:6>120000<BAND:3>20m<MODE:3>FT8<GRIDSQUARE:6>PM95AA<EOR>
                <CALL:6>JA2XYZ<QSO_DATE:8>20261230<TIME_ON:6>121000<BAND:3>40m<MODE:3>FT8<GRIDSQUARE:4>PM85<EOR>
                <CALL:4>W1AW<QSO_DATE:8>20261230<TIME_ON:6>122000<BAND:3>40m<MODE:4>MFSK<SUBMODE:3>FT4<EOR>
            """.trimIndent())
            assertEquals(3, imported.importedCount)
            val index = log.currentState.workedIndex
            val h = highlighter(index = index)
            assertEquals(0xC000C0, highlighter(index = empty).paint(cq).backgroundRgb)
            assertTrue(h.paint(cq).strike)
            assertNull(h.paint(cq).backgroundRgb)
            assertTrue(h.paint(addressed).strike)
            assertEquals(0xFF0000, h.paint(addressed).textRgb)
            assertEquals(0xA0A030, h.paint(cq.copy(callsignFrom = "JA1DEF")).backgroundRgb)
            assertEquals(0xE0E070, h.paint(cq.copy(callsignFrom = "JA2XYZ")).backgroundRgb)
            assertEquals(0xD080D0, h.paint(cq.copy(callsignFrom = "W1AW")).backgroundRgb)
            assertEquals(0xD080D0, highlighter(index = index, mode = "FT4").paint(cq).backgroundRgb)
            val ft4 = highlighter(index = index, rig = RigFrequencyState(effectiveFreqHz = 7_047_500L), mode = "FT4")
            assertTrue(ft4.text(TextDecodeItem(0, "CQ W1AW FN31", callsignFrom = "W1AW")).strike)
            val green = defaults.withStrikeWorked(false).withEnabled(WORKED, true)
            val b4 = highlighter(green, index).paint(cq)
            assertFalse(b4.strike)
            assertEquals(0x00FF00, b4.backgroundRgb)
            val here = highlighter(defaults.withEnabled(NEW_GRID, true), index)
            assertEquals(0x00A0A0, here.paint(cq.copy(maidenGrid = "PM96")).backgroundRgb)
            assertFalse(here.paint(cq.copy(maidenGrid = "PM96")).strike)
            val changes = listOf(
                FrequencyRecord(2, 7_074_000, AdifBand.BAND_40M, FrequencySource.RIG, RadioName.UNKNOWN,
                    45_000, FrequencyRecordReason.RIG_READBACK),
                FrequencyRecord(1, 14_074_000, AdifBand.BAND_20M, FrequencySource.RIG, RadioName.UNKNOWN,
                    0, FrequencyRecordReason.RIG_READBACK, 30_000),
            )
            val history = highlighter(index = index, rig = RigFrequencyState(effectiveFreqHz = 7_074_000, history = changes))
            assertTrue(history.paint(cq, 15_000).strike)
            assertFalse(history.paint(cq, 30_000).strike)
            assertNull(history.paint(cq, 30_000).backgroundRgb)
            assertEquals(0xE0E070, history.paint(cq, 45_000).backgroundRgb)
        } finally {
            log.closeAndJoin()
        }
    }

    @Test
    fun missingBandAndExplicitNoEntityDoNotProduceFalseMatches() {
        val index = QsoWorkedIndex.Builder().apply {
            add("JA1ABC", "JA1ABC", "20m", "FT8", "PM95", 0, null, null)
        }.build()
        val missingBand = RigFrequencyState(selectedFreqHz = 14_074_000)
        val other = highlighter(index = index, rig = missingBand).paint(cq.copy(callsignFrom = "JA1XYZ"))
        assertEquals(NEW_DXCC.lightRgb, other.backgroundRgb)
        val same = highlighter(defaults.withEnabled(NEW_DXCC, false), index, missingBand).paint(cq)
        assertFalse(same.strike)
        assertNull(same.backgroundRgb)
    }

    @Test
    fun priorityRunsFromZonesThroughEntityGridPrefixAndCall() {
        val index = QsoWorkedIndex.Builder().apply {
            add("JA2XYZ", "JA2XYZ", "40m", "FT8", "PM95", 339, 25, 45)
        }.build()
        var rules = defaults
        for (rule in DecodeColorGroups.global + DecodeColorGroups.band) rules = rules.withEnabled(rule, true)
        for (rule in listOf(BAND_CQ_ZONE, BAND_ITU_ZONE, BAND_DXCC, BAND_GRID, NEW_PREFIX, NEW_CALL)) {
            assertEquals(rule.lightRgb, highlighter(rules, index).paint(cq).backgroundRgb, rule.name)
            rules = rules.withEnabled(rule, false)
        }
        assertNull(highlighter(rules, index).paint(cq).backgroundRgb)
        assertEquals("BV2", QsoWorkedIndex.callsignPrefix("BV2/BG5GEB/P"))
        assertEquals("JA3", QsoWorkedIndex.callsignPrefix("JA1ABC/3"))
        assertEquals("3DA0", QsoWorkedIndex.callsignPrefix("3DA0AA"))
    }
}
