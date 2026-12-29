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
import kotlin.time.Clock
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** 一个接口盒共用一个会话。连接和恢复进度由 [state] 发布，销毁持有者时调用 [close]。 */
class DeviceSession internal constructor(
    private val transport: Transport,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    constructor() : this(WebSocketTransport("ws://192.168.4.1:80"))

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

    private data class Demand(val requested: Boolean = false, val foreground: Boolean = true, val attempt: Long = 0)
    private class Active(val attempt: Long, val device: LiveDevice)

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
            val device = LiveDevice(transport, mutableState, audio, serial, streams, clock, timeSource)
            active.value = Active(request.attempt, device)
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
            else it.copy(requested = true, attempt = it.attempt + 1)
        }
    }

    fun disconnect() {
        demand.update { it.copy(requested = false) }
    }

    /** 挂起时放弃旧请求，回到前台仅重建先前主动连接的会话。 */
    fun setForeground(foreground: Boolean) {
        demand.update {
            // NOTE: 快速切回前台时 StateFlow 可能合并两次更新，代次变化仍须让旧连接和暂存失效。
            if (it.foreground == foreground) it else it.copy(
                foreground = foreground,
                requested = it.requested && state.value.connection != Connection.FAILED,
                attempt = it.attempt + 1,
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
                    state.first {
                        val latest = it.snapshot
                        latest == null || latest.connection !== applied.connection ||
                            !edits.samePreset(latest) || latest.status.storage != Storage.SAVING
                    }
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

    /** 启用和禁用全局禁发均立即执行，禁用只作用于点击时的连接和预设。 */
    fun inhibitTx() = changeInhibit(null)

    fun confirmTxAllowed(base: DeviceSnapshot) = changeInhibit(base)

    private fun changeInhibit(base: DeviceSnapshot?) {
        val owner = active.value ?: return
        mutableState.update {
            if (active.value !== owner || it.control.connection != Connection.CONNECTED ||
                it.connection == Connection.CONNECTING || it.txChange == ChangeState.APPLYING || it.snapshot == null
            ) return
            if (base != null && !it.canEnableTx) return
            it.copy(txChange = ChangeState.APPLYING)
        }
        scope.launch {
            val result = changeResult {
                if (device() !== owner.device) reject(ResultCode.STALE)
                if (base == null) {
                    owner.device.audio.interrupt()
                    owner.device.control.disable(null)
                } else owner.device.control.disable(base)
            }
            mutableState.update {
                if (active.value === owner && it.txChange == ChangeState.APPLYING) it.copy(txChange = result) else it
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
    suspend fun disableTx(): DeviceSnapshot {
        val device = device()
        device.audio.interrupt()
        return device.control.disable(null)
    }

    /** 仅供操作者已单独确认解除禁发时调用。 */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun confirmEnableTx(base: DeviceSnapshot) = device().control.disable(base)

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun lines(port: Port) = device().serial(port).lines()

    /** 与电脑 USB接口共用线路编码。两端都可修改，实际生效的设置可通过 [lines] 查询。 */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun setCoding(port: Port, coding: LineCoding) = device().serial(port).coding(coding)

    /** 更新 WebSocket 的 DTR（位值 1）和 RTS（位值 2）。传 0 只撤销本端请求。 */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun setSignals(port: Port, value: Int) = device().serial(port).signals(value)

    /**
     * 与电脑 USB接口共用发送队列，长消息可能与另一端的数据交错。两端都能收到电台的应答。
     * 成功时返回确认提交长度。失败见 [BridgeException.confirmedBytes]，不得据此推断电台已执行。
     */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun write(port: Port, data: ByteArray) = device().serial(port).write(data)

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun setReceiving(enabled: Boolean) = device().audio.setReceiving(enabled)

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun audioDirection() = device().audio.query()

    /** 模式已核实频率后提交完整的 48 kHz 单声道波形。返回前释放手机 PTT 并恢复 RX。 */
    @Throws(BridgeException::class, CancellationException::class)
    suspend fun transmit(base: DeviceSnapshot, samples: ShortArray) = device().audio.transmit(base, samples)

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun stopTransmission() {
        active.value?.device?.audio?.stop()
    }
}

class Subscription internal constructor(private val job: Job) {
    fun cancel() = job.cancel()
}
