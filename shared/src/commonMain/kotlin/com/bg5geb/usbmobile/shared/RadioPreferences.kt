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

/** 内置解码模式。NONE 只显示频谱，没有解码时隙。 */
enum class DigitalMode(val periodSeconds: Int) {
    NONE(0),
    FT8(15),
}

/** 频谱横轴的显示宽度，不改变电台频率或 USB 采样率。 */
object SpectrumWidth {
    const val minimumHz = 2500
    const val maximumHz = 5000
    const val defaultHz = 3500

    fun parseHz(input: String): Int? =
        input.trim().toIntOrNull()?.takeIf { it in minimumHz..maximumHz }
}
