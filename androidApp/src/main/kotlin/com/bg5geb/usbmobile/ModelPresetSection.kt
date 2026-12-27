package com.bg5geb.usbmobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.bg5geb.usbmobile.shared.bridge.Daughterboard
import com.bg5geb.usbmobile.shared.bridge.DeviceSnapshot
import com.bg5geb.usbmobile.shared.bridge.DeviceStatus
import com.bg5geb.usbmobile.shared.bridge.ModelChange
import com.bg5geb.usbmobile.shared.bridge.PresetState
import com.bg5geb.usbmobile.shared.bridge.RadioModel
import com.bg5geb.usbmobile.shared.bridge.RadioName

@Composable
internal fun ModelPresetSection(
    snapshot: DeviceSnapshot,
    canChoose: Boolean,
    change: ModelChange,
    confirm: (DeviceSnapshot, Int) -> Unit,
) {
    Section(R.string.model_preset) {
        StatusRow(R.string.daughterboard, snapshot.status.boardLabel())
        val current = snapshot.currentModel?.label()
        if (canChoose) {
            var draft by remember { mutableStateOf<DeviceSnapshot?>(null) }
            PreferenceRow(
                R.string.radio_model,
                Modifier.clickable(role = Role.Button) { draft = snapshot },
                current ?: stringResource(R.string.choose_model),
            ) { Chevron() }
            draft?.let { base ->
                ModelDialog(base.status.model, base.models, dismiss = { draft = null }) { model ->
                    draft = null
                    confirm(base, model)
                }
            }
        } else {
            StatusRow(R.string.radio_model, current ?: stringResource(R.string.unselected))
        }
        when (snapshot.presetState) {
            PresetState.UNSTABLE -> PresetNote(R.string.board_wait)
            PresetState.INVALID -> PresetNote(R.string.board_check, error = true)
            PresetState.FAULT -> PresetNote(R.string.board_fault, error = true)
            PresetState.UNAVAILABLE -> PresetNote(R.string.no_models)
            PresetState.OPTIONAL -> PresetNote(R.string.empty_rx)
            PresetState.REQUIRED -> PresetNote(R.string.model_required)
            PresetState.SELECTED -> Unit
        }
        when (change) {
            ModelChange.IDLE -> Unit
            ModelChange.APPLYING -> PresetNote(R.string.model_applying)
            ModelChange.STALE -> PresetNote(R.string.model_stale, error = true)
            ModelChange.REJECTED -> PresetNote(R.string.model_rejected, error = true)
            ModelChange.UNCONFIRMED -> PresetNote(R.string.model_unconfirmed, error = true)
        }
    }
}

@Composable
private fun PresetNote(body: Int, error: Boolean = false) {
    Text(
        stringResource(body),
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun ModelDialog(
    current: Int,
    models: List<RadioModel>,
    dismiss: () -> Unit,
    confirm: (Int) -> Unit,
) {
    var selected by remember { mutableIntStateOf(current) }
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.padding(horizontal = 24.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(stringResource(R.string.choose_model)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.switch_notice))
                Column(Modifier.selectableGroup()) {
                    models.forEach { model ->
                        val checked = model.id == selected
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(checked, role = Role.RadioButton) { selected = model.id },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(checked, onClick = null)
                            Text(model.label(), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = selected != current, onClick = { confirm(selected) }) {
                Text(stringResource(R.string.apply_model))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } },
    )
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
    return stringResource(R.string.board_id, stringResource(name), slot)
}

@Composable
private fun RadioModel.label() = when (radioName) {
    RadioName.AUX -> stringResource(R.string.aux_audio)
    RadioName.DIRECT -> stringResource(R.string.ts50_direct)
    RadioName.ADAPTER -> stringResource(R.string.ts50_adapter)
    else -> radioName.designation ?: stringResource(R.string.numbered_preset, id)
}
