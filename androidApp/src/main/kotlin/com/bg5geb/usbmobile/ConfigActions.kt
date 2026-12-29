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

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.bridge.ChangeState
import com.bg5geb.usbmobile.shared.bridge.ConfigProblem
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.SessionState

@Composable
internal fun SaveFeedback(state: SessionState, session: DeviceSession) {
    val notice = state.saveNotice ?: return
    val context = LocalContext.current
    val message = when {
        notice.storageFailed -> stringResource(R.string.save_failed)
        notice.problem != null -> stringResource(requireNotNull(notice.problem).label())
        notice.change == ChangeState.REJECTED -> stringResource(R.string.config_rejected)
        else -> stringResource(R.string.config_unconfirmed)
    }
    LaunchedEffect(notice) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        session.dismissNotice(notice)
    }
}

@Composable
internal fun ConfigActions(state: SessionState, session: DeviceSession, invalidInput: String? = null) {
    if (!state.showSaveActions) return
    val settings = state.settings
    val draft = state.draft
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (state.saving) {
            Surface(shape = MaterialTheme.shapes.large, color = colors.primaryContainer, shadowElevation = 6.dp) {
                val label = stringResource(R.string.applying_config)
                CircularProgressIndicator(
                    Modifier.size(56.dp).padding(15.dp).semantics { contentDescription = label },
                    color = colors.onPrimaryContainer, strokeWidth = 3.dp,
                )
            }
            return@Row
        }
        if (draft != null) {
            FloatingActionButton(
                onClick = {
                    focus.clearFocus()
                    session.discardConfig(draft)
                },
                containerColor = colors.errorContainer, contentColor = colors.error,
            ) {
                Icon(painterResource(R.drawable.ic_discard), stringResource(R.string.discard_config))
            }
        }
        if (settings != null && state.canEdit) {
            val label = if (state.canRetrySave) R.string.retry_save else R.string.save
            FloatingActionButton(
                onClick = {
                    if (invalidInput != null) {
                        Toast.makeText(context, invalidInput, Toast.LENGTH_LONG).show()
                    } else {
                        focus.clearFocus()
                        session.submitConfig(settings)
                    }
                },
                containerColor = colors.primary, contentColor = colors.onPrimary,
            ) {
                Icon(painterResource(R.drawable.ic_save), stringResource(label))
            }
        } else {
            // NOTE: 断线时保持丢弃按钮的位置，避免重试保存时误触丢弃。
            IconButton(onClick = {}, enabled = false, modifier = Modifier.size(56.dp)) {
                Icon(painterResource(R.drawable.ic_save), stringResource(R.string.save))
            }
        }
    }
}

@Composable
internal fun ConfigNote(label: Int, error: Boolean = false) {
    Text(
        stringResource(label), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun ConfigProblem.label() = when (this) {
    ConfigProblem.TARGET -> R.string.invalid_target
    ConfigProblem.OVERLAP -> R.string.overlap
    ConfigProblem.LINE -> R.string.invalid_line
    ConfigProblem.DUPLICATE_LINE -> R.string.duplicate_line
    ConfigProblem.DUPLICATE_KEY -> R.string.duplicate_key
    ConfigProblem.INVALID -> R.string.invalid_config
}
