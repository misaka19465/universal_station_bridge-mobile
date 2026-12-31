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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.reception.DecodeColorGroups
import com.bg5geb.usbmobile.shared.reception.DecodeColorRule
import com.bg5geb.usbmobile.shared.reception.DecodeColors
import kotlin.math.roundToInt

@Composable
internal fun isDarkPalette() = MaterialTheme.colorScheme.surface.luminance() < 0.5f

internal fun Int.decodeColor() = Color(0xFF000000.toInt() or this)

private fun Int.hexRgb() = toString(16).uppercase().padStart(6, '0')

@Composable
internal fun DecodeColorSettings(preferences: AppPreferences, back: () -> Unit) {
    val initialDark = isDarkPalette()
    var dark by rememberSaveable { mutableStateOf(initialDark) }
    var editing by rememberSaveable { mutableStateOf<DecodeColorRule?>(null) }
    var resetting by rememberSaveable { mutableStateOf(false) }
    val palette = preferences.decodeColors

    @Composable
    fun RuleRow(rule: DecodeColorRule) {
        val label = stringResource(rule.label())
        val rgb = palette.rgb(rule, dark)
        val description = stringResource(R.string.color_edit, label, rgb.hexRgb())
        val enabled = palette.enabled(rule)
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { editing = rule }, modifier = Modifier.semantics { contentDescription = description }) {
                Swatch(rgb)
            }
            Row(
                Modifier.weight(1f).toggleable(enabled, role = Role.Switch) {
                    preferences.decodeColors = palette.withEnabled(rule, it)
                }.padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(label, Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = null)
            }
        }
    }

    Page(R.string.message_colors, back = back, backLabel = R.string.settings) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val label = stringResource(R.string.color_palette)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().semantics { contentDescription = label }) {
                listOf(R.string.light_theme, R.string.dark_theme).forEachIndexed { index, title ->
                    SegmentedButton(
                        selected = dark == (index == 1),
                        onClick = { dark = index == 1 },
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                    ) { Text(stringResource(title)) }
                }
            }
            Text(
                stringResource(R.string.color_palette_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Section(R.string.color_text) {
            RuleRow(DecodeColorRule.MY_CALL)
            RuleRow(DecodeColorRule.CQ)
            SwitchRow(R.string.color_sign_off, palette.signOffAsCq) {
                preferences.decodeColors = palette.withSignOffAsCq(it)
            }
            RuleRow(DecodeColorRule.STANDARD)
            SwitchRow(R.string.color_marker, palette.markStandard) {
                preferences.decodeColors = palette.withMarkStandard(it)
            }
            SwitchRow(R.string.color_invert, palette.invertColors) {
                preferences.decodeColors = palette.withInvertColors(it)
            }
        }
        Section(R.string.color_b4) {
            SwitchRow(R.string.color_strike, palette.strikeWorked) {
                preferences.decodeColors = palette.withStrikeWorked(it)
            }
            RuleRow(DecodeColorRule.WORKED)
        }
        Section(R.string.color_new_global) {
            DecodeColorGroups.global.forEach { RuleRow(it) }
        }
        Section(R.string.color_new_band) {
            DecodeColorGroups.band.forEach { RuleRow(it) }
        }
        TextButton(onClick = { resetting = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.color_reset))
        }
    }

    editing?.let { rule ->
        ColorEditor(
            label = stringResource(rule.label()),
            rgb = palette.rgb(rule, dark),
            defaultRgb = rule.defaultRgb(dark),
            dismiss = { editing = null },
        ) {
            preferences.decodeColors = palette.withRgb(rule, dark, it)
            editing = null
        }
    }
    if (resetting) {
        AlertDialog(
            onDismissRequest = { resetting = false },
            title = { Text(stringResource(R.string.color_reset_title)) },
            confirmButton = {
                TextButton(onClick = {
                    preferences.decodeColors = DecodeColors("")
                    resetting = false
                }) { Text(stringResource(R.string.color_reset)) }
            },
            dismissButton = {
                TextButton(onClick = { resetting = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun Swatch(rgb: Int) {
    Box(Modifier.size(28.dp).background(rgb.decodeColor(), CircleShape)
        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f), CircleShape))
}

@Composable
private fun ColorEditor(label: String, rgb: Int, defaultRgb: Int, dismiss: () -> Unit, save: (Int) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(rgb.hexRgb()) }
    val parsed = draft.takeIf { it.length == 6 }?.toIntOrNull(16)
    val preview = parsed ?: rgb
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        val hex = it.trim().removePrefix("#").uppercase()
                        if (hex.length <= 6 && hex.all { c -> c in "0123456789ABCDEF" }) draft = hex
                    },
                    label = { Text(stringResource(R.string.color_hex)) },
                    prefix = { Text("#") },
                    trailingIcon = { Swatch(preview) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                listOf(R.string.color_red, R.string.color_green, R.string.color_blue).forEachIndexed { index, name ->
                    val shift = (2 - index) * 8
                    val value = (preview shr shift) and 255
                    val title = stringResource(name)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(title)
                        Slider(
                            value = value.toFloat(),
                            valueRange = 0f..255f,
                            onValueChange = {
                                draft = ((preview and (255 shl shift).inv()) or (it.roundToInt() shl shift)).hexRgb()
                            },
                            modifier = Modifier.weight(1f).semantics { contentDescription = title },
                        )
                        Text(value.toString().padStart(3), fontFamily = FontFamily.Monospace)
                    }
                }
                TextButton(onClick = { draft = defaultRgb.hexRgb() }) { Text(stringResource(R.string.color_default)) }
            }
        },
        confirmButton = {
            TextButton(enabled = parsed != null, onClick = { parsed?.let(save) }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun DecodeColorRule.label() = when (this) {
    DecodeColorRule.MY_CALL -> R.string.color_my_call
    DecodeColorRule.CQ -> R.string.color_cq
    DecodeColorRule.STANDARD -> R.string.color_standard
    DecodeColorRule.WORKED -> R.string.color_worked
    DecodeColorRule.NEW_CQ_ZONE -> R.string.color_new_cq_zone
    DecodeColorRule.NEW_ITU_ZONE -> R.string.color_new_itu_zone
    DecodeColorRule.NEW_DXCC -> R.string.color_new_dxcc
    DecodeColorRule.NEW_GRID -> R.string.color_new_grid
    DecodeColorRule.NEW_PREFIX -> R.string.color_new_prefix
    DecodeColorRule.NEW_CALL -> R.string.color_new_call
    DecodeColorRule.BAND_CQ_ZONE -> R.string.color_band_cq_zone
    DecodeColorRule.BAND_ITU_ZONE -> R.string.color_band_itu_zone
    DecodeColorRule.BAND_DXCC -> R.string.color_band_dxcc
    DecodeColorRule.BAND_GRID -> R.string.color_band_grid
    DecodeColorRule.BAND_PREFIX -> R.string.color_band_prefix
    DecodeColorRule.BAND_CALL -> R.string.color_band_call
}
