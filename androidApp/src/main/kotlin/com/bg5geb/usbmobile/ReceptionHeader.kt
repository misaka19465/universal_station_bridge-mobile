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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.AudioInputLevel
import com.bg5geb.usbmobile.shared.reception.AudioLevelStatus
import com.bg5geb.usbmobile.shared.reception.DecodeMath
import com.bg5geb.usbmobile.shared.reception.ModeResultKind
import com.bg5geb.usbmobile.shared.reception.ReceptionModeDescriptor
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus
import com.bg5geb.usbmobile.shared.reception.SpectrumMath
import kotlin.math.roundToInt

internal val ReceptionContentMaxWidth = 680.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReceptionHeader(
    state: SessionState,
    receptionState: ReceptionState,
    reception: ReceptionSession?,
    rig: RigFrequencyState,
    onSelectFrequency: (Long) -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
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

    Column(Modifier.widthIn(max = ReceptionContentMaxWidth).fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.Top,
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
                        ModeSelector(receptionState, reception)
                    }
                } else {
                    ModeSelector(receptionState, reception)
                    UtcClock(receptionState)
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

            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }

        if (state.connection == Connection.CONNECTED) {
            if (receptionState.active && receptionState.activeMode.resultKind != ModeResultKind.NONE) {
                CycleTelemetryBar(state, receptionState)
            }
            if (receptionState.activeIsFt8) {
                FrequencyNotice(receptionState.dialNotice(rig))
            }
        }
    }
}

@Composable
private fun ModeSelector(
    receptionState: ReceptionState,
    reception: ReceptionSession?,
) {
    val activeMode = receptionState.activeMode
    var modeMenuExpanded by rememberSaveable { mutableStateOf(false) }
    val noneLabel = stringResource(R.string.mode_none)
    fun label(mode: ReceptionModeDescriptor) = if (mode.resultKind == ModeResultKind.NONE) noneLabel else mode.name
    val activeLabel = label(activeMode)
    val modeContentDesc = stringResource(R.string.mode)
    Box {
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
            if (receptionState.activeIsFt8) UtcClock(receptionState)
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
                        if (!isCurrent) reception?.selectMode(option.id)
                    },
                )
            }
        }
    }
}

@Composable
private fun UtcClock(receptionState: ReceptionState) {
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
private fun CycleTelemetryBar(
    state: SessionState,
    receptionState: ReceptionState,
) {
    val sync = receptionState.sync
    val isImage = receptionState.activeMode.resultKind == ModeResultKind.IMAGE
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
