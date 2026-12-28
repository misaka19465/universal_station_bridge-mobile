package com.bg5geb.usbmobile

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.reception.AudioInputLevel
import com.bg5geb.usbmobile.shared.reception.AudioLevelStatus
import com.bg5geb.usbmobile.shared.reception.DecodeFilterCounts
import com.bg5geb.usbmobile.shared.reception.DecodeMath
import com.bg5geb.usbmobile.shared.reception.DecodeMessageFilter
import com.bg5geb.usbmobile.shared.reception.FilteredFt8Slot
import com.bg5geb.usbmobile.shared.reception.FilteredTextSlot
import com.bg5geb.usbmobile.shared.reception.ModeOutput
import com.bg5geb.usbmobile.shared.reception.ModeResultKind
import com.bg5geb.usbmobile.shared.reception.ReceptionModeDescriptor
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus
import com.bg5geb.usbmobile.shared.reception.SpectrumMath
import com.bg5geb.usbmobile.shared.reception.TextDecodeItem
import com.bg5geb.usbmobile.shared.reception.WaterfallMessageKind
import com.bg5geb.usbmobile.shared.reception.formatUtcTime
import kotlin.math.roundToInt

/**
 * 与 FT8AF 解码页一致的语义色（适配明暗主题，保持高可读性与低噪感）。
 */
private data class DecodePalette(
    val accentEven: Color,
    val accentEvenSoft: Color,
    val accentOdd: Color,
    val accentOddSoft: Color,
    val toMeBg: Color,
    val toMeBorder: Color,
    val toMeText: Color,
    val cqBg: Color,
    val cqBorder: Color,
    val levelGood: Color,
    val levelLow: Color,
    val levelWarn: Color,
    val levelClip: Color,
    val barEmpty: Color,
)

@Composable
private fun rememberDecodePalette(): DecodePalette {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    return remember(isDark, surfaceContainer, outlineVariant) {
        if (isDark) {
            DecodePalette(
                accentEven = Color(0xFFFFAF5E),
                accentEvenSoft = Color(0x24FFAF5E),
                accentOdd = Color(0xFF5CD6E8),
                accentOddSoft = Color(0x245CD6E8),
                toMeBg = Color(0x1C5CD6E8),
                toMeBorder = Color(0x4D5CD6E8),
                toMeText = Color(0xFF5CD6E8),
                cqBg = surfaceContainer,
                cqBorder = outlineVariant,
                levelGood = Color(0xFF4ADE80),
                levelLow = Color(0xFF5CD6E8),
                levelWarn = Color(0xFFFACC15),
                levelClip = Color(0xFFEF4444),
                barEmpty = Color(0x2E94A3B8),
            )
        } else {
            DecodePalette(
                accentEven = Color(0xFFD97706),
                accentEvenSoft = Color(0x1FD97706),
                accentOdd = Color(0xFF0E7490),
                accentOddSoft = Color(0x1A0E7490),
                toMeBg = Color(0x180E7490),
                toMeBorder = Color(0x4D0E7490),
                toMeText = Color(0xFF0E7490),
                cqBg = surfaceContainer,
                cqBorder = outlineVariant,
                levelGood = Color(0xFF16A34A),
                levelLow = Color(0xFF0284C7),
                levelWarn = Color(0xFFCA8A04),
                levelClip = Color(0xFFDC2626),
                barEmpty = Color(0x240F172A),
            )
        }
    }
}

