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

enum class ConfigGroup { AUDIO, SERIAL, KEYING, KEYER }
enum class ConfigProblem { TARGET, OVERLAP, LINE, DUPLICATE_LINE, DUPLICATE_KEY, INVALID }

enum class Contact(val bit: Int) {
    PTT(1), CW(2);

    fun ready(status: DeviceStatus) = status.readyKeys and bit != 0
    fun closed(status: DeviceStatus) = status.outputs and bit != 0
    fun timedOut(status: DeviceStatus) = status.timedOut and bit != 0
}

/** 以最近一次回读为基准。切换串口不隐式清除其他字段的键控映射。 */
@ConsistentCopyVisibility
data class ConfigDraft internal constructor(val base: DeviceSnapshot, val config: DeviceConfig = base.config) {
    val model get() = base.currentModel
    val targets get() = TargetKind.entries.filter { model?.supports(it) == true }
    val mappings get() = if (model == null) emptyList() else Mapping.entries.filter(config::supports)
    val keyboardKeys: List<KeyboardKey> get() = KeyboardKey.entries
    val affectsComputer get() = config.a != base.config.a || config.b != base.config.b ||
        config.ptt.usb != base.config.ptt.usb || config.cw.usb != base.config.cw.usb ||
        config.ptt.webSocket != base.config.ptt.webSocket || config.cw.webSocket != base.config.cw.webSocket

    val problem: ConfigProblem? get() = with(config) {
        when {
            !a.valid() || !b.valid() -> ConfigProblem.TARGET
            a.overlaps(b) -> ConfigProblem.OVERLAP
            ptt.usage != 0 && ptt.usage == cw.usage -> ConfigProblem.DUPLICATE_KEY
            (ptt.usb != Mapping.OFF && ptt.usb == cw.usb) ||
                (ptt.webSocket != Mapping.OFF && ptt.webSocket == cw.webSocket) -> ConfigProblem.DUPLICATE_LINE
            listOf(ptt.usb, cw.usb, ptt.webSocket, cw.webSocket).any { it !in mappings } -> ConfigProblem.LINE
            base.currentModel?.let { isValidFor(it) } != true -> ConfigProblem.INVALID
            else -> null
        }
    }

    internal fun samePreset(latest: DeviceSnapshot) =
        config.slot == latest.config.slot && config.model == latest.config.model

    // NOTE: 只覆盖相对基准改过的字段。切换目标类型时，原类型的描述符不再适用。
    internal fun merged(latest: DeviceSnapshot): ConfigDraft {
        require(samePreset(latest))
        if (base.matches(latest)) return this
        fun <T> keep(old: T, edited: T, current: T) = if (old == edited) current else edited
        fun gain(old: Gain, edited: Gain, current: Gain) = Gain(
            keep(old.rxDb10, edited.rxDb10, current.rxDb10),
            keep(old.txDb10, edited.txDb10, current.txDb10),
            keep(old.rxMuted, edited.rxMuted, current.rxMuted),
            keep(old.txMuted, edited.txMuted, current.txMuted),
        )
        fun key(old: KeyBinding, edited: KeyBinding, current: KeyBinding) = KeyBinding(
            keep(old.usb, edited.usb, current.usb),
            keep(old.webSocket, edited.webSocket, current.webSocket),
            keep(old.usage, edited.usage, current.usage),
            keep(old.limitSeconds, edited.limitSeconds, current.limitSeconds),
        )
        fun target(before: SerialTarget, local: SerialTarget, remote: SerialTarget) = when {
            before == local -> remote
            before.kind != local.kind || before.kind != remote.kind -> local
            else -> remote.copy(
                hubPort = keep(before.hubPort, local.hubPort, remote.hubPort),
                interfaceNumber = keep(before.interfaceNumber, local.interfaceNumber, remote.interfaceNumber),
                vid = keep(before.vid, local.vid, remote.vid),
                pid = keep(before.pid, local.pid, remote.pid),
            )
        }
        val old = base.config
        val current = latest.config
        return ConfigDraft(latest, current.copy(
            a = target(old.a, config.a, current.a), b = target(old.b, config.b, current.b),
            ptt = key(old.ptt, config.ptt, current.ptt), cw = key(old.cw, config.cw, current.cw),
            voice = gain(old.voice, config.voice, current.voice),
            digital = gain(old.digital, config.digital, current.digital),
            keyMode = keep(old.keyMode, config.keyMode, current.keyMode),
            wpm = keep(old.wpm, config.wpm, current.wpm),
            swap = keep(old.swap, config.swap, current.swap),
            preset = keep(old.preset, config.preset, current.preset),
            adc = keep(old.adc, config.adc, current.adc),
        ))
    }

