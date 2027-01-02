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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.qso.Ft8Contact
import com.bg5geb.usbmobile.shared.qso.Ft8Problem
import com.bg5geb.usbmobile.shared.qso.Ft8QsoSession
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.DecodeMath
import com.bg5geb.usbmobile.shared.reception.MessageEntry
import com.bg5geb.usbmobile.shared.reception.MessageFeed
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.ReceptionState

@Composable
internal fun QsoScreen(
    state: SessionState,
    rx: ReceptionState,
    preferences: AppPreferences,
    reception: ReceptionSession?,
    rig: RigFrequencyState,
    onSelectFrequency: (Long) -> Unit,
    workedIndex: QsoWorkedIndex?,
    qso: Ft8QsoSession,
    contact: Ft8Contact,
    reply: (MessageEntry, Boolean) -> Unit,
) {
    Column(Modifier.widthIn(max = ReceptionContentMaxWidth).fillMaxSize()) {
        ReceptionHeader(state, rx, reception, rig, onSelectFrequency) {
            // TODO: 通联日志浏览页就绪后再启用入口。
            IconButton(enabled = false, onClick = {}) {
                Icon(painterResource(R.drawable.ic_logbook), stringResource(R.string.logbook))
            }
        }
        if (!rx.activeIsFt8) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.select_mode_first))
            }
            return@Column
        }
        val hz = preferences.tuning.rxHz
        val entries = remember(
            rx.activeFt8Slots, contact.ownCall, contact.dxCall, contact.sent, hz, preferences.showWeakPrefix, reception,
        ) {
            MessageFeed.monitor(rx.activeFt8Slots, contact, hz, preferences.showWeakPrefix, reception)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val scroll = maxHeight < 352.dp * scale
            val monitorHeight = (maxHeight - 294.dp * scale).coerceIn(60.dp, 160.dp)
            Column(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()) {
                val listSize = (if (scroll) Modifier.height(monitorHeight) else Modifier.weight(1f)).fillMaxWidth()
                if (entries.isEmpty()) {
                    Box(listSize, contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(if (state.connection == Connection.CONNECTED) R.string.monitor_empty else R.string.offline),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    DecodedMessageList(
                        entries, preferences, reception, rig, rx.activeMode.id.id, workedIndex, listSize,
                        compact = true, onReply = reply.takeUnless { contact.armed },
                    )
                }
                HorizontalDivider()
                Column(Modifier.padding(horizontal = 16.dp).padding(top = 8.dp)) {
                    TargetFields(contact, qso)
                    ContactTuner(preferences, !contact.armed)
                    HorizontalDivider()
                    ContactOptions(contact, qso)
                    TxSelector(contact, qso)
                    Spacer(Modifier.height(8.dp))
                    OutputGain(state, qso, enabled = !contact.armed)
                }
            }
        }
        ContactActions(contact, state, qso, preferences, onQsoPage = true)
    }
}

@Composable
private fun TargetFields(c: Ft8Contact, qso: Ft8QsoSession) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TargetField(
            c.dxCall, { qso.setTarget(it, "") }, !c.armed, R.string.dx_call, R.string.dx_call_hint,
            Modifier.weight(1.08f).testTag("dx_call"),
        )
        TargetField(
            c.dxGrid, { qso.setTarget(c.dxCall, it) }, !c.armed, R.string.dx_grid, R.string.dx_grid_hint,
            Modifier.weight(1f).testTag("dx_grid"), c.distanceKm?.let { stringResource(R.string.dx_distance, it) },
        )
    }
}

@Composable
private fun TargetField(
    value: String, change: (String) -> Unit, enabled: Boolean, label: Int, hint: Int,
    modifier: Modifier, accessory: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val title = stringResource(label)
    Surface(modifier, color = colors.surfaceContainer, shape = MaterialTheme.shapes.medium) {
        BasicTextField(
            value, change, singleLine = true, enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done,
            ),
            textStyle = MaterialTheme.typography.titleLarge.copy(color = colors.onSurface, fontWeight = FontWeight.Bold),
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { input ->
                Column(
                    Modifier.heightIn(min = 56.dp).padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(title, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        if (accessory != null) {
                            Spacer(Modifier.weight(1f))
                            Text(accessory, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
                                maxLines = 1, autoSize = TextAutoSize.StepBased(9.sp, 12.sp))
                        }
                    }
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) Text(
                            stringResource(hint), color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        input()
                    }
                }
            },
        )
    }
}

