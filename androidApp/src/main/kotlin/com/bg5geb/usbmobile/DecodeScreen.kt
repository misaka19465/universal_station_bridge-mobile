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

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.AudioInputLevel
import com.bg5geb.usbmobile.shared.reception.AudioLevelStatus
import com.bg5geb.usbmobile.shared.reception.DecodeFilterCounts
import com.bg5geb.usbmobile.shared.reception.DecodeHighlight
import com.bg5geb.usbmobile.shared.reception.DecodeHighlighter
import com.bg5geb.usbmobile.shared.reception.DecodeMath
import com.bg5geb.usbmobile.shared.reception.DecodeMessageFilter
import com.bg5geb.usbmobile.shared.reception.ModeOutput
import com.bg5geb.usbmobile.shared.reception.ModeResultKind
import com.bg5geb.usbmobile.shared.reception.ReceptionModeDescriptor
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus
import com.bg5geb.usbmobile.shared.reception.SnrQuality
import com.bg5geb.usbmobile.shared.reception.SpectrumMath
import com.bg5geb.usbmobile.shared.reception.TextDecodeItem
import com.bg5geb.usbmobile.shared.reception.formatUtcTime
import kotlin.math.roundToInt

private data class InspectedMessage(
    val text: String,
    val utc: String,
    val from: String,
    val to: String,
    val dxcc: String,
    val grid: String,
    val snr: String,
    val dt: String,
    val freq: String,
)

private sealed interface DecodeListItem {
    val key: String

    data class TimeDivider(
        override val key: String,
        val utc: String,
        val count: Int,
    ) : DecodeListItem

    data class Ft8Row(
        override val key: String,
        val slotUtcMillis: Long,
        val message: Ft8Message,
        val formatted: String,
    ) : DecodeListItem

