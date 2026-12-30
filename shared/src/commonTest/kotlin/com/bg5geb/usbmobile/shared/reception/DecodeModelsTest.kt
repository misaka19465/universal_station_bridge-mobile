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

import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DecodeModelsTest {

    private fun sampleSlots(): List<Ft8SlotRecord> {
        val slot1 = Ft8SlotRecord(
            slotUtcMillis = 15_000L,
            sequenceId = 1L,
            messages = listOf(
                Ft8Message(
                    utcMillis = 15_000L,
                    callsignTo = "CQ",
                    modifier = "POTA",
                    callsignFrom = "JA1ABC",
                    extraInfo = "PM95",
                    maidenGrid = "PM95",
                    snr = -6,
                    timeSec = 0.2f,
                    freqHz = 1200f,
                ),
                Ft8Message(
                    utcMillis = 15_000L,
                    callsignTo = "BG5GEB",
                    callsignFrom = "K1XYZ",
                    extraInfo = "-12",
                    snr = -12,
                    timeSec = -0.3f,
                    freqHz = 1500f,
                ),
            ),
        )
        val slot2 = Ft8SlotRecord(
            slotUtcMillis = 30_000L,
            sequenceId = 2L,
            messages = listOf(
                Ft8Message(
                    utcMillis = 30_000L,
                    callsignTo = "W1AW",
                    callsignFrom = "VK2DEF",
                    extraInfo = "RR73",
                    snr = 2,
                    timeSec = 1.2f,
                    freqHz = 1850f,
                ),
                Ft8Message(
                    utcMillis = 30_000L,
                    callsignTo = "CQ",
                    callsignFrom = "<BG5GEB>",
                    extraInfo = "OM89",
                    maidenGrid = "OM89",
                    snr = -19,
                    timeSec = 0.0f,
                    freqHz = 900f,
                    isWeakSignal = true,
                ),
            ),
        )
        return listOf(slot2, slot1)
    }

    @Test
    fun ft8FilteringCountsAndSortingBehaveConsistently() {
        val slots = sampleSlots()

        val counts = DecodeMath.countFt8Messages(slots, ownCallsign = "bg5geb")
        assertEquals(DecodeFilterCounts(all = 4, cq = 2, toMe = 2), counts)

        val countsWithoutCall = DecodeMath.countFt8Messages(slots, ownCallsign = "")
        assertEquals(DecodeFilterCounts(all = 4, cq = 2, toMe = 0), countsWithoutCall)

        // All + newest first
        val allNewest = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.ALL, "", "BG5GEB", DecodeSortOrder.NEWEST_FIRST)
        assertEquals(listOf(2L, 1L), allNewest.map { it.sequenceId })
        assertEquals(listOf(2, 2), allNewest.map { it.messages.size })

        // All + oldest first
        val allOldest = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.ALL, "", "BG5GEB", DecodeSortOrder.OLDEST_FIRST)
        assertEquals(listOf(1L, 2L), allOldest.map { it.sequenceId })

        // CQ only
        val cqOnly = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.CQ, "", "BG5GEB")
        assertEquals(listOf("<BG5GEB>", "JA1ABC"), cqOnly.flatMap { it.messages }.map { it.callsignFrom })

        // Directed to/from own callsign
        val toMeOnly = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.TO_ME, "", "bg5geb")
        assertEquals(listOf("<BG5GEB>", "K1XYZ"), toMeOnly.flatMap { it.messages }.map { it.callsignFrom })

        // Combined CQ + query on modifier/grid/callsign
        val potaCq = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.CQ, "pota", "BG5GEB")
        assertEquals(listOf("JA1ABC"), potaCq.flatMap { it.messages }.map { it.callsignFrom })

        val gridQuery = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.ALL, "om89", "BG5GEB")
        assertEquals(listOf("<BG5GEB>"), gridQuery.flatMap { it.messages }.map { it.callsignFrom })

        // Non-matching query drops empty slots cleanly
        val none = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.ALL, "NO_SUCH_STATION", "BG5GEB")
        assertTrue(none.isEmpty())

        // DXCC query matches via caller-supplied localized label resolver only when provided
        val hiddenDxccQuery = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.ALL, "日本", "BG5GEB")
        assertTrue(hiddenDxccQuery.isEmpty())
        val labelsZh = mapOf(339 to "日本", 150 to "澳大利亚")
        val shownDxccZh = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.ALL, "日本", "BG5GEB") {
            labelsZh[it.code].orEmpty()
        }
        assertEquals(listOf("JA1ABC"), shownDxccZh.flatMap { it.messages }.map { it.callsignFrom })
        val labelsEn = mapOf(339 to "Japan", 150 to "Australia")
        val shownDxccEn = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.ALL, "australia", "BG5GEB") {
            labelsEn[it.code].orEmpty()
        }
        assertEquals(listOf("VK2DEF"), shownDxccEn.flatMap { it.messages }.map { it.callsignFrom })
    }

    @Test
    fun dxpeditionSecondRecipientIsCountedAndMatchedInToMeFilter() {
        val dxMsg = Ft8Message(
            utcMillis = 45_000L,
            i3 = 0,
            n3 = 1,
            callsignTo = "K1ABC",
            dxCallTo2 = "BG5GEB",
            report = -7,
            snr = -9,
            timeSec = 0.1f,
            freqHz = 750f,
        )
        val dxBracketed = Ft8Message(
            utcMillis = 45_000L,
            i3 = 0,
            n3 = 1,
            callsignTo = "JA1XYZ",
            dxCallTo2 = "<BG5GEB/P>",
            report = -12,
            snr = -14,
            timeSec = 0.2f,
            freqHz = 810f,
        )
        val otherDx = Ft8Message(
            utcMillis = 45_000L,
            i3 = 0,
            n3 = 1,
            callsignTo = "W1AW",
            dxCallTo2 = "VK2DEF",
            report = -5,
            snr = -6,
            timeSec = 0.0f,
            freqHz = 870f,
        )
        val slots = listOf(
            Ft8SlotRecord(
                slotUtcMillis = 45_000L,
                sequenceId = 3L,
                messages = listOf(dxMsg, dxBracketed, otherDx),
            ),
        )

        assertEquals(WaterfallMessageKind.TO_ME, SpectrumMath.classifyMessage(dxMsg, "bg5geb"))
        assertEquals(WaterfallMessageKind.NORMAL, SpectrumMath.classifyMessage(dxBracketed, "BG5GEB"))
        assertEquals(WaterfallMessageKind.TO_ME, SpectrumMath.classifyMessage(dxBracketed, "BG5GEB/P"))
        assertEquals(WaterfallMessageKind.NORMAL, SpectrumMath.classifyMessage(otherDx, "BG5GEB"))

        val counts = DecodeMath.countFt8Messages(slots, ownCallsign = "BG5GEB")
        assertEquals(DecodeFilterCounts(all = 3, cq = 0, toMe = 1), counts)

        val toMeSlots = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.TO_ME, "", "BG5GEB")
        assertEquals(listOf("BG5GEB"), toMeSlots.flatMap { it.messages }.map { it.dxCallTo2 })

        val queryMatched = DecodeMath.filterFt8Slots(slots, DecodeMessageFilter.ALL, "vk2def", "BG5GEB")
        assertEquals(listOf("VK2DEF"), queryMatched.flatMap { it.messages }.map { it.dxCallTo2 })
    }

    @Test
    fun genericTextModeFilteringGroupingAndCountingSupportsFutureModes() {
        val items = listOf(
            TextDecodeItem(slotUtcMillis = 7_500L, text = "CQ FT4 JA1AAA PM95", freqHz = 1100f, snr = -5, timeSec = 0.1f),
            TextDecodeItem(slotUtcMillis = 7_500L, text = "BG5GEB K1BBB -08", freqHz = 1400f, snr = -8, timeSec = 0.0f),
            TextDecodeItem(slotUtcMillis = 15_000L, text = "W1AW VE3CCC R-11", freqHz = 1600f, snr = -11),
        )

        val counts = DecodeMath.countTextItems(items, ownCallsign = "bg5geb")
        assertEquals(DecodeFilterCounts(all = 3, cq = 1, toMe = 1), counts)

        val newest = DecodeMath.filterTextItems(items, DecodeMessageFilter.ALL, "", "BG5GEB", DecodeSortOrder.NEWEST_FIRST)
        assertEquals(listOf(15_000L, 7_500L), newest.map { it.slotUtcMillis })
        assertEquals(listOf("00:00:15", "00:00:07"), newest.map { it.formattedSlotUtc })

        val oldest = DecodeMath.filterTextItems(items, DecodeMessageFilter.ALL, "", "BG5GEB", DecodeSortOrder.OLDEST_FIRST)
        assertEquals(listOf(7_500L, 15_000L), oldest.map { it.slotUtcMillis })

        val cqOnly = DecodeMath.filterTextItems(items, DecodeMessageFilter.CQ, "", "BG5GEB")
        assertEquals(listOf("CQ FT4 JA1AAA PM95"), cqOnly.flatMap { it.items }.map { it.text })

        val toMeOnly = DecodeMath.filterTextItems(items, DecodeMessageFilter.TO_ME, "", "BG5GEB")
        assertEquals(listOf("BG5GEB K1BBB -08"), toMeOnly.flatMap { it.items }.map { it.text })

        val searched = DecodeMath.filterTextItems(items, DecodeMessageFilter.ALL, "ve3ccc", "BG5GEB")
        assertEquals(listOf("W1AW VE3CCC R-11"), searched.flatMap { it.items }.map { it.text })
    }

    @Test
    fun formattingQualityAndPeriodHelpersCoverEdgeCases() {
        assertEquals("--", DecodeMath.formatSnr(Ft8Constants.SNR_UNKNOWN))
        assertEquals("+00 dB", DecodeMath.formatSnr(0))
        assertEquals("+05 dB", DecodeMath.formatSnr(5))
        assertEquals("-08 dB", DecodeMath.formatSnr(-8))
        assertEquals("-21 dB", DecodeMath.formatSnr(-21))

        assertEquals(SnrQuality.UNKNOWN, DecodeMath.classifySnr(Ft8Constants.SNR_UNKNOWN))
        assertEquals(SnrQuality.STRONG, DecodeMath.classifySnr(3))
        assertEquals(SnrQuality.GOOD, DecodeMath.classifySnr(-10))
        assertEquals(SnrQuality.MODERATE, DecodeMath.classifySnr(-15))
        assertEquals(SnrQuality.WEAK, DecodeMath.classifySnr(-22))

        assertEquals("--", DecodeMath.formatDt(Float.NaN))
        assertEquals("0.0 s", DecodeMath.formatDt(0.02f))
        assertEquals("+0.2 s", DecodeMath.formatDt(0.24f))
        assertEquals("-1.3 s", DecodeMath.formatDt(-1.26f))
        assertFalse(DecodeMath.isClockDriftWarning(0.9f))
        assertTrue(DecodeMath.isClockDriftWarning(1.0f))
        assertTrue(DecodeMath.isClockDriftWarning(-1.4f))
        assertFalse(DecodeMath.isClockDriftWarning(Float.NaN))

        assertEquals("--", DecodeMath.formatFreqHz(0f))
        assertEquals("--", DecodeMath.formatFreqHz(Float.NaN))
        assertEquals("1500 Hz", DecodeMath.formatFreqHz(1499.6f))

        assertEquals("--", DecodeMath.formatCompactSnr(Ft8Constants.SNR_UNKNOWN))
        assertEquals("+05", DecodeMath.formatCompactSnr(5))
        assertEquals("-08", DecodeMath.formatCompactSnr(-8))
        assertEquals("0.0", DecodeMath.formatCompactDt(0.02f))
        assertEquals("+0.2", DecodeMath.formatCompactDt(0.24f))
        assertEquals("-1.3", DecodeMath.formatCompactDt(-1.26f))
        assertEquals("1500", DecodeMath.formatCompactFreq(1499.6f))
        assertEquals("--", DecodeMath.formatCompactFreq(0f))
        assertEquals(0, DecodeMath.remainingSeconds(0L))
        assertEquals(1, DecodeMath.remainingSeconds(1L))
        assertEquals(15, DecodeMath.remainingSeconds(15_000L))

        val fromAdc = SpectrumMath.levelFromPeakDbfs(-12f)
        assertEquals(AudioLevelStatus.GOOD, fromAdc.status)
        assertTrue(fromAdc.peakFraction in 0.2f..0.3f)
        assertEquals(AudioLevelStatus.SILENT, SpectrumMath.levelFromPeakDbfs(-120f).status)

        assertEquals("15", DecodeMath.formatPeriodSeconds(15_000L))
        assertEquals("7.5", DecodeMath.formatPeriodSeconds(7_500L))
        assertEquals("60", DecodeMath.formatPeriodSeconds(60_000L))
        assertEquals("", DecodeMath.formatPeriodSeconds(0L))

        assertEquals("8", DecodeMath.formatElapsedSeconds(8_400L, 15_000L))
        assertEquals("3.5", DecodeMath.formatElapsedSeconds(3_540L, 7_500L))
    }

    @Test
    fun preferenceParsersFallBackSafely() {
        assertEquals(Ft8DecodeDepth.FAST, DecodeMath.parseDecodeDepth("fast"))
        assertEquals(Ft8DecodeDepth.BALANCED, DecodeMath.parseDecodeDepth("BALANCED"))
        assertEquals(Ft8DecodeDepth.DEEP, DecodeMath.parseDecodeDepth("unknown"))
        assertEquals(Ft8DecodeDepth.DEEP, DecodeMath.parseDecodeDepth(null))

        assertEquals(DecodeMessageFilter.CQ, DecodeMath.parseMessageFilter("cq"))
        assertEquals(DecodeMessageFilter.TO_ME, DecodeMath.parseMessageFilter("TO_ME"))
        assertEquals(DecodeMessageFilter.ALL, DecodeMath.parseMessageFilter("invalid"))

        assertEquals(DecodeSortOrder.OLDEST_FIRST, DecodeMath.parseSortOrder("oldest_first"))
        assertEquals(DecodeSortOrder.NEWEST_FIRST, DecodeMath.parseSortOrder(null))
    }

    @Test
    fun receptionStateExposesTypedActiveModeOutputsAndImageProgress() {
        val ft4Id = ReceptionModeId("FT4")
        val sstvId = ReceptionModeId("SSTV")
        val ft4Desc = ReceptionModeDescriptor(
            id = ft4Id,
            name = "FT4",
            periodSeconds = 8,
            resultKind = ModeResultKind.TEXT_MESSAGES,
            supportsTransmit = true,
            periodMillis = 7_500L,
        )
        val sstvDesc = ReceptionModeDescriptor(
            id = sstvId,
            name = "SSTV",
            periodSeconds = 0,
            resultKind = ModeResultKind.IMAGE,
            supportsTransmit = false,
            periodMillis = 0L,
        )
        assertTrue(ft4Desc.hasFixedPeriod)
        assertEquals("7.5", ft4Desc.formattedPeriodSeconds)
        assertFalse(sstvDesc.hasFixedPeriod)
        assertEquals("", sstvDesc.formattedPeriodSeconds)

        val imgA = ModeOutput.ImageOutput(
            width = 320,
            height = 256,
            completedLines = 128,
            totalLines = 256,
            complete = false,
            revision = 1L,
            pixelsArgb = intArrayOf(0xFF112233.toInt(), 0xFF445566.toInt()),
        )
        val imgSame = imgA.copy(pixelsArgb = intArrayOf(0xFF112233.toInt(), 0xFF445566.toInt()))
        val imgDiff = imgA.copy(pixelsArgb = intArrayOf(0xFF112233.toInt(), 0xFF000000.toInt()))
        assertEquals(imgA, imgSame)
        assertNotEquals(imgA, imgDiff)
        assertEquals(0.5f, imgA.progress)
        assertTrue(imgA.hasImage)

        val modes = listOf(FT8_MODE_DESCRIPTOR, ft4Desc, sstvDesc)
        val outputs = mapOf(
            ft4Id to ModeOutput.TextOutput(items = listOf(TextDecodeItem(7_500L, "CQ FT4 TEST"))),
            sstvId to imgA,
        )

        val stateFt8 = ReceptionState(
            activeModeId = ReceptionModeId.FT8,
            availableModes = modes,
            ft8Slots = sampleSlots(),
            modeOutputs = outputs,
        )
        assertTrue(stateFt8.activeIsFt8)
        assertTrue(stateFt8.activeModeHasResults)
        assertEquals(2, stateFt8.activeFt8Slots.size)
        assertTrue(stateFt8.activeTextItems.isEmpty())
        assertNull(stateFt8.activeImageOutput)

        val stateFt4 = stateFt8.copy(activeModeId = ft4Id)
        assertFalse(stateFt4.activeIsFt8)
        assertTrue(stateFt4.activeModeHasResults)
        assertEquals(1, stateFt4.activeTextItems.size)
        assertTrue(stateFt4.activeFt8Slots.isEmpty())

        val stateSstv = stateFt8.copy(activeModeId = sstvId)
        assertFalse(stateSstv.activeIsFt8)
        assertTrue(stateSstv.activeModeHasResults)
        assertNotNull(stateSstv.activeImageOutput)
        assertEquals(128, stateSstv.activeImageOutput?.completedLines)

        val aperiodicSync = computeSlotSyncMillis(12_345L, 0L)
        assertFalse(aperiodicSync.hasFixedPeriod)
        assertEquals(0L, aperiodicSync.periodMillis)
        assertEquals(0f, aperiodicSync.progress)
    }
}
