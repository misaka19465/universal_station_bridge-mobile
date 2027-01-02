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

import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class MessageTouchesTest {
    private val clock = TestTimeSource()
    private var slots = emptyList<Ft8SlotRecord>()
    private val taps = MessageTouches({ it.plainCallsignFrom }, { slots }, clock)
    private val index = QsoWorkedIndex.Builder().apply {
        add("JA1ABC", "JA1ABC", "20m", "FT8", "PM95", 339, 25, 45)
    }.build()
    private val own = "BG5GEB"
    private val rig = RigFrequencyState(effectiveFreqHz = 14_074_000)
    private fun palette(colors: DecodeColors = DecodeColors("")) =
        DecodeHighlighter(colors, false, own, index, rig, "FT8")
    private val normal = palette()
    private val worked = row("JA1ABC", "K1ABC")
    private val cq = row("JA1XYZ", "CQ")
    private val mine = row("HL2XYZ", own)

    private fun row(from: String, to: String, extra: String = "-09", utc: Long = 0, seq: Long = 0): MessageEntry {
        val msg = Ft8Message(callsignFrom = from, callsignTo = to, extraInfo = extra, freqHz = 1400f)
        val text = msg.formattedText()
        return MessageEntry("$utc $seq $text", utc, text, message = msg, sequenceId = seq)
    }

    private fun hit(
        fraction: Double, row: MessageEntry = worked, top: MessageEntry? = null, bottom: MessageEntry? = cq,
        colors: DecodeHighlighter = normal, dx: String = "",
    ) = checkNotNull(taps.press(row, top, bottom, fraction, colors, own, dx))

    @Test
    fun workedRowLendsSeventyPercentEvenWithWorkedHighlightDisabled() {
        assertSame(worked, hit(.29).target)
        assertSame(cq, hit(.31).target)
        assertSame(cq, hit(.69, top = cq, bottom = null).target)
        assertSame(worked, hit(.71, top = cq, bottom = null).target)
        val other = row("JA4XYZ", "K1ABC")
        assertSame(other, hit(.63, row = other).target)
        assertSame(cq, hit(.66, row = other).target)
        val hidden = palette(DecodeColors("").withMarkStandard(false))
        assertSame(cq, hit(.41, row = other, colors = hidden).target)
        val plain = palette(DecodeColors("").withEnabled(DecodeColorRule.NEW_CALL, false))
        assertSame(worked, hit(.48, colors = plain).target)
        assertSame(cq, hit(.52, colors = plain).target)
    }

    @Test
    fun markedGridWinsOverWorkedAndSignOffIsNotAnOrdinaryCall() {
        val grid = palette(DecodeColors("").withEnabled(DecodeColorRule.NEW_GRID, true))
        val active = row("JA1ABC", "CQ", "PM96")
        assertSame(active, hit(.99, row = active, bottom = mine, colors = grid).target)
        val done = row("JA3XYZ", "K1ABC", "RR73")
        assertSame(worked, hit(.39, bottom = done).target)
        assertSame(done, hit(.41, bottom = done).target)
        val workedDone = row("JA1ABC", "K1ABC", "73")
        assertSame(workedDone, hit(.59, row = workedDone).target)
        assertSame(cq, hit(.61, row = workedDone).target)
    }

    @Test
    fun bothSidesShareAtMostThreeQuartersAndKeepPriorityRowsIntact() {
        assertSame(mine, hit(.38, top = mine).target)
        assertSame(worked, hit(.39, top = mine).target)
        assertSame(worked, hit(.63, top = mine).target)
        assertSame(cq, hit(.64, top = mine).target)
        assertSame(cq, hit(.01, row = cq, top = mine).target)
        assertSame(mine, hit(.99, row = mine).target)
        assertSame(worked, hit(.99, bottom = mine, dx = "JA1ABC").target)
        assertSame(cq, hit(.26, dx = "JA1XYZ").target)
    }

    @Test
    fun groupBoundaryEchoAndNewerUnfilteredTrafficBlockRedirection() {
        val msg = checkNotNull(cq.message)
        for (barrier in listOf(
            row("JA1XYZ", "CQ", utc = 15000), row("JA1XYZ", "CQ", seq = 2),
            MessageEntry("divider", 0, "01.01.70 00:00:00 UTC", isDivider = true), MessageEntry("sent", 0, "", message = msg, sent = true),
            MessageEntry("echo", 0, "", message = msg.copy(isOwnEcho = true)), row(own, "CQ"),
        )) assertSame(worked, hit(.99, bottom = barrier).target)
        slots = listOf(Ft8SlotRecord(15000, listOf(msg.copy(callsignTo = "K1ABC"))))
        assertSame(worked, hit(.99).target)
        slots = listOf(Ft8SlotRecord(30000, listOf(msg))) + slots
        assertSame(cq, hit(.99).target)
    }

    @Test
    fun insertionsKeepThePressedIdentityAndDistinctPayloadsNeverCombine() {
        fun rows(vararg messages: Ft8Message) = MessageFeed.decoded(
            ReceptionState(ft8Slots = listOf(Ft8SlotRecord(0, messages.toList()))),
            DecodeMessageFilter.ALL, "", own, DecodeSortOrder.NEWEST_FIRST, false, rig, null, null,
        ).drop(1)
        val original = checkNotNull(cq.message).copy(payload = byteArrayOf(1))
        val first = hit(.5, row = rows(original).single(), bottom = null)
        val updated = rows(checkNotNull(mine.message), original.copy(payload = byteArrayOf(2)), original, original)
        assertEquals(updated.size, updated.map { it.key }.distinct().size)
        assertFalse(taps.starts(first, hit(.5, row = updated[1], bottom = null)))
        assertTrue(taps.starts(first, hit(.5, row = updated[2], bottom = null)))
    }

    @Test
    fun doubleTapRequiresOnePhysicalHitAndIdenticalMessage() {
        val extended = hit(.9)
        val actual = hit(.1, row = cq, top = worked, bottom = null)
        assertFalse(taps.starts(extended, null))
        assertFalse(taps.starts(extended, hit(.8)))
        assertTrue(taps.starts(extended, actual))
        assertTrue(taps.starts(actual, extended))
        assertTrue(taps.starts(actual, actual))
        assertFalse(taps.starts(actual, hit(.1, row = row("JA1XYZ", "CQ", utc = 15000))))
        assertFalse(taps.starts(actual, hit(.1)))
    }

    @Test
    fun correctionFollowsTheOriginalSenderAcrossPagesAndExpires() {
        val first = hit(.9)
        val second = hit(.8)
        assertSame(cq, second.target)
        taps.commit(first, second)
        clock += 2999.milliseconds
        val updated = row("JA1ABC", "HL2XYZ", "-03", 15000)
        val neighbor = row("HL2XYZ", "CQ", utc = 15000)
        val again = hit(.9, row = updated, bottom = neighbor)
        assertSame(updated, again.target)
        assertNull(taps.commit(again, null))
        clock += 29999.milliseconds
        assertSame(worked, hit(.99).target)
        clock += 1.milliseconds
        assertSame(cq, hit(.99).target)
        taps.commit(hit(.9), null)
        clock += 3000.milliseconds
        assertSame(cq, hit(.9).target)
    }
}
