package com.bg5geb.usbmobile

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.reception.AudioLevelStatus
import com.bg5geb.usbmobile.shared.reception.DecodeFilterCounts
import com.bg5geb.usbmobile.shared.reception.DecodeMath
import com.bg5geb.usbmobile.shared.reception.DecodeMessageFilter
import com.bg5geb.usbmobile.shared.reception.FilteredFt8Slot
import com.bg5geb.usbmobile.shared.reception.FilteredTextSlot
import com.bg5geb.usbmobile.shared.reception.InterruptionReason
import com.bg5geb.usbmobile.shared.reception.ModeOutput
import com.bg5geb.usbmobile.shared.reception.ModeResultKind
import com.bg5geb.usbmobile.shared.reception.ReceptionModeDescriptor
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus
import com.bg5geb.usbmobile.shared.reception.SlotInterruption
import com.bg5geb.usbmobile.shared.reception.SnrQuality
import com.bg5geb.usbmobile.shared.reception.SpectrumMath
import com.bg5geb.usbmobile.shared.reception.TextDecodeItem
import com.bg5geb.usbmobile.shared.reception.WaterfallMessageKind
import com.bg5geb.usbmobile.shared.reception.formatUtcTime

private data class InspectedMessage(
    val text: String,
    val slotUtc: String,
    val from: String,
    val to: String,
    val grid: String,
    val snr: String,
    val dt: String,
    val freq: String,
    val isWeak: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DecodeScreen(
    state: SessionState,
    receptionState: ReceptionState,
    preferences: AppPreferences,
    reception: ReceptionSession?,
    openDevice: () -> Unit,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var inspected by remember { mutableStateOf<InspectedMessage?>(null) }

    val activeMode = receptionState.activeMode
    val isTextMode = activeMode.resultKind == ModeResultKind.TEXT_MESSAGES
    val isFt8 = receptionState.activeIsFt8
    val ownCallsign = preferences.callsign
    val showWeakPrefix = preferences.showWeakPrefix
    val sortOrder = preferences.decodeSortOrder
    val activeFilter = preferences.decodeFilter

    val filterCounts = remember(receptionState.activeFt8Slots, receptionState.activeTextItems, isFt8, isTextMode, ownCallsign) {
        when {
            !isTextMode -> DecodeFilterCounts()
            isFt8 -> DecodeMath.countFt8Messages(receptionState.activeFt8Slots, ownCallsign)
            else -> DecodeMath.countTextItems(receptionState.activeTextItems, ownCallsign)
        }
    }

    val filteredFt8Slots = remember(
        receptionState.activeFt8Slots,
        isFt8,
        activeFilter,
        searchQuery,
        ownCallsign,
        sortOrder,
        showWeakPrefix,
        reception,
    ) {
        if (!isFt8) emptyList()
        else DecodeMath.filterFt8Slots(
            slots = receptionState.activeFt8Slots,
            filter = activeFilter,
            query = searchQuery,
            ownCallsign = ownCallsign,
            sortOrder = sortOrder,
            showWeakPrefix = showWeakPrefix,
            reception = reception,
        )
    }

    val filteredTextSlots = remember(
        receptionState.activeTextItems,
        isTextMode,
        isFt8,
        activeFilter,
        searchQuery,
        ownCallsign,
        sortOrder,
    ) {
        if (!isTextMode || isFt8) emptyList()
        else DecodeMath.filterTextItems(
            items = receptionState.activeTextItems,
            filter = activeFilter,
            query = searchQuery,
            ownCallsign = ownCallsign,
            sortOrder = sortOrder,
        )
    }

    val hasAnyResults = receptionState.activeModeHasResults
    val hasFilteredResults = when {
        !isTextMode -> receptionState.activeImageOutput?.hasImage == true
        isFt8 -> filteredFt8Slots.isNotEmpty()
        else -> filteredTextSlots.isNotEmpty()
    }

    LazyColumn(
        modifier = Modifier.widthIn(max = 600.dp).fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.decode),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge,
                )
                if (hasAnyResults && reception != null) {
                    IconButton(onClick = { reception.clearHistory() }) {
                        Icon(
                            painterResource(R.drawable.ic_discard),
                            contentDescription = stringResource(R.string.clear_decodes),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item(key = "mode_selector") {
            ModeSelectorCard(
                activeMode = activeMode,
                availableModes = receptionState.availableModes,
                onSelectMode = { chosen ->
                    if (chosen.id != activeMode.id) {
                        reception?.selectMode(chosen.id)
                    }
                },
            )
        }

        if (receptionState.active && state.connection == Connection.CONNECTED) {
            item(key = "progress") {
                ModeProgressCard(
                    state = state,
                    receptionState = receptionState,
                    activeMode = activeMode,
                )
            }
        }

        val interruption = receptionState.lastInterruption
        if (interruption != null && interruption.reason != InterruptionReason.TRANSMITTED) {
            item(key = "interruption") {
                InterruptionBanner(interruption)
            }
        }

        if (isTextMode && (hasAnyResults || activeFilter != DecodeMessageFilter.ALL || searchQuery.isNotEmpty())) {
            item(key = "filter_bar") {
                MessageFilterBar(
                    selected = activeFilter,
                    counts = filterCounts,
                    query = searchQuery,
                    onSelectFilter = { preferences.decodeFilter = it },
                    onQueryChange = { searchQuery = it },
                )
            }
        }

        when {
            !isTextMode -> {
                val imageOutput = receptionState.activeImageOutput
                if (imageOutput != null && imageOutput.hasImage) {
                    item(key = "image_result") {
                        ImageModeResultCard(imageOutput)
                    }
                } else {
                    item(key = "empty_image") {
                        ReceptionEmptyPanel(
                            state = state,
                            receptionState = receptionState,
                            activeMode = activeMode,
                            openDevice = openDevice,
                        )
                    }
                }
            }

            isFt8 && filteredFt8Slots.isNotEmpty() -> {
                items(
                    items = filteredFt8Slots,
                    key = { "ft8_slot_${it.sequenceId}" },
                ) { filteredSlot ->
                    Ft8SlotSection(
                        filteredSlot = filteredSlot,
                        ownCallsign = ownCallsign,
                        showWeakPrefix = showWeakPrefix,
                        reception = reception,
                        onInspect = { msg, formatted ->
                            inspected = InspectedMessage(
                                text = formatted,
                                slotUtc = formatUtcTime(filteredSlot.slotUtcMillis),
                                from = msg.plainCallsignFrom,
                                to = if (msg.isCq) {
                                    msg.callsignTo
                                } else {
                                    listOf(msg.plainCallsignTo, msg.plainDxCallTo2)
                                        .filter { it.isNotEmpty() }
                                        .joinToString(" / ")
                                },
                                grid = msg.maidenGrid,
                                snr = DecodeMath.formatSnr(msg.snr),
                                dt = DecodeMath.formatDt(msg.timeSec),
                                freq = DecodeMath.formatFreqHz(msg.freqHz),
                                isWeak = msg.isWeakSignal,
                            )
                        },
                    )
                }
            }

            !isFt8 && filteredTextSlots.isNotEmpty() -> {
                items(
                    items = filteredTextSlots,
                    key = { "text_slot_${it.slotUtcMillis}" },
                ) { filteredSlot ->
                    GenericTextSlotSection(
                        filteredSlot = filteredSlot,
                        ownCallsign = ownCallsign,
                        onInspect = { item ->
                            inspected = InspectedMessage(
                                text = item.text,
                                slotUtc = filteredSlot.formattedSlotUtc,
                                from = item.callsignFrom,
                                to = item.callsignTo,
                                grid = "",
                                snr = DecodeMath.formatSnr(item.snr),
                                dt = DecodeMath.formatDt(item.timeSec),
                                freq = DecodeMath.formatFreqHz(item.freqHz),
                                isWeak = false,
                            )
                        },
                    )
                }
            }

            hasAnyResults && !hasFilteredResults -> {
                item(key = "filtered_empty") {
                    FilteredEmptyPanel(
                        filter = activeFilter,
                        ownCallsignBlank = ownCallsign.isBlank(),
                        onShowAll = {
                            preferences.decodeFilter = DecodeMessageFilter.ALL
                            searchQuery = ""
                        },
                    )
                }
            }

            else -> {
                item(key = "empty_panel") {
                    ReceptionEmptyPanel(
                        state = state,
                        receptionState = receptionState,
                        activeMode = activeMode,
                        openDevice = openDevice,
                    )
                }
            }
        }

        if (state.connection != Connection.CONNECTED && hasAnyResults) {
            item(key = "offline_cta") {
                Button(onClick = openDevice, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.go_device))
                }
            }
        }
    }

    inspected?.let { detail ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { inspected = null },
            sheetState = sheetState,
        ) {
            MessageDetailSheetContent(detail) { inspected = null }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModeSelectorCard(
    activeMode: ReceptionModeDescriptor,
    availableModes: List<ReceptionModeDescriptor>,
    onSelectMode: (ReceptionModeDescriptor) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.mode),
                        modifier = Modifier.padding(end = 12.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            activeMode.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            modeCycleSummary(activeMode),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Chevron(expanded)
            }

            if (expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Column(Modifier.selectableGroup().padding(vertical = 4.dp)) {
                    availableModes.forEach { option ->
                        val checked = option.id == activeMode.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .selectable(selected = checked, role = Role.RadioButton) {
                                    expanded = false
                                    onSelectMode(option)
                                }
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = checked, onClick = null)
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    option.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        modeCycleSummary(option),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (!option.supportsTransmit) {
                                        Text(
                                            stringResource(R.string.mode_receive_only),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun modeCycleSummary(mode: ReceptionModeDescriptor): String = when {
    mode.hasFixedPeriod -> stringResource(R.string.mode_period_seconds, mode.formattedPeriodSeconds)
    mode.resultKind == ModeResultKind.IMAGE -> stringResource(R.string.mode_image_sync)
    else -> ""
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModeProgressCard(
    state: SessionState,
    receptionState: ReceptionState,
    activeMode: ReceptionModeDescriptor,
) {
    val sync = receptionState.sync
    val isImage = activeMode.resultKind == ModeResultKind.IMAGE
    val imageOutput = receptionState.activeImageOutput
    val progressValue = if (isImage) {
        imageOutput?.progress ?: 0f
    } else {
        sync.progress
    }

    val statusDotColor = when (receptionState.status) {
        ReceptionStatus.RECEIVING -> MaterialTheme.colorScheme.primary
        ReceptionStatus.TRANSMITTING -> MaterialTheme.colorScheme.error
        ReceptionStatus.MUTED, ReceptionStatus.WAITING_SLOT, ReceptionStatus.CLOCK_JUMPED,
        ReceptionStatus.MODEL_SWITCHING, ReceptionStatus.RECONNECTING, ReceptionStatus.CONNECTING ->
            MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.outline
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusDotColor),
                    )
                    Text(
                        stringResource(receptionState.status.label()),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!isImage && sync.aligned && sync.hasFixedPeriod) {
                        val badgeRes = when {
                            receptionState.activeIsFt8 && sync.isEvenSlot -> R.string.slot_even
                            receptionState.activeIsFt8 -> R.string.slot_odd
                            sync.isEvenSlot -> R.string.slot_even_generic
                            else -> R.string.slot_odd_generic
                        }
                        SmallPill(
                            text = stringResource(badgeRes),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
                Text(
                    stringResource(R.string.utc_clock, formatUtcTime(sync.utcMillis)),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            LinearProgressIndicator(
                progress = { progressValue.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                val timingText = when {
                    isImage -> when {
                        imageOutput == null || !imageOutput.hasImage -> stringResource(R.string.image_waiting_sync)
                        imageOutput.complete -> stringResource(R.string.image_complete)
                        else -> stringResource(
                            R.string.image_receiving_lines,
                            imageOutput.completedLines,
                            imageOutput.totalLines.coerceAtLeast(imageOutput.completedLines),
                        )
                    }
                    receptionState.isDecoding -> stringResource(R.string.decoding_slot)
                    sync.aligned && sync.hasFixedPeriod -> stringResource(
                        R.string.slot_progress_text,
                        DecodeMath.formatElapsedSeconds(sync.elapsedMillis, sync.periodMillis),
                        DecodeMath.formatPeriodSeconds(sync.periodMillis),
                    )
                    sync.hasFixedPeriod -> {
                        val remainingSec = ((sync.remainingMillis + 999L) / 1000L).coerceAtLeast(0L)
                        stringResource(R.string.slot_wait_countdown, remainingSec)
                    }
                    else -> stringResource(R.string.text_mode_listening, activeMode.name)
                }
                Text(
                    timingText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (activeMode.supportsTransmit) {
                        Text(
                            stringResource(R.string.tx_freq_hz, receptionState.txFreqHz),
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    val level = receptionState.audioLevel
                    val phonePeak = receptionState.audioPeakDbfs
                    val adcPeak = state.snapshot?.status?.meters?.rxPeakDb10
                    val levelText = when {
                        phonePeak != null -> stringResource(R.string.rx_peak, phonePeak.toDouble())
                        adcPeak != null -> stringResource(R.string.rx_peak, adcPeak / 10.0)
                        else -> stringResource(R.string.no_peak)
                    }
                    Text(
                        levelText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (level?.status == AudioLevelStatus.CLIPPING) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            if (!isImage && receptionState.noDecodesAfterCompleteSlot) {
                Text(
                    stringResource(R.string.no_decodes_mode_help, activeMode.name),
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
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                stringResource(R.string.utc_clock, interruption.formattedTimeRange),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageFilterBar(
    selected: DecodeMessageFilter,
    counts: DecodeFilterCounts,
    query: String,
    onSelectFilter: (DecodeMessageFilter) -> Unit,
    onQueryChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val options = listOf(
                Triple(DecodeMessageFilter.ALL, R.string.filter_all, counts.all),
                Triple(DecodeMessageFilter.CQ, R.string.filter_cq, counts.cq),
                Triple(DecodeMessageFilter.TO_ME, R.string.filter_to_me, counts.toMe),
            )
            options.forEach { (filter, labelRes, count) ->
                val isSelected = selected == filter
                val baseLabel = stringResource(labelRes)
                val label = if (count > 0) stringResource(R.string.filter_count, baseLabel, count) else baseLabel
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectFilter(filter) },
                    label = { Text(label) },
                    modifier = Modifier.testTag("decode_filter_${filter.name}"),
                    leadingIcon = if (isSelected) {
                        {
                            Icon(
                                painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        }
                    } else null,
                )
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text(stringResource(R.string.filter_search_hint)) },
            leadingIcon = {
                Icon(
                    painterResource(R.drawable.ic_search),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            painterResource(R.drawable.ic_cancel),
                            contentDescription = stringResource(R.string.filter_clear),
                        )
                    }
                }
            } else null,
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Search,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Ft8SlotSection(
    filteredSlot: FilteredFt8Slot,
    ownCallsign: String,
    showWeakPrefix: Boolean,
    reception: ReceptionSession?,
    onInspect: (Ft8Message, String) -> Unit,
) {
    val slot = filteredSlot.slot
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    slot.formattedSlotUtc,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    stringResource(R.string.slot_messages_count, filteredSlot.messages.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (slot.meanTimeOffsetSec.isFinite()) {
                Text(
                    stringResource(R.string.slot_mean_dt, DecodeMath.formatDt(slot.meanTimeOffsetSec)),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.large,
        ) {
            Column {
                filteredSlot.messages.forEachIndexed { idx, msg ->
                    if (idx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                    val formatted = reception?.formatMessage(msg, showWeakPrefix)
                        ?: msg.formattedText(showWeakPrefix = showWeakPrefix)
                    val kind = SpectrumMath.classifyMessage(msg, ownCallsign)
                    DecodedMessageRow(
                        text = formatted,
                        kind = kind,
                        snr = msg.snr,
                        timeSec = msg.timeSec,
                        freqHz = msg.freqHz,
                        isWeak = msg.isWeakSignal,
                        onClick = { onInspect(msg, formatted) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenericTextSlotSection(
    filteredSlot: FilteredTextSlot,
    ownCallsign: String,
    onInspect: (TextDecodeItem) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                filteredSlot.formattedSlotUtc,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                stringResource(R.string.slot_messages_count, filteredSlot.items.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.large,
        ) {
            Column {
                filteredSlot.items.forEachIndexed { idx, item ->
                    if (idx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                    val kind = DecodeMath.classifyTextItem(item, ownCallsign)
                    DecodedMessageRow(
                        text = item.text,
                        kind = kind,
                        snr = item.snr,
                        timeSec = item.timeSec,
                        freqHz = item.freqHz,
                        isWeak = false,
                        onClick = { onInspect(item) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecodedMessageRow(
    text: String,
    kind: WaterfallMessageKind,
    snr: Int,
    timeSec: Float,
    freqHz: Float,
    isWeak: Boolean,
    onClick: () -> Unit,
) {
    val rowBg = when (kind) {
        WaterfallMessageKind.TO_ME -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
        WaterfallMessageKind.CQ -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
        WaterfallMessageKind.NORMAL -> Color.Transparent
    }
    val textColor = when (kind) {
        WaterfallMessageKind.TO_ME -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val snrColor = when (DecodeMath.classifySnr(snr)) {
        SnrQuality.STRONG, SnrQuality.GOOD -> MaterialTheme.colorScheme.primary
        SnrQuality.MODERATE -> MaterialTheme.colorScheme.onSurfaceVariant
        SnrQuality.WEAK -> MaterialTheme.colorScheme.tertiary
        SnrQuality.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val driftWarn = DecodeMath.isClockDriftWarning(timeSec)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                fontWeight = if (kind != WaterfallMessageKind.NORMAL) FontWeight.SemiBold else FontWeight.Medium,
                color = textColor,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (kind == WaterfallMessageKind.TO_ME) {
                    SmallPill(
                        text = stringResource(R.string.badge_to_me),
                        containerColor = MaterialTheme.colorScheme.tertiary,
                        contentColor = MaterialTheme.colorScheme.onTertiary,
                    )
                } else if (kind == WaterfallMessageKind.CQ) {
                    SmallPill(
                        text = stringResource(R.string.badge_cq),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                if (isWeak) {
                    SmallPill(
                        text = stringResource(R.string.badge_weak),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                DecodeMath.formatSnr(snr),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                fontWeight = FontWeight.Medium,
                color = snrColor,
            )
            if (timeSec.isFinite()) {
                Text(
                    DecodeMath.formatDt(timeSec),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (driftWarn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (freqHz.isFinite() && freqHz > 0f) {
                Text(
                    DecodeMath.formatFreqHz(freqHz),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (driftWarn) {
                Text(
                    stringResource(R.string.badge_dt_warn),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun SmallPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImageModeResultCard(imageOutput: ModeOutput.ImageOutput) {
    val renderedBitmap = remember(imageOutput.revision, imageOutput.width, imageOutput.height, imageOutput.pixelsArgb) {
        val pixels = imageOutput.pixelsArgb
        if (pixels != null && imageOutput.width > 0 && imageOutput.height > 0 &&
            pixels.size >= imageOutput.width * imageOutput.height
        ) {
            createBitmap(imageOutput.width, imageOutput.height, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, imageOutput.width, 0, 0, imageOutput.width, imageOutput.height)
            }.asImageBitmap()
        } else {
            null
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (imageOutput.complete) {
                        stringResource(R.string.image_complete)
                    } else {
                        stringResource(
                            R.string.image_receiving_lines,
                            imageOutput.completedLines,
                            imageOutput.totalLines.coerceAtLeast(imageOutput.completedLines),
                        )
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    stringResource(R.string.image_dimensions, imageOutput.width, imageOutput.height),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val aspect = if (imageOutput.width > 0 && imageOutput.height > 0) {
                (imageOutput.width.toFloat() / imageOutput.height.toFloat()).coerceIn(0.5f, 2.5f)
            } else {
                4f / 3f
            }

            if (renderedBitmap != null) {
                Image(
                    bitmap = renderedBitmap,
                    contentDescription = stringResource(
                        R.string.image_dimensions,
                        imageOutput.width,
                        imageOutput.height,
                    ),
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .clip(MaterialTheme.shapes.medium)
                        .background(Color.Black),
                )
            } else {
                val activeColor = MaterialTheme.colorScheme.primaryContainer
                val pendingColor = MaterialTheme.colorScheme.surfaceContainerHighest
                val scanlineColor = MaterialTheme.colorScheme.primary
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .clip(MaterialTheme.shapes.medium),
                ) {
                    drawRect(color = pendingColor)
                    val filledHeight = size.height * imageOutput.progress.coerceIn(0f, 1f)
                    if (filledHeight > 0f) {
                        drawRect(
                            color = activeColor,
                            topLeft = Offset.Zero,
                            size = Size(size.width, filledHeight),
                        )
                        if (!imageOutput.complete && filledHeight < size.height) {
                            drawLine(
                                color = scanlineColor,
                                start = Offset(0f, filledHeight),
                                end = Offset(size.width, filledHeight),
                                strokeWidth = 3f,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilteredEmptyPanel(
    filter: DecodeMessageFilter,
    ownCallsignBlank: Boolean,
    onShowAll: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(R.drawable.ic_search),
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.filter_empty_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(
                if (filter == DecodeMessageFilter.TO_ME && ownCallsignBlank) {
                    R.string.filter_empty_callsign_detail
                } else {
                    R.string.filter_empty_detail
                },
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        FilledTonalButton(onClick = onShowAll) {
            Text(stringResource(R.string.show_all_messages))
        }
    }
}

@Composable
private fun ReceptionEmptyPanel(
    state: SessionState,
    receptionState: ReceptionState,
    activeMode: ReceptionModeDescriptor,
    openDevice: () -> Unit,
) {
    val online = state.connection == Connection.CONNECTED
    val headline = when {
        !receptionState.active -> if (online) state.audioLabel() else state.connection.label()
        else -> receptionState.status.label()
    }
    val detailText = when {
        !online -> when {
            state.occupied -> stringResource(R.string.port_busy)
            state.connection == Connection.RETRYING -> stringResource(R.string.reception_reconnecting_help)
            else -> stringResource(R.string.reception_connect)
        }
        receptionState.status == ReceptionStatus.MUTED || state.reception == Reception.MUTED ->
            stringResource(R.string.muted_help)
        receptionState.status == ReceptionStatus.SILENT || state.reception == Reception.SILENT ->
            stringResource(R.string.signal_steps)
        receptionState.status == ReceptionStatus.CLOCK_JUMPED ->
            stringResource(R.string.clock_jumped_help)
        receptionState.status == ReceptionStatus.MODEL_SWITCHING ->
            stringResource(R.string.model_applying)
        receptionState.status == ReceptionStatus.WAITING_SLOT ->
            stringResource(R.string.waiting_slot_help)
        receptionState.status == ReceptionStatus.RECONNECTING ->
            stringResource(R.string.reception_reconnecting_help)
        receptionState.status == ReceptionStatus.DSP_UNAVAILABLE ->
            stringResource(R.string.dsp_unavailable_help)
        activeMode.resultKind == ModeResultKind.IMAGE ->
            stringResource(R.string.image_status_help)
        receptionState.activeIsFt8 ->
            stringResource(R.string.decode_status)
        else ->
            stringResource(R.string.text_mode_listening, activeMode.name)
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(R.drawable.ic_decode),
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(headline),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(
            detailText,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (!online) {
            Button(onClick = openDevice) {
                Text(stringResource(R.string.go_device))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageDetailSheetContent(
    detail: InspectedMessage,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var copied by remember(detail) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.message_detail),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                detail.text,
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                fontWeight = FontWeight.SemiBold,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DetailFieldRow(R.string.field_utc, detail.slotUtc)
            if (detail.from.isNotEmpty()) DetailFieldRow(R.string.field_from, detail.from)
            if (detail.to.isNotEmpty()) DetailFieldRow(R.string.field_to, detail.to)
            if (detail.grid.isNotEmpty()) DetailFieldRow(R.string.field_grid, detail.grid)
            DetailFieldRow(R.string.field_snr, detail.snr)
            if (detail.dt != "--") DetailFieldRow(R.string.field_dt, detail.dt)
            if (detail.freq != "--") DetailFieldRow(R.string.field_freq, detail.freq)
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("decoded_message", detail.text))
                    copied = true
                },
            ) {
                Text(stringResource(if (copied) R.string.message_copied else R.string.copy_message))
            }
            OutlinedButton(onClick = onClose) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailFieldRow(label: Int, value: String) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            fontWeight = FontWeight.Medium,
        )
    }
}
