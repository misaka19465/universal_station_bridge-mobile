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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** 一个接口盒共用一个会话。连接和恢复进度由 [state] 发布，销毁持有者时调用 [close]。 */
class DeviceSession internal constructor(
    private val transport: Transport,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    constructor() : this(WebSocketTransport("ws://192.168.4.1:80"))

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutableState = MutableStateFlow(SessionState())
    private val audio = MutableSharedFlow<AudioBlock>(extraBufferCapacity = 25, onBufferOverflow = BufferOverflow.DROP_OLDEST)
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
                mutableState.value = SessionState()
                return@collectLatest
            }
            mutableState.value = SessionState(connection = Connection.CONNECTING)
            // NOTE: 固件异步释放独占连接，立即重新握手可能收到旧连接的 409 或断连。
            lastClose?.let { delay(100 - it.elapsedNow().inWholeMilliseconds) }
            val device = LiveDevice(transport, mutableState, audio, serial, streams)
            active.value = Active(request.attempt, device)
            try {
                device.run()
            } finally {
                active.value = null
                lastClose = TimeSource.Monotonic.markNow()
            }
        }
    }.also { it.invokeOnCompletion { transport.close() } }

    /** 四个端点均建立后才可提交操作。自动恢复耗尽后可再次显式连接。 */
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
            it.copy(modelChange = ModelChange.APPLYING)
        }
        scope.launch {
            val result = try {
                selectModel(base, model)
                ModelChange.IDLE
            } catch (error: BridgeException) {
                when {
                    error.code == ResultCode.STALE -> ModelChange.STALE
                    error.failure == Failure.REJECTED -> ModelChange.REJECTED
                    else -> ModelChange.UNCONFIRMED
                }
            }
            mutableState.update {
                if (active.value === owner) it.copy(modelChange = result) else it
            }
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

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun setCoding(port: Port, coding: LineCoding) = device().serial(port).coding(coding)

    @Throws(BridgeException::class, CancellationException::class)
    suspend fun setSignals(port: Port, value: Int) = device().serial(port).signals(value)

    /** 成功时返回确认提交长度。失败见 [BridgeException.confirmedBytes]，不得据此推断电台已执行。 */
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
