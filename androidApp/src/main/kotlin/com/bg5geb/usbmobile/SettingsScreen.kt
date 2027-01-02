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

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.OpenSourceLicenses
import com.bg5geb.usbmobile.shared.SpectrumWidth
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.reception.DecodeSortOrder

private enum class SettingsSubpage { MESSAGE_COLORS, LICENSES, ABOUT }

@Composable
internal fun SettingsScreen(preferences: AppPreferences, logbook: LogbookViewModel) {
    var subpage by rememberSaveable { mutableStateOf<SettingsSubpage?>(null) }
    val scroll = rememberScrollState()
    when (subpage) {
        SettingsSubpage.MESSAGE_COLORS -> {
            BackHandler { subpage = null }
            DecodeColorSettings(preferences) { subpage = null }
            return
        }
        SettingsSubpage.LICENSES -> {
            BackHandler { subpage = null }
            OpenSourceLicensesScreen { subpage = null }
            return
        }
        SettingsSubpage.ABOUT -> {
            BackHandler { subpage = null }
            AboutScreen { subpage = null }
            return
        }
        null -> Unit
    }
    Page(R.string.settings, scroll = scroll) {
        Section(R.string.my_station) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StationField(R.string.callsign, preferences.callsign, ImeAction.Next) { preferences.callsign = it }
                StationField(R.string.grid, preferences.grid, ImeAction.Done) { preferences.grid = it }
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
            ChoiceRow(
                label = R.string.decode_depth,
                current = preferences.decodeDepth,
                choices = Ft8DecodeDepth.entries,
                title = { stringResource(it.label()) },
                note = R.string.decode_depth_note,
            ) { preferences.decodeDepth = it }
            ChoiceRow(
                label = R.string.message_order,
                current = preferences.decodeSortOrder,
                choices = DecodeSortOrder.entries,
                title = { stringResource(it.label()) },
            ) { preferences.decodeSortOrder = it }
            PreferenceRow(
                R.string.message_colors,
                Modifier.clickable(role = Role.Button) { subpage = SettingsSubpage.MESSAGE_COLORS },
            ) { Chevron() }
            SwitchRow(R.string.show_dxcc, preferences.showDxcc) { preferences.showDxcc = it }
            SwitchRow(R.string.show_weak_prefix, preferences.showWeakPrefix) { preferences.showWeakPrefix = it }
            ChoiceRow(
                label = R.string.tx_frequency_mode,
                current = preferences.tuning.linked,
                choices = listOf(true, false),
                title = { stringResource(if (it) R.string.linked_reply else R.string.split_reply) },
            ) { linked ->
                val tuning = preferences.tuning
                if (linked != tuning.linked) preferences.tuning = tuning.toggleLink()
            }
        }
        LogbookSettings(logbook, preferences.callsign)
        Section(R.string.about) {
            HelpRow(R.string.connection_help, R.string.connection_steps)
            HelpRow(R.string.signal_help, R.string.signal_steps)
            PreferenceRow(
                R.string.open_source,
                Modifier.clickable(role = Role.Button) { subpage = SettingsSubpage.LICENSES },
            ) { Chevron() }
            PreferenceRow(
                R.string.about_app,
                Modifier.clickable(role = Role.Button) { subpage = SettingsSubpage.ABOUT },
            ) { Chevron() }
        }
    }
}

@Composable
private fun AboutScreen(back: () -> Unit) {
    Page(R.string.about_app, back = back, backLabel = R.string.settings) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppLogo(Modifier.size(80.dp))
            Text(
                OpenSourceLicenses.appName,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Medium,
            )
            Text(
                stringResource(R.string.version_value, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Section {
            AboutInfoRow(R.string.copyright, OpenSourceLicenses.appCopyright)
            AboutInfoRow(R.string.license, OpenSourceLicenses.agpl3Name)
        }
        Section {
            SelectionContainer {
                Text(
                    OpenSourceLicenses.agpl3Notice,
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AppLogo(modifier: Modifier = Modifier) {
    // NOTE: 采用 M3 Expressive 20dp（Large increased）圆角，并隐藏装饰性图标避免与下方标题重复播报。
    Box(
        modifier.clip(RoundedCornerShape(20.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.drawable.ic_launcher_background),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
        )
        Image(
            painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.fillMaxSize().scale(1.5f),
        )
    }
}

@Composable
private fun AboutInfoRow(label: Int, value: String) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun OpenSourceLicensesScreen(back: () -> Unit) {
    Page(R.string.open_source, back = back, backLabel = R.string.settings) {
        Section(R.string.open_source_components) {
            OpenSourceLicenses.androidComponents.forEach { component ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(component.name, Modifier.padding(end = 12.dp))
                        Text(component.license, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        OpenSourceLicenses.licenseDocuments.forEach { document ->
            Section(document.title) {
                SelectionContainer {
                    Text(
                        document.text,
                        Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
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
    InlineNumber(
        label = R.string.spectrum_width,
        display = stringResource(R.string.width_hz, preferences.spectrumWidth),
        current = preferences.spectrumWidth,
        initial = preferences.spectrumWidth.toString(),
        hint = stringResource(R.string.width_range, SpectrumWidth.minimumHz, SpectrumWidth.maximumHz),
        parse = SpectrumWidth::parseHz,
    ) { preferences.spectrumWidth = it }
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
