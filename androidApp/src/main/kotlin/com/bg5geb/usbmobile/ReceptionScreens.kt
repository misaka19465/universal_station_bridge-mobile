package com.bg5geb.usbmobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.DigitalMode
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.reception.Ft8SlotRecord
import com.bg5geb.usbmobile.shared.reception.InterruptionReason
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus
import com.bg5geb.usbmobile.shared.reception.SlotInterruption
import com.bg5geb.usbmobile.shared.reception.formatUtcTime
import kotlin.math.roundToInt

@Composable
internal fun SpectrumScreen(
    state: SessionState,
    receptionState: ReceptionState,
    openDevice: () -> Unit,
) {
    Page(R.string.spectrum) {
        ReceptionPanel(
            state = state,
            receptionState = receptionState,
            icon = R.drawable.ic_spectrum,
            defaultDetail = R.string.spectrum_status,
            openDevice = openDevice,
        )
        if (receptionState.active && state.connection == Connection.CONNECTED) {
            SlotSyncSection(state, receptionState)
        }
        receptionState.lastInterruption?.let { InterruptionBanner(it) }
    }
}

@Composable
internal fun DecodeScreen(
    state: SessionState,
    receptionState: ReceptionState,
    reception: ReceptionSession?,
    openDevice: () -> Unit,
) {
    var mode by rememberSaveable { mutableStateOf(DigitalMode.FT8) }
    Page(R.string.decode) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
            ChoiceRow(
                R.string.mode,
                mode,
                DigitalMode.entries,
                { stringResource(R.string.mode_period, it.name, it.periodSeconds) },
            ) {
                mode = it
                reception?.selectMode(it)
            }
        }
        if (receptionState.active && state.connection == Connection.CONNECTED) {
            SlotSyncSection(state, receptionState)
        }
        receptionState.lastInterruption?.let { InterruptionBanner(it) }
        val visibleSlots = receptionState.visibleFt8Slots
        if (visibleSlots.isNotEmpty()) {
            DecodedSlotsList(visibleSlots, reception)
        } else {
            ReceptionPanel(
                state = state,
                receptionState = receptionState,
                icon = R.drawable.ic_decode,
                defaultDetail = R.string.decode_status,
                openDevice = openDevice,
            )
        }
        if (state.connection != Connection.CONNECTED && visibleSlots.isNotEmpty()) {
            Button(onClick = openDevice, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.go_device))
            }
        }
    }
}

@Composable
private fun ReceptionPanel(
    state: SessionState,
    receptionState: ReceptionState,
    icon: Int,
    defaultDetail: Int,
    openDevice: () -> Unit,
) {
    val online = state.connection == Connection.CONNECTED
    val headline = when {
        !receptionState.active -> if (online) state.audioLabel() else state.connection.label()
        else -> receptionState.status.label()
    }
    val detail = when {
        !online -> when {
            state.occupied -> R.string.port_busy
            state.connection == Connection.RETRYING -> R.string.reception_reconnecting_help
            else -> R.string.reception_connect
        }
        receptionState.status == ReceptionStatus.MUTED || state.reception == Reception.MUTED -> R.string.muted_help
        receptionState.status == ReceptionStatus.SILENT || state.reception == Reception.SILENT -> R.string.signal_steps
        receptionState.status == ReceptionStatus.CLOCK_JUMPED -> R.string.clock_jumped_help
        receptionState.status == ReceptionStatus.MODEL_SWITCHING -> R.string.model_applying
        receptionState.status == ReceptionStatus.WAITING_SLOT -> R.string.waiting_slot_help
        receptionState.status == ReceptionStatus.RECONNECTING -> R.string.reception_reconnecting_help
        receptionState.status == ReceptionStatus.DSP_UNAVAILABLE -> R.string.dsp_unavailable_help
        else -> defaultDetail
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), contentDescription = null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(headline),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(stringResource(detail), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (!online) Button(onClick = openDevice) { Text(stringResource(R.string.go_device)) }
    }
}

