package com.bg5geb.usbmobile

import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import com.bg5geb.usbmobile.shared.bridge.ConfigDraft
import com.bg5geb.usbmobile.shared.bridge.ConfigGroup
import com.bg5geb.usbmobile.shared.bridge.ConfigNumber
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.DeviceSnapshot
import com.bg5geb.usbmobile.shared.bridge.DeviceStatus
import com.bg5geb.usbmobile.shared.bridge.SessionState

private fun ConfigGroup.title() = when (this) {
    ConfigGroup.AUDIO -> R.string.audio_settings
    ConfigGroup.SERIAL -> R.string.serial_settings
    ConfigGroup.KEYING -> R.string.keying
    ConfigGroup.KEYER -> R.string.keyer
}

@Composable
internal fun ConfigMenu(open: (ConfigGroup) -> Unit) {
    Section(R.string.device_config) {
        ConfigGroup.entries.forEach { group ->
            PreferenceRow(group.title(), Modifier.clickable(role = Role.Button) { open(group) }) { Chevron() }
        }
    }
}

@Composable
internal fun ConfigScreen(
    group: ConfigGroup,
    state: SessionState,
    snapshot: DeviceSnapshot,
    session: DeviceSession,
    invalidInputs: MutableMap<Any, String>,
    back: () -> Unit,
) {
    Page(group.title(), back, state.showSaveActions) {
        val settings = state.settings ?: return@Page
        Editor(settings, session::editConfig, snapshot.status, state.canEdit, invalidInputs).Fields(group)
        if (group in listOf(ConfigGroup.SERIAL, ConfigGroup.KEYING) &&
            snapshot.status.usbConnected && settings.affectsComputer
        ) ConfigNote(R.string.computer_impact)
    }
}

internal class Editor(
    val draft: ConfigDraft,
    val edit: (ConfigDraft) -> Unit,
    val status: DeviceStatus,
    val enabled: Boolean,
    private val invalidInputs: MutableMap<Any, String>,
) {
    @Composable
    fun <T : Any> Choice(label: Int, value: T, choices: List<T>, title: @Composable (T) -> String, update: (T) -> ConfigDraft) {
        ChoiceRow(label, value, choices, title, enabled) { edit(update(it)) }
    }

    @Composable
    fun Toggle(label: Int, value: Boolean, update: (Boolean) -> ConfigDraft) {
        SwitchRow(label, value, enabled) { edit(update(it)) }
    }

    @Composable
    fun Number(label: Int, value: Int, type: ConfigNumber, update: (Int) -> ConfigDraft) {
        val key = remember { Any() }
        val display = when {
            type == ConfigNumber.GAIN -> stringResource(R.string.gain_db, value / 10.0)
            type == ConfigNumber.USAGE && value == 0 -> stringResource(R.string.line_off)
            else -> type.format(value)
        }
        val keyboard = if (type.radix == 16 || type == ConfigNumber.GAIN) KeyboardType.Ascii else KeyboardType.Number
        InlineNumber(
            label = label,
            display = display,
            current = value,
            initial = type.format(value),
            hint = stringResource(type.hint()),
            enabled = enabled,
            keyboard = keyboard,
            onInvalidChange = { message ->
                if (message == null) invalidInputs.remove(key) else invalidInputs[key] = message
            },
            parse = type::parse,
        ) {
            edit(update(it))
        }
    }
}

private fun ConfigNumber.hint() = when (this) {
    ConfigNumber.USAGE -> R.string.usage_help
    ConfigNumber.INTERFACE -> R.string.interface_help
    ConfigNumber.VID -> R.string.vid_help
    ConfigNumber.PID -> R.string.pid_help
    ConfigNumber.SECONDS -> R.string.limit_help
    ConfigNumber.WPM -> R.string.speed_help
    ConfigNumber.GAIN -> R.string.gain_help
}