    fun withAdc(value: Adc) = copy(config = config.copy(adc = value))
    fun withPreset(value: Preset) = copy(config = config.copy(preset = value))
    fun gain(preset: Preset) = if (preset == Preset.VOICE) config.voice else config.digital

    private fun withGain(preset: Preset, gain: Gain) =
        copy(config = if (preset == Preset.VOICE) config.copy(voice = gain) else config.copy(digital = gain))

    fun withDb10(preset: Preset, tx: Boolean, value: Int): ConfigDraft {
        val gain = gain(preset)
        return withGain(preset, if (tx) gain.copy(txDb10 = value) else gain.copy(rxDb10 = value))
    }

    fun withMute(preset: Preset, tx: Boolean, muted: Boolean): ConfigDraft {
        val gain = gain(preset)
        return withGain(preset, if (tx) gain.copy(txMuted = muted) else gain.copy(rxMuted = muted))
    }

    fun target(port: Port) = if (port == Port.A) config.a else config.b

    private fun withTarget(port: Port, target: SerialTarget) =
        copy(config = if (port == Port.A) config.copy(a = target) else config.copy(b = target))

    fun withKind(port: Port, kind: TargetKind): ConfigDraft {
        if (kind == target(port).kind) return this
        val target = when (kind) {
            TargetKind.USB_CP2105 -> SerialTarget(kind, interfaceNumber = port.ordinal, vid = 0x10c4, pid = 0xea70)
            else -> SerialTarget(kind)
        }
        return withTarget(port, target)
    }

    fun withHub(port: Port, value: Int) = withTarget(port, target(port).copy(hubPort = value))
    fun withInterface(port: Port, value: Int) = withTarget(port, target(port).copy(interfaceNumber = value))
    fun withVid(port: Port, value: Int) = withTarget(port, target(port).copy(vid = value))
    fun withPid(port: Port, value: Int) = withTarget(port, target(port).copy(pid = value))

    fun key(contact: Contact) = if (contact == Contact.PTT) config.ptt else config.cw
    fun supports(contact: Contact) = (model?.contacts ?: 0) and contact.bit != 0

    private fun withKey(contact: Contact, key: KeyBinding) =
        copy(config = if (contact == Contact.PTT) config.copy(ptt = key) else config.copy(cw = key))

    fun withMapping(contact: Contact, source: LineSource, line: Mapping): ConfigDraft {
        val key = key(contact)
        return withKey(contact, if (source == LineSource.USB) key.copy(usb = line) else key.copy(webSocket = line))
    }

    fun withUsage(contact: Contact, value: Int) = withKey(contact, key(contact).copy(usage = value))
    fun withLimit(contact: Contact, seconds: Int) = withKey(contact, key(contact).copy(limitSeconds = seconds))
    fun withMode(value: KeyMode) = copy(config = config.copy(keyMode = value))
    fun withSpeed(value: Int) = copy(config = config.copy(wpm = value))
    fun withSwap(value: Boolean) = copy(config = config.copy(swap = value))
}

/** 十六进制输入沿用 USB 描述符的表示法。 */
enum class ConfigNumber(val radix: Int, private val range: IntRange) {
    VID(16, 1..65534), PID(16, 0..65535), INTERFACE(10, 0..255),
    SECONDS(10, 1..3600), WPM(10, 5..60), GAIN(10, -900..240);

    fun format(value: Int): String = when {
        this == GAIN -> (value / 10.0).toString()
        radix == 16 -> value.toString(16).uppercase().padStart(4, '0')
        else -> value.toString()
    }

    fun parse(input: String): Int? {
        val text = input.trim()
        if (this == GAIN) {
            val number = text.replace(',', '.').replace('−', '-')
            if (!Regex("[+-]?[0-9]+([.][0-9])?").matches(number)) return null
            val tenths = if ('.' in number) number.replace(".", "") else number + "0"
            return tenths.toIntOrNull()?.takeIf { it in range }
        }
        val digits = if (radix == 16 && text.startsWith("0x", ignoreCase = true)) text.drop(2) else text
        if (digits.any { it.digitToIntOrNull(radix) == null }) return null
        return digits.toIntOrNull(radix)?.takeIf { it in range }
    }
}