@Composable
private fun ContactOptions(c: Ft8Contact, qso: Ft8QsoSession) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(
            enabled = !c.armed, onClick = qso::switchPeriod, shape = RoundedCornerShape(11.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer),
        ) {
            Text(stringResource(if (c.even) R.string.tx_even else R.string.tx_odd),
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Spacer(Modifier.weight(1f))
        if (c.dxCall.isNotBlank() && c.txNumber in 1..3) {
            ReportPicker(c, qso)
        }
        Spacer(Modifier.weight(1f))
        val label = stringResource(R.string.auto_sequence)
        Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant, maxLines = 1)
        Spacer(Modifier.size(6.dp))
        Switch(c.automatic && !c.isCustom, qso::setAutomatic, enabled = !c.armed && !c.isCustom,
            modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun ReportPicker(c: Ft8Contact, qso: Ft8QsoSession) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(enabled = !c.armed, onClick = { open = true }) {
            Text(stringResource(R.string.tx_report_label, c.reportText), maxLines = 1)
        }
        DropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.height(240.dp)) {
            for (db in -50..50) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.tx_report_label, DecodeMath.formatCompactSnr(db))) },
                    onClick = { qso.setReport(db); open = false },
                )
            }
        }
    }
}

@Composable
internal fun ContactActions(
    c: Ft8Contact,
    state: SessionState,
    qso: Ft8QsoSession,
    preferences: AppPreferences,
    onQsoPage: Boolean = false,
) {
    val needsPrompt = !onQsoPage || c.preview.isNotEmpty()
    val status = when (c.problem) {
        Ft8Problem.STATION -> R.string.qso_station.takeIf { needsPrompt }
        Ft8Problem.TARGET -> R.string.qso_target.takeIf { needsPrompt }
        Ft8Problem.FREQUENCY -> R.string.qso_frequency
        Ft8Problem.DEVICE -> R.string.qso_device
        Ft8Problem.ENCODING -> R.string.qso_encoding
        Ft8Problem.INTERRUPTED -> R.string.qso_interrupted
        null -> when {
            !c.validStation && needsPrompt -> R.string.qso_station
            !c.ready && needsPrompt -> R.string.qso_target
            c.listening -> R.string.wait_reply
            c.armed && !state.transmitting -> R.string.tx_wait
            else -> null
        }
    }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (status != null) {
            Text(stringResource(status), style = MaterialTheme.typography.labelMedium,
                color = if (c.problem != null) colors.error else colors.onSurfaceVariant)
        }
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (onQsoPage) {
                FilledTonalButton(
                    onClick = qso::clearDx,
                    enabled = !c.armed && (c.dxCall.isNotEmpty() || c.dxGrid.isNotEmpty() || c.isCustom),
                    modifier = Modifier.weight(0.38f).heightIn(min = 52.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.primaryContainer,
                        contentColor = colors.onPrimaryContainer),
                ) {
                    Icon(painterResource(R.drawable.ic_erase), null, Modifier.size(19.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.clear_dx), fontWeight = FontWeight.SemiBold, maxLines = 1,
                        autoSize = TextAutoSize.StepBased(11.sp, 16.sp))
                }
            } else {
                Text(c.preview, Modifier.weight(1f), fontFamily = FontFamily.Monospace,
                    autoSize = TextAutoSize.StepBased(10.sp, 15.sp), maxLines = 2)
            }
            Button(
                enabled = c.armed || c.ready && state.connection == Connection.CONNECTED && !state.transmitting,
                onClick = { if (c.armed) qso.stop() else qso.start(preferences.tuning) },
                modifier = if (onQsoPage) Modifier.weight(0.62f).heightIn(min = 52.dp) else Modifier,
                colors = if (c.armed) ButtonDefaults.buttonColors(containerColor = colors.error,
                    contentColor = colors.onError) else ButtonDefaults.buttonColors(),
            ) {
                if (onQsoPage) {
                    Icon(painterResource(if (c.armed) R.drawable.ic_stop_tx else R.drawable.ic_transmit),
                        null, Modifier.size(20.dp))
                    Spacer(Modifier.size(7.dp))
                }
                Text(stringResource(if (c.armed) R.string.stop_tx else R.string.enable_tx),
                    maxLines = 1, fontWeight = FontWeight.SemiBold, autoSize = TextAutoSize.StepBased(11.sp, 16.sp))
            }
        }
    }
}
