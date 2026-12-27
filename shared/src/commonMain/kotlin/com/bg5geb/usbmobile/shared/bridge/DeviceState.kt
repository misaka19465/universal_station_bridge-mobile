package com.bg5geb.usbmobile.shared.bridge

const val PTT = 1
const val CW = 2

/** 固件结果码按协议顺序排列。 */
enum class ResultCode { OK, INVALID, UNSUPPORTED, STALE, DENIED, NOT_READY, BUSY, SESSION, SEQUENCE }

enum class Failure {
    OCCUPIED, UNREACHABLE, DISCONNECTED, TIMEOUT, MALFORMED, REJECTED,
    INTERRUPTED, CLOCK_CHANGED, OVERFLOW,
}

/** [confirmedBytes] 仅在收到 write 回执时有效。缺少回执时无法推断已执行的长度。 */
class BridgeException internal constructor(
    val failure: Failure,
    val code: ResultCode? = null,
    val confirmedBytes: Int? = null,
    cause: Throwable? = null,
) : Exception(code?.name ?: failure.name, cause)

internal fun reject(code: ResultCode): Nothing = throw BridgeException(Failure.REJECTED, code)
internal fun expectFrame(valid: Boolean) {
    if (!valid) throw BridgeException(Failure.MALFORMED)
}

enum class Storage { SAVED, SAVING, FAILED }

data class PortStatus(
    val routing: Routing,
    val ready: Boolean,
    val overflow: Long,
    val capabilities: Int,
    val error: ResultCode,
)

data class Meters(
    val adc: Adc,
    val rxPeakDb10: Int?,
    val txPeakDb10: Int?,
    val rxClips: Long,
    val txClips: Long,
)

data class DeviceStatus(
    val slot: Int,
    val model: Int,
    val flags: Int,
    val modelMask: Long,
    val readyKeys: Int,
    val outputs: Int,
    val timedOut: Int,
    val a: PortStatus,
    val b: PortStatus,
    val meters: Meters,
    val storageCode: Long,
) {
    val board get() = Daughterboard.fromSlot(slot)
    val txDisabled get() = flags and 1 != 0
    val webSocketActive get() = flags and 2 != 0
    val usbConnected get() = flags and 4 != 0
    val keyPlugged get() = flags and 8 != 0
    val vbusStable get() = flags and 16 != 0
    val playingTx get() = flags and 32 != 0
    val slotFault get() = flags and 64 != 0
    val audioActive get() = flags and 128 != 0
    val storage get() = when (storageCode) {
        0L -> Storage.SAVED
        0x10cL -> Storage.SAVING
        else -> Storage.FAILED
    }
    val storageHex get() = storageCode.toString(16).uppercase()

    fun port(port: Port) = if (port == Port.A) a else b
}

/** 同一连接、同一代次的状态、完整配置和可选机型。epoch 是固件的无符号 32 位值。 */
@ConsistentCopyVisibility
data class DeviceSnapshot internal constructor(
    internal val connection: Any,
    val epoch: Long,
    val status: DeviceStatus,
    val config: DeviceConfig,
    val models: List<RadioModel>,
) {
    val currentModel get() = models.firstOrNull { it.id == status.model }
    val presetState get() = when {
        status.board == Daughterboard.UNSTABLE -> PresetState.UNSTABLE
        status.board == Daughterboard.INVALID -> PresetState.INVALID
        status.slotFault -> PresetState.FAULT
        models.isEmpty() -> PresetState.UNAVAILABLE
        status.model != 0 -> PresetState.SELECTED
        status.board == Daughterboard.EMPTY -> PresetState.OPTIONAL
        else -> PresetState.REQUIRED
    }

    internal fun matches(other: DeviceSnapshot) =
        connection === other.connection && epoch == other.epoch && config == other.config &&
            models == other.models && status.slotFault == other.status.slotFault
}

enum class Connection { CLOSED, CONNECTING, CONNECTED, RETRYING, FAILED }
enum class Direction { OFF, RX, TX }
enum class Reception { IDLE, WAITING, RECEIVING, MUTED, SILENT }

data class EndpointState(
    val connection: Connection = Connection.CLOSED,
    val failure: Failure? = null,
    val code: ResultCode? = null,
)

/** [snapshot] 为空时不得推断当前禁发状态或触点已释放。 */
data class SessionState(
    val connection: Connection = Connection.CLOSED,
    val control: EndpointState = EndpointState(),
    val audio: EndpointState = EndpointState(),
    val a: EndpointState = EndpointState(),
    val b: EndpointState = EndpointState(),
    val snapshot: DeviceSnapshot? = null,
    val direction: Direction = Direction.OFF,
    val reception: Reception = Reception.IDLE,
    val transmitting: Boolean = false,
    val modelChange: ModelChange = ModelChange.IDLE,
) {
    /** 静音和全零样本仍是接收中的音频流。仅确认 RX 方向、尚未收到样本时不计入。 */
    val receivingAudio get() = audio.connection == Connection.CONNECTED && direction == Direction.RX &&
        (reception == Reception.RECEIVING || reception == Reception.MUTED || reception == Reception.SILENT)

    val outputs: Int? get() = snapshot?.status?.outputs
    val canConnect get() = connection == Connection.CLOSED || connection == Connection.FAILED
    val canChooseModel get() = connection == Connection.CONNECTED && modelChange != ModelChange.APPLYING &&
        snapshot?.presetState?.selectable == true
    val occupied get() = listOf(control, audio, a, b).any { it.failure == Failure.OCCUPIED }
}

internal fun SessionState.withEndpoint(id: Endpoint, value: EndpointState): SessionState {
    val changed = when (id) {
        Endpoint.CONTROL -> copy(control = value)
        Endpoint.AUDIO -> copy(audio = value)
        Endpoint.A -> copy(a = value)
        Endpoint.B -> copy(b = value)
    }
    val connections = listOf(changed.control, changed.audio, changed.a, changed.b)
    val status = when {
        connections.any { it.connection == Connection.FAILED } -> Connection.FAILED
        connections.any { it.connection == Connection.RETRYING } -> Connection.RETRYING
        connections.all { it.connection == Connection.CONNECTED } -> Connection.CONNECTED
        else -> Connection.CONNECTING
    }
    return changed.copy(connection = status)
}