private data class InspectedMessage(
    val text: String,
    val utc: String,
    val from: String,
    val to: String,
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
        val kind: WaterfallMessageKind,
    ) : DecodeListItem

    data class TextRow(
        override val key: String,
        val formattedUtc: String,
        val item: TextDecodeItem,
        val kind: WaterfallMessageKind,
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
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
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

    val palette = rememberDecodePalette()
    var inspected by remember { mutableStateOf<InspectedMessage?>(null) }

    val isTextMode = activeMode.resultKind == ModeResultKind.TEXT_MESSAGES
    val isFt8 = receptionState.activeIsFt8
    val ownCallsign = preferences.callsign
    val showWeakPrefix = preferences.showWeakPrefix
    val compactMode = preferences.compactDecodeRows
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

    val flatItems = remember(filteredFt8Slots, filteredTextSlots, isFt8, isTextMode, ownCallsign, showWeakPrefix, reception) {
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
                                kind = SpectrumMath.classifyMessage(msg, ownCallsign),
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
                                kind = DecodeMath.classifyTextItem(item, ownCallsign),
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
            isTextMode = isTextMode,
            compactMode = compactMode,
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
            onToggleCompact = { preferences.compactDecodeRows = !compactMode },
            onClear = { reception?.clearHistory() },
        )

        if (receptionState.active && state.connection == Connection.CONNECTED) {
            CycleTelemetryBar(
                state = state,
                receptionState = receptionState,
                activeMode = activeMode,
                palette = palette,
            )
        }

        if (isTextMode && (hasAnyResults || activeFilter != DecodeMessageFilter.ALL || searchQuery.isNotEmpty())) {
            DecodeFilterBar(
                selected = activeFilter,
                counts = filterCounts,
                query = searchQuery,
                searchVisible = searchOpen || searchQuery.isNotEmpty(),
                palette = palette,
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
                                    compact = compactMode,
                                )
                            }
                            is DecodeListItem.Ft8Row -> {
                                DecodeMessageRow(
                                    text = entry.formatted,
                                    kind = entry.kind,
                                    snr = entry.message.snr,
                                    timeSec = entry.message.timeSec,
                                    freqHz = entry.message.freqHz,
                                    compact = compactMode,
                                    palette = palette,
                                    onClick = {
                                        val msg = entry.message
                                        inspected = InspectedMessage(
                                            text = entry.formatted,
                                            utc = formatUtcTime(entry.slotUtcMillis),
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
                                        )
                                    },
                                )
                            }
                            is DecodeListItem.TextRow -> {
                                DecodeMessageRow(
                                    text = entry.item.text,
                                    kind = entry.kind,
                                    snr = entry.item.snr,
                                    timeSec = entry.item.timeSec,
                                    freqHz = entry.item.freqHz,
                                    compact = compactMode,
                                    palette = palette,
                                    onClick = {
                                        val item = entry.item
                                        inspected = InspectedMessage(
                                            text = item.text,
                                            utc = entry.formattedUtc,
                                            from = item.callsignFrom,
                                            to = item.callsignTo,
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
) {
    val activeMode = receptionState.activeMode
    var modeMenuExpanded by rememberSaveable { mutableStateOf(false) }
    val noneLabel = stringResource(R.string.mode_none)
    fun label(mode: ReceptionModeDescriptor) = if (mode.resultKind == ModeResultKind.NONE) noneLabel else mode.name
    val activeLabel = label(activeMode)
    val modeContentDesc = stringResource(R.string.mode)
    Box(modifier) {
        Row(
            modifier = Modifier
                .testTag("decode_mode_selector")
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button) { modeMenuExpanded = true }
                .padding(end = 6.dp, top = 2.dp, bottom = 2.dp)
                .semantics {
                    heading()
                    contentDescription = "$modeContentDesc $activeLabel"
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = activeLabel,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Icon(
                painter = painterResource(R.drawable.ic_chevron),
                contentDescription = null,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(if (modeMenuExpanded) 270f else 90f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
private fun DecodeTopBar(
    state: SessionState,
    receptionState: ReceptionState,
    isTextMode: Boolean,
    compactMode: Boolean,
    searchOpen: Boolean,
    showSearchAction: Boolean,
    canClear: Boolean,
    onSelectMode: (ReceptionModeDescriptor) -> Unit,
    onToggleSearch: () -> Unit,
    onToggleCompact: () -> Unit,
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
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            DecodeModeSelector(receptionState, onSelectMode)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.utc_clock, formatUtcTime(receptionState.sync.utcMillis)),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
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
            if (isTextMode) {
                IconButton(onClick = onToggleCompact) {
                    Icon(
                        painter = painterResource(if (compactMode) R.drawable.ic_view_expanded else R.drawable.ic_view_compact),
                        contentDescription = stringResource(if (compactMode) R.string.expanded_view else R.string.compact_view),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
private fun CycleTelemetryBar(
    state: SessionState,
    receptionState: ReceptionState,
    activeMode: ReceptionModeDescriptor,
    palette: DecodePalette,
) {
    val sync = receptionState.sync
    val isImage = activeMode.resultKind == ModeResultKind.IMAGE
    val imageOutput = receptionState.activeImageOutput
    val progress = (if (isImage) imageOutput?.progress ?: 0f else sync.progress).coerceIn(0f, 1f)
    val parityColor = if (sync.isEvenSlot) palette.accentEven else palette.accentOdd
    val paritySoft = if (sync.isEvenSlot) palette.accentEvenSoft else palette.accentOddSoft
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest

    val effectiveLevel = receptionState.audioLevel
        ?: state.snapshot?.status?.meters?.rxPeakDb10?.let { SpectrumMath.levelFromPeakDbfs(it / 10f) }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!isImage && sync.hasFixedPeriod) {
                val parityLabel = when {
                    receptionState.activeIsFt8 && sync.isEvenSlot -> R.string.cycle_even
                    receptionState.activeIsFt8 -> R.string.cycle_odd
                    sync.isEvenSlot -> R.string.cycle_even_generic
                    else -> R.string.cycle_odd_generic
                }
                Text(
                    text = stringResource(parityLabel),
                    color = parityColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(paritySoft)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(trackColor),
                ) {
                    if (progress > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .fillMaxHeight()
                                .background(parityColor),
                        )
                    }
                }

                Text(
                    text = "${DecodeMath.remainingSeconds(sync.remainingMillis)}s",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.width(24.dp),
                )
            } else if (isImage) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(trackColor),
                ) {
                    if (progress > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
                if (imageOutput != null && imageOutput.hasImage) {
                    Text(
                        text = "${imageOutput.completedLines}/${imageOutput.totalLines.coerceAtLeast(imageOutput.completedLines)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
            } else {
                Spacer(Modifier.weight(1f))
            }

            RxLevelMeter(level = effectiveLevel, palette = palette)
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
}

@Composable
private fun RxLevelMeter(
    level: AudioInputLevel?,
    palette: DecodePalette,
) {
    val effective = level ?: AudioInputLevel.SILENCE
    val barColor = when (effective.status) {
        AudioLevelStatus.SILENT -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        AudioLevelStatus.LOW -> palette.levelLow
        AudioLevelStatus.GOOD -> palette.levelGood
        AudioLevelStatus.HIGH -> palette.levelWarn
        AudioLevelStatus.CLIPPING -> palette.levelClip
    }
    val dbfsText = if (level == null || effective.peakDbfs <= AudioInputLevel.MIN_DBFS + 1f) {
        "--"
    } else {
        "${effective.peakDbfs.roundToInt()} dB"
    }
    val barWidth = 48.dp

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Text(
            text = "RX",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
        )
        Box(
            modifier = Modifier
                .width(barWidth)
                .height(7.dp)
                .clip(RoundedCornerShape(3.5.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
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
            color = if (effective.status == AudioLevelStatus.CLIPPING) {
                palette.levelClip
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(38.dp),
        )
    }
}

@Composable
private fun DecodeFilterBar(
    selected: DecodeMessageFilter,
    counts: DecodeFilterCounts,
    query: String,
    searchVisible: Boolean,
    palette: DecodePalette,
    onSelectFilter: (DecodeMessageFilter) -> Unit,
    onQueryChange: (String) -> Unit,
) {
    val pillShape = RoundedCornerShape(999.dp)
    val options = listOf(
        Triple(DecodeMessageFilter.ALL, R.string.filter_all, counts.all),
        Triple(DecodeMessageFilter.CQ, R.string.filter_cq, counts.cq),
        Triple(DecodeMessageFilter.TO_ME, R.string.filter_to_me, counts.toMe),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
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
                val bg = if (isSelected) palette.accentEvenSoft else MaterialTheme.colorScheme.surfaceContainer
                val border = if (isSelected) palette.accentEven.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
                val textColor = if (isSelected) palette.accentEven else MaterialTheme.colorScheme.onSurfaceVariant

                Row(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(pillShape)
                        .background(bg, pillShape)
                        .border(1.dp, border, pillShape)
                        .clickable(role = Role.Tab) { onSelectFilter(filter) }
                        .padding(horizontal = 14.dp)
                        .testTag("decode_filter_${filter.name}")
                        .semantics { this.selected = isSelected },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = label,
                        color = textColor,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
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
private fun TimeGroupDivider(
    utc: String,
    count: Int,
    compact: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = if (compact) 4.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        )
        Text(
            text = "$utc · $count",
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        )
    }
}

@Composable
private fun DecodeMessageRow(
    text: String,
    kind: WaterfallMessageKind,
    snr: Int,
    timeSec: Float,
    freqHz: Float,
    compact: Boolean,
    palette: DecodePalette,
    onClick: () -> Unit,
) {
    val isToMe = kind == WaterfallMessageKind.TO_ME
    val isCq = kind == WaterfallMessageKind.CQ
    val isOtherQso = !isToMe && !isCq

    val shape = RoundedCornerShape(10.dp)
    val bgColor = when {
        isToMe -> palette.toMeBg
        isCq -> palette.cqBg
        else -> Color.Transparent
    }
    val borderColor = when {
        isToMe -> palette.toMeBorder
        isCq -> palette.cqBorder
        else -> Color.Transparent
    }
    val accentBarColor = when {
        isToMe -> palette.toMeText
        isCq -> palette.accentEven
        else -> null
    }
    val messageColor = when {
        isToMe -> palette.toMeText
        else -> MaterialTheme.colorScheme.onSurface
    }
    val snrColor = when {
        snr == Ft8Constants.SNR_UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
        snr >= -5 -> palette.levelGood
        snr >= -12 -> palette.levelLow
        snr >= -18 -> palette.levelWarn
        else -> palette.levelClip
    }
    val dtColor = if (DecodeMath.isClockDriftWarning(timeSec)) {
        palette.levelWarn
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isOtherQso) 0.82f else 1f)
            .padding(horizontal = 12.dp, vertical = if (compact) 1.5.dp else 3.dp)
            .clip(shape)
            .background(bgColor, shape)
            .border(1.dp, borderColor, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(
                start = 0.dp,
                end = 12.dp,
                top = if (compact) 5.dp else 8.dp,
                bottom = if (compact) 5.dp else 8.dp,
            )
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (accentBarColor != null) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(if (compact) 16.dp else 36.dp)
                    .background(accentBarColor, RoundedCornerShape(99.dp)),
            )
            Spacer(Modifier.width(9.dp))
        } else {
            Spacer(Modifier.width(12.dp))
        }

        if (compact) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = text,
                    color = messageColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    fontWeight = if (isToMe || isCq) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = DecodeMath.formatCompactSnr(snr),
                    color = snrColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.width(28.dp),
                )
                Text(
                    text = DecodeMath.formatCompactFreq(freqHz),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.width(34.dp),
                )
                Text(
                    text = DecodeMath.formatCompactDt(timeSec),
                    color = dtColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.width(30.dp),
                )
            }
        } else {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = text,
                    color = messageColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    fontWeight = if (isToMe || isCq) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SignalBars(
                        snr = snr,
                        activeColor = snrColor,
                        emptyColor = palette.barEmpty,
                    )
                    Text(
                        text = DecodeMath.formatSnr(snr),
                        color = snrColor,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    if (freqHz.isFinite() && freqHz > 0f) {
                        Text(
                            text = DecodeMath.formatFreqHz(freqHz),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                    if (timeSec.isFinite()) {
                        Text(
                            text = DecodeMath.formatDt(timeSec),
                            color = dtColor,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalBars(
    snr: Int,
    activeColor: Color,
    emptyColor: Color,
    width: Dp = 26.dp,
    height: Dp = 11.dp,
) {
    val total = 5
    val filled = DecodeMath.signalBarCount(snr)
    val gap = 2.dp
    val barWidth = (width - gap * (total - 1)) / total
    val shape = RoundedCornerShape(1.dp)

    Row(
        modifier = Modifier.height(height),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        for (i in 0 until total) {
            val barHeight = 3.dp + (height - 3.dp) * (i.toFloat() / (total - 1).toFloat())
            Box(
                modifier = Modifier
                    .width(barWidth)
                    .height(barHeight)
                    .clip(shape)
                    .background(if (i < filled) activeColor else emptyColor),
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
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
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
                else -> stringResource(R.string.reception_connect)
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
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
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
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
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
