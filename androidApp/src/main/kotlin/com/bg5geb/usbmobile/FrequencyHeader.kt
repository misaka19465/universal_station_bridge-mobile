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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.DialNotice

@Composable
internal fun FrequencyHeader(
    rig: RigFrequencyState,
    enabled: Boolean,
    onSelect: (Long) -> Unit,
    mode: @Composable () -> Unit,
) {
    var showPicker by rememberSaveable(enabled, rig.modelId) { mutableStateOf(false) }
    val mhz = rig.effectiveFreqMhzString
    val label = if (mhz == null) stringResource(R.string.dial_choose) else stringResource(R.string.dial_mhz, mhz)
    val action = stringResource(R.string.dial_choose)
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        // NOTE: 窄屏或长读数优先换行，给各页的右侧操作保留完整点击区域。
        val extra = (label.length - 10).coerceAtLeast(0)
        val stacked = maxWidth < 18.dp + (180 + extra * 8).dp * scale
        val button: @Composable (Modifier) -> Unit = { modifier ->
            Row(
                modifier.testTag("decode_frequency")
                    .clip(MaterialTheme.shapes.small)
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = action) { showPicker = true }
                    .heightIn(min = 48.dp)
                    .padding(bottom = if (stacked) 0.dp else 16.dp * scale),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    label, Modifier.weight(1f, fill = false),
                    color = if (enabled) colors.primary else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(if (stacked) 10.sp else 14.sp, 20.sp),
                )
                if (rig.changingFrequency) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else if (enabled) {
                    Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp).rotate(90f), tint = colors.primary)
                }
            }
        }
        if (stacked) {
            Column {
                mode()
                button(Modifier)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                mode()
                button(Modifier.weight(1f, fill = false))
            }
        }
    }
    if (showPicker && enabled) {
        FrequencyPicker(rig, onDismiss = { showPicker = false }, onSelect = onSelect)
    }
}

@Composable
internal fun FrequencyNotice(notice: DialNotice) {
    val message = when (notice) {
        DialNotice.NONE -> return
        DialNotice.REJECTED -> R.string.dial_rejected
        DialNotice.UNCONFIRMED -> R.string.dial_unconfirmed
    }
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.small,
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
    ) {
        Text(stringResource(message), Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall)
    }
}
