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

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.bg5geb.usbmobile.shared.bridge.Adc
import com.bg5geb.usbmobile.shared.bridge.ConfigGroup
import com.bg5geb.usbmobile.shared.bridge.ConfigNumber
import com.bg5geb.usbmobile.shared.bridge.Contact
import com.bg5geb.usbmobile.shared.bridge.KeyMode
import com.bg5geb.usbmobile.shared.bridge.KeyboardKey
import com.bg5geb.usbmobile.shared.bridge.LineSource
import com.bg5geb.usbmobile.shared.bridge.Mapping
import com.bg5geb.usbmobile.shared.bridge.Meters
import com.bg5geb.usbmobile.shared.bridge.Port
import com.bg5geb.usbmobile.shared.bridge.Preset
import com.bg5geb.usbmobile.shared.bridge.ResultCode
import com.bg5geb.usbmobile.shared.bridge.TargetKind
import kotlin.math.roundToInt

@Composable
internal fun AudioMeters(meters: Meters) {
    if (meters.rxPeakDb10 == null && meters.txPeakDb10 == null && meters.rxClips == 0L && meters.txClips == 0L) return
    Section(R.string.levels) {
        StatusRow(R.string.rx_level, meters.rxPeakDb10?.let { stringResource(R.string.dbfs, it / 10.0) }
            ?: stringResource(R.string.no_level))
        if (meters.rxClips > 0) ConfigNote(R.string.clip_help, error = true)
        StatusRow(R.string.tx_level, meters.txPeakDb10?.let { stringResource(R.string.dbfs, it / 10.0) }
            ?: stringResource(R.string.no_level))
        if (meters.txClips > 0) ConfigNote(R.string.tx_clip_help, error = true)
    }
}

@Composable
internal fun Editor.Fields(group: ConfigGroup) {
    when (group) {
        ConfigGroup.AUDIO -> {
            AudioMeters(status.meters)
            AudioFields()
        }
        ConfigGroup.SERIAL -> {
            for (port in Port.entries) SerialFields(port)
            ConfigNote(R.string.shared_serial_help)
        }
        ConfigGroup.KEYING -> {
            for (contact in Contact.entries) KeyFields(contact)
        }
        ConfigGroup.KEYER -> Section {
            StatusRow(R.string.key_input, stringResource(if (status.keyPlugged) R.string.plugged else R.string.unplugged))
            Choice(R.string.mode, draft.config.keyMode, KeyMode.entries, { stringResource(it.title()) }, draft::withMode)
            Number(R.string.speed, draft.config.wpm, ConfigNumber.WPM, draft::withSpeed)
            Toggle(R.string.swap, draft.config.swap, draft::withSwap)
        }
    }
}

@Composable
private fun Editor.AudioFields() {
    Section {
        Choice(R.string.adc, draft.config.adc, Adc.entries, {
            stringResource(if (it == Adc.NORMAL) R.string.normal else R.string.high)
        }, draft::withAdc)
        Choice(R.string.gain_preset, draft.config.preset, Preset.entries, { stringResource(it.title()) }, draft::withPreset)
    }
    for (preset in Preset.entries) {
        Section(preset.title()) {
            val gain = draft.gain(preset)
            for (tx in listOf(false, true)) {
                val label = if (tx) R.string.tx_gain else R.string.rx_gain
                val db10 = if (tx) gain.txDb10 else gain.rxDb10
                Number(label, db10, ConfigNumber.GAIN) { draft.withDb10(preset, tx, it) }
                val name = stringResource(label)
                val level = stringResource(R.string.gain_db, db10 / 10.0)
                Slider(
                    value = db10.toFloat(), valueRange = -900f..240f, enabled = enabled,
                    onValueChange = { edit(draft.withDb10(preset, tx, it.roundToInt())) },
                    modifier = Modifier.padding(horizontal = 16.dp).semantics {
                        contentDescription = name
                        stateDescription = level
                    },
                )
                Toggle(if (tx) R.string.mute_tx else R.string.mute_rx, if (tx) gain.txMuted else gain.rxMuted) {
                    draft.withMute(preset, tx, it)
                }
            }
        }
    }
}

@Composable
private fun Editor.SerialFields(port: Port) {
    val target = draft.target(port)
    Section(port.title()) {
        val current = status.port(port)
        if (current.target.kind != TargetKind.NONE) {
            val state = when {
                current.error != ResultCode.OK -> R.string.driver_error
                current.ready -> R.string.ready
                else -> R.string.not_ready
            }
            StatusRow(R.string.port_state, stringResource(state))
            if (current.overflow > 0) ConfigNote(R.string.overflow, error = true)
        }
        Choice(R.string.serial_target, target.kind, draft.targets, { stringResource(it.title()) }) {
            draft.withKind(port, it)
        }
        if (target.kind == TargetKind.USB_ACM || target.kind == TargetKind.USB_CP2105) {
            Choice(R.string.socket, target.hubPort, listOf(0, 1, 2), {
                if (it == 0) stringResource(R.string.any_socket) else it.toString()
            }) { draft.withHub(port, it) }
            if (target.kind == TargetKind.USB_ACM) {
                Number(R.string.vid, target.vid, ConfigNumber.VID) { draft.withVid(port, it) }
                Number(R.string.pid, target.pid, ConfigNumber.PID) { draft.withPid(port, it) }
                Number(R.string.usb_interface, target.interfaceNumber, ConfigNumber.INTERFACE) { draft.withInterface(port, it) }
            } else {
                Choice(R.string.usb_interface, target.interfaceNumber, listOf(0, 1), {
                    stringResource(if (it == 0) R.string.enhanced else R.string.standard)
                }) { draft.withInterface(port, it) }
            }
        }
    }
}

