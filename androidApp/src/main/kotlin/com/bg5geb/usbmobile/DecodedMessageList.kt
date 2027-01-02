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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick as semanticsClick
import androidx.compose.ui.semantics.onLongClick as semanticsLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.qso.Ft8QsoSession
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.DecodeHighlight
import com.bg5geb.usbmobile.shared.reception.DecodeHighlighter
import com.bg5geb.usbmobile.shared.reception.DecodeMath
import com.bg5geb.usbmobile.shared.reception.MessageEntry
import com.bg5geb.usbmobile.shared.reception.MessagePress
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.SnrQuality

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DecodedMessageList(
    entries: List<MessageEntry>,
    preferences: AppPreferences,
    reception: ReceptionSession?,
    rig: RigFrequencyState,
    mode: String,
    workedIndex: QsoWorkedIndex?,
    modifier: Modifier = Modifier,
    openDevice: (() -> Unit)? = null,
    qso: Ft8QsoSession? = null,
    openQso: () -> Unit = {},
) {
    val context = LocalContext.current
    val palette = preferences.decodeColors
    val dark = isDarkPalette()
    val ownCallsign = preferences.callsign
    val highlighter = remember(palette, dark, ownCallsign, workedIndex, rig.effectiveBandName, rig.history, mode) {
        DecodeHighlighter(palette, dark, ownCallsign, workedIndex, rig, mode)
    }
    var inspected by remember(mode) { mutableStateOf<InspectedMessage?>(null) }
    var highlighted by remember(mode) { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val armed = qso?.state?.collectAsState()?.value?.armed == true
    fun inspect(entry: MessageEntry) {
        val msg = entry.message
        val item = entry.item
        val highlight = entry.highlight(highlighter, reception)
        inspected = InspectedMessage(
            text = entry.text,
            utc = entry.utc,
            from = if (msg == null) item?.callsignFrom.orEmpty()
                else reception?.resolveSenderCallsign(msg) ?: msg.plainCallsignFrom,
            to = when {
                msg == null -> item?.callsignTo.orEmpty()
                msg.isCq -> msg.callsignTo
                else -> listOf(msg.plainCallsignTo, msg.plainDxCallTo2).filter { it.isNotEmpty() }.joinToString(" / ")
            },
            dxcc = highlight.entity?.detailLabel(context).orEmpty(),
            grid = msg?.maidenGrid.orEmpty(),
            snr = DecodeMath.formatSnr(msg?.snr ?: checkNotNull(item).snr),
            dt = DecodeMath.formatDt(if (entry.sent) Float.NaN else msg?.timeSec ?: checkNotNull(item).timeSec),
            freq = DecodeMath.formatFreqHz(msg?.freqHz ?: checkNotNull(item).freqHz),
        )
    }
    fun reply(first: MessagePress, second: MessagePress?) {
        val result = qso?.reply(first, second, preferences.tuning) ?: return
        result.tuning?.let { preferences.tuning = it }
        if (result.openQso) openQso()
    }
    LazyColumn(
        state = list,
        modifier = modifier.messageTouchInput(
            list, qso, entries, highlighter, ownCallsign, { highlighted = it }, ::inspect, ::reply,
        ),
        contentPadding = PaddingValues(vertical = 4.dp),
    ) {
        items(entries, key = { it.key }) { entry ->
            if (entry.isDivider) {
                TimeGroupDivider(entry.text, entry.band)
                return@items
            }
            val msg = entry.message
            val item = entry.item
            val highlight = remember(highlighter, entry, reception) {
                entry.highlight(highlighter, reception)
            }
            val snr = msg?.snr ?: checkNotNull(item).snr
            val time = if (entry.sent) Float.NaN else msg?.timeSec ?: checkNotNull(item).timeSec
            val freq = msg?.freqHz ?: checkNotNull(item).freqHz
            val interactive = qso != null && entry.canReply(ownCallsign)
            fun activate(start: Boolean) {
                val press = qso?.press(entry, null, null, .5, highlighter)
                if (press == null) inspect(entry) else reply(press, press.takeIf { start })
            }
            DecodeMessageRow(
                text = entry.text, highlight = highlight, snr = snr, timeSec = time, freqHz = freq,
                dxcc = if (preferences.showDxcc) highlight.entity?.localizedName(context) else null,
                sent = entry.sent,
                highlighted = highlighted == entry.key,
                armed = armed,
                onClick = { if (interactive) activate(false) else inspect(entry) },
                onDoubleClick = if (interactive) ({ activate(true) }) else null,
                inspect = { inspect(entry) },
            )
        }
        if (openDevice != null) {
            item(key = "offline_cta") {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Button(onClick = openDevice, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.go_device)) }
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

@Composable
private fun TimeGroupDivider(time: String, band: String) {
    val style = MaterialTheme.typography.labelMedium
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(Modifier.width(16.dp))
        Text(
            text = time,
            color = color,
            style = style,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
        HorizontalDivider(Modifier.weight(1f))
        if (band.isNotEmpty()) {
            Text(
                text = band,
                color = color,
                style = style,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
            )
            HorizontalDivider(Modifier.width(16.dp))
        }
    }
}

@Composable
private fun DecodeMessageRow(
    text: String,
    highlight: DecodeHighlight,
    snr: Int,
    timeSec: Float,
    freqHz: Float,
    dxcc: String?,
    sent: Boolean,
    highlighted: Boolean,
    armed: Boolean,
    onClick: () -> Unit,
    onDoubleClick: (() -> Unit)?,
    inspect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ink = highlight.textRgb?.decodeColor()
    val contentColor = ink ?: colors.onSurface
    val metricColor = ink ?: colors.onSurfaceVariant
    val outline = if (highlight.backgroundRgb == null) colors.primary else contentColor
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

    val replyLabel = stringResource(R.string.enable_tx)
    val prepareLabel = stringResource(R.string.qso_selected)
    val detailLabel = stringResource(R.string.message_detail)
    val actions = if (onDoubleClick == null) Modifier.clickable(role = Role.Button, onClick = onClick)
        else Modifier.semantics(mergeDescendants = true) {
            role = Role.Button
            semanticsClick(prepareLabel) { onClick(); true }
            semanticsLongClick(detailLabel) { inspect(); true }
            if (!armed) customActions = listOf(CustomAccessibilityAction(replyLabel) { onDoubleClick(); true })
        }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (sent) colors.tertiaryContainer else highlight.backgroundRgb?.decodeColor() ?: Color.Transparent)
            .semantics { contentDescription = description }
            .then(if (highlighted) Modifier.border(2.dp, outline) else Modifier)
            .then(actions)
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
            text = if (sent) stringResource(R.string.tx_marker) else DecodeMath.formatCompactSnr(snr),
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
