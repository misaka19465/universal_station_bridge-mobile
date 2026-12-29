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

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bg5geb.usbmobile.shared.bridge.ChangeState
import com.bg5geb.usbmobile.shared.bridge.Daughterboard
import com.bg5geb.usbmobile.shared.bridge.DeviceSnapshot
import com.bg5geb.usbmobile.shared.bridge.DeviceStatus
import com.bg5geb.usbmobile.shared.bridge.PresetState
import com.bg5geb.usbmobile.shared.bridge.RadioModel
import com.bg5geb.usbmobile.shared.bridge.RadioName

@Composable
internal fun ModelPresetSection(
    snapshot: DeviceSnapshot,
    canChoose: Boolean,
    change: ChangeState,
    confirm: (DeviceSnapshot, Int) -> Unit,
) {
    Section(R.string.model_preset) {
        StatusRow(R.string.daughterboard, snapshot.status.boardLabel())
        if (canChoose) {
            ModelChoice(snapshot.currentModel, snapshot.models) { confirm(snapshot, it) }
        } else {
            StatusRow(R.string.radio_model, snapshot.currentModel?.label() ?: stringResource(R.string.unselected))
        }
        when (snapshot.presetState) {
            PresetState.UNSTABLE -> ConfigNote(R.string.board_wait)
            PresetState.INVALID -> ConfigNote(R.string.board_check, error = true)
            PresetState.FAULT -> ConfigNote(R.string.board_fault, error = true)
            PresetState.UNAVAILABLE -> ConfigNote(R.string.no_models)
            PresetState.OPTIONAL -> ConfigNote(R.string.empty_rx)
            PresetState.REQUIRED -> ConfigNote(R.string.model_required)
            PresetState.SELECTED -> Unit
        }
        when (change) {
            ChangeState.IDLE -> Unit
            ChangeState.APPLYING -> ConfigNote(R.string.model_applying)
            ChangeState.STALE -> ConfigNote(R.string.model_stale, error = true)
            ChangeState.REJECTED -> ConfigNote(R.string.model_rejected, error = true)
            ChangeState.UNCONFIRMED -> ConfigNote(R.string.model_unconfirmed, error = true)
        }
    }
}

@Composable
internal fun ModelChoice(current: RadioModel?, models: List<RadioModel>, choose: (Int) -> Unit) {
    ChoiceRow(R.string.radio_model, current, models, { it.label() }, note = R.string.switch_notice) { choose(it.id) }
}

@Composable
private fun DeviceStatus.boardLabel(): String {
    val name = when (board) {
        Daughterboard.YAESU -> R.string.yaesu
        Daughterboard.ICOM -> R.string.icom
        Daughterboard.KENWOOD -> R.string.kenwood
        Daughterboard.XIEGU -> R.string.xiegu
        Daughterboard.EMPTY -> R.string.empty_slot
        Daughterboard.UNSTABLE -> R.string.detecting
        Daughterboard.INVALID -> R.string.invalid_slot
    }
    return stringResource(name)
}

@Composable
internal fun RadioModel.label() = when (radioName) {
    RadioName.AUX -> stringResource(R.string.aux_audio)
    RadioName.DIRECT -> stringResource(R.string.ts50_direct)
    RadioName.ADAPTER -> stringResource(R.string.ts50_adapter)
    else -> radioName.designation ?: stringResource(R.string.numbered_preset, id)
}