@Composable
private fun Editor.KeyFields(contact: Contact) {
    Section(contact.title()) {
        val label = when {
            contact.timedOut(status) -> R.string.contact_timeout
            contact.closed(status) -> R.string.contact_closed
            contact.ready(status) -> R.string.contact_open
            else -> R.string.not_ready
        }
        StatusRow(R.string.contact, stringResource(label))
        if (!draft.supports(contact)) {
            ConfigNote(R.string.unsupported_contact)
            return@Section
        }
        val key = draft.key(contact)
        for (source in LineSource.entries) {
            val current = if (source == LineSource.USB) key.usb else key.webSocket
            Choice(source.title(), current, draft.mappings, { stringResource(it.title()) }) {
                draft.withMapping(contact, source, it)
            }
        }
        KeyboardMapping(contact, key.keyboardKey, enabled) { edit(draft.withUsage(contact, it.usage)) }
        Number(R.string.limit, key.limitSeconds, ConfigNumber.SECONDS) { draft.withLimit(contact, it) }
    }
}

@Composable
internal fun KeyboardMapping(contact: Contact, current: KeyboardKey, enabled: Boolean, choose: (KeyboardKey) -> Unit) {
    DropdownRow(R.string.usage, current, KeyboardKey.entries, { stringResource(it.title()) }, enabled, choose)
    if (contact == Contact.CW) ConfigNote(R.string.keyboard_cw_help)
}

private fun KeyboardKey.title() = when (this) {
    KeyboardKey.OFF -> R.string.line_off
    KeyboardKey.LEFT_CTRL -> R.string.key_left_ctrl
    KeyboardKey.RIGHT_CTRL -> R.string.key_right_ctrl
    KeyboardKey.LEFT_ALT -> R.string.key_left_alt
    KeyboardKey.RIGHT_ALT -> R.string.key_right_alt
    KeyboardKey.LEFT_GUI -> R.string.key_left_gui
    KeyboardKey.RIGHT_GUI -> R.string.key_right_gui
    KeyboardKey.F1 -> R.string.key_f1
    KeyboardKey.F2 -> R.string.key_f2
    KeyboardKey.F3 -> R.string.key_f3
    KeyboardKey.F4 -> R.string.key_f4
    KeyboardKey.F5 -> R.string.key_f5
    KeyboardKey.F6 -> R.string.key_f6
    KeyboardKey.F7 -> R.string.key_f7
    KeyboardKey.F8 -> R.string.key_f8
    KeyboardKey.F9 -> R.string.key_f9
    KeyboardKey.F10 -> R.string.key_f10
    KeyboardKey.F11 -> R.string.key_f11
    KeyboardKey.F12 -> R.string.key_f12
    KeyboardKey.CAPS_LOCK -> R.string.key_caps_lock
    KeyboardKey.INSERT -> R.string.key_insert
    KeyboardKey.DELETE -> R.string.key_delete
    KeyboardKey.HOME -> R.string.key_home
    KeyboardKey.END -> R.string.key_end
    KeyboardKey.PRINT_SCREEN -> R.string.key_print_screen
    KeyboardKey.SCROLL_LOCK -> R.string.key_scroll_lock
    KeyboardKey.PAUSE -> R.string.key_pause
    KeyboardKey.NUM_LOCK -> R.string.key_num_lock
    KeyboardKey.MENU -> R.string.key_menu
}

private fun Preset.title() = if (this == Preset.VOICE) R.string.voice else R.string.digital
private fun Port.title() = if (this == Port.A) R.string.port_a else R.string.port_b
private fun Contact.title() = if (this == Contact.PTT) R.string.ptt else R.string.cw
private fun LineSource.title() = if (this == LineSource.USB) R.string.usb else R.string.websocket
private fun TargetKind.title() = when (this) {
    TargetKind.NONE -> R.string.unbound
    TargetKind.RS232 -> R.string.rs232
    TargetKind.SLOT_UART -> R.string.slot_uart
    TargetKind.USB_ACM -> R.string.usb_acm
    TargetKind.USB_CP2105 -> R.string.usb_cp2105
}

private fun KeyMode.title() = when (this) {
    KeyMode.STRAIGHT -> R.string.straight
    KeyMode.IAMBIC_A -> R.string.iambic_a
    KeyMode.IAMBIC_B -> R.string.iambic_b
    KeyMode.BUG -> R.string.bug
    KeyMode.ULTIMATIC -> R.string.ultimatic
}

private fun Mapping.title() = when (this) {
    Mapping.OFF -> R.string.line_off
    Mapping.A_DTR -> R.string.a_dtr
    Mapping.A_RTS -> R.string.a_rts
    Mapping.B_DTR -> R.string.b_dtr
    Mapping.B_RTS -> R.string.b_rts
}
