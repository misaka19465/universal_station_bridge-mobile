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

/** 槽 ID 标识接线能力，不能据此推断正在使用的电台。 */
enum class Daughterboard {
    YAESU, ICOM, KENWOOD, XIEGU, EMPTY, UNSTABLE, INVALID;

    companion object {
        internal fun fromSlot(slot: Int) = when (slot) {
            1 -> YAESU
            2 -> ICOM
            3 -> KENWOOD
            4 -> XIEGU
            7 -> EMPTY
            8 -> UNSTABLE
            else -> INVALID
        }
    }
}

/** 固件 model.h 的固定编号只用于命名。可选范围始终由当前 [DeviceSnapshot.models] 决定。 */
enum class RadioName(val designation: String? = null) {
    UNKNOWN, AUX, FT450D("FT-450D"), TS480SAT("TS-480SAT"), FT891("FT-891"),
    FT817ND("FT-817ND / FT-818"), FT857D("FT-857D / FT-897D"),
    IC707("IC-707"), IC725("IC-725"), IC718("IC-718"), IC735("IC-735"), IC7000("IC-7000"),
    DIRECT, ADAPTER, TS440S("TS-440S"), TS450S("TS-450S"),
    G90S("G90S"), G106C("G106C"), X5105("X5105"), G1M("G1M"),
}

enum class PresetState(val selectable: Boolean) {
    UNSTABLE(false), INVALID(false), FAULT(false), UNAVAILABLE(false),
    OPTIONAL(true), REQUIRED(true), SELECTED(true),
}
