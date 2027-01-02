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

package com.bg5geb.usbmobile.shared.qso

import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.log.AdifBand
import com.bg5geb.usbmobile.shared.log.AdifDateTime
import com.bg5geb.usbmobile.shared.radio.FrequencyRecord
import com.bg5geb.usbmobile.shared.radio.FrequencyRecordReason
import com.bg5geb.usbmobile.shared.radio.FrequencySource
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.reception.DecodeMessageFilter
import com.bg5geb.usbmobile.shared.reception.DecodeSortOrder
import com.bg5geb.usbmobile.shared.reception.Ft8SlotRecord
import com.bg5geb.usbmobile.shared.reception.MessageFeed
import com.bg5geb.usbmobile.shared.reception.ModeOutput
import com.bg5geb.usbmobile.shared.reception.ModeResultKind
import com.bg5geb.usbmobile.shared.reception.ReceptionModeDescriptor
import com.bg5geb.usbmobile.shared.reception.ReceptionModeId
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.TextDecodeItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Ft8ContactTest {
    private val station = Ft8Contact(ownCall = "BG5GEB", ownGrid = "OL97AB")
    private val cq = Ft8Message(
        callsignFrom = "JA1ABC", callsignTo = "CQ", extraInfo = "PM95", snr = -8, freqHz = 1200f,
    )
    private val mine = cq.copy(callsignFrom = "K1XYZ", callsignTo = station.ownCall, extraInfo = "-10", freqHz = 2400f)
    private val target = assertNotNull(station.reply(cq, 15_000, cq.callsignFrom))

    @Test
    fun generatesSixExchangesFromStationAndCurrentPeer() {
        assertTrue(target.even)
        assertEquals("PM95", target.dxGrid)
        assertEquals(1, target.txNumber)
        assertEquals(listOf(
            "JA1ABC BG5GEB OL97", "JA1ABC BG5GEB -08", "JA1ABC BG5GEB R-08",
            "JA1ABC BG5GEB RR73", "JA1ABC BG5GEB 73", "CQ BG5GEB OL97",
        ), (1..6).map { target.copy(txNumber = it).preview })
        val cleared = target.target("", "")
        assertEquals(6, cleared.txNumber)
        assertEquals("", cleared.dxGrid)
        assertEquals("CQ BG5GEB OL97", cleared.preview)
        assertFalse(target.target("BG5GEB", "").ready)
        assertFalse(target.copy(ownGrid = "MMxx").ready)
        assertFalse(target.copy(dxGrid = "ZZ99").ready)
        assertNull(station.reply(cq, 0, "..."))
        assertNull(station.reply(cq.copy(isOwnEcho = true), 0, "JA1ABC"))
    }

    @Test
    fun customMessageMatchesPreviewAndCannotAdvanceOrTruncate() {
        val custom = assertNotNull(target.custom("  tnx  73?  "))
        assertTrue(custom.isCustom)
        assertTrue(custom.ready)
        assertEquals("TNX 73?", custom.preview)
        assertEquals(0, custom.message().i3)
        assertEquals(0, custom.message().n3)
        assertEquals(custom.preview, custom.message().formattedText())
        assertEquals("JA1ABC BG5GEB R-08", custom.previewFor(3))
        assertEquals("CQ BG5GEB OL97", custom.previewFor(6))
        assertTrue(assertNotNull(station.custom("A1+-./?456789")).ready)
        assertFalse(assertNotNull(Ft8Contact().custom("73")).ready)
        assertNull(custom.advance(mine.copy(callsignFrom = target.dxCall), 45_000))
        assertEquals(6, custom.target("", "").txNumber)
        assertEquals(1, custom.reply(cq, 0, cq.callsignFrom)?.txNumber)
        assertNotNull(target.distanceKm)
        assertNull(station.distanceKm)
        for (input in listOf(" ", "ABCDEFGHIJKLMN", "你好", "73!", "73\n", "ß", "A#B")) {
            assertNull(station.custom(input))
            assertFalse(custom.copy(customText = input).ready)
        }
    }

    @Test
    fun directedExchangeAdvancesOnlyForTheRightReply() {
        assertNull(target.advance(mine, 45_000))
        assertNull(target.advance(cq, 45_000))
        val report = mine.copy(callsignFrom = target.dxCall, snr = -5)
        val ack = assertNotNull(target.advance(report, 45_000))
        assertEquals("JA1ABC BG5GEB R-05", ack.preview)
        assertEquals("PM95", ack.dxGrid)
        assertNull(ack.advance(report, 75_000))
        assertEquals(5, ack.advance(report.copy(extraInfo = "RR73"), 75_000)?.txNumber)
        assertNull(ack.advance(report.copy(extraInfo = "73"), 75_000))
        val incoming = assertNotNull(station.reply(mine.copy(extraInfo = "FN31"), 30_000, "K1XYZ"))
        assertFalse(incoming.even)
        assertEquals(2, incoming.txNumber)
        assertEquals(4, incoming.advance(mine.copy(extraInfo = "R+01"), 60_000)?.txNumber)
        assertEquals(15_000, nextFt8Start(9_000, even = false))
        assertEquals(30_000, nextFt8Start(9_000, even = true))
        assertEquals(60_000, nextFt8Start(30_100, even = true))
    }

    @Test
    fun sameFrequencyIsBidirectionalAndSplitDoesNotRetuneTheOtherSide() {
        val tuning = Ft8Tuning(1300, 1900, sameFrequency = false, holdTx = false, widthHz = 3000)
        assertEquals(tuning.copy(rxHz = 1200), tuning.tune(false, 1200))
        val linked = tuning.toggleLink().tune(false, 2950)
        assertEquals(2900, linked.txHz)
        assertEquals(linked.rxHz, linked.txHz)
        val moved = linked.tune(true, 1800)
        assertEquals(1800, moved.rxHz)
        assertEquals(moved.rxHz, moved.txHz)
        assertTrue(moved.linked)
        val held = moved.toggleLink().tune(true, 1800).tune(false, 50)
        assertFalse(held.linked)
        assertEquals(100, held.rxHz)
        assertEquals(1800, held.txHz)
        assertEquals(held.rxHz, held.toggleLink().txHz)
    }

    @Test
    fun filterScopeAndReceivedOrderAreIndependentOfMonitorAndSentHistory() {
        val off = cq.copy(callsignFrom = "HL2XYZ", freqHz = 1890f)
        val edge = cq.copy(callsignFrom = "JA3DEF", freqHz = 1010f)
        val otherSide = off.copy(freqHz = 990f)
        val callingDx = off.copy(callsignTo = target.dxCall)
        val secondary = off.copy(dxCallTo2 = "<JA1ABC>")
        val mention = Ft8Message(i3 = 0, extraInfo = "JA1ABC 73", freqHz = 2222f)
        val portable = off.copy(callsignTo = station.ownCall + "/P")
        val nearby = listOf(edge, otherSide, off.copy(freqHz = 989f), off.copy(freqHz = 1011f))
        val slots = listOf(
            Ft8SlotRecord(30_000, listOf(cq, off, mine, callingDx, secondary, portable, mention, mention.copy(extraInfo = "JA1ABCD")) +
                nearby, sequenceId = 3),
            Ft8SlotRecord(0, listOf(off), sequenceId = 2),
        )
        val rig = RigFrequencyState(effectiveFreqHz = 14_074_000L)
        val sent = target.message().copy(freqHz = 1930f, utcMillis = 15_000)
        val focus = MessageFeed.monitor(
            slots, target.copy(sent = listOf(sent)), 1000, DecodeSortOrder.NEWEST_FIRST,
            showWeakPrefix = false, rig = rig, reception = null,
        )
        assertEquals(2, focus.count { it.isDivider })
        assertTrue(focus.first().isDivider)
        assertEquals("01.01.70 00:00:30 UTC", focus.first().text)
        assertEquals("20m", focus.first().band)
        assertEquals(listOf(cq, mine, callingDx, secondary, portable, mention, edge, otherSide, sent), focus.filterNot { it.isDivider }.map { it.message })
        assertTrue(focus.last().sent)
        val oldestFocus = MessageFeed.monitor(
            slots, target.copy(sent = listOf(sent)), 1000, DecodeSortOrder.OLDEST_FIRST,
            showWeakPrefix = false, rig = rig, reception = null,
        )
        assertEquals(2, oldestFocus.count { it.isDivider })
        assertEquals("01.01.70 00:00:15 UTC", oldestFocus.first().text)
        assertEquals(listOf(sent, cq, mine, callingDx, secondary, portable, mention, edge, otherSide), oldestFocus.filterNot { it.isDivider }.map { it.message })
        fun decoded(filter: DecodeMessageFilter, query: String) = MessageFeed.decoded(
            ReceptionState(ft8Slots = slots), filter, query, station.ownCall, DecodeSortOrder.NEWEST_FIRST,
            false, rig, null, null,
        )
        val filtered = decoded(DecodeMessageFilter.CQ, "ja3")
        assertTrue(filtered.first().isDivider)
        assertEquals("01.01.70 00:00:30 UTC", filtered.first().text)
        assertEquals("20m", filtered.first().band)
        assertEquals(edge, filtered.last().message)
        assertEquals(filtered.last().key, focus.single { it.message == edge }.key)
        assertEquals(2, decoded(DecodeMessageFilter.CQ, "hl2").count { it.isDivider })
        assertEquals(mine, decoded(DecodeMessageFilter.TO_ME, "").last().message)
        assertTrue(decoded(DecodeMessageFilter.ALL, "").none { it.sent })
    }

    @Test
    fun periodDividersMatchJtdxDateUtcBandAndFollowHistoryAndSortOrder() {
        val t0 = assertNotNull(AdifDateTime.toEpochMillis("20270102", "123400"))
        val t1 = t0 + 15_000L
        val t2 = t0 + 30_000L
        val rig = RigFrequencyState(
            effectiveFreqHz = 7_074_000L,
            history = listOf(
                FrequencyRecord(2L, 7_074_000L, AdifBand.fromFreqHz(7_074_000L), FrequencySource.RIG, RadioName.IC7000, t2, FrequencyRecordReason.RIG_SET_CONFIRMED),
                FrequencyRecord(1L, 14_074_000L, AdifBand.fromFreqHz(14_074_000L), FrequencySource.RIG, RadioName.IC7000, t0, FrequencyRecordReason.RIG_READBACK, validUntilUtcMillis = t1),
            ),
        )
        val rx0 = cq.copy(utcMillis = t0)
        val rx2 = mine.copy(callsignFrom = target.dxCall, utcMillis = t2, freqHz = 1200f)
        val tx1 = target.message().copy(utcMillis = t1, freqHz = 1900f)
        val tx2 = target.message().copy(utcMillis = t2, freqHz = 1900f)
        val slots = listOf(
            Ft8SlotRecord(t2, listOf(rx2), sequenceId = 2L),
            Ft8SlotRecord(t0, listOf(rx0), sequenceId = 1L),
        )

        val newest = MessageFeed.monitor(
            slots, target.copy(sent = listOf(tx1, tx2)), 1200, DecodeSortOrder.NEWEST_FIRST,
            showWeakPrefix = false, rig = rig, reception = null,
        )
        assertEquals(
            listOf(
                "02.01.27 12:34:30 UTC" to "40m",
                "02.01.27 12:34:15 UTC" to "",
                "02.01.27 12:34:00 UTC" to "20m",
            ),
            newest.filter { it.isDivider }.map { it.text to it.band },
        )
        val oldest = MessageFeed.monitor(
            slots, target.copy(sent = listOf(tx1, tx2)), 1200, DecodeSortOrder.OLDEST_FIRST,
            showWeakPrefix = false, rig = rig, reception = null,
        )
        assertEquals(
            listOf(
                "02.01.27 12:34:00 UTC" to "20m",
                "02.01.27 12:34:15 UTC" to "",
                "02.01.27 12:34:30 UTC" to "40m",
            ),
            oldest.filter { it.isDivider }.map { it.text to it.band },
        )

        val jt65Id = ReceptionModeId("JT65")
        val jt65Mode = ReceptionModeDescriptor(jt65Id, "JT65", 60, ModeResultKind.TEXT_MESSAGES, supportsTransmit = false)
        val jt65State = ReceptionState(
            activeModeId = jt65Id,
            availableModes = listOf(jt65Mode),
            modeOutputs = mapOf(jt65Id to ModeOutput.TextOutput(listOf(TextDecodeItem(t0, "CQ JA1ABC PM95")))),
        )
        val jt65Div = MessageFeed.decoded(
            jt65State, DecodeMessageFilter.ALL, "", station.ownCall, DecodeSortOrder.NEWEST_FIRST,
            showWeakPrefix = false, rig = rig, reception = null, resolveDxccLabel = null,
        ).first()
        assertTrue(jt65Div.isDivider)
        assertEquals("02.01.27 12:34 UTC", jt65Div.text)
        assertEquals("20m", jt65Div.band)
    }

    @Test
    fun followsOnlyTheSelectedSenderOncePerReceptionAndPrefersAReplyToUs() {
        val initial = Ft8SlotRecord(0, listOf(cq), sequenceId = 1)
        val follower = DxFollower(initial)
        fun update(slot: Ft8SlotRecord, contact: Ft8Contact = target) =
            follower.update(slot, contact) { it.plainCallsignFrom }
        assertNull(update(initial))
        val caller = mine.copy(callsignTo = target.dxCall, freqHz = 1280f)
        val next = Ft8SlotRecord(15_000, listOf(caller, mine), sequenceId = 2)
        assertNull(update(next))
        val dx = cq.copy(callsignFrom = "JA1ABC/P", freqHz = 1630.8f)
        val merged = next.copy(messages = next.messages + dx)
        assertEquals(1631, update(merged))
        assertNull(update(merged.copy(isFinal = true)))
        assertNull(update(merged.copy(messages = merged.messages + mine)))
        val direct = dx.copy(callsignTo = station.ownCall, freqHz = 1211f, snr = -20)
        val latest = Ft8SlotRecord(30_000, listOf(dx, direct), sequenceId = 3)
        assertEquals(1211, update(latest))
        assertNull(update(latest.copy(sequenceId = 4), station))
        assertNull(update(latest.copy(sequenceId = 5, messages = listOf(dx.copy(isOwnEcho = true)))))
    }

    @Test
    fun refusesUnconfirmedOrChangingFrequency() {
        val radio = RigFrequencyState(active = true, source = FrequencySource.RIG, effectiveFreqHz = 14_074_000L)
        assertEquals(14_074_000L, radio.confirmedDial)
        assertNull(radio.copy(changingFrequency = true).confirmedDial)
        assertNull(radio.copy(source = FrequencySource.MANUAL_FALLBACK).confirmedDial)
        assertNull(radio.copy(active = false).confirmedDial)
        assertEquals(14_074_000L, radio.copy(source = FrequencySource.MANUAL).confirmedDial)
    }
}
