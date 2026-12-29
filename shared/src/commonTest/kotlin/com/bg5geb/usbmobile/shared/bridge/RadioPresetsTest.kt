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

package com.bg5geb.usbmobile.shared.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RadioPresetsTest {
    private val models = decodeCatalog(catalogBytes).models

    private fun unselected(slot: Int, flags: Int = 0, choices: List<RadioModel> = models): DeviceSnapshot {
        val status = decodeStatus(statusBytes).copy(slot = slot, model = 0, flags = flags)
        val config = decodeConfig(configBytes).copy(slot = slot, model = 0)
        return DeviceSnapshot(Any(), 7, status, config, choices)
    }

    @Test
    fun stableBoardsRequireManualSelectionFromTheReturnedDirectory() {
        val boards = listOf(Daughterboard.YAESU, Daughterboard.ICOM, Daughterboard.KENWOOD, Daughterboard.XIEGU)
        boards.forEachIndexed { index, board ->
            val snapshot = unselected(index + 1, choices = listOf(models.first().copy(id = 23)))
            assertEquals(board, snapshot.status.board)
            assertEquals(PresetState.REQUIRED, snapshot.presetState)
            assertTrue(snapshot.presetState.selectable)
            assertNull(snapshot.currentModel)
            assertEquals(RadioName.UNKNOWN, snapshot.models.single().radioName)
        }
        val empty = unselected(7)
        assertEquals(Daughterboard.EMPTY, empty.status.board)
        assertEquals(PresetState.OPTIONAL, empty.presetState)
        assertTrue(empty.presetState.selectable)
        assertEquals(listOf(1, 2, 3, 4), empty.models.map { it.id })
    }

    @Test
    fun unstableInvalidAndFaultedBoardsDoNotOfferPresets() {
        for (slot in listOf(0, 5, 6)) {
            val snapshot = unselected(slot)
            assertEquals(Daughterboard.INVALID, snapshot.status.board)
            assertEquals(PresetState.INVALID, snapshot.presetState)
            assertFalse(snapshot.presetState.selectable)
        }
        assertEquals(PresetState.UNSTABLE, unselected(8).presetState)
        assertEquals(PresetState.FAULT, unselected(3, flags = 0x40).presetState)
        assertEquals(PresetState.UNAVAILABLE, unselected(7, choices = emptyList()).presetState)
        for (snapshot in listOf(unselected(8), unselected(3, 0x40), unselected(7, choices = emptyList()))) {
            assertFalse(SessionState(connection = Connection.CONNECTED, snapshot = snapshot).canChooseModel)
        }
    }

    @Test
    fun namesFollowFirmwareIdsIncludingSharedWiringAndBothTs50sVariants() {
        fun name(id: Int) = models.first().copy(id = id).radioName
        assertEquals(RadioName.AUX, name(1))
        assertEquals("FT-817ND / FT-818", name(5).designation)
        assertEquals("FT-857D / FT-897D", name(6).designation)
        assertEquals("IC-7000", name(11).designation)
        assertEquals(RadioName.DIRECT, name(12))
        assertEquals(RadioName.ADAPTER, name(13))
        assertEquals("G1M", name(19).designation)
        assertEquals(RadioName.UNKNOWN, name(31))
    }
}
