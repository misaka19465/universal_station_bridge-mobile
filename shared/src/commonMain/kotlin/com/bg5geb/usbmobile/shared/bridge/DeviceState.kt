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

const val PTT = 1
const val CW = 2

/** 固件结果码按协议顺序排列。 */
enum class ResultCode { OK, INVALID, UNSUPPORTED, STALE, DENIED, NOT_READY, BUSY, SESSION, SEQUENCE }

enum class Failure {
    OCCUPIED, UNREACHABLE, DISCONNECTED, TIMEOUT, MALFORMED, REJECTED,
    INTERRUPTED, CLOCK_CHANGED, OVERFLOW, DEVICE_CHANGED, DEVICE_INFO_UNAVAILABLE,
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

/** 控制请求的确认结果。预设的异步保存结果由 [DeviceStatus.storage] 单独报告。 */
enum class ChangeState { IDLE, APPLYING, STALE, REJECTED, UNCONFIRMED }
enum class Storage { SAVED, SAVING, FAILED }

/** 同一存储错误会随每次轮询返回。只在新失败或操作者再次尝试时通知一次。 */
class SaveNotice internal constructor(
    val storageFailed: Boolean = false,
    val problem: ConfigProblem? = null,
    val change: ChangeState = ChangeState.IDLE,
)

data class PortStatus(
    val target: SerialTarget,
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

    val settings get() = ConfigDraft(this)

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

/** [snapshot] 为空时不得推断触点已释放。 */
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
    val modelChange: ChangeState = ChangeState.IDLE,
    val draft: ConfigDraft? = null,
    val configChange: ChangeState = ChangeState.IDLE,
    val saveNotice: SaveNotice? = null,
    val deviceInfo: DeviceInfo? = null,
    val failure: Failure? = null,
) {
    /** 静音和全零样本仍是接收中的音频流。仅确认 RX 方向、尚未收到样本时不计入。 */
    val receivingAudio get() = audio.connection == Connection.CONNECTED && direction == Direction.RX &&
        (reception == Reception.RECEIVING || reception == Reception.MUTED || reception == Reception.SILENT)

    val outputs: Int? get() = snapshot?.status?.outputs
    val canConnect get() = connection == Connection.CLOSED || connection == Connection.FAILED
    val saving get() = configChange == ChangeState.APPLYING
    val showSaveActions get() = saving || draft != null || canRetrySave
    private val canChange get() = connection == Connection.CONNECTED && control.connection == Connection.CONNECTED &&
        modelChange != ChangeState.APPLYING && !saving && snapshot?.status?.storage != Storage.SAVING
    val canChooseModel get() = canChange && draft == null && snapshot?.presetState?.selectable == true
    val canEdit get() = canChange && snapshot?.presetState == PresetState.SELECTED &&
        draft?.let { it.base.connection === snapshot.connection && it.samePreset(snapshot) } != false
    val settings get() = snapshot?.let { latest ->
        draft?.takeIf { it.base.connection === latest.connection && it.samePreset(latest) } ?: latest.settings
    }
    val canApply get() = canEdit && draft != null && draft.problem == null
    val canRetrySave get() = canEdit && draft == null && snapshot?.status?.storage == Storage.FAILED
    val occupied get() = listOf(control, audio, a, b).any { it.failure == Failure.OCCUPIED }
}

// NOTE: 提交期间保留原修改，直到异步存储结束。换子板或机型时暂存修改，不能套用到其他接线。
// NOTE: 控制连接变化后可能已切到另一台 USB，必须丢弃旧草稿。
internal fun SessionState.syncEdits(): SessionState {
    val latest = snapshot ?: return this
    val local = draft ?: return this
    if (configChange == ChangeState.APPLYING) return this
    if (local.base.connection !== latest.connection) return copy(draft = null)
    if (!local.samePreset(latest)) return this
    if (configChange == ChangeState.UNCONFIRMED && latest.status.storage == Storage.SAVING) return this
    val merged = local.merged(latest)
    val pending = merged.takeIf { it.config != latest.config || latest.status.storage == Storage.FAILED }
    if (configChange == ChangeState.UNCONFIRMED && pending == null && latest.status.storage == Storage.SAVED) {
        return copy(draft = null, configChange = ChangeState.IDLE,
            saveNotice = saveNotice?.takeUnless { it.change == ChangeState.UNCONFIRMED })
    }
    return if (pending === draft) this else copy(draft = pending)
}

// NOTE: 断连或进入新会话后清空草稿，避免旧连接的未保存修改串写到另一台 USB。
internal fun SessionState.reset(connection: Connection = Connection.CLOSED) = SessionState(
    connection = connection,
    configChange = if (configChange == ChangeState.APPLYING) ChangeState.UNCONFIRMED else ChangeState.IDLE,
    saveNotice = when {
        connection == Connection.CONNECTING -> null
        configChange == ChangeState.APPLYING -> SaveNotice(change = ChangeState.UNCONFIRMED)
        else -> saveNotice
    },
)

internal fun SessionState.withEndpoint(id: Endpoint, value: EndpointState): SessionState {
    val changed = when (id) {
        Endpoint.CONTROL -> copy(control = value)
        Endpoint.AUDIO -> copy(audio = value)
        Endpoint.A -> copy(a = value)
        Endpoint.B -> copy(b = value)
    }
    val connections = listOf(changed.control, changed.audio, changed.a, changed.b)
    val failed = connections.firstOrNull { it.connection == Connection.FAILED }
    val status = when {
        failed != null -> Connection.FAILED
        connections.any { it.connection == Connection.RETRYING } -> Connection.RETRYING
        connections.all { it.connection == Connection.CONNECTED } -> Connection.CONNECTED
        else -> Connection.CONNECTING
    }
    return changed.copy(connection = status, failure = failed?.failure)
}
