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

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.log.PendingAdiImport

@Composable
internal fun LogbookSettings(model: LogbookViewModel, callsign: String) {
    val state = model.state
    val source = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.inspect(uri, callsign)
    }
    // NOTE: 不使用 application/octet-stream，避免系统 MimeTypeMap 在部分设备上自动追加 .bin 后缀。
    val destination = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-adif"),
        model::save,
    )
    LaunchedEffect(model) {
        if (model.recordCount == null) model.refreshCount()
    }
    Section(R.string.logbook) {
        LogAction(R.string.import_log, state) {
            try {
                source.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                model.failed(R.string.import_log)
            }
        }
        LogAction(R.string.export_log, state, model::prepareExport)
        model.recordCount?.let { count ->
            Text(
                stringResource(R.string.log_count, count),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    when (state) {
        is LogbookState.Preview -> ImportPreview(state.pending, model::confirmImport, model::dismiss)
        is LogbookState.Export -> LaunchedEffect(state) {
            if (!state.pickerOpen) {
                model.openingDestination(state)
                try {
                    destination.launch(state.file.fileName)
                } catch (_: ActivityNotFoundException) {
                    model.failed(R.string.export_log)
                }
            }
        }
        is LogbookState.Notice -> {
            val context = LocalContext.current
            val message = if (state.count == null) stringResource(state.message) else stringResource(state.message, state.count)
            LaunchedEffect(state, message) {
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                model.dismiss()
            }
        }
        else -> Unit
    }
}

@Composable
private fun LogAction(label: Int, state: LogbookState, action: () -> Unit) {
    PreferenceRow(label, Modifier.clickable(enabled = state == LogbookState.Idle, role = Role.Button, onClick = action)) {
        if (state is LogbookState.Busy && state.action == label) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Chevron()
        }
    }
}

@Composable
private fun ImportPreview(pending: PendingAdiImport, confirm: () -> Unit, dismiss: () -> Unit) {
    val canImport = pending.newRecordsCount > 0
    val summary = stringResource(
        R.string.log_import_summary,
        pending.newRecordsCount,
        pending.totalDuplicateCount,
        pending.invalidCount,
    )
    val mismatch = pending.stationCallsignMismatchCount
    val missing = pending.stationCallsignMissingCount
    val message = listOfNotNull(
        summary,
        if (mismatch > 0) stringResource(R.string.log_callsign_mismatch, mismatch) else null,
        if (missing > 0) stringResource(R.string.log_callsign_missing, missing) else null,
    ).joinToString("\n")
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(if (canImport) R.string.import_log else R.string.log_no_new_records)) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = if (canImport) confirm else dismiss) {
                Text(stringResource(if (canImport) R.string.confirm_import else R.string.done))
            }
        },
        dismissButton = {
            if (canImport) TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
