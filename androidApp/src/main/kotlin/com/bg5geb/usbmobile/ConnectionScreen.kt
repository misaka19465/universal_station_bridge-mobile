package com.bg5geb.usbmobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Direction
import com.bg5geb.usbmobile.shared.bridge.EndpointState
import com.bg5geb.usbmobile.shared.bridge.Failure
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.bridge.Storage

@Composable
internal fun ConnectionScreen(
    state: SessionState,
    permissionDenied: Boolean,
    connect: () -> Unit,
    disconnect: () -> Unit,
) {
    val action = when (state.connection) {
        Connection.CLOSED -> R.string.connect
        Connection.FAILED -> R.string.retry
        Connection.CONNECTING -> R.string.cancel
        else -> R.string.disconnect
    }
    val help = when {
        permissionDenied -> R.string.access_denied
        state.connection == Connection.CLOSED -> R.string.join_wifi
        state.connection == Connection.FAILED -> if (state.occupied) R.string.port_busy else R.string.check_network
        state.control.connection == Connection.RETRYING -> R.string.key_unknown
        else -> null
    }
    Page(R.string.app_name) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(state.connection.label()), style = MaterialTheme.typography.titleLarge)
                if (help != null) Text(stringResource(help))
                Button(onClick = if (state.canConnect) connect else disconnect, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(action))
                }
            }
        }
        state.snapshot?.status?.let {
            Section(R.string.device_status) {
                StatusRow(R.string.usb, if (it.usbConnected) R.string.connected else R.string.offline)
                StatusRow(R.string.tx_lock, if (it.txDisabled) R.string.enabled else R.string.disabled)
                StatusRow(R.string.storage, when (it.storage) {
                    Storage.SAVED -> R.string.saved
                    Storage.SAVING -> R.string.saving
                    Storage.FAILED -> R.string.save_failed
                })
            }
        }
        Section(R.string.endpoints) {
            StatusRow(R.string.control, state.control.label())
            StatusRow(R.string.audio, state.audioLabel())
            StatusRow(R.string.serial_a, state.a.label())
            StatusRow(R.string.serial_b, state.b.label())
        }
    }
}

@Composable
private fun StatusRow(label: Int, value: Int) {
    PreferenceRow(label, Modifier.semantics(mergeDescendants = true) {}, stringResource(value))
}

internal fun Connection.label() = when (this) {
    Connection.CLOSED -> R.string.offline
    Connection.CONNECTING -> R.string.connecting
    Connection.CONNECTED -> R.string.connected
    Connection.RETRYING -> R.string.retrying
    Connection.FAILED -> R.string.failed
}

private fun EndpointState.label() = if (failure == Failure.OCCUPIED) R.string.occupied else connection.label()

internal fun SessionState.audioLabel() = when {
    direction == Direction.TX -> R.string.tx
    reception == Reception.WAITING -> R.string.waiting_audio
    reception == Reception.MUTED -> R.string.muted
    reception == Reception.SILENT -> R.string.silent
    reception == Reception.RECEIVING -> R.string.rx
    else -> audio.label()
}
