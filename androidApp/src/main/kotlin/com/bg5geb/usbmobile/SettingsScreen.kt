package com.bg5geb.usbmobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.SpectrumWidth

@Composable
internal fun SettingsScreen(preferences: AppPreferences) {
    Page(R.string.settings) {
        Section(R.string.my_station) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StationField(R.string.callsign, preferences.callsign, ImeAction.Next) { preferences.callsign = it }
                StationField(R.string.grid, preferences.grid, ImeAction.Done) { preferences.grid = it }
                Text(
                    stringResource(R.string.station_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Section(R.string.display) {
            ChoiceRow(R.string.theme, preferences.theme, ThemeChoice.entries, { stringResource(it.label) }) {
                preferences.theme = it
            }
            SwitchRow(R.string.keep_awake, preferences.keepAwake) { preferences.keepAwake = it }
        }
        SpectrumSettings(preferences)
        Section(R.string.digital_modes) {
            SwitchRow(R.string.same_frequency, preferences.sameFrequency) { preferences.sameFrequency = it }
            SwitchRow(R.string.hold_tx, preferences.holdTx) { preferences.holdTx = it }
        }
        Section(R.string.about) {
            PreferenceRow(R.string.version, Modifier.semantics(mergeDescendants = true) {}, BuildConfig.VERSION_NAME)
            HelpRow(R.string.connection_help, R.string.connection_steps)
            HelpRow(R.string.signal_help, R.string.signal_steps)
            HelpRow(R.string.open_source, R.string.component_credits)
        }
    }
}

@Composable
private fun StationField(label: Int, text: String, action: ImeAction, update: (String) -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = update,
        label = { Text(stringResource(label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            imeAction = action,
        ),
    )
}

@Composable
private fun SpectrumSettings(preferences: AppPreferences) {
    Section(R.string.spectrum_preferences) {
        WidthRow(preferences)
        SwitchRow(R.string.reduce_noise, preferences.noiseReduction) { preferences.noiseReduction = it }
        SwitchRow(R.string.mark_messages, preferences.markMessages) { preferences.markMessages = it }
    }
}

@Composable
private fun WidthRow(preferences: AppPreferences) {
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    PreferenceRow(
        R.string.spectrum_width,
        Modifier.clickable(role = Role.Button) { draft = preferences.spectrumWidth.toString() },
        stringResource(R.string.width_hz, preferences.spectrumWidth),
    ) { Chevron() }

    val input = draft ?: return
    val width = SpectrumWidth.parseHz(input)
    AlertDialog(
        onDismissRequest = { draft = null },
        title = { Text(stringResource(R.string.spectrum_width)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { draft = it },
                label = { Text(stringResource(R.string.width_range, SpectrumWidth.minimumHz, SpectrumWidth.maximumHz)) },
                isError = width == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(enabled = width != null, onClick = {
                if (width != null) preferences.spectrumWidth = width
                draft = null
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = { draft = null }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun HelpRow(label: Int, body: Int) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val interaction = Modifier.clickable(role = Role.Button) { expanded = !expanded }.semantics {
        if (expanded) {
            collapse {
                expanded = false
                true
            }
        } else {
            expand {
                expanded = true
                true
            }
        }
    }
    PreferenceRow(label, interaction) { Chevron(expanded) }
    if (expanded) {
        Text(
            stringResource(body),
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
