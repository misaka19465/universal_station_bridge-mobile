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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bg5geb.usbmobile.shared.qso.Ft8Tuning
import com.bg5geb.usbmobile.shared.reception.SpectrumMath

@Composable
internal fun LinkButton(preferences: AppPreferences, enabled: Boolean) {
    val tuning = preferences.tuning
    TextButton(enabled = enabled, onClick = { preferences.tuning = tuning.toggleLink() }) {
        Text(stringResource(if (tuning.linked) R.string.linked_reply else R.string.split_reply),
            fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun SpectrumTuner(
    tuning: Ft8Tuning,
    tuneTx: Boolean,
    enabled: Boolean,
    select: (Boolean) -> Unit,
    commit: (Int) -> Unit,
) {
    val hz = if (tuneTx) tuning.txHz else tuning.rxHz
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StepButton(false, enabled) { commit(SpectrumMath.stepTxFreqHz(hz, -SpectrumMath.txStepHz, tuning.widthHz)) }
        for (tx in listOf(false, true)) {
            val active = tuneTx == tx
            val display = if (tx) tuning.txHz else tuning.rxHz
            Surface(
                selected = active, onClick = { select(tx) }, enabled = enabled,
                shape = MaterialTheme.shapes.large, modifier = Modifier.weight(1f),
                color = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
            ) {
                AudioFrequency(tx, display)
            }
        }
        StepButton(true, enabled) { commit(SpectrumMath.stepTxFreqHz(hz, SpectrumMath.txStepHz, tuning.widthHz)) }
    }
}

@Composable
private fun StepButton(up: Boolean, enabled: Boolean, click: () -> Unit) {
    val label = stringResource(if (up) R.string.freq_more else R.string.freq_less)
    IconButton(onClick = click, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Text(if (up) "+" else "−", style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun AudioFrequency(tx: Boolean, hz: Int) {
    Text(
        stringResource(if (tx) R.string.tx_freq_hz else R.string.rx_freq_hz, hz),
        Modifier.padding(vertical = 12.dp),
        fontFamily = FontFamily.Monospace, maxLines = 1, textAlign = TextAlign.Center,
        autoSize = TextAutoSize.StepBased(9.sp, 14.sp),
    )
}

@Composable
internal fun ContactTuner(preferences: AppPreferences, enabled: Boolean) {
    val tuning = preferences.tuning
    var editing by remember { mutableStateOf<Boolean?>(null) }
    Row(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (tx in listOf(false, true)) {
            val dark = isDarkPalette()
            val tint = if (tx) {
                if (dark) Color(0xFFFFB778) else Color(0xFF994500)
            } else {
                if (dark) Color(0xFF71DDD1) else Color(0xFF00685E)
            }
            val number = if (tx) tuning.txHz else tuning.rxHz
            val display = stringResource(if (tx) R.string.tx_freq_hz else R.string.rx_freq_hz, number)
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .clickable(enabled = enabled, role = Role.Button) { editing = tx },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(buildAnnotatedString {
                    withStyle(SpanStyle(color = tint, fontWeight = FontWeight.Bold)) { append(display.take(2)) }
                    append(display.drop(2))
                }, fontWeight = FontWeight.SemiBold, maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, 15.sp))
            }
        }
        LinkButton(preferences, enabled)
    }
    editing?.let { tx ->
        var input by remember(tx) { mutableStateOf((if (tx) tuning.txHz else tuning.rxHz).toString()) }
        val value = input.toIntOrNull()
        val valid = value != null && SpectrumMath.clampTxFreqHz(value, tuning.widthHz) == value
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(stringResource(if (tx) R.string.adjust_tx else R.string.adjust_rx)) },
            text = {
                OutlinedTextField(
                    input, { input = it }, singleLine = true, isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text(stringResource(R.string.hz_input)) },
                    supportingText = {
                        Text(stringResource(R.string.width_range, 100, SpectrumMath.clampTxFreqHz(Int.MAX_VALUE, tuning.widthHz)))
                    },
                )
            },
            confirmButton = {
                TextButton(enabled = enabled && valid, onClick = {
                    preferences.tuning = tuning.tune(tx, checkNotNull(value))
                    editing = null
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
