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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
    openModelPicker: () -> Unit,
) {
    Section(R.string.model_preset) {
        StatusRow(R.string.daughterboard, snapshot.status.boardLabel())
        if (canChoose) {
            PreferenceRow(
                R.string.radio_model,
                Modifier.clickable(role = Role.Button, onClick = openModelPicker),
                snapshot.currentModel?.label() ?: stringResource(R.string.choose_model),
            ) { Chevron() }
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
internal fun RadioModelScreen(
    current: RadioModel?,
    models: List<RadioModel>,
    back: () -> Unit,
    choose: (Int) -> Unit,
) {
    Page(R.string.radio_model, back = back) {
        Section {
            Column(Modifier.selectableGroup()) {
                models.forEach { option ->
                    val checked = current == option
                    // NOTE: 外层 Section 使用 16dp 圆角（Large），选中行缩进 4dp 后采用 12dp 圆角（Medium）以保持光学同心。
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 4.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(if (checked) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .heightIn(min = 56.dp)
                            .selectable(checked, role = Role.RadioButton) {
                                if (checked) back() else choose(option.id)
                            }.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        RadioButton(checked, onClick = null)
                        Text(
                            option.label(),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal,
                            color = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
        ConfigNote(R.string.switch_notice)
    }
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
