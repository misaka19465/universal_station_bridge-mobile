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

package com.bg5geb.usbmobile.shared.bridge

enum class Port { A, B }
enum class LineSource { USB, WEBSOCKET }
enum class TargetKind { NONE, RS232, SLOT_UART, USB_ACM, USB_CP2105 }
enum class Mapping { OFF, A_DTR, A_RTS, B_DTR, B_RTS }
enum class KeyMode { STRAIGHT, IAMBIC_A, BUG, IAMBIC_B, ULTIMATIC }
enum class Preset { VOICE, DIGITAL }
enum class Adc { NORMAL, HIGH }
enum class Dac { MIC, DATA }
enum class Rs232 { GENERAL, FT450D, TS480SAT }

data class SerialTarget(
    val kind: TargetKind,
    val hubPort: Int = 0,
    val interfaceNumber: Int = 0,
    val vid: Int = 0,
    val pid: Int = 0,
) {
    internal fun valid(): Boolean {
        if (hubPort !in 0..2 || interfaceNumber !in 0..255 || pid !in 0..65535) return false
        val cp2105 = vid == 0x10c4 && pid == 0xea70
        return when (kind) {
            TargetKind.USB_ACM -> vid in 1..65534 && !cp2105
            TargetKind.USB_CP2105 -> cp2105 && interfaceNumber <= 1
            else -> hubPort == 0 && interfaceNumber == 0 && vid == 0 && pid == 0
        }
    }

    internal fun overlaps(other: SerialTarget) =
        kind != TargetKind.NONE && (hubPort == 0 || other.hubPort == 0 || hubPort == other.hubPort) &&
            copy(hubPort = other.hubPort) == other
}

data class RadioModel(
    val id: Int,
    val targetMask: Int,
    val defaultA: TargetKind,
    val defaultB: TargetKind,
    val dac: Dac,
    val contacts: Int,
    val rs232: Rs232,
    val stopMask: Int,
    val handshake: Boolean,
    val baudRates: List<Int>,
) {
    val radioName get() = RadioName.entries.getOrElse(id) { RadioName.UNKNOWN }

    fun supports(kind: TargetKind) = kind == TargetKind.NONE || targetMask and (1 shl kind.ordinal) != 0
}

/** 增益以 0.1 dB 为单位。静音不会覆盖原增益。 */
data class Gain(val rxDb10: Int, val txDb10: Int, val rxMuted: Boolean, val txMuted: Boolean) {
    internal fun valid() = rxDb10 in -900..240 && txDb10 in -900..240
}

enum class KeyboardKey(val usage: Int) {
    OFF(0x00),
    LEFT_CTRL(0xe0), RIGHT_CTRL(0xe4),
    LEFT_ALT(0xe2), RIGHT_ALT(0xe6),
    LEFT_GUI(0xe3), RIGHT_GUI(0xe7),
    F1(0x3a), F2(0x3b), F3(0x3c), F4(0x3d), F5(0x3e), F6(0x3f),
    F7(0x40), F8(0x41), F9(0x42), F10(0x43), F11(0x44), F12(0x45),
    CAPS_LOCK(0x39), INSERT(0x49), DELETE(0x4c), HOME(0x4a), END(0x4d),
    PRINT_SCREEN(0x46), SCROLL_LOCK(0x47), PAUSE(0x48), NUM_LOCK(0x53), MENU(0x65);

    companion object {
        fun fromUsage(usage: Int) = entries.firstOrNull { it.usage == usage }
    }
}

internal fun validUsage(usage: Int) = KeyboardKey.fromUsage(usage) != null

data class KeyBinding(val usb: Mapping, val webSocket: Mapping, val usage: Int, val limitSeconds: Int) {
    val keyboardKey get() = KeyboardKey.fromUsage(usage) ?: KeyboardKey.OFF
    internal fun valid() = limitSeconds in 1..3600 && validUsage(usage)
    internal val enabled get() = usb != Mapping.OFF || webSocket != Mapping.OFF || usage != 0
}

/** 由 [DeviceSnapshot.config] 复制编辑。提交时必须同时保留原快照。 */
data class DeviceConfig(
    val slot: Int,
    val model: Int,
    val a: SerialTarget,
    val b: SerialTarget,
    val ptt: KeyBinding,
    val cw: KeyBinding,
    val keyMode: KeyMode,
    val wpm: Int,
    val swap: Boolean,
    val preset: Preset,
    val adc: Adc,
    val voice: Gain,
    val digital: Gain,
) {
    val gain get() = if (preset == Preset.VOICE) voice else digital

    internal fun rtsMapped(port: Port): Boolean {
        val line = if (port == Port.A) Mapping.A_RTS else Mapping.B_RTS
        return ptt.usb == line || cw.usb == line || ptt.webSocket == line || cw.webSocket == line
    }

    internal fun valid(): Boolean =
        slot in 0..8 && model in 0..31 && wpm in 5..60 && voice.valid() && digital.valid() &&
            ptt.valid() && cw.valid() && (ptt.usage == 0 || ptt.usage != cw.usage) &&
            (ptt.usb == Mapping.OFF || ptt.usb != cw.usb) &&
            (ptt.webSocket == Mapping.OFF || ptt.webSocket != cw.webSocket) &&
            a.valid() && b.valid() && !a.overlaps(b)

    fun isValidFor(profile: RadioModel): Boolean {
        if (!valid() || profile.id != model ||
            !profile.supports(a.kind) || !profile.supports(b.kind) ||
            (ptt.enabled && profile.contacts and PTT == 0) || (cw.enabled && profile.contacts and CW == 0)
        ) return false
        return listOf(ptt.usb, ptt.webSocket, cw.usb, cw.webSocket).all(::supports)
    }

    // NOTE: 键控截获的是来源端的控制线，目标串口无需具备相应的物理引脚。
    internal fun supports(line: Mapping) = when (line) {
        Mapping.OFF -> true
        Mapping.A_DTR, Mapping.A_RTS -> a.kind != TargetKind.NONE
        Mapping.B_DTR, Mapping.B_RTS -> b.kind != TargetKind.NONE
    }
}
