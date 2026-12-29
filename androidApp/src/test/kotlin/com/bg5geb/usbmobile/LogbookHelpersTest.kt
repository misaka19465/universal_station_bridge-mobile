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

package com.bg5geb.usbmobile

import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogbookHelpersTest {
    @Test
    fun adiFileNameRequiresExplicitAdiOrAdifExtension() {
        assertTrue(isAdiFileName("USB-20261229-131500.adi"))
        assertTrue(isAdiFileName("backup.ADIF"))
        assertTrue(isAdiFileName("my.log.Adi"))
        assertFalse(isAdiFileName("adi"))
        assertFalse(isAdiFileName("adif"))
        assertFalse(isAdiFileName("USB-20261229-131500.adi.bin"))
        assertFalse(isAdiFileName("notes.txt"))
        assertFalse(isAdiFileName(""))
    }

    @Test
    fun readBoundedReadsUpToLimitAndRejectsOversizedStreams() {
        val payload = ByteArray(1024) { (it % 127).toByte() }
        assertContentEquals(payload, readBounded(ByteArrayInputStream(payload), maxBytes = 1024))
        assertContentEquals(ByteArray(0), readBounded(ByteArrayInputStream(ByteArray(0)), maxBytes = 1024))
        assertFailsWith<IOException> {
            readBounded(ByteArrayInputStream(payload), maxBytes = 1023)
        }
    }
}