    data class TextRow(
        override val key: String,
        val formattedUtc: String,
        val item: TextDecodeItem,
    ) : DecodeListItem
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DecodeScreen(
    state: SessionState,
    receptionState: ReceptionState,
    preferences: AppPreferences,
    reception: ReceptionSession?,
    openDevice: () -> Unit,
    rig: RigFrequencyState,
    onSelectFrequency: (Long) -> Unit,
    workedIndex: QsoWorkedIndex?,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val activeMode = receptionState.activeMode
    val selectMode: (ReceptionModeDescriptor) -> Unit = { mode ->
        if (mode.id != activeMode.id) reception?.selectMode(mode.id)
    }
    if (activeMode.resultKind == ModeResultKind.NONE) {
        Box(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
            DecodeModeSelector(
                receptionState,
                selectMode,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp),
            )
            Column(
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_info),
                    contentDescription = null,
                    modifier = Modifier.size(40.dp).testTag("decode_mode_info"),
                    tint = MaterialTheme.colorScheme.outline,
                )
                Text(
                    text = stringResource(R.string.select_mode_first),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    var inspected by remember { mutableStateOf<InspectedMessage?>(null) }

    val isTextMode = activeMode.resultKind == ModeResultKind.TEXT_MESSAGES
    val isFt8 = receptionState.activeIsFt8
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val ownCallsign = preferences.callsign
    val showDxcc = preferences.showDxcc
    val showWeakPrefix = preferences.showWeakPrefix
    val sortOrder = preferences.decodeSortOrder
    val activeFilter = preferences.decodeFilter
    val palette = preferences.decodeColors
    val dark = isDarkPalette()
    val highlighter = remember(palette, dark, ownCallsign, workedIndex, rig.effectiveBandName, rig.history, activeMode.id) {
        DecodeHighlighter(palette, dark, ownCallsign, workedIndex, rig, activeMode.id.id)
    }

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
        showDxcc,
        reception,
        configuration,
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
            resolveDxccLabel = if (showDxcc) { entity -> entity.localizedName(context) } else null,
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

    val flatItems = remember(filteredFt8Slots, filteredTextSlots, isFt8, isTextMode, showWeakPrefix, reception) {
        buildList {
            if (isFt8) {
                for (group in filteredFt8Slots) {
                    add(
                        DecodeListItem.TimeDivider(
                            key = "div_ft8_${group.sequenceId}",
                            utc = group.formattedSlotUtc,
                            count = group.messages.size,
                        )
                    )
                    group.messages.forEachIndexed { idx, msg ->
                        val formatted = reception?.formatMessage(msg, showWeakPrefix)
                            ?: msg.formattedText(showWeakPrefix = showWeakPrefix)
                        add(
                            DecodeListItem.Ft8Row(
                                key = "ft8_${group.sequenceId}_$idx",
                                slotUtcMillis = group.slotUtcMillis,
                                message = msg,
                                formatted = formatted,
                            )
                        )
                    }
                }
            } else if (isTextMode) {
                for (group in filteredTextSlots) {
                    add(
                        DecodeListItem.TimeDivider(
                            key = "div_txt_${group.slotUtcMillis}",
                            utc = group.formattedSlotUtc,
                            count = group.items.size,
                        )
                    )
                    group.items.forEachIndexed { idx, item ->
                        add(
                            DecodeListItem.TextRow(
                                key = "txt_${group.slotUtcMillis}_$idx",
                                formattedUtc = group.formattedSlotUtc,
                                item = item,
                            )
                        )
                    }
                }
            }
        }
    }

    val hasAnyResults = receptionState.activeModeHasResults
    val hasFilteredResults = when {
        !isTextMode -> receptionState.activeImageOutput?.hasImage == true
        else -> flatItems.isNotEmpty()
    }
    val showSearchAction = isTextMode && (hasAnyResults || searchQuery.isNotEmpty())

    Column(
        modifier = Modifier
            .widthIn(max = 680.dp)
            .fillMaxSize(),
    ) {
        DecodeTopBar(
            state = state,
            receptionState = receptionState,
            rig = rig,
            onSelectFrequency = onSelectFrequency,
            searchOpen = searchOpen || searchQuery.isNotEmpty(),
            showSearchAction = showSearchAction,
            canClear = hasAnyResults && reception != null,
            onSelectMode = selectMode,
            onToggleSearch = {
                if (searchOpen && searchQuery.isNotEmpty()) {
                    searchQuery = ""
                    searchOpen = false
                } else {
                    searchOpen = !searchOpen
                }
            },
            onClear = { reception?.clearHistory() },
        )

        if (receptionState.active && state.connection == Connection.CONNECTED) {
            CycleTelemetryBar(
                state = state,
                receptionState = receptionState,
                activeMode = activeMode,
            )
        }

        if (isTextMode && (hasAnyResults || activeFilter != DecodeMessageFilter.ALL || searchQuery.isNotEmpty())) {
            DecodeFilterBar(
                selected = activeFilter,
                counts = filterCounts,
                query = searchQuery,
                searchVisible = searchOpen || searchQuery.isNotEmpty(),
                onSelectFilter = { preferences.decodeFilter = it },
                onQueryChange = { searchQuery = it },
            )
        }

        if (isFt8 && state.connection == Connection.CONNECTED) {
            FrequencyNotice(receptionState.dialNotice(rig))
        }

        when {
            !isTextMode -> {
                val imageOutput = receptionState.activeImageOutput
                if (imageOutput != null && imageOutput.hasImage) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "image_result") {
                            ImageModeResultCard(imageOutput)
                        }
                        if (state.connection != Connection.CONNECTED) {
                            item(key = "offline_cta") {
                                Button(onClick = openDevice, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.go_device))
                                }
                            }
                        }
                    }
                } else {
                    ReceptionEmptyState(
                        state = state,
                        receptionState = receptionState,
                        activeMode = activeMode,
                        openDevice = openDevice,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }

            flatItems.isNotEmpty() -> {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                ) {
                    items(
                        items = flatItems,
                        key = { it.key },
                    ) { entry ->
                        when (entry) {
                            is DecodeListItem.TimeDivider -> {
                                TimeGroupDivider(
                                    utc = entry.utc,
                                    count = entry.count,
                                )
                            }
                            is DecodeListItem.Ft8Row -> {
                                val highlight = remember(highlighter, entry, reception) {
                                    highlighter.ft8(entry.message, entry.slotUtcMillis, reception)
                                }
                                val dxccDisplay = if (showDxcc) {
                                    highlight.entity?.let { entity ->
                                        entity.labelRes()?.let { stringResource(it) } ?: entity.primaryPrefix
                                    }
                                } else {
                                    null
                                }
                                DecodeMessageRow(
                                    text = entry.formatted,
                                    highlight = highlight,
                                    snr = entry.message.snr,
                                    timeSec = entry.message.timeSec,
                                    freqHz = entry.message.freqHz,
                                    dxcc = dxccDisplay,
                                    onClick = {
                                        val msg = entry.message
                                        inspected = InspectedMessage(
                                            text = entry.formatted,
                                            utc = formatUtcTime(entry.slotUtcMillis),
                                            from = reception?.resolveSenderCallsign(msg) ?: msg.plainCallsignFrom,
                                            to = if (msg.isCq) {
                                                msg.callsignTo
                                            } else {
                                                listOf(msg.plainCallsignTo, msg.plainDxCallTo2)
                                                    .filter { it.isNotEmpty() }
                                                    .joinToString(" / ")
                                            },
                                            dxcc = highlight.entity?.detailLabel(context).orEmpty(),
                                            grid = msg.maidenGrid,
                                            snr = DecodeMath.formatSnr(msg.snr),
                                            dt = DecodeMath.formatDt(msg.timeSec),
                                            freq = DecodeMath.formatFreqHz(msg.freqHz),
                                        )
                                    },
                                )
                            }
                            is DecodeListItem.TextRow -> {
                                DecodeMessageRow(
                                    text = entry.item.text,
                                    highlight = remember(highlighter, entry) { highlighter.text(entry.item) },
                                    snr = entry.item.snr,
                                    timeSec = entry.item.timeSec,
                                    freqHz = entry.item.freqHz,
                                    onClick = {
                                        val item = entry.item
                                        inspected = InspectedMessage(
                                            text = item.text,
                                            utc = entry.formattedUtc,
                                            from = item.callsignFrom,
                                            to = item.callsignTo,
                                            dxcc = "",
                                            grid = "",
                                            snr = DecodeMath.formatSnr(item.snr),
                                            dt = DecodeMath.formatDt(item.timeSec),
                                            freq = DecodeMath.formatFreqHz(item.freqHz),
                                        )
                                    },
                                )
                            }
                        }
                    }

                    if (state.connection != Connection.CONNECTED) {
                        item(key = "offline_cta") {
                            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Button(onClick = openDevice, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.go_device))
                                }
                            }
                        }
                    }
                }
            }

            hasAnyResults && !hasFilteredResults -> {
                FilteredEmptyState(
                    filter = activeFilter,
                    ownCallsignBlank = ownCallsign.isBlank(),
                    onShowAll = {
                        preferences.decodeFilter = DecodeMessageFilter.ALL
                        searchQuery = ""
                        searchOpen = false
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }

            else -> {
                ReceptionEmptyState(
                    state = state,
                    receptionState = receptionState,
                    activeMode = activeMode,
                    openDevice = openDevice,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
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

@Composable
private fun DecodeModeSelector(
    receptionState: ReceptionState,
    onSelectMode: (ReceptionModeDescriptor) -> Unit,
    modifier: Modifier = Modifier,
    withClock: Boolean = false,
) {
    val activeMode = receptionState.activeMode
    var modeMenuExpanded by rememberSaveable { mutableStateOf(false) }
    val noneLabel = stringResource(R.string.mode_none)
    fun label(mode: ReceptionModeDescriptor) = if (mode.resultKind == ModeResultKind.NONE) noneLabel else mode.name
    val activeLabel = label(activeMode)
    val modeContentDesc = stringResource(R.string.mode)
    Box(modifier) {
        Column(
            modifier = Modifier
                .testTag("decode_mode_selector")
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button) { modeMenuExpanded = true }
                .minimumInteractiveComponentSize()
                .padding(end = 4.dp)
                .semantics {
                    heading()
                    contentDescription = "$modeContentDesc $activeLabel"
                },
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = activeLabel,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Icon(
                    painter = painterResource(R.drawable.ic_chevron),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp).rotate(if (modeMenuExpanded) 270f else 90f),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (withClock) DecodeClock(receptionState)
        }

        DropdownMenu(
            expanded = modeMenuExpanded,
            onDismissRequest = { modeMenuExpanded = false },
        ) {
            receptionState.availableModes.forEach { option ->
                val isCurrent = option.id == activeMode.id
                DropdownMenuItem(
                    text = {
                        Text(
                            text = label(option),
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                    trailingIcon = if (isCurrent) {
                        {
                            Icon(
                                painter = painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else null,
                    modifier = Modifier.semantics { selected = isCurrent },
                    onClick = {
                        modeMenuExpanded = false
                        onSelectMode(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun DecodeClock(receptionState: ReceptionState) {
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    Text(
        text = stringResource(R.string.utc_clock, receptionState.sync.formattedUtc),
        style = if (receptionState.activeIsFt8 && width < 358.dp) MaterialTheme.typography.labelSmall
            else MaterialTheme.typography.labelMedium,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecodeTopBar(
    state: SessionState,
    receptionState: ReceptionState,
    rig: RigFrequencyState,
    onSelectFrequency: (Long) -> Unit,
    searchOpen: Boolean,
    showSearchAction: Boolean,
    canClear: Boolean,
    onSelectMode: (ReceptionModeDescriptor) -> Unit,
    onToggleSearch: () -> Unit,
    onClear: () -> Unit,
) {
    val abnormalStatusLabel: Int? = when {
        state.connection != Connection.CONNECTED -> null
        receptionState.status == ReceptionStatus.TRANSMITTING -> R.string.tx
        receptionState.status == ReceptionStatus.MUTED || state.reception == Reception.MUTED -> R.string.muted
        receptionState.status == ReceptionStatus.SILENT || state.reception == Reception.SILENT -> R.string.rx_silent
        receptionState.status == ReceptionStatus.RECONNECTING -> R.string.retrying
        receptionState.status == ReceptionStatus.MODEL_SWITCHING -> R.string.model_applying
        receptionState.status == ReceptionStatus.DSP_UNAVAILABLE -> R.string.status_dsp_unavailable
        else -> null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (receptionState.activeIsFt8) {
                FrequencyHeader(
                    rig = rig,
                    enabled = state.connection == Connection.CONNECTED && !state.transmitting && rig.canSelectFrequency,
                    onSelect = onSelectFrequency,
                ) {
                    DecodeModeSelector(receptionState, onSelectMode, withClock = true)
                }
            } else {
                DecodeModeSelector(receptionState, onSelectMode)
                DecodeClock(receptionState)
            }
            if (abnormalStatusLabel != null) {
                val dotColor = if (receptionState.status == ReceptionStatus.TRANSMITTING) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.tertiary
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = stringResource(abnormalStatusLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = dotColor,
                        maxLines = 1,
                    )
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (showSearchAction) {
                IconButton(onClick = onToggleSearch) {
                    Icon(
                        painter = painterResource(R.drawable.ic_search),
                        contentDescription = stringResource(R.string.search_decodes),
                        tint = if (searchOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (canClear) {
                IconButton(onClick = onClear) {
                    Icon(
                        painter = painterResource(R.drawable.ic_discard),
                        contentDescription = stringResource(R.string.clear_decodes),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CycleTelemetryBar(
    state: SessionState,
    receptionState: ReceptionState,
    activeMode: ReceptionModeDescriptor,
) {
    val sync = receptionState.sync
    val isImage = activeMode.resultKind == ModeResultKind.IMAGE
    val imageOutput = receptionState.activeImageOutput
    val progress = (if (isImage) imageOutput?.progress ?: 0f else sync.progress).coerceIn(0f, 1f)
    val colors = MaterialTheme.colorScheme
    val showCycle = !isImage && sync.hasFixedPeriod
    val oddCycle = showCycle && !sync.isEvenSlot

    val effectiveLevel = receptionState.audioLevel
        ?: state.snapshot?.status?.meters?.rxPeakDb10?.let { SpectrumMath.levelFromPeakDbfs(it / 10f) }

    Column(Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (showCycle) {
                val parityLabel = when {
                    receptionState.activeIsFt8 && sync.isEvenSlot -> R.string.cycle_even
                    receptionState.activeIsFt8 -> R.string.cycle_odd
                    sync.isEvenSlot -> R.string.cycle_even_generic
                    else -> R.string.cycle_odd_generic
                }
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = if (oddCycle) colors.tertiaryContainer else colors.primaryContainer,
                    contentColor = if (oddCycle) colors.onTertiaryContainer else colors.onPrimaryContainer,
                ) {
                    Text(
                        text = stringResource(parityLabel),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (showCycle || isImage) {
                LinearProgressIndicator(
                    progress = { progress },
                    color = if (oddCycle) colors.tertiary else colors.primary,
                    modifier = Modifier.weight(1f).width(40.dp),
                )
                val progressLabel = when {
                    showCycle -> stringResource(R.string.cycle_remaining, DecodeMath.remainingSeconds(sync.remainingMillis))
                    imageOutput?.hasImage == true -> stringResource(
                        R.string.image_line_progress,
                        imageOutput.completedLines,
                        imageOutput.totalLines.coerceAtLeast(imageOutput.completedLines),
                    )
                    else -> null
                }
                if (progressLabel != null) {
                    Text(
                        text = progressLabel,
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                    )
                }
            }
            RxLevelMeter(effectiveLevel)
        }

        HorizontalDivider()
    }
}

@Composable
private fun RxLevelMeter(level: AudioInputLevel?) {
    val effective = level ?: AudioInputLevel.SILENCE
    val colors = MaterialTheme.colorScheme
    val barColor = when (effective.status) {
        AudioLevelStatus.SILENT -> colors.outline
        AudioLevelStatus.LOW -> colors.secondary
        AudioLevelStatus.GOOD -> colors.primary
        AudioLevelStatus.HIGH -> colors.tertiary
        AudioLevelStatus.CLIPPING -> colors.error
    }
    val dbfsText = if (level == null || effective.peakDbfs <= AudioInputLevel.MIN_DBFS + 1f) {
        "--"
    } else {
        stringResource(R.string.rx_peak_db, effective.peakDbfs.roundToInt())
    }
    val barWidth = 48.dp

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Text(
            text = stringResource(R.string.rx_meter),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
        )
        Box(
            modifier = Modifier
                .width(barWidth)
                .height(8.dp)
                .clip(CircleShape)
                .background(colors.surfaceContainerHighest),
        ) {
            if (effective.rmsFraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(effective.rmsFraction)
                        .fillMaxHeight()
                        .background(barColor),
                )
            }
            if (effective.peakFraction > 0f) {
                Box(
                    modifier = Modifier
                        .offset(x = (barWidth * effective.peakFraction - 2.dp).coerceAtLeast(0.dp))
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(barColor),
                )
            }
        }
        Text(
            text = dbfsText,
            color = if (effective.status == AudioLevelStatus.CLIPPING) colors.error else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 44.dp * LocalDensity.current.fontScale),
        )
    }
}

@Composable
private fun DecodeFilterBar(
    selected: DecodeMessageFilter,
    counts: DecodeFilterCounts,
    query: String,
    searchVisible: Boolean,
    onSelectFilter: (DecodeMessageFilter) -> Unit,
    onQueryChange: (String) -> Unit,
) {
    val options = listOf(
        Triple(DecodeMessageFilter.ALL, R.string.filter_all, counts.all),
        Triple(DecodeMessageFilter.CQ, R.string.filter_cq, counts.cq),
        Triple(DecodeMessageFilter.TO_ME, R.string.filter_to_me, counts.toMe),
    )

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (filter, labelRes, count) ->
                val isSelected = selected == filter
                val base = stringResource(labelRes)
                val label = if (count > 0) stringResource(R.string.filter_count, base, count) else base
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectFilter(filter) },
                    label = { Text(label, maxLines = 1) },
                    leadingIcon = if (isSelected) {
                        {
                            Icon(
                                painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        }
                    } else null,
                    modifier = Modifier.testTag("decode_filter_${filter.name}"),
                )
            }
        }

        if (searchVisible) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.filter_search_hint)) },
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_search),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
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
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )
        }
    }
}

@Composable
private fun TimeGroupDivider(utc: String, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f))
        Text(
            text = stringResource(R.string.decode_time_group, utc, count),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.semantics { heading() },
        )
        HorizontalDivider(Modifier.weight(1f))
    }
}

@Composable
private fun DecodeMessageRow(
    text: String,
    highlight: DecodeHighlight,
    snr: Int,
    timeSec: Float,
    freqHz: Float,
    dxcc: String? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ink = highlight.textRgb?.decodeColor()
    val contentColor = ink ?: colors.onSurface
    val metricColor = ink ?: colors.onSurfaceVariant
    val metricStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
    val fontScale = LocalDensity.current.fontScale
    val metricWidth = 32.dp * fontScale
    val quality = DecodeMath.classifySnr(snr)
    val drift = DecodeMath.isClockDriftWarning(timeSec)
    val description = if (!dxcc.isNullOrEmpty()) {
        stringResource(
            R.string.decode_message_description_with_dxcc,
            text,
            dxcc,
            DecodeMath.formatSnr(snr),
            DecodeMath.formatFreqHz(freqHz),
            DecodeMath.formatDt(timeSec),
        )
    } else {
        stringResource(
            R.string.decode_message_description,
            text,
            DecodeMath.formatSnr(snr),
            DecodeMath.formatFreqHz(freqHz),
            DecodeMath.formatDt(timeSec),
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(highlight.backgroundRgb?.decodeColor() ?: Color.Transparent)
            .semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick)
            .minimumInteractiveComponentSize()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MessageWithTrailingLabel(
            modifier = Modifier.weight(1f),
            spacing = 8.dp,
            primary = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = text,
                        modifier = Modifier.weight(1f, fill = false),
                        color = contentColor,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (highlight.bold) FontWeight.Bold else FontWeight.Normal,
                        textDecoration = if (highlight.strike) TextDecoration.LineThrough else TextDecoration.None,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    highlight.markerRgb?.let {
                        Spacer(Modifier.size(8.dp).background(it.decodeColor(), CircleShape))
                    }
                }
            },
            trailing = if (!dxcc.isNullOrEmpty()) {
                {
                    Text(
                        text = dxcc,
                        color = metricColor,
                        style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                null
            },
        )
        Text(
            text = DecodeMath.formatCompactSnr(snr),
            color = if (quality == SnrQuality.STRONG || quality == SnrQuality.GOOD) contentColor else metricColor,
            style = metricStyle,
            fontWeight = if (quality == SnrQuality.STRONG) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
        Text(
            text = DecodeMath.formatCompactFreq(freqHz),
            color = metricColor,
            style = metricStyle,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = metricWidth),
        )
        Text(
            text = DecodeMath.formatCompactDt(timeSec),
            color = if (drift && highlight.backgroundRgb == null) colors.error else metricColor,
            style = metricStyle,
            fontWeight = if (drift) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = metricWidth),
        )
    }
}

@Composable
private fun MessageWithTrailingLabel(
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    minTrailingWidth: Dp = 24.dp,
    primary: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)?,
) {
    Layout(
        content = {
            primary()
            trailing?.invoke()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val spacingPx = spacing.roundToPx()
        val minTrailingPx = minTrailingWidth.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        // NOTE: 优先保证主 FT8 报文完整显示，剩余空间足够时再右对齐展示 DXCC 实体名，避免窄屏或大字号下截断呼号与信号报告。
        val primaryPlaceable = measurables[0].measure(loose.copy(maxWidth = constraints.maxWidth))
        val trailingMeasurable = measurables.getOrNull(1)
        val trailingPlaceable = if (trailingMeasurable != null) {
            if (!constraints.hasBoundedWidth) {
                trailingMeasurable.measure(loose)
            } else {
                val remaining = constraints.maxWidth - primaryPlaceable.width - spacingPx
                if (remaining >= minTrailingPx) {
                    trailingMeasurable.measure(loose.copy(maxWidth = remaining))
                } else {
                    null
                }
            }
        } else {
            null
        }
        val height = maxOf(primaryPlaceable.height, trailingPlaceable?.height ?: 0)
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        val contentWidth = primaryPlaceable.width + (trailingPlaceable?.let { spacingPx + it.width } ?: 0)
        val width = if (constraints.hasFixedWidth) {
            constraints.maxWidth
        } else {
            contentWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        }
        layout(width, height) {
            primaryPlaceable.placeRelative(0, Alignment.CenterVertically.align(primaryPlaceable.height, height))
            if (trailingPlaceable != null) {
                trailingPlaceable.placeRelative(
                    x = width - trailingPlaceable.width,
                    y = Alignment.CenterVertically.align(trailingPlaceable.height, height),
                )
            }
        }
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
private fun FilteredEmptyState(
    filter: DecodeMessageFilter,
    ownCallsignBlank: Boolean,
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.filter_empty_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(
                if (filter == DecodeMessageFilter.TO_ME && ownCallsignBlank) {
                    R.string.filter_empty_callsign_detail
                } else {
                    R.string.filter_empty_detail
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        FilledTonalButton(onClick = onShowAll) {
            Text(stringResource(R.string.show_all_messages))
        }
    }
}

@Composable
private fun ReceptionEmptyState(
    state: SessionState,
    receptionState: ReceptionState,
    activeMode: ReceptionModeDescriptor,
    openDevice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val online = state.connection == Connection.CONNECTED
    val title: String
    val subtitle: String?
    when {
        !online -> {
            title = stringResource(state.connection.label())
            subtitle = when {
                state.occupied -> stringResource(R.string.port_busy)
                else -> stringResource(state.identityHelp() ?: R.string.reception_connect)
            }
        }
        receptionState.status == ReceptionStatus.MUTED || state.reception == Reception.MUTED -> {
            title = stringResource(R.string.muted)
            subtitle = stringResource(R.string.muted_help)
        }
        receptionState.status == ReceptionStatus.SILENT || state.reception == Reception.SILENT -> {
            title = stringResource(R.string.rx_silent)
            subtitle = stringResource(R.string.signal_steps)
        }
        receptionState.status == ReceptionStatus.DSP_UNAVAILABLE -> {
            title = stringResource(R.string.status_dsp_unavailable)
            subtitle = stringResource(R.string.dsp_unavailable_help)
        }
        receptionState.status == ReceptionStatus.MODEL_SWITCHING -> {
            title = stringResource(R.string.model_applying)
            subtitle = null
        }
        receptionState.status == ReceptionStatus.TRANSMITTING -> {
            title = stringResource(R.string.tx)
            subtitle = null
        }
        activeMode.resultKind == ModeResultKind.IMAGE -> {
            title = stringResource(R.string.image_waiting_sync)
            subtitle = stringResource(R.string.image_status_help)
        }
        receptionState.activeIsFt8 -> {
            title = stringResource(R.string.decode_status)
            subtitle = null
        }
        else -> {
            title = stringResource(R.string.text_mode_listening, activeMode.name)
            subtitle = null
        }
    }

    Column(
        modifier = modifier.padding(horizontal = 32.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(R.drawable.ic_decode),
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.outline,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (!online) {
            Spacer(Modifier.height(16.dp))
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
            .verticalScroll(rememberScrollState())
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
            DetailFieldRow(R.string.field_utc, detail.utc)
            if (detail.from.isNotEmpty()) DetailFieldRow(R.string.field_from, detail.from)
            if (detail.to.isNotEmpty()) DetailFieldRow(R.string.field_to, detail.to)
            if (detail.dxcc.isNotEmpty()) DetailFieldRow(R.string.field_dxcc, detail.dxcc)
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
