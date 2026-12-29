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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpenSourceLicensesTest {
    @Test
    fun listsPlatformComponentsWithLicenses() {
        assertEquals(
            listOf("AndroidX", "Jetpack Compose", "Kotlin", "kotlinx.coroutines", "Ktor", "AndroidX SQLite", "SQLite", "FT8AF", "ft8_lib", "KISS FFT"),
            OpenSourceLicenses.androidComponents.map { it.name },
        )
        assertEquals(
            listOf("Kotlin", "kotlinx.coroutines", "Ktor", "AndroidX SQLite", "SQLite", "FT8AF", "ft8_lib", "KISS FFT"),
            OpenSourceLicenses.iosComponents.map { it.name },
        )
        val byName = OpenSourceLicenses.sharedComponents.associate { it.name to it.license }
        assertEquals(OpenSourceLicenses.apache2Name, byName["Kotlin"])
        assertEquals(OpenSourceLicenses.apache2Name, byName["AndroidX SQLite"])
        assertEquals(OpenSourceLicenses.publicDomainName, byName["SQLite"])
        assertEquals(OpenSourceLicenses.mitName, byName["FT8AF"])
        assertEquals(OpenSourceLicenses.mitName, byName["ft8_lib"])
        assertEquals(OpenSourceLicenses.bsd3Name, byName["KISS FFT"])
    }

    @Test
    fun includesAllLicenseDocuments() {
        assertEquals(4, OpenSourceLicenses.licenseDocuments.size)
        assertTrue(OpenSourceLicenses.apache2Text.startsWith("Apache License\nVersion 2.0"))
        assertTrue(OpenSourceLicenses.apache2Text.contains("END OF TERMS AND CONDITIONS"))
        assertTrue(OpenSourceLicenses.ft8afLicenseText.contains("Copyright (c) 2023 BG7YOZ"))
        assertTrue(OpenSourceLicenses.ft8LibLicenseText.contains("Copyright (c) 2018 Kārlis Goba"))
        assertTrue(OpenSourceLicenses.kissFftLicenseText.contains("Mark Borgerding"))
    }

    @Test
    fun includesAppAboutMetadata() {
        assertEquals("USB Mobile", OpenSourceLicenses.appName)
        assertTrue(OpenSourceLicenses.appCopyright.contains("BG5GEB"))
        assertTrue(OpenSourceLicenses.agpl3Name.contains("AGPL"))
        assertTrue(OpenSourceLicenses.agpl3Notice.contains("GNU Affero General Public License"))
    }
}