@Composable
private fun SlotSyncSection(state: SessionState, receptionState: ReceptionState) {
    val sync = receptionState.sync
    Section(R.string.reception_session) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    stringResource(receptionState.status.label()),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.utc_clock, formatUtcTime(sync.utcMillis)),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LinearProgressIndicator(
                progress = { sync.progress },
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val remainingSec = ((sync.remainingMillis + 999L) / 1000L).coerceAtLeast(0L)
                Text(
                    when {
                        receptionState.isDecoding -> stringResource(R.string.decoding_slot)
                        sync.aligned -> stringResource(R.string.slot_progress, sync.elapsedMillis / 1000L, sync.periodSeconds)
                        else -> stringResource(R.string.slot_wait_countdown, remainingSec)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val phonePeak = receptionState.audioPeakDbfs
                val adcPeak = state.snapshot?.status?.meters?.rxPeakDb10
                val levelText = when {
                    phonePeak != null -> stringResource(R.string.rx_peak, phonePeak.toDouble())
                    adcPeak != null -> stringResource(R.string.rx_peak, adcPeak / 10.0)
                    else -> stringResource(R.string.no_peak)
                }
                Text(
                    levelText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (receptionState.noDecodesAfterCompleteSlot) {
                Text(
                    stringResource(R.string.no_decodes_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun InterruptionBanner(interruption: SlotInterruption) {
    val message = when (interruption.reason) {
        InterruptionReason.DISCONNECTED -> R.string.interrupted_disconnected
        InterruptionReason.AUDIO_DROPOUT -> R.string.interrupted_dropout
        InterruptionReason.CLOCK_JUMP -> R.string.interrupted_clock_jump
        InterruptionReason.MODEL_CHANGED -> R.string.interrupted_model_changed
        InterruptionReason.BACKGROUNDED -> R.string.interrupted_backgrounded
        InterruptionReason.TRANSMITTED -> return
    }
    val timeLabel = interruption.formattedTimeRange
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.utc_clock, timeLabel),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun DecodedSlotsList(slots: List<Ft8SlotRecord>, reception: ReceptionSession?) {
    slots.forEach { slot ->
        Section(formatUtcTime(slot.slotUtcMillis)) {
            slot.messages.forEachIndexed { idx, msg ->
                if (idx > 0) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                DecodedMessageRow(msg, reception)
            }
        }
    }
}

@Composable
private fun DecodedMessageRow(message: Ft8Message, reception: ReceptionSession?) {
    val text = reception?.formatMessage(message) ?: message.formattedText()
    val snr = if (message.hasSnr) "${if (message.snr >= 0) "+" else ""}${message.snr} dB" else "--"
    val dt = "${((message.timeSec * 10f).roundToInt() / 10f)} s"
    val freq = "${message.freqHz.roundToInt()} Hz"
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(snr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(dt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(freq, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal fun ReceptionStatus.label(): Int = when (this) {
    ReceptionStatus.INACTIVE, ReceptionStatus.OFFLINE -> R.string.offline
    ReceptionStatus.CONNECTING -> R.string.connecting
    ReceptionStatus.OCCUPIED -> R.string.status_occupied
    ReceptionStatus.RECONNECTING -> R.string.retrying
    ReceptionStatus.TRANSMITTING -> R.string.tx
    ReceptionStatus.WAITING_AUDIO -> R.string.rx_waiting
    ReceptionStatus.MUTED -> R.string.muted
    ReceptionStatus.SILENT -> R.string.rx_silent
    ReceptionStatus.MODEL_SWITCHING -> R.string.model_applying
    ReceptionStatus.CLOCK_JUMPED -> R.string.status_clock_jumped
    ReceptionStatus.WAITING_SLOT -> R.string.status_waiting_slot
    ReceptionStatus.RECEIVING -> R.string.rx
    ReceptionStatus.DSP_UNAVAILABLE -> R.string.status_dsp_unavailable
}
