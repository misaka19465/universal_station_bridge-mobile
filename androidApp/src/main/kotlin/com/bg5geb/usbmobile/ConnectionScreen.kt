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

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.bridge.ConfigGroup
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.Direction
import com.bg5geb.usbmobile.shared.bridge.Failure
import com.bg5geb.usbmobile.shared.bridge.PresetState
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState

@Composable
internal fun ConnectionScreen(
    state: SessionState,
    permissionDenied: Boolean,
    connect: () -> Unit,
    session: DeviceSession,
    invalidInputs: MutableMap<Any, String>,
    disconnect: () -> Unit,
) {
    var group by rememberSaveable { mutableStateOf<ConfigGroup?>(null) }
    var choosingModel by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val selected = group
    val snapshot = state.snapshot
    LaunchedEffect(state.canChooseModel) {
        if (!state.canChooseModel) choosingModel = false
    }
    if (choosingModel && snapshot != null && state.canChooseModel) {
        BackHandler { choosingModel = false }
        RadioModelScreen(snapshot.currentModel, snapshot.models, back = { choosingModel = false }) { modelId ->
            choosingModel = false
            session.confirmModel(snapshot, modelId)
        }
        return
    }
    if (selected != null && snapshot != null && snapshot.presetState == PresetState.SELECTED) {
        BackHandler { group = null }
        ConfigScreen(selected, state, snapshot, session, invalidInputs) { group = null }
        return
    }
    Page(R.string.app_name, floating = state.showSaveActions, scroll = scroll) {
        ConnectionPanel(state, permissionDenied, connect, disconnect)
        if (state.canConnect) {
            HotspotGuide()
        } else if (state.connection != Connection.CONNECTING && snapshot != null) {
            ModelPresetSection(snapshot, state.canChooseModel, state.modelChange) { choosingModel = true }
            val status = snapshot.status
            Section(R.string.device_status) {
                StatusRow(R.string.usb, stringResource(if (status.usbConnected) R.string.connected else R.string.offline))
                StatusRow(R.string.audio_direction, stringResource(state.audioLabel()))
            }
            if (snapshot.presetState == PresetState.SELECTED) {
                ConfigMenu { group = it }
            } else if (snapshot.presetState == PresetState.OPTIONAL) {
                AudioMeters(status.meters)
            }
        }
        if (state.connection == Connection.CONNECTED || state.connection == Connection.RETRYING) {
            state.deviceInfo?.let { info ->
                Section(R.string.device_info) {
                    StatusRow(R.string.hotspot_name, info.ssid)
                    StatusRow(R.string.hotspot_mac, info.apMac)
                    StatusRow(R.string.wifi_chip, info.chip)
                    StatusRow(R.string.firmware, info.firmwareLabel)
                    StatusRow(R.string.config_version, info.configVersion.toString())
                }
            }
        }
    }
}

internal fun SessionState.identityHelp() = when (failure) {
    Failure.DEVICE_CHANGED -> R.string.device_changed
    Failure.DEVICE_INFO_UNAVAILABLE -> R.string.device_info_unavailable
    else -> null
}

@Composable
private fun ConnectionPanel(state: SessionState, denied: Boolean, connect: () -> Unit, disconnect: () -> Unit) {
    val (action, icon) = when (state.connection) {
        Connection.CLOSED -> R.string.connect to R.drawable.ic_connect
        Connection.FAILED -> R.string.retry to R.drawable.ic_retry
        Connection.CONNECTING -> R.string.cancel to R.drawable.ic_cancel
        else -> R.string.disconnect to R.drawable.ic_disconnect
    }
    val help = when {
        denied -> R.string.access_denied
        state.control.connection == Connection.RETRYING -> R.string.key_unknown
        state.occupied -> R.string.port_busy
        state.connection == Connection.FAILED -> state.identityHelp() ?: R.string.check_network
        else -> null
    }
    Surface(
        color = if (help == null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(state.connection.label()), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (state.canConnect) {
                    FilledIconButton(onClick = connect) {
                        Icon(painterResource(icon), stringResource(action))
                    }
                } else {
                    OutlinedIconButton(onClick = disconnect) {
                        Icon(painterResource(icon), stringResource(action))
                    }
                }
            }
            if (help != null) Text(stringResource(help))
            if (state.connection == Connection.CONNECTED && state.deviceInfo == null) {
                Text(stringResource(R.string.manual_reconnect))
            }
            if (denied) SettingsButton(appSettings = true)
        }
    }
}

@Composable
private fun HotspotGuide() {
    Section(R.string.hotspot_guide) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            GuideStep(1, R.string.join_wifi) { SettingsButton(appSettings = false) }
            GuideStep(2, R.string.wifi_offline)
            GuideStep(3, R.string.return_connect)
        }
    }
}

@Composable
private fun GuideStep(number: Int, body: Int, action: @Composable () -> Unit = {}) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
            Box(Modifier.sizeIn(minWidth = 28.dp, minHeight = 28.dp), contentAlignment = Alignment.Center) {
                Text(number.toString(), style = MaterialTheme.typography.labelLarge)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(body))
            action()
        }
    }
}

@Composable
private fun SettingsButton(appSettings: Boolean) {
    val context = LocalContext.current
    TextButton(onClick = {
        val intent = if (appSettings) {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        } else Intent(Settings.ACTION_WIFI_SETTINGS)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }) { Text(stringResource(if (appSettings) R.string.app_settings else R.string.wifi_settings)) }
}

@Composable
internal fun StatusRow(label: Int, value: String) {
    PreferenceRow(label, Modifier.semantics(mergeDescendants = true) {}, value)
}

internal fun Connection.label() = when (this) {
    Connection.CLOSED -> R.string.offline
    Connection.CONNECTING -> R.string.connecting
    Connection.CONNECTED -> R.string.connected
    Connection.RETRYING -> R.string.retrying
    Connection.FAILED -> R.string.failed
}

internal fun SessionState.audioLabel() = when (audio.connection) {
    Connection.CLOSED, Connection.CONNECTED -> directionLabel()
    else -> audio.connection.label()
}

private fun SessionState.directionLabel() = when (direction) {
    Direction.OFF -> R.string.audio_off
    Direction.TX -> R.string.tx
    Direction.RX -> when (reception) {
        Reception.MUTED -> R.string.muted
        Reception.SILENT -> R.string.rx_silent
        Reception.WAITING -> R.string.rx_waiting
        else -> R.string.rx
    }
}
