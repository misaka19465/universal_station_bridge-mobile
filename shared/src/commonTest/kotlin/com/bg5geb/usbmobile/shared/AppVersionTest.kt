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

class AppVersionTest {
    @Test
    fun formatsPlatformVersionsFromPrefixCommitAndDirtyFlag() {
        assertTrue(AppVersion.prefix.matches(Regex("""\d+\.\d+\.\d+""")), AppVersion.prefix)
        assertTrue(AppVersion.code >= 1)
        assertTrue(AppVersion.commitHash.isNotEmpty())
        val suffix = if (AppVersion.dirty) "-dirty" else ""
        assertEquals("${AppVersion.prefix}+android-${AppVersion.commitHash}$suffix", AppVersion.androidName)
        assertEquals("${AppVersion.prefix}+ios-${AppVersion.commitHash}$suffix", AppVersion.iosName)
    }
}
