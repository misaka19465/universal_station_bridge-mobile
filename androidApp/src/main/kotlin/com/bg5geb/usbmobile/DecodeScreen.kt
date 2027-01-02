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

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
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
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.DecodeFilterCounts
import com.bg5geb.usbmobile.shared.reception.DecodeMath
import com.bg5geb.usbmobile.shared.reception.DecodeMessageFilter
import com.bg5geb.usbmobile.shared.reception.ModeOutput
import com.bg5geb.usbmobile.shared.reception.ModeResultKind
import com.bg5geb.usbmobile.shared.reception.ReceptionModeDescriptor
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus
import com.bg5geb.usbmobile.shared.reception.MessageFeed
import com.bg5geb.usbmobile.shared.qso.Ft8QsoSession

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
    qso: Ft8QsoSession? = null,
    openQso: () -> Unit = {},
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val activeMode = receptionState.activeMode

    val isTextMode = activeMode.resultKind == ModeResultKind.TEXT_MESSAGES
    val isFt8 = receptionState.activeIsFt8
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val ownCallsign = preferences.callsign
    val showDxcc = preferences.showDxcc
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

    val flatItems = remember(
        receptionState.activeFt8Slots, receptionState.activeTextItems, activeMode.id,
        activeFilter, searchQuery, ownCallsign, sortOrder, showWeakPrefix, showDxcc, rig, reception, configuration,
    ) {
        if (!isTextMode) emptyList() else MessageFeed.decoded(
            state = receptionState,
            filter = activeFilter,
            query = searchQuery,
            ownCallsign = ownCallsign,
            sortOrder = sortOrder,
            showWeakPrefix = showWeakPrefix,
            rig = rig,
            reception = reception,
            resolveDxccLabel = if (showDxcc) { entity -> entity.localizedName(context) } else null,
        )
    }

    val hasAnyResults = receptionState.activeModeHasResults
    val hasFilteredResults = when {
        !isTextMode -> receptionState.activeImageOutput?.hasImage == true
        else -> flatItems.isNotEmpty()
    }
    val showSearchAction = isTextMode && (hasAnyResults || searchQuery.isNotEmpty())

    Column(
        modifier = Modifier
            .widthIn(max = ReceptionContentMaxWidth)
            .fillMaxSize(),
    ) {
        ReceptionHeader(state, receptionState, reception, rig, onSelectFrequency) {
            if (showSearchAction) {
                IconButton(onClick = {
                    if (searchOpen) searchQuery = ""
                    searchOpen = !searchOpen
                }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_search),
                        contentDescription = stringResource(R.string.search_decodes),
                        tint = if (searchOpen || searchQuery.isNotEmpty()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (hasAnyResults && reception != null) {
                IconButton(onClick = { reception.clearHistory() }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_discard),
                        contentDescription = stringResource(R.string.clear_decodes),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (activeMode.resultKind == ModeResultKind.NONE) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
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
            return@Column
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

            flatItems.isNotEmpty() -> DecodedMessageList(
                entries = flatItems, preferences = preferences, reception = reception,
                rig = rig, mode = activeMode.id.id, workedIndex = workedIndex,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                openDevice = openDevice.takeIf { state.connection != Connection.CONNECTED },
                qso = qso.takeIf { isFt8 },
                openQso = openQso,
            )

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
