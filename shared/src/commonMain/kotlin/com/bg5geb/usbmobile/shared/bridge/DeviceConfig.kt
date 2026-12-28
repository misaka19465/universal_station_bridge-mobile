package com.bg5geb.usbmobile.shared.bridge

enum class Port { A, B }
enum class Writer { USB, WEBSOCKET }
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

    internal fun handshake(model: RadioModel) = when (kind) {
        TargetKind.RS232 -> true
        TargetKind.SLOT_UART -> model.handshake
        TargetKind.USB_CP2105 -> interfaceNumber == 0
        else -> false
    }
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

data class Routing(val target: SerialTarget, val writer: Writer) {
    internal fun valid() = target.valid() && (target.kind != TargetKind.NONE || writer == Writer.USB)
}

/** 增益以 0.1 dB 为单位。静音不会覆盖原增益。 */
data class Gain(val rxDb10: Int, val txDb10: Int, val rxMuted: Boolean, val txMuted: Boolean) {
    internal fun valid() = rxDb10 in -900..240 && txDb10 in -900..240
}

internal fun validUsage(usage: Int) = usage == 0 || usage in 4..0x65 || usage in 0xe0..0xe7

data class KeyBinding(val usb: Mapping, val webSocket: Mapping, val usage: Int, val limitSeconds: Int) {
    internal fun valid() = limitSeconds in 1..3600 && validUsage(usage)
    internal val enabled get() = usb != Mapping.OFF || webSocket != Mapping.OFF || usage != 0
}

/** 由 [DeviceSnapshot.config] 复制编辑。提交时必须同时保留原快照。 */
data class DeviceConfig(
    val slot: Int,
    val model: Int,
    val a: Routing,
    val b: Routing,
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

    internal fun valid(): Boolean =
        slot in 0..8 && model in 0..31 && wpm in 5..60 && voice.valid() && digital.valid() &&
            ptt.valid() && cw.valid() && (ptt.usage == 0 || ptt.usage != cw.usage) &&
            (ptt.usb == Mapping.OFF || ptt.usb != cw.usb) &&
            (ptt.webSocket == Mapping.OFF || ptt.webSocket != cw.webSocket) &&
            a.valid() && b.valid() && !a.target.overlaps(b.target)

    fun isValidFor(profile: RadioModel): Boolean {
        if (!valid() || profile.id != model ||
            !profile.supports(a.target.kind) || !profile.supports(b.target.kind) ||
            (ptt.enabled && profile.contacts and PTT == 0) || (cw.enabled && profile.contacts and CW == 0)
        ) return false
        return listOf(ptt.usb, ptt.webSocket, cw.usb, cw.webSocket).all { supports(it, profile) }
    }

    // NOTE: 固件允许盒内 DTR 键控，即使物理串口没有 DTR 引脚。
    internal fun supports(line: Mapping, profile: RadioModel) = when (line) {
        Mapping.OFF -> true
        Mapping.A_DTR -> a.target.kind != TargetKind.NONE
        Mapping.A_RTS -> a.target.kind != TargetKind.NONE && !a.target.handshake(profile)
        Mapping.B_DTR -> b.target.kind != TargetKind.NONE
        Mapping.B_RTS -> b.target.kind != TargetKind.NONE && !b.target.handshake(profile)
    }
}
