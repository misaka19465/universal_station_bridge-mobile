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

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlatformLogFilesTest {
    @Test
    fun atomicExportReplacesFileButPreservesAnIncompatibleDestination() {
        val dir = Files.createTempDirectory("adi-export").toFile()
        try {
            val file = dir.resolve("log.adi").apply { writeText("old") }
            val bytes = "new".encodeToByteArray()
            PlatformLogFiles.writeBytesAtomic(file.path, bytes)
            assertContentEquals(bytes, file.readBytes())

            val blocked = dir.resolve("existing").apply { mkdir() }
            val error = assertFailsWith<QsoLogException> {
                PlatformLogFiles.writeBytesAtomic(blocked.path, bytes)
            }
            assertEquals(QsoLogErrorCode.IO_ERROR, error.code)
            assertTrue(blocked.isDirectory)
            assertEquals(setOf(file, blocked), dir.listFiles()!!.toSet())
        } finally {
            dir.deleteRecursively()
        }
    }
}
