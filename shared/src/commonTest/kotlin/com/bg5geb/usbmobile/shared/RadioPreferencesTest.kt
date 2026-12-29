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

package com.bg5geb.usbmobile.shared

import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Direction
import com.bg5geb.usbmobile.shared.bridge.EndpointState
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RadioPreferencesTest {
    @Test
    fun widthAcceptsWholeHertzWithinDisplayRange() {
        assertEquals(3500, SpectrumWidth.defaultHz)
        for (width in listOf(2500, 3123, 5000)) {
            assertEquals(width, SpectrumWidth.parseHz(" $width "))
        }
        for (input in listOf("", "2499", "5001", "-5", "3.5", "3500 Hz", "999999999999")) {
            assertNull(SpectrumWidth.parseHz(input))
        }
    }

    @Test
    fun onlyAnActiveRxStreamCanKeepTheDisplayAwake() {
        val stream = SessionState(
            connection = Connection.CONNECTED,
            audio = EndpointState(Connection.CONNECTED),
            direction = Direction.RX,
            reception = Reception.RECEIVING,
        )
        assertFalse(SessionState().receivingAudio)
        assertFalse(stream.copy(direction = Direction.TX).receivingAudio)
        assertFalse(stream.copy(direction = Direction.OFF).receivingAudio)
        assertFalse(stream.copy(audio = EndpointState(Connection.RETRYING)).receivingAudio)
        assertFalse(stream.copy(reception = Reception.WAITING).receivingAudio)
        assertFalse(stream.copy(reception = Reception.IDLE).receivingAudio)
        assertTrue(stream.receivingAudio)
        assertTrue(stream.copy(reception = Reception.MUTED).receivingAudio)
        assertTrue(stream.copy(reception = Reception.SILENT).receivingAudio)
    }
}
