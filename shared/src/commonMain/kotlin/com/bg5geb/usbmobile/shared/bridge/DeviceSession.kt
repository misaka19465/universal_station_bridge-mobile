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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val STORAGE_CONFIRM_TIMEOUT_MS = 10_000L

/** 一个接口盒共用一个会话。连接和恢复进度由 [state] 发布，销毁持有者时调用 [close]。 */
class DeviceSession internal constructor(
    private val transport: Transport,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    clock: (() -> Long)? = null,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    constructor() : this(BridgeTransport("192.168.4.1:80"))

    private val utcNanos: () -> Long = if (clock == null) {
        { Clock.System.now().let { it.epochSeconds * 1_000_000_000 + it.nanosecondsOfSecond } }
    } else {
        { clock() * 1_000_000 }
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutableState = MutableStateFlow(SessionState())
    private val audio = MutableSharedFlow<AudioBlock>(extraBufferCapacity = 100, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val serial = MutableSharedFlow<SerialChunk>(extraBufferCapacity = 128)
    private val streams = MutableStateFlow(0L)
    private val demand = MutableStateFlow(Demand())
    private val active = MutableStateFlow<Active?>(null)

    val state = mutableState.asStateFlow()
    val pcm = audio.asSharedFlow()
    val serialData = serial.asSharedFlow()
    val currentState get() = state.value

    private data class Demand(
        val requested: Boolean = false,
        val foreground: Boolean = true,
        val attempt: Long = 0,
        val resumeMac: String? = null,
    )
    private class Active(val attempt: Long, val device: LiveDevice, val apMac: String)

    private val runner = scope.launch {
        var lastClose: TimeMark? = null
        demand.collectLatest { request ->
            if (!request.requested || !request.foreground) {
                mutableState.update { it.reset() }
                return@collectLatest
            }
            mutableState.update { it.reset(Connection.CONNECTING) }
            // NOTE: 固件异步释放独占连接，立即重新握手可能收到旧连接的 409 或断连。
            lastClose?.let { delay(100 - it.elapsedNow().inWholeMilliseconds) }
            val info = try {
                transport.identify(request.resumeMac)
            } catch (error: BridgeException) {
                mutableState.update { it.reset(Connection.FAILED).copy(failure = error.failure) }
                return@collectLatest
            }
            val device = LiveDevice(transport, info.apMac, mutableState, audio, serial, streams, utcNanos, timeSource)
            active.value = Active(request.attempt, device, info.apMac)
            try {
                device.run()
            } finally {
                active.value = null
                lastClose = timeSource.markNow()
            }
        }
    }.also { it.invokeOnCompletion { transport.close() } }

    fun connect() {
        demand.update {
            if (it.requested && state.value.connection != Connection.FAILED) it
            else it.copy(requested = true, attempt = it.attempt + 1, resumeMac = null)
        }
    }

    fun disconnect() {
        demand.update { it.copy(requested = false, resumeMac = null) }
    }

    /** 挂起时放弃旧请求，回到前台仅重建先前主动连接的会话。 */
    fun setForeground(foreground: Boolean) {
        demand.update {
            // NOTE: 快速切回前台时 StateFlow 可能合并两次更新，代次变化仍须让旧连接和暂存失效。
            if (it.foreground == foreground) return@update it
            val mac = it.resumeMac ?: active.value?.takeIf { owner -> owner.attempt == it.attempt }?.apMac
            // NOTE: 首次查询未完成时还没有可核对的地址，离开前台就取消自动恢复。
            val requested = it.requested && state.value.connection != Connection.FAILED && (foreground || mac != null)
            it.copy(
                foreground = foreground,
                requested = requested,
                attempt = it.attempt + 1,
                resumeMac = mac.takeIf { requested },
            )
        }
    }

    /** 在主线程向原生界面交付状态，停止观察时调用 [Subscription.cancel]。 */
    fun observe(observer: (SessionState) -> Unit): Subscription =
        Subscription(scope.launch(Dispatchers.Main.immediate) { state.collect(observer) })

    fun close() = scope.cancel()

    internal suspend fun awaitClosed() = runner.join()

    private fun device(): LiveDevice {
        val requested = demand.value
        if (!requested.requested || !requested.foreground ||
            state.value.connection !in listOf(Connection.CONNECTED, Connection.RETRYING)
        ) throw BridgeException(Failure.DISCONNECTED)
        return active.value?.takeIf { it.attempt == requested.attempt }?.device
            ?: throw BridgeException(Failure.DISCONNECTED)
    }

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun refresh() = device().control.refresh()

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun applyConfig(base: DeviceSnapshot, config: DeviceConfig): DeviceSnapshot {
        val device = device()
        device.audio.stop()
        return device.control.apply(base, config)
    }

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun selectModel(base: DeviceSnapshot, model: Int): DeviceSnapshot {
        val device = device()
        device.control.checkBase(base)
        if (!base.presetState.selectable) reject(ResultCode.NOT_READY)
        if (base.models.none { it.id == model }) reject(ResultCode.UNSUPPORTED)
        if (model == base.status.model) return base
        device.audio.stop()
        return device.control.select(base, model)
    }

    /** 提交操作者确认时的原始快照。切栏不取消已提交的选型，结果通过 [SessionState.modelChange] 发布。 */
    fun confirmModel(base: DeviceSnapshot, model: Int) {
        val owner = active.value ?: return
        if (model == base.status.model) return
        mutableState.update {
            if (active.value !== owner || !it.canChooseModel) return
            it.copy(modelChange = ChangeState.APPLYING)
        }
        scope.launch {
            val result = changeResult { selectModel(base, model) }
            mutableState.update {
                if (active.value === owner) it.copy(modelChange = result) else it
            }
        }
    }

    /** 编辑不写设备。界面响应与轮询交错时，使用最新回读补齐未改字段。 */
    fun editConfig(draft: ConfigDraft) {
        mutableState.update {
            val latest = it.snapshot ?: return
            if (!it.canEdit || latest.connection !== draft.base.connection || !draft.samePreset(latest)) return
            val edited = draft.merged(latest).takeIf { d -> d.config != latest.config }
            it.copy(draft = edited, configChange = ChangeState.IDLE)
        }
    }

    fun discardConfig(draft: ConfigDraft) {
        mutableState.update {
            if (it.draft != draft || it.configChange == ChangeState.APPLYING) return
            it.copy(draft = null, configChange = ChangeState.IDLE)
        }
    }

    fun dismissNotice(notice: SaveNotice) {
        mutableState.update { if (it.saveNotice === notice) it.copy(saveNotice = null) else it }
    }

    /** 对同一预设合并未修改的字段，等应用回执和异步存储都成功后再清除编辑。 */
    fun submitConfig(draft: ConfigDraft) {
        val owner = active.value ?: return
        val submitted = mutableState.updateAndGet {
            val latest = it.snapshot ?: return
            if (active.value !== owner || !it.canEdit || latest.connection !== draft.base.connection ||
                !draft.samePreset(latest) || it.draft == null && !it.canRetrySave
            ) return
            val current = it.draft ?: latest.settings
            if (draft.merged(latest).config != current.config) return
            val problem = current.problem
            if (problem != null) return@updateAndGet it.copy(saveNotice = SaveNotice(problem = problem))
            it.copy(configChange = ChangeState.APPLYING, saveNotice = null)
        }
        if (submitted.configChange != ChangeState.APPLYING) return
        val edits = requireNotNull(submitted.settings)
        scope.launch {
            val result = changeResult {
                if (device() !== owner.device) throw BridgeException(Failure.DISCONNECTED)
                owner.device.audio.stop()
                val applied = owner.device.control.submit(edits)
                if (applied.status.storage == Storage.SAVING) {
                    // NOTE: 轮询仍有响应时单次请求不会超时。保留未确认的编辑，由后续状态确认存储结果。
                    withTimeoutOrNull(STORAGE_CONFIRM_TIMEOUT_MS) {
                        state.first {
                            val latest = it.snapshot
                            latest == null || latest.connection !== applied.connection ||
                                !edits.samePreset(latest) || latest.status.storage != Storage.SAVING
                        }
                    } ?: throw BridgeException(Failure.TIMEOUT)
                }
            }
            mutableState.update {
                if (active.value !== owner || it.configChange != ChangeState.APPLYING) return@update it
                val latest = it.snapshot
                val change = when {
                    result != ChangeState.IDLE -> result
                    latest == null || latest.connection !== edits.base.connection -> ChangeState.UNCONFIRMED
                    !edits.samePreset(latest) || edits.merged(latest).config != latest.config -> ChangeState.STALE
                    else -> ChangeState.IDLE
                }
                when {
                    change != ChangeState.IDLE -> it.copy(configChange = change, saveNotice = SaveNotice(change = change)).syncEdits()
                    latest?.status?.storage == Storage.FAILED -> it.copy(
                        configChange = ChangeState.IDLE, saveNotice = SaveNotice(storageFailed = true),
                        // NOTE: 值已生效，重试必须带回读的新代次，丢弃也不能把旧值写回设备。
                        draft = it.draft?.let { latest.settings },
                    )
                    else -> it.copy(configChange = ChangeState.IDLE, draft = null)
                }
            }
        }
    }

    private suspend fun changeResult(block: suspend () -> Unit) = try {
        block()
        ChangeState.IDLE
    } catch (error: BridgeException) {
        when {
            error.code == ResultCode.STALE -> ChangeState.STALE
            error.failure == Failure.REJECTED -> ChangeState.REJECTED
            else -> ChangeState.UNCONFIRMED
        }
    }

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun lines(port: Port) = device().serial(port).lines()

    /** 与电脑 USB接口共用线路编码。两端都可修改，实际生效的设置可通过 [lines] 查询。 */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun setCoding(port: Port, coding: LineCoding) = device().serial(port).coding(coding)

    /** 更新 WebSocket 的 DTR（位值 1）和 RTS（位值 2）。传 0 只撤销本端请求。 */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun setSignals(port: Port, value: Int) = device().serial(port).signals(value)

    internal suspend fun handshakeRts(
        base: DeviceSnapshot,
        port: Port,
        asserted: Boolean,
        valid: (SessionState) -> Boolean,
    ) {
        val device = device()
        device.serial(port).handshakeRts(device.control, base, asserted, valid)
    }

    /**
     * 与电脑 USB接口共用发送队列，长消息可能与另一端的数据交错。两端都能收到电台的应答。
     * 成功时返回确认提交长度。失败见 [BridgeException.confirmedBytes]，不得据此推断电台已执行。
     */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun write(port: Port, data: ByteArray) = device().serial(port).write(data)

    /** 串口排队结束后再次检查频控目标，禁止将旧地址的命令交给新会话。 */
    internal suspend fun writeForRig(port: Port, data: ByteArray, valid: (SessionState) -> Boolean) =
        device().serial(port).write(data, valid)

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun setReceiving(enabled: Boolean) = device().audio.setReceiving(enabled)

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun audioDirection() = device().audio.query()

    /** 模式已核实频率后提交完整的 48 kHz 单声道波形。返回前释放手机 PTT 并恢复 RX。 */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun transmit(base: DeviceSnapshot, samples: ShortArray) = device().audio.transmit(base, samples)

    /**
     * 将 79 个符号的 48 kHz 单声道波形对准指定 UTC 时隙起点后 500 ms。
     * 调用者须核实频率，传入整 15 秒边界和未补前后静音的 606720 个样点。过期会拒绝发送。
     */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun transmitFt8(base: DeviceSnapshot, samples: ShortArray, slotStartUtcMillis: Long) =
        device().audio.transmit(base, samples, slotStartUtcMillis)

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun stopTransmission() {
        active.value?.device?.audio?.stop()
    }
}

class Subscription internal constructor(private val job: Job) {
    fun cancel() = job.cancel()
}
