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

import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.reception.DecodeSortOrder
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus

internal fun ReceptionStatus.label(): Int = when (this) {
    ReceptionStatus.INACTIVE, ReceptionStatus.OFFLINE -> R.string.offline
    ReceptionStatus.CONNECTING -> R.string.connecting
    ReceptionStatus.OCCUPIED -> R.string.status_occupied
    ReceptionStatus.RECONNECTING -> R.string.retrying
    ReceptionStatus.TRANSMITTING -> R.string.tx
    ReceptionStatus.WAITING_AUDIO -> R.string.rx_waiting
    ReceptionStatus.MUTED -> R.string.muted
    ReceptionStatus.SILENT -> R.string.rx_silent
    ReceptionStatus.MODEL_SWITCHING -> R.string.model_applying
    ReceptionStatus.CLOCK_JUMPED -> R.string.status_clock_jumped
    ReceptionStatus.WAITING_SLOT, ReceptionStatus.RECEIVING -> R.string.rx
    ReceptionStatus.DSP_UNAVAILABLE -> R.string.status_dsp_unavailable
}

internal fun Ft8DecodeDepth.label(): Int = when (this) {
    Ft8DecodeDepth.FAST -> R.string.decode_depth_fast
    Ft8DecodeDepth.BALANCED -> R.string.decode_depth_balanced
    Ft8DecodeDepth.DEEP -> R.string.decode_depth_deep
}

internal fun DecodeSortOrder.label(): Int = when (this) {
    DecodeSortOrder.NEWEST_FIRST -> R.string.order_newest_first
    DecodeSortOrder.OLDEST_FIRST -> R.string.order_oldest_first
}
