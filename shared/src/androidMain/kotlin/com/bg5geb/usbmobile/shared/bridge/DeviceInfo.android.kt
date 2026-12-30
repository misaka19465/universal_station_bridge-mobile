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

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal actual fun deviceInfoJson(bytes: ByteArray): Map<*, *>? {
    val text = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        return null
    }
    return try {
        val tokens = JSONTokener(text)
        val obj = tokens.nextValue() as? JSONObject ?: return null
        if (tokens.nextClean() != 0.toChar()) return null
        obj.keys().asSequence().associateWith { obj.get(it) }
    } catch (_: JSONException) {
        null
    }
}
