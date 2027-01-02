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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.qso.Ft8QsoSession
import kotlin.math.roundToInt

@Composable
internal fun OutputGain(s: SessionState, qso: Ft8QsoSession, enabled: Boolean) {
    val config = s.snapshot?.config
    val gain = config?.gain?.txDb10
    val peak = s.snapshot?.status?.meters?.txPeakDb10
    var adjusting by remember(config) { mutableStateOf<Int?>(null) }
    val value = adjusting ?: gain
    val label = stringResource(R.string.tx_gain)
    val style = MaterialTheme.typography.labelMedium
    val adjustable = enabled && gain != null && s.canEdit && s.draft == null && !s.transmitting
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.tx_level), style = style, color = colors.onSurfaceVariant)
                val inactive = colors.surfaceContainerHighest
                Canvas(Modifier.weight(1f).height(12.dp)) {
                    val step = size.width / 32
                    val lit = (((peak ?: -600) + 600) * 32 / 600f).roundToInt()
                    repeat(32) { index ->
                        val fill = when {
                            index >= lit -> inactive
                            index >= 30 -> colors.error
                            index >= 24 -> Color(0xFFE89313)
                            else -> Color(0xFF009878)
                        }
                        drawRect(fill, Offset(index * step, 0f), Size(step * .67f, size.height))
                    }
                }
                Text(peak?.let { stringResource(R.string.dbfs, it / 10.0) } ?: stringResource(R.string.no_level),
                    style = style, color = colors.onSurfaceVariant, textAlign = TextAlign.End)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(label, style = style)
                Slider(
                    value = (value ?: -900).toFloat(), onValueChange = { adjusting = it.roundToInt() },
                    onValueChangeFinished = { adjusting?.let(qso::setGain); adjusting = null },
                    valueRange = -900f..240f, enabled = adjustable,
                    modifier = Modifier.weight(1f).semantics { contentDescription = label },
                )
                Text(value?.let { stringResource(R.string.gain_db, it / 10.0) } ?: stringResource(R.string.no_tx_gain),
                    style = style, color = if (adjustable) colors.primary else colors.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
            }
        }
    }
}
