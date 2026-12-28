package com.bg5geb.usbmobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.DigitalMode
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Failure
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState

@Composable
internal fun SpectrumScreen(state: SessionState, openDevice: () -> Unit, retry: () -> Unit) {
    Page(R.string.spectrum) {
        ReceptionPanel(state, R.drawable.ic_spectrum, R.string.spectrum_status, openDevice, retry)
    }
}

@Composable
internal fun DecodeScreen(state: SessionState, openDevice: () -> Unit, retry: () -> Unit) {
    var mode by rememberSaveable { mutableStateOf(DigitalMode.FT8) }
    Page(R.string.decode) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
            ChoiceRow(
                R.string.mode,
                mode,
                DigitalMode.entries,
                { stringResource(R.string.mode_period, it.name, it.periodSeconds) },
            ) { mode = it }
        }
        ReceptionPanel(state, R.drawable.ic_decode, R.string.decode_status, openDevice, retry)
    }
}

@Composable
private fun ReceptionPanel(state: SessionState, icon: Int, description: Int, openDevice: () -> Unit, retry: () -> Unit) {
    val online = state.connection == Connection.CONNECTED
    val failed = state.audio.connection == Connection.FAILED
    val detail = when {
        !online -> R.string.reception_connect
        failed -> if (state.audio.failure == Failure.OCCUPIED) R.string.audio_busy else R.string.audio_failed
        state.reception == Reception.SILENT -> R.string.signal_steps
        state.reception == Reception.MUTED -> R.string.muted_help
        else -> description
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), contentDescription = null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(if (online) state.audioLabel() else state.connection.label()),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(stringResource(detail), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (online && state.receivingAudio) {
            val peak = state.snapshot?.status?.meters?.rxPeakDb10
            Text(
                if (peak != null) stringResource(R.string.rx_peak, peak / 10.0) else stringResource(R.string.no_peak),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
        }
        if (online && failed) Button(onClick = retry) { Text(stringResource(R.string.retry)) }
        if (!online) Button(onClick = openDevice) { Text(stringResource(R.string.go_device)) }
    }
}
