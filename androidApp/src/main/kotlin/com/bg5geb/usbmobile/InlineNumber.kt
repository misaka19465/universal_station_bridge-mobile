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

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

@Composable
internal fun InlineNumber(
    label: Int,
    display: String,
    current: Int,
    initial: String,
    hint: String,
    enabled: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Number,
    onInvalidChange: (String?) -> Unit = {},
    parse: (String) -> Int?,
    update: (Int) -> Unit,
) {
    var input by remember(label, enabled) { mutableStateOf<TextFieldValue?>(null) }
    val value = input
    val valid = value == null || parse(value.text) != null
    val reportInvalid by rememberUpdatedState(onInvalidChange)
    DisposableEffect(valid, hint) {
        reportInvalid(if (valid) null else hint)
        onDispose { reportInvalid(null) }
    }
    if (value == null) {
        PreferenceRow(label, Modifier.clickable(enabled = enabled, role = Role.Button) {
            input = TextFieldValue(initial, selection = TextRange(0, initial.length))
        }, display) { Chevron() }
        return
    }
    val original = remember { current }
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = {
            input = it
            // NOTE: 输入暂时越界时撤回中间值，避免把未输完的数字保存到设备。
            if (it.text != value.text) update(parse(it.text) ?: original)
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .focusRequester(focus).onFocusChanged {
                if (focused && !it.isFocused) input = null
                focused = it.isFocused
            },
        label = { Text(stringResource(label)) },
        trailingIcon = {
            TextButton(onClick = { input = null }, enabled = valid) { Text(stringResource(R.string.done)) }
        },
        singleLine = true,
        isError = !valid,
        supportingText = { if (!valid) Text(hint) },
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false, capitalization = KeyboardCapitalization.Characters,
            keyboardType = keyboard, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { if (valid) input = null }),
    )
    LaunchedEffect(focus) { focus.requestFocus() }
    LaunchedEffect(current) {
        if (valid && parse(value.text) != current) input = null
    }
    BackHandler { input = null }
}
