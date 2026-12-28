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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
    initial: String,
    hint: String,
    enabled: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Number,
    parse: (String) -> Int?,
    update: (Int) -> Unit,
) {
    var input by remember(label, enabled) { mutableStateOf<TextFieldValue?>(null) }
    val value = input
    if (value == null) {
        PreferenceRow(label, Modifier.clickable(enabled = enabled, role = Role.Button) {
            input = TextFieldValue(initial, selection = TextRange(0, initial.length))
        }, display) { Chevron() }
        return
    }
    val original = remember { parse(initial) }
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val valid = parse(value.text) != null
    OutlinedTextField(
        value = value,
        onValueChange = {
            input = it
            // NOTE: 输入暂时越界时撤回中间值，避免把未输完的数字保存到设备。
            if (it.text != value.text) (parse(it.text) ?: original)?.let(update)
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
    LaunchedEffect(initial) {
        if (valid && parse(value.text) != parse(initial)) input = null
    }
    BackHandler { input = null }
}
