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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun PreferenceRow(
    label: Int,
    modifier: Modifier = Modifier,
    value: String? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(label), Modifier.padding(end = 12.dp))
            if (value != null) Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
internal fun SwitchRow(label: Int, checked: Boolean, enabled: Boolean = true, update: (Boolean) -> Unit) {
    PreferenceRow(label, Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = update)) {
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun Chevron(expanded: Boolean = false) {
    Icon(
        painterResource(R.drawable.ic_chevron),
        contentDescription = null,
        modifier = Modifier.rotate(if (expanded) 90f else 0f),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun <T : Any> ChoiceRow(
    label: Int,
    current: T?,
    choices: List<T>,
    title: @Composable (T) -> String,
    enabled: Boolean = true,
    note: Int? = null,
    choose: (T) -> Unit,
) {
    var expanded by remember(enabled) { mutableStateOf(false) }
    PreferenceRow(
        label,
        Modifier.clickable(enabled = enabled, role = Role.Button) { expanded = !expanded },
        if (current == null) stringResource(R.string.choose_model) else title(current),
    ) { Chevron(expanded) }
    if (!expanded) return
    if (note != null) ConfigNote(note)
    Column(Modifier.selectableGroup()) {
        choices.forEach { option ->
            val checked = current == option
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(checked, role = Role.RadioButton) {
                        expanded = false
                        if (!checked) choose(option)
                    }.padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RadioButton(checked, onClick = null)
                Text(title(option))
            }
        }
    }
}

@Composable
internal fun <T : Any> DropdownRow(
    label: Int,
    current: T,
    choices: List<T>,
    title: @Composable (T) -> String,
    enabled: Boolean = true,
    choose: (T) -> Unit,
) {
    var expanded by remember(enabled) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        PreferenceRow(
            label,
            Modifier.clickable(enabled = enabled, role = Role.Button) { expanded = true },
            title(current),
        ) { Chevron(expanded) }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 320.dp),
        ) {
            choices.forEach { option ->
                val checked = current == option
                DropdownMenuItem(
                    text = {
                        Text(
                            text = title(option),
                            fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                    trailingIcon = if (checked) {
                        {
                            Icon(
                                painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else null,
                    modifier = Modifier.semantics { selected = checked },
                    onClick = {
                        expanded = false
                        if (!checked) choose(option)
                    },
                )
            }
        }
    }
}
