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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bg5geb.usbmobile.shared.radio.FrequencySource
import com.bg5geb.usbmobile.shared.radio.Ft8Frequency
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FrequencyPicker(rig: RigFrequencyState, onDismiss: () -> Unit, onSelect: (Long) -> Unit) {
    var typing by rememberSaveable { mutableStateOf(false) }
    fun choose(hz: Long) {
        onDismiss()
        if (!rig.isCurrentFrequency(hz)) onSelect(hz)
    }
    if (typing) {
        FrequencyInput(rig, onBack = { typing = false }, onSelect = ::choose)
        return
    }
    val options = remember(rig.radioName, rig.effectiveFreqHz, rig.source) { rig.ft8DialOptions }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        modifier = Modifier.statusBarsPadding(),
        sheetState = sheet,
        onDismissRequest = onDismiss,
        dragHandle = {
            Surface(
                Modifier.padding(top = 12.dp, bottom = 2.dp).size(32.dp, 4.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = colors.onSurfaceVariant,
            ) {}
        },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.dial_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { typing = true }) { Text(stringResource(R.string.dial_input)) }
            IconButton(onClick = onDismiss) {
                Icon(painterResource(R.drawable.ic_cancel), stringResource(R.string.cancel))
            }
        }
        val hint = when {
            !rig.supportsFrequencyControl -> R.string.dial_manual_hint
            rig.source == FrequencySource.MANUAL_FALLBACK -> R.string.dial_unconfirmed
            else -> null
        }
        if (hint != null) {
            Text(stringResource(hint), Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = colors.tertiary)
        }
        HorizontalDivider()
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            val rowHeight = maxOf(48.dp, 24.dp * LocalDensity.current.fontScale + 12.dp)
            val above = ((maxHeight / rowHeight).toInt() - 1).coerceAtLeast(0) / 2
            val current = options.indexOfFirst { rig.isCurrentFrequency(it.freqHz) }
            val list = rememberLazyListState(initialFirstVisibleItemIndex = (current - above).coerceAtLeast(0))
            LazyColumn(state = list, modifier = Modifier.fillMaxWidth().testTag("decode_frequencies")) {
                items(options, key = { it.freqHz }) { option ->
                    FrequencyRow(option, rig.isCurrentFrequency(option.freqHz), Modifier.height(rowHeight)) {
                        choose(option.freqHz)
                    }
                }
            }
        }
    }
}

@Composable
private fun FrequencyRow(option: Ft8Frequency, current: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val label = stringResource(R.string.dial_option, option.pickerMhz, option.bandName)
    val spoken = stringResource(R.string.dial_option, option.displayMhz, option.bandName)
    val description = if (option.primary) stringResource(R.string.dial_primary, spoken) else spoken
    val colors = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag("dial_${option.freqHz}").semantics {
            selected = current
            contentDescription = description
        },
        color = if (current) colors.primaryContainer else colors.surfaceContainerLow,
    ) {
        Row(
            modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            Text(
                label,
                Modifier.widthIn(max = 274.dp * scale).fillMaxWidth().weight(1f, fill = false),
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(11.sp, 17.sp),
            )
            Box(Modifier.size(20.dp)) {
                if (current) Icon(painterResource(R.drawable.ic_check), null, tint = colors.primary)
            }
        }
    }
}

@Composable
private fun FrequencyInput(rig: RigFrequencyState, onBack: () -> Unit, onSelect: (Long) -> Unit) {
    var raw by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val entry = rig.parseFrequencyKhz(raw)
    val invalid = raw.isNotBlank() && entry == null
    AlertDialog(
        onDismissRequest = onBack,
        title = { Text(stringResource(R.string.dial_input_title)) },
        text = {
            OutlinedTextField(
                raw, { raw = it }, modifier = Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(stringResource(R.string.dial_custom)) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = invalid,
                supportingText = { if (invalid) Text(stringResource(R.string.dial_input_error)) },
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(
                onClick = { entry?.let { onSelect(it.freqHz) } },
                enabled = entry != null && !rig.isCurrentFrequency(entry.freqHz),
            ) {
                Text(stringResource(if (rig.supportsFrequencyControl) R.string.dial_apply else R.string.dial_mark))
            }
        },
        dismissButton = { TextButton(onClick = onBack) { Text(stringResource(R.string.cancel)) } },
    )
}
