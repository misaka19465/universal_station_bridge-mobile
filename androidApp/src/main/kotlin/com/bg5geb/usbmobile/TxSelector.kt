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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bg5geb.usbmobile.shared.qso.Ft8Contact
import com.bg5geb.usbmobile.shared.qso.Ft8FreeText
import com.bg5geb.usbmobile.shared.qso.Ft8QsoSession

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TxSelector(c: Ft8Contact, qso: Ft8QsoSession) {
    var open by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = { open = true }, enabled = !c.armed,
        modifier = Modifier.fillMaxWidth().testTag("tx_selector"),
        shape = MaterialTheme.shapes.medium, color = colors.surfaceContainer,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (c.isCustom) stringResource(R.string.tx_custom) else stringResource(R.string.tx_step, c.txNumber),
                color = colors.primary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall,
            )
            if (c.preview.isEmpty()) {
                Text(stringResource(if (!c.validStation) R.string.qso_station else R.string.qso_target),
                    Modifier.weight(1f), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            } else {
                Text(
                    c.preview, Modifier.weight(1f).testTag("tx_preview"), fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold, autoSize = TextAutoSize.StepBased(11.sp, 15.sp), maxLines = 2,
                )
            }
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp).rotate(90f),
                tint = colors.onSurfaceVariant)
        }
    }
    if (open && !c.armed) {
        ModalBottomSheet(
            onDismissRequest = { open = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp).padding(bottom = 20.dp),
            ) {
                Text(stringResource(R.string.tx_messages), Modifier.padding(bottom = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                for (number in 1..6) {
                    val selected = c.txNumber == number
                    val preview = c.previewFor(number)
                    val enabled = number == 6 || c.dxCall.isNotBlank()
                    Surface(
                        selected = selected, enabled = enabled,
                        onClick = { qso.selectTx(number); open = false },
                        shape = MaterialTheme.shapes.medium,
                        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth().testTag("tx_option_$number"),
                    ) {
                        Row(
                            Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.tx_step, number),
                                color = if (enabled) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.6f),
                                fontWeight = FontWeight.Bold)
                            if (preview.isEmpty()) {
                                Text(stringResource(txDescription(number)), Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                            } else {
                                Text(preview, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
                            }
                            if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp))
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                CustomMessage(c.customText) { qso.selectCustom(it); open = false }
            }
        }
    }
}

private fun txDescription(number: Int) = when (number) {
    1 -> R.string.field_grid
    2 -> R.string.signal_report
    3 -> R.string.tx_reply_report
    4 -> R.string.tx_rr73
    5 -> R.string.tx_73
    else -> R.string.filter_cq
}

@Composable
private fun CustomMessage(initial: String, use: (String) -> Unit) {
    var draft by rememberSaveable(initial) { mutableStateOf(initial) }
    val text = Ft8FreeText.normalize(draft)
    val invalid = draft.isNotEmpty() && text == null
    OutlinedTextField(
        value = draft, onValueChange = { draft = it },
        label = { Text(stringResource(if (invalid) R.string.tx_custom_invalid else R.string.tx_custom_message)) },
        modifier = Modifier.fillMaxWidth().testTag("tx_custom_input"), singleLine = true, isError = invalid,
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { text?.let(use) }),
    )
    Text(stringResource(R.string.tx_custom_hint), Modifier.padding(top = 6.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}
