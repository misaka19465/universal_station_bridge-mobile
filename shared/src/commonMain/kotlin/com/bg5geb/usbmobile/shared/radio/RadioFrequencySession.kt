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

package com.bg5geb.usbmobile.shared.radio

import com.bg5geb.usbmobile.shared.bridge.BridgeException
import com.bg5geb.usbmobile.shared.bridge.ChangeState
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.DeviceSnapshot
import com.bg5geb.usbmobile.shared.bridge.Direction
import com.bg5geb.usbmobile.shared.bridge.LINE_PENDING
import com.bg5geb.usbmobile.shared.bridge.LineCoding
import com.bg5geb.usbmobile.shared.bridge.Lines
import com.bg5geb.usbmobile.shared.bridge.Port
import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.bridge.ResultCode
import com.bg5geb.usbmobile.shared.bridge.SIGNAL_RTS
import com.bg5geb.usbmobile.shared.bridge.SerialChunk
import com.bg5geb.usbmobile.shared.bridge.SerialTarget
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.bridge.Subscription
import com.bg5geb.usbmobile.shared.log.AdifBand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * 电台频率控制与记录会话内核。
 *
 * 挂载在 [DeviceSession] 之上，统一负责：
 * 1. 按当前选定的电台机型自动解析控制串口（兼容 FT-891 双串口、子板串口与自定义改绑 A/B 口）；
 * 2. 经对应串口下发品牌专属频率控制命令（八重洲新/老 CAT、建伍 CAT、艾可慕 CI-V、协谷 COMM）；
 * 3. 定时回读电台实际频率（发射 TX 与切机型期间自动暂停，避免干扰发射与路由重建）；
 * 4. 维护唯一权威的有效频率 [RigFrequencyState.effectiveFreqHz] 及时间线历史 [RigFrequencyState.history]：
 *    - 串口回读有效时忠实反映电台上的真实频率，不受手动选择覆盖；
 *    - 无串口频率控制的机型（如 AUX 通用音频）或串口控制/回读失败时，自动回退为手动选择的频率。
 *
 * NOTE: 解码页、频谱频段上下文与 `QsoDraftBuilder` /
 * `QsoLogSession.checkWorked` 应直接订阅本会话的 [state] 并读取 `effectiveFreqHz` / `effectiveBand`
 * （或按通联开始时刻调用 [frequencyAt]），不要直接使用 `selectedFreqHz`。
 */
class RadioFrequencySession internal constructor(
    private val deviceSession: DeviceSession,
    dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val timeSource: TimeSource = TimeSource.Monotonic,
    initialConfig: RigControlConfig = RigControlConfig.DEFAULT,
) : AutoCloseable {

    constructor(deviceSession: DeviceSession) : this(
        deviceSession = deviceSession,
        dispatcher = Dispatchers.Default.limitedParallelism(1),
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val mutableState = MutableStateFlow(RigFrequencyState())

    val state = mutableState.asStateFlow()
    val currentState: RigFrequencyState get() = state.value

    @Volatile
    private var closed = false

    private var config: RigControlConfig = initialConfig
    private var running = false
    private var foreground = true

    private var collectorsJob: Job? = null
    private var workerJob: Job? = null

    private var lastSessionState: SessionState = deviceSession.currentState
    private var currentRoute: RouteContext? = null
    private var routeGeneration: Long = 0L

    private var codec: RigProtocolCodec? = null
    private var civCandidates: List<Int> = emptyList()
    private var civCandidateIndex: Int = 0
    private var civAddressLocked: Boolean = false
    private var lastSerialStream: Long = -1L

    private var configuredSignature: SerialSetupSignature? = null
    private var activeCoding: LineCoding? = null
    private var assertedRtsPort: Port? = null

    private var rigFreqHz: Long? = null
    private var rigFreqLive: Boolean = false
    private var rigFreqUpdatedAtUtcMillis: Long? = null
    private var selectedFreqHz: Long? = null
    private var activeVfo: ActiveVfo = ActiveVfo.UNKNOWN
    private var consecutivePollFailures: Int = 0
    private var lastControlResult: FrequencyControlResult? = null
    private var lastPollMark: TimeMark? = null
    private var immediatePollRequested: Boolean = false

    private var nextSetRequestId: Long = 0L
    private var pendingSetRequest: PendingSetRequest? = null

    private var nextRecordSeq: Long = 1L
    private val historyRing = ArrayDeque<FrequencyRecord>()

    private var activeReplyChannel: Channel<RigEvent>? = null
    private var awaitingBinaryReadReply: Boolean = false

    private data class RouteContext(
        val connection: Any,
        val slot: Int,
        val modelId: Int,
        val radioName: RadioName,
        val profile: RadioRigProfile,
        val port: Port?,
        val target: SerialTarget?,
    )

    private data class SerialSetupSignature(
        val routeGeneration: Long,
        val baudOverride: Int?,
        val stopOverride: Int?,
        val wantsRtsHandshake: Boolean,
        val autoConfigure: Boolean,
    )

    private data class PendingSetRequest(
        val id: Long,
        val freqHz: Long,
    )

    private sealed interface WorkerAction {
        data object WaitIndefinitely : WorkerAction
        data class WaitForPoll(val delayMillis: Long) : WorkerAction
        data class ExecuteSet(val request: PendingSetRequest) : WorkerAction
        data object ExecutePoll : WorkerAction
    }

    init {
        syncFromDeviceState(deviceSession.currentState, publishInitial = true)
    }

    /** 启动设备状态跟踪、串口响应监听与定时回读（重复调用幂等）。 */
    fun start() {
        if (closed) return
        scope.launch {
            if (closed || running) return@launch
            running = true
            syncFromDeviceState(deviceSession.currentState, publishInitial = false)
            startCollectors()
            ensureWorkerStarted()
            immediatePollRequested = true
            publishState()
            wake.trySend(Unit)
        }
    }

    /** 暂停串口监听与定时回读（取消在途串口操作，保留已手动选择的频率与历史记录）。 */
    fun stop() {
        if (closed) return
        scope.launch {
            if (!running) return@launch
            running = false
            routeGeneration++
            pendingSetRequest = null
            immediatePollRequested = false
            val wasLive = rigFreqLive
            rigFreqLive = false
            consecutivePollFailures = 0
            stopCollectors()
            val activeWorker = workerJob
            workerJob = null
            activeWorker?.cancel()
            releaseAssertedRtsSafely()
            if (wasLive) {
                selectedFreqHz?.let { sel ->
                    val route = currentRoute
                    val src = resolveManualSource(route)
                    recordEffectiveFrequencyIfChanged(
                        freqHz = sel,
                        source = src,
                        radioName = route?.radioName ?: RadioName.UNKNOWN,
                        nowUtcMillis = clock(),
                        reason = if (src == FrequencySource.MANUAL) {
                            FrequencyRecordReason.MANUAL_SELECTED
                        } else {
                            FrequencyRecordReason.FALLBACK_TO_MANUAL
                        },
                    )
                }
            }
            publishState()
        }
    }

    /** 配合应用前后台切换调用；后台时暂停定时回读，返回前台后恢复。 */
    fun setForeground(foreground: Boolean) {
        if (closed) return
        scope.launch {
            if (this@RadioFrequencySession.foreground == foreground) return@launch
            this@RadioFrequencySession.foreground = foreground
            if (foreground && running) {
                immediatePollRequested = true
            }
            publishState()
            wake.trySend(Unit)
        }
    }

    /** 在线更新回读周期、波特率、停止位或 CI-V 地址覆盖配置。 */
    fun updateConfig(nextConfig: RigControlConfig) {
        if (closed) return
        scope.launch {
            applyConfig(nextConfig)
        }
    }

    /**
     * 在线修改自定义 CI-V 电台地址（`0x01..0xDF`）；传 `null` 恢复机型默认地址及协谷自动探测。
     *
     * 供 Android Compose 与 iOS SwiftUI 设置界面直接调用，无需重填其余配置项。
     */
    fun setCivAddressOverride(address: Int?) {
        require(address == null || CivAddress.isValid(address)) { "Invalid CI-V address: $address" }
        if (closed) return
        scope.launch {
            applyConfig(config.copy(civAddressOverride = address))
        }
    }

    /** 在线修改自定义串口波特率；传 `null` 恢复当前已确认编码或机型默认速率。 */
    fun setBaudRateOverride(baudRate: Int?) {
        require(baudRate == null || baudRate > 0) { "Invalid baudRateOverride: $baudRate" }
        if (closed) return
        scope.launch {
            applyConfig(config.copy(baudRateOverride = baudRate))
        }
    }

    /** 在线修改自定义串口停止位（1 或 2）；传 `null` 按固件机型规则自动决定。 */
    fun setStopBitsOverride(stopBits: Int?) {
        require(stopBits == null || stopBits in 1..2) { "Invalid stopBitsOverride: $stopBits" }
        if (closed) return
        scope.launch {
            applyConfig(config.copy(stopBitsOverride = stopBits))
        }
    }

    private fun applyConfig(nextConfig: RigControlConfig) {
        if (config == nextConfig) return
        val old = config
        config = nextConfig
        while (historyRing.size > config.maxHistorySize) {
            historyRing.removeLast()
        }
        val civChanged = old.civAddressOverride != nextConfig.civAddressOverride
        val serialChanged = old.baudRateOverride != nextConfig.baudRateOverride ||
            old.stopBitsOverride != nextConfig.stopBitsOverride ||
            old.autoConfigureSerial != nextConfig.autoConfigureSerial
        val route = currentRoute
        if (civChanged && route != null && route.profile.supportsCivAddress) {
            invalidateControlTarget()
            configureCodecForRoute(route)
            selectedFreqHz?.let {
                recordEffectiveFrequencyIfChanged(it, FrequencySource.MANUAL_FALLBACK, route.radioName,
                    clock(), FrequencyRecordReason.FALLBACK_TO_MANUAL)
            }
        }
        if (serialChanged) {
            configuredSignature = null
        }
        if (civChanged || serialChanged) {
            consecutivePollFailures = 0
            immediatePollRequested = true
        }
        publishState()
        wake.trySend(Unit)
    }

    /**
     * 设置目标工作频率（Hz）。
     *
     * - 无串口频率控制机型（如 AUX 通用音频）：立即更新手动频率与 [RigFrequencyState.effectiveFreqHz]；
     * - 有串口频率控制机型且串口就绪、非发射状态：向对应串口发送调频命令并回读核实；
     *   若电台在线但拒绝/未改频，[RigFrequencyState.effectiveFreqHz] 仍忠实保持电台实测频率；
     *   若离线、串口未就绪或串口通信失败，则回退至手动选择频率。
     */
    fun selectFrequency(freqHz: Long) {
        if (closed || freqHz <= 0L) return
        scope.launch {
            if (closed) return@launch
            onSelectFrequency(freqHz)
        }
    }

    /** 快捷选择一条预设 FT8 频率。 */
    fun selectFt8Frequency(preset: Ft8Frequency) = selectFrequency(preset.freqHz)

    /** 立即触发一次串口频率回读（不影响既有定时周期）。 */
    fun pollNow() {
        if (closed) return
        scope.launch {
            if (!running) return@launch
            immediatePollRequested = true
            wake.trySend(Unit)
        }
    }

    /** 清空内存中的有效频率变化历史记录。 */
    fun clearHistory() {
        if (closed) return
        scope.launch {
            if (historyRing.isNotEmpty()) {
                historyRing.clear()
                publishState()
            }
        }
    }

    /** 查询指定 UTC 时刻正在生效的频率记录（用于通联日志回溯起始频点）。 */
    fun frequencyAt(utcMillis: Long): FrequencyRecord? = currentState.frequencyAt(utcMillis)

    /** 在主线程向原生界面交付频率状态变化，停止观察时调用 [Subscription.cancel]。 */
    fun observe(observer: (RigFrequencyState) -> Unit): Subscription =
        Subscription(scope.launch(Dispatchers.Main.immediate) { state.collect(observer) })

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        wake.close()
    }

    internal suspend fun awaitClosed() {
        scope.coroutineContext[Job]?.join()
    }

    private fun startCollectors() {
        if (collectorsJob != null) return
        collectorsJob = scope.launch {
            launch {
                deviceSession.state.collect { sessionState ->
                    syncFromDeviceState(sessionState, publishInitial = false)
                }
            }
            launch {
                deviceSession.serialData.collect { chunk ->
                    handleSerialChunk(chunk)
                }
            }
        }
    }

    private fun stopCollectors() {
        collectorsJob?.cancel()
        collectorsJob = null
    }

    private fun ensureWorkerStarted() {
        if (workerJob != null) return
        workerJob = scope.launch {
            try {
                while (true) {
                    when (val action = nextWorkerAction()) {
                        WorkerAction.WaitIndefinitely -> if (wake.receiveCatching().isClosed) break
                        is WorkerAction.WaitForPoll -> {
                            val signal = withTimeoutOrNull(action.delayMillis) { wake.receiveCatching() }
                            if (signal != null && signal.isClosed) break
                        }
                        is WorkerAction.ExecuteSet -> try {
                            executeSetFrequency(action.request)
                        } finally {
                            // NOTE: 直到回读结束才解除界面锁定，不能清掉等待期间收到的下一次请求。
                            if (pendingSetRequest?.id == action.request.id) {
                                pendingSetRequest = null
                                publishState()
                            }
                        }
                        WorkerAction.ExecutePoll -> executePollOnce()
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    releaseAssertedRtsSafely()
                }
            }
        }
    }

    private fun nextWorkerAction(): WorkerAction {
        if (!running || !foreground) return WorkerAction.WaitIndefinitely
        val route = currentRoute ?: return WorkerAction.WaitIndefinitely
        if (!canUseSerialNow(lastSessionState, route)) return WorkerAction.WaitIndefinitely

        pendingSetRequest?.let { pending ->
            return WorkerAction.ExecuteSet(pending)
        }
        if (immediatePollRequested) {
            return WorkerAction.ExecutePoll
        }
        val lastPoll = lastPollMark ?: return WorkerAction.ExecutePoll
        val elapsed = lastPoll.elapsedNow().inWholeMilliseconds
        val remaining = config.pollIntervalMillis - elapsed
        return if (remaining <= 0L) WorkerAction.ExecutePoll else WorkerAction.WaitForPoll(remaining)
    }

    private fun onSelectFrequency(freqHz: Long) {
        val now = clock()
        selectedFreqHz = freqHz

        val route = currentRoute
        val sessionState = lastSessionState

        // 1. 当前机型不支持频率控制（如 AUX 通用音频）：直接以手动选择为准。
        if (route != null && !route.profile.supportsFrequencyControl) {
            pendingSetRequest = null
            lastControlResult = FrequencyControlResult(
                requestedFreqHz = freqHz,
                actualRigFreqHz = null,
                outcome = FrequencyControlOutcome.MANUAL_ONLY,
                atUtcMillis = now,
            )
            recordEffectiveFrequencyIfChanged(
                freqHz = freqHz,
                source = FrequencySource.MANUAL,
                radioName = route.radioName,
                nowUtcMillis = now,
                reason = FrequencyRecordReason.MANUAL_SELECTED,
            )
            publishState()
            return
        }

        // 2. 正在发射（含手机音频 TX、电脑 USB 发射音频与任意来源闭合 PTT/CW 触点）：严禁改频，保留实测频率并报告推迟。
        if (isTransmittingNow(sessionState)) {
            pendingSetRequest = null
            lastControlResult = FrequencyControlResult(
                requestedFreqHz = freqHz,
                actualRigFreqHz = if (rigFreqLive) rigFreqHz else null,
                outcome = FrequencyControlOutcome.DEFERRED_TX,
                atUtcMillis = now,
            )
            if (!rigFreqLive) {
                recordEffectiveFrequencyIfChanged(
                    freqHz = freqHz,
                    source = resolveManualSource(route),
                    radioName = route?.radioName ?: RadioName.UNKNOWN,
                    nowUtcMillis = now,
                    reason = FrequencyRecordReason.FALLBACK_TO_MANUAL,
                )
            }
            publishState()
            return
        }

        // 3. 未启动、后台暂停、离线、未就绪或正在切机型：不向串口发令且不滞留到未来重连后意外 QSY；
        //    若当前已无实测频率则回退至手动选择，若仍持有在线实测频率（如短暂后台或切机型中）则保持状态与历史一致。
        if (!running || !foreground || route == null || !canUseSerialNow(sessionState, route)) {
            pendingSetRequest = null
            val manualSource = resolveManualSource(route)
            val outcome = if (manualSource == FrequencySource.MANUAL) {
                FrequencyControlOutcome.MANUAL_ONLY
            } else {
                FrequencyControlOutcome.FALLBACK_MANUAL
            }
            lastControlResult = FrequencyControlResult(
                requestedFreqHz = freqHz,
                actualRigFreqHz = if (rigFreqLive) rigFreqHz else null,
                outcome = outcome,
                atUtcMillis = now,
            )
            if (!rigFreqLive) {
                recordEffectiveFrequencyIfChanged(
                    freqHz = freqHz,
                    source = manualSource,
                    radioName = route?.radioName ?: RadioName.UNKNOWN,
                    nowUtcMillis = now,
                    reason = if (manualSource == FrequencySource.MANUAL) {
                        FrequencyRecordReason.MANUAL_SELECTED
                    } else {
                        FrequencyRecordReason.FALLBACK_TO_MANUAL
                    },
                )
            }
            publishState()
            return
        }

        // 4. 串口可用：排队执行（连续快速选频自动合并为最后一次目标），若当前尚未同步电台频率则先以手动回退展示。
        pendingSetRequest = PendingSetRequest(id = ++nextSetRequestId, freqHz = freqHz)
        if (!rigFreqLive) {
            recordEffectiveFrequencyIfChanged(
                freqHz = freqHz,
                source = FrequencySource.MANUAL_FALLBACK,
                radioName = route.radioName,
                nowUtcMillis = now,
                reason = FrequencyRecordReason.FALLBACK_TO_MANUAL,
            )
        }
        publishState()
        wake.trySend(Unit)
    }

    private fun syncFromDeviceState(sessionState: SessionState, publishInitial: Boolean) {
        val previousState = lastSessionState
        lastSessionState = sessionState
        val snapshot = sessionState.snapshot

        val nextRoute = if (snapshot != null && isDeviceReachable(sessionState)) {
            val profile = RadioRigProfiles.forModel(snapshot.currentModel)
            val port = RadioRigProfiles.resolveControlPort(snapshot, profile)
            val target = port?.let { snapshot.status.port(it).target }
            RouteContext(
                connection = snapshot.connection,
                slot = snapshot.status.slot,
                modelId = snapshot.status.model,
                radioName = profile.radioName,
                profile = profile,
                port = port,
                target = target,
            )
        } else {
            null
        }

        val routeChanged = currentRoute != nextRoute
        if (routeChanged) {
            invalidateControlTarget()
            currentRoute = nextRoute
            activeCoding = null
            lastSerialStream = -1L
            assertedRtsPort = null

            if (nextRoute != null) {
                configureCodecForRoute(nextRoute)
                immediatePollRequested = nextRoute.profile.supportsFrequencyControl
            } else {
                codec = null
                civCandidates = emptyList()
                civCandidateIndex = 0
                civAddressLocked = false
                immediatePollRequested = false
            }

            // 断连或切换至无控制机型时，若已有手动选择频率则记录回退/切换。
            val sel = selectedFreqHz
            if (sel != null) {
                val src = resolveManualSource(nextRoute)
                val reason = if (src == FrequencySource.MANUAL) {
                    FrequencyRecordReason.MANUAL_SELECTED
                } else {
                    FrequencyRecordReason.FALLBACK_TO_MANUAL
                }
                recordEffectiveFrequencyIfChanged(
                    freqHz = sel,
                    source = src,
                    radioName = nextRoute?.radioName ?: RadioName.UNKNOWN,
                    nowUtcMillis = clock(),
                    reason = reason,
                )
            }
        } else if (nextRoute != null && nextRoute.profile.supportsFrequencyControl) {
            // 同一机型与端口下，检查端口就绪、RTS 键控映射切换或 TX 状态切换。
            val wasReady = canUseSerialNow(previousState, nextRoute)
            val nowReady = canUseSerialNow(sessionState, nextRoute)
            val port = nextRoute.port
            val portLost = port == null || !snapshot!!.status.port(port).ready ||
                portEndpointConnection(sessionState, port) != Connection.CONNECTED

            if (portLost) {
                // NOTE: 无论此前是否已同步成功，串口掉线或重插均可能重置编码与握手状态，必须清空配置签名与缓冲。
                val wasLive = rigFreqLive
                if (wasReady || wasLive || activeReplyChannel != null) invalidateControlTarget()
                configuredSignature = null
                activeCoding = null
                assertedRtsPort = null
                pendingSetRequest = null
                codec?.resetBuffer()
                if (wasLive) {
                    selectedFreqHz?.let { sel ->
                        recordEffectiveFrequencyIfChanged(
                            freqHz = sel,
                            source = FrequencySource.MANUAL_FALLBACK,
                            radioName = nextRoute.radioName,
                            nowUtcMillis = clock(),
                            reason = FrequencyRecordReason.FALLBACK_TO_MANUAL,
                        )
                    }
                }
            } else {
                val prevConfig = previousState.snapshot?.config
                val rtsMappedNow = snapshot.config.rtsMapped(port)
                val rtsMappingChanged = prevConfig != null &&
                    prevConfig.rtsMapped(port) != rtsMappedNow
                if (rtsMappingChanged) {
                    routeGeneration++
                    immediatePollRequested = true
                    // NOTE: 固件在 RTS 键控映射变化时会执行 DROP_TX 撤销物理 RTS 输出，需使配置缓存失效以便恢复握手。
                    configuredSignature = null
                    if (rtsMappedNow && assertedRtsPort == port) {
                        assertedRtsPort = null
                    }
                }
            }
            if (!wasReady && nowReady) {
                immediatePollRequested = true
            }
        }

        if (publishInitial || routeChanged || previousState != sessionState) {
            publishState()
            if (running) wake.trySend(Unit)
        }
    }

    // NOTE: 串口路由或 CI-V 目标变化后，旧读数、已编码指令和等待中的应答都属于上一个目标。
    private fun invalidateControlTarget() {
        routeGeneration++
        activeReplyChannel?.close()
        activeReplyChannel = null
        awaitingBinaryReadReply = false
        rigFreqHz = null
        rigFreqLive = false
        rigFreqUpdatedAtUtcMillis = null
        activeVfo = ActiveVfo.UNKNOWN
        consecutivePollFailures = 0
        configuredSignature = null
        pendingSetRequest = null
        lastControlResult = null
        lastPollMark = null
    }

    private fun configureCodecForRoute(route: RouteContext) {
        if (route.profile.protocol == RigProtocolFamily.ICOM_CIV) {
            val override = config.civAddressOverride
            if (override != null) {
                civCandidates = listOf(override and 0xFF)
                civCandidateIndex = 0
                civAddressLocked = true
            } else {
                civCandidates = route.profile.suggestedCivAddresses
                civCandidateIndex = 0
                civAddressLocked = civCandidates.size <= 1
            }
            val targetAddr = civCandidates.getOrNull(civCandidateIndex) ?: return
            val accepted = if (civAddressLocked) emptySet() else civCandidates.toSet()
            codec = RigProtocolCodecs.create(
                profile = route.profile,
                civAddress = targetAddr,
                acceptedCivRigAddresses = accepted,
            )
        } else {
            civCandidates = emptyList()
            civCandidateIndex = 0
            civAddressLocked = false
            codec = RigProtocolCodecs.create(route.profile)
        }
    }

    private fun handleSerialChunk(chunk: SerialChunk) {
        val route = currentRoute ?: return
        val expectedPort = route.port ?: return
        if (chunk.port != expectedPort || lastSessionState.snapshot?.status?.port(expectedPort)?.ready != true ||
            portEndpointConnection(lastSessionState, expectedPort) != Connection.CONNECTED
        ) return
        val activeCodec = codec ?: return

        if (lastSerialStream != -1L && lastSerialStream != chunk.stream) {
            // NOTE: 串口重连或路由重建后流号递增，必须丢弃旧流中未拼完的半帧。
            activeCodec.resetBuffer()
        }
        lastSerialStream = chunk.stream

        val events = activeCodec.parseIncoming(chunk.bytes, awaitingReadReply = awaitingBinaryReadReply)
        if (events.isEmpty()) return

        val waiter = activeReplyChannel
        for (event in events) {
            if (waiter != null) {
                waiter.trySend(event)
            } else if (event is RigEvent.FrequencyReading && activeCodec.supportsPassiveFrequencyUpdates) {
                handlePassiveFrequencyReading(route, event)
            }
        }
    }

    private fun handlePassiveFrequencyReading(route: RouteContext, reading: RigEvent.FrequencyReading) {
        // NOTE: 共享串口场景下电脑可能轮询 FA;，若已知电台在 VFO B 或存储信道，不应被 FA; 覆盖真实频率。
        if (!reading.fromActiveStatus && activeVfo != ActiveVfo.UNKNOWN && activeVfo != reading.activeVfo) {
            return
        }
        maybeLockCivAddress(route, reading.sourceCivAddress)
        applyConfirmedRigReading(
            route = route,
            reading = reading,
            reason = FrequencyRecordReason.RIG_READBACK,
        )
    }

    private suspend fun executePollOnce() {
        immediatePollRequested = false
        val startGen = routeGeneration
        val route = currentRoute ?: return
        val port = route.port ?: return
        val snapshot = lastSessionState.snapshot ?: return
        val activeCodec = codec ?: return
        if (!canProceed(startGen, route)) return

        lastPollMark = timeSource.markNow()

        if (!ensureSerialConfigured(snapshot, port, route, startGen)) {
            if (canProceed(startGen, route)) {
                onPollFailed(route)
            }
            return
        }
        if (!canProceed(startGen, route)) return

        val reading = performReadbackOnce(port, activeCodec, route, startGen)
        if (!running || routeGeneration != startGen) return

        if (reading != null) {
            maybeLockCivAddress(route, reading.sourceCivAddress)
            applyConfirmedRigReading(
                route = route,
                reading = reading,
                reason = FrequencyRecordReason.RIG_READBACK,
            )
        } else if (canProceed(startGen, route)) {
            onPollFailed(route)
        }
    }

    private suspend fun executeSetFrequency(request: PendingSetRequest) {
        val startGen = routeGeneration
        val route = currentRoute ?: return
        val port = route.port ?: return
        val snapshot = lastSessionState.snapshot ?: return
        val activeCodec = codec ?: return
        if (!canProceed(startGen, route)) return

        val now = clock()
        val encoded = activeCodec.encodeSetFrequency(request.freqHz, activeVfo)
        if (encoded == null) {
            lastControlResult = FrequencyControlResult(
                requestedFreqHz = request.freqHz,
                actualRigFreqHz = if (rigFreqLive) rigFreqHz else null,
                outcome = FrequencyControlOutcome.OUT_OF_RANGE,
                atUtcMillis = now,
            )
            if (!rigFreqLive) {
                recordEffectiveFrequencyIfChanged(
                    freqHz = request.freqHz,
                    source = FrequencySource.MANUAL_FALLBACK,
                    radioName = route.radioName,
                    nowUtcMillis = now,
                    reason = FrequencyRecordReason.FALLBACK_TO_MANUAL,
                )
            }
            publishState()
            return
        }

        if (!ensureSerialConfigured(snapshot, port, route, startGen)) {
            if (canProceed(startGen, route)) {
                onSetCommunicationFailed(route, request.freqHz)
            }
            return
        }
        if (!canProceed(startGen, route)) return

        val replyChannel = Channel<RigEvent>(Channel.UNLIMITED)
        activeReplyChannel = replyChannel
        awaitingBinaryReadReply = false
        var explicitlyRejected = false
        var writeOk = false
        try {
            writeOk = writeWithBusyRetry(port, encoded, route, startGen)
            if (routeGeneration != startGen) return
            if (writeOk && activeCodec.expectsWriteAck) {
                val ackEvent = awaitWriteAck(replyChannel, config.commandTimeoutMillis)
                if (routeGeneration != startGen) return
                if (ackEvent is RigEvent.CommandRejected) {
                    explicitlyRejected = true
                    maybeLockCivAddress(route, ackEvent.sourceCivAddress)
                } else if (ackEvent is RigEvent.CommandAck) {
                    maybeLockCivAddress(route, ackEvent.sourceCivAddress)
                }
            } else if (writeOk && config.settleDelayMillis > 0L) {
                // 等待电台切频稳定，同时捕获 ASCII CAT 可能返回的 `?;` 拒绝应答。
                val earlyReject = withTimeoutOrNull(config.settleDelayMillis) {
                    while (true) {
                        val event = replyChannel.receiveCatching().getOrNull() ?: return@withTimeoutOrNull null
                        if (event is RigEvent.CommandRejected) return@withTimeoutOrNull event
                    }
                    @Suppress("UNREACHABLE_CODE")
                    null
                }
                if (earlyReject != null) {
                    explicitlyRejected = true
                }
            }
        } finally {
            if (activeReplyChannel === replyChannel) {
                activeReplyChannel = null
                awaitingBinaryReadReply = false
            }
            replyChannel.close()
        }

        if (!running || routeGeneration != startGen) return
        if (!writeOk) {
            if (canProceed(startGen, route)) {
                // NOTE: 写入结果不明时只回读实际频率，不重放调频命令。
                immediatePollRequested = true
                onSetCommunicationFailed(route, request.freqHz)
            }
            return
        }
        // NOTE: 等待写频确认或稳定期间若进入 TX / 后台 / 切机型 / 端口离线，不得继续发回读命令，待恢复后立刻补读。
        if (!canProceed(startGen, route)) {
            immediatePollRequested = true
            return
        }

        // 写频后始终执行一次回读，以电台真实频率作为最终依据（并核实写频是否生效）。
        val currentCodec = codec ?: return
        lastPollMark = timeSource.markNow()
        val reading = performReadbackOnce(port, currentCodec, route, startGen)
        if (!running || routeGeneration != startGen) return

        if (reading == null) {
            if (canProceed(startGen, route)) {
                onSetCommunicationFailed(route, request.freqHz)
            }
            return
        }

        maybeLockCivAddress(route, reading.sourceCivAddress)
        val matched = abs(reading.freqHz - request.freqHz) <= currentCodec.matchToleranceHz
        val outcome = when {
            explicitlyRejected -> FrequencyControlOutcome.REJECTED_BY_RADIO
            matched -> FrequencyControlOutcome.APPLIED
            else -> FrequencyControlOutcome.READBACK_MISMATCH
        }
        lastControlResult = FrequencyControlResult(
            requestedFreqHz = request.freqHz,
            actualRigFreqHz = reading.freqHz,
            outcome = outcome,
            atUtcMillis = clock(),
        )
        applyConfirmedRigReading(
            route = route,
            reading = reading,
            reason = if (outcome == FrequencyControlOutcome.APPLIED) {
                FrequencyRecordReason.RIG_SET_CONFIRMED
            } else {
                FrequencyRecordReason.RIG_READBACK
            },
        )
    }

    private suspend fun performReadbackOnce(
        port: Port,
        activeCodec: RigProtocolCodec,
        route: RouteContext,
        startGen: Long,
    ): RigEvent.FrequencyReading? {
        val primaryCmd = activeCodec.encodeReadFrequency()
        val primaryResult = queryFrequencyWithCommand(
            port = port,
            activeCodec = activeCodec,
            route = route,
            startGen = startGen,
            command = primaryCmd,
            expectActiveStatus = true,
        )
        if (!running || routeGeneration != startGen) return null
        if (primaryResult is QueryResult.Frequency) return primaryResult.reading

        if (primaryResult is QueryResult.Rejected && canProceed(startGen, route)) {
            val fallbackCmd = activeCodec.encodeFallbackReadFrequency() ?: return null
            val fallbackResult = queryFrequencyWithCommand(
                port = port,
                activeCodec = activeCodec,
                route = route,
                startGen = startGen,
                command = fallbackCmd,
                expectActiveStatus = false,
            )
            if (!running || routeGeneration != startGen) return null
            if (fallbackResult is QueryResult.Frequency) return fallbackResult.reading
        }
        return null
    }

    private sealed interface QueryResult {
        data class Frequency(val reading: RigEvent.FrequencyReading) : QueryResult
        data object Rejected : QueryResult
        data object Failed : QueryResult
    }

    private suspend fun queryFrequencyWithCommand(
        port: Port,
        activeCodec: RigProtocolCodec,
        route: RouteContext,
        startGen: Long,
        command: ByteArray,
        expectActiveStatus: Boolean,
    ): QueryResult {
        val replyChannel = Channel<RigEvent>(Channel.UNLIMITED)
        activeReplyChannel = replyChannel
        if (!activeCodec.supportsPassiveFrequencyUpdates) {
            // NOTE: 定长二进制 CAT（FT-817/857）无帧分隔符，发起读取前必须清空残留字节。
            activeCodec.resetBuffer()
            awaitingBinaryReadReply = true
        }
        return try {
            if (!writeWithBusyRetry(port, command, route, startGen)) {
                return QueryResult.Failed
            }
            withTimeoutOrNull(config.commandTimeoutMillis) {
                while (true) {
                    when (val event = replyChannel.receiveCatching().getOrNull() ?: return@withTimeoutOrNull QueryResult.Failed) {
                        is RigEvent.FrequencyReading -> {
                            // NOTE: 发送 IF; 时只接受当前工作状态应答（fromActiveStatus），避免被共享串口上电脑轮询的 FA; 抢答。
                            if (!expectActiveStatus || event.fromActiveStatus) {
                                return@withTimeoutOrNull QueryResult.Frequency(event)
                            }
                        }
                        is RigEvent.CommandRejected -> return@withTimeoutOrNull QueryResult.Rejected
                        is RigEvent.CommandAck -> Unit
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                QueryResult.Failed
            } ?: QueryResult.Failed
        } finally {
            if (activeReplyChannel === replyChannel) {
                awaitingBinaryReadReply = false
                activeReplyChannel = null
            }
            replyChannel.close()
        }
    }

    private suspend fun awaitWriteAck(
        replyChannel: Channel<RigEvent>,
        timeoutMillis: Long,
    ): RigEvent? = withTimeoutOrNull(timeoutMillis) {
        while (true) {
            val event = replyChannel.receiveCatching().getOrNull() ?: return@withTimeoutOrNull null
            if (event is RigEvent.CommandAck || event is RigEvent.CommandRejected) {
                return@withTimeoutOrNull event
            }
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    private suspend fun ensureSerialConfigured(
        snapshot: DeviceSnapshot,
        port: Port,
        route: RouteContext,
        startGen: Long,
    ): Boolean {
        val portStatus = snapshot.status.port(port)
        val rtsMapped = snapshot.config.rtsMapped(port)
        val wantsRtsHandshake = (portStatus.capabilities and CAP_RTS_HANDSHAKE) != 0 && !rtsMapped
        val signature = SerialSetupSignature(
            routeGeneration = startGen,
            baudOverride = config.baudRateOverride,
            stopOverride = config.stopBitsOverride,
            wantsRtsHandshake = wantsRtsHandshake,
            autoConfigure = config.autoConfigureSerial,
        )
        if (configuredSignature == signature) return true

        val deadline = timeSource.markNow()
        return try {
            var currentLines = deviceSession.lines(port)
            if (!canProceed(startGen, route)) return false
            if ((currentLines.outputs and LINE_PENDING) != 0) {
                currentLines = awaitLinesReady(port, route, startGen, deadline, currentLines) ?: return false
            }

            var effectiveCoding = currentLines.coding
            var linesModified = false
            if (config.autoConfigureSerial) {
                val desired = RadioRigProfiles.resolveDesiredCoding(
                    snapshot = snapshot,
                    port = port,
                    profile = route.profile,
                    baudRateOverride = config.baudRateOverride,
                    stopBitsOverride = config.stopBitsOverride,
                )
                val hasExplicitOverride = config.baudRateOverride != null || config.stopBitsOverride != null
                if (desired != null && (currentLines.coding == null || (hasExplicitOverride && currentLines.coding != desired))) {
                    if (!setCodingWithBusyRetry(port, desired, route, startGen, deadline)) return false
                    effectiveCoding = desired
                    linesModified = true
                }
                // NOTE: 仅在目标支持硬件 RTS/CTS 握手且 RTS 未被任一端映射给 PTT/CW 时置位 RTS，严禁误触发键控。
                // 同时检查 outputs：固件在 RTS 键控映射撤销后会清零物理 RTS 而保留 inputs[WS]，需重新置位以恢复流控。
                val needsRts = wantsRtsHandshake &&
                    ((currentLines.webSocket and SIGNAL_RTS) == 0 || (currentLines.outputs and SIGNAL_RTS) == 0)
                if (needsRts) {
                    if (!assertRtsWithBusyRetry(port, snapshot, route, startGen, deadline)) {
                        return false
                    }
                    assertedRtsPort = port
                    linesModified = true
                }
                if (linesModified) {
                    // NOTE: 隔离 USB（CP2105 / CDC ACM）通过 EP0 异步执行 coding/signals，完成前 LINE_PENDING 置位且 credit 为 0。
                    val confirmed = awaitLinesReady(port, route, startGen, deadline) ?: return false
                    effectiveCoding = confirmed.coding ?: effectiveCoding
                }
            }
            if (!canProceed(startGen, route)) return false
            activeCoding = effectiveCoding
            configuredSignature = signature
            publishState()
            true
        } catch (_: BridgeException) {
            false
        }
    }

    private suspend fun awaitLinesReady(
        port: Port,
        route: RouteContext,
        startGen: Long,
        deadline: TimeMark,
        initial: Lines? = null,
    ): Lines? {
        var current = initial ?: deviceSession.lines(port)
        while ((current.outputs and LINE_PENDING) != 0 || current.credit == 0) {
            if (!canProceed(startGen, route)) return null
            val remaining = config.commandTimeoutMillis - deadline.elapsedNow().inWholeMilliseconds
            if (remaining <= 0L) return null
            delay(minOf(BUSY_RETRY_DELAY_MS, remaining))
            if (!canProceed(startGen, route)) return null
            current = deviceSession.lines(port)
        }
        return if (canProceed(startGen, route)) current else null
    }

    private suspend fun setCodingWithBusyRetry(
        port: Port,
        coding: LineCoding,
        route: RouteContext,
        startGen: Long,
        deadline: TimeMark,
    ): Boolean {
        while (true) {
            if (!canProceed(startGen, route)) return false
            try {
                deviceSession.setCoding(port, coding)
                return true
            } catch (error: BridgeException) {
                if (error.code != ResultCode.BUSY) return false
                val remaining = config.commandTimeoutMillis - deadline.elapsedNow().inWholeMilliseconds
                if (remaining <= 0L) return false
                delay(minOf(BUSY_RETRY_DELAY_MS, remaining))
            }
        }
    }

    private suspend fun assertRtsWithBusyRetry(
        port: Port,
        base: DeviceSnapshot,
        route: RouteContext,
        startGen: Long,
        deadline: TimeMark,
    ): Boolean {
        while (true) {
            if (!canProceed(startGen, route)) return false
            try {
                deviceSession.handshakeRts(base, port, asserted = true) { latest ->
                    canProceed(startGen, route) && canUseSerialNow(latest, route) &&
                        (latest.snapshot?.status?.port(port)?.capabilities ?: 0) and CAP_RTS_HANDSHAKE != 0
                }
                return canProceed(startGen, route)
            } catch (error: BridgeException) {
                if (error.code != ResultCode.BUSY) return false
                val remaining = config.commandTimeoutMillis - deadline.elapsedNow().inWholeMilliseconds
                if (remaining <= 0L) return false
                delay(minOf(BUSY_RETRY_DELAY_MS, remaining))
            }
        }
    }

    private suspend fun writeWithBusyRetry(
        port: Port,
        data: ByteArray,
        route: RouteContext,
        startGen: Long,
    ): Boolean {
        val deadline = timeSource.markNow()
        while (true) {
            if (!canProceed(startGen, route)) return false
            try {
                deviceSession.writeForRig(port, data) { latest ->
                    canProceed(startGen, route) && latest.snapshot?.connection === route.connection &&
                        latest.snapshot.status.port(port).target == route.target && canUseSerialNow(latest, route)
                }
                return true
            } catch (error: BridgeException) {
                // NOTE: 仅在 BUSY 且已确认提交字节数为 0 时安全重试，避免重复执行已部分入队的指令。
                if (error.code != ResultCode.BUSY || error.confirmedBytes != 0) return false
                val remaining = config.commandTimeoutMillis - deadline.elapsedNow().inWholeMilliseconds
                if (remaining <= 0L) return false
                delay(minOf(BUSY_RETRY_DELAY_MS, remaining))
            }
        }
    }

    private suspend fun releaseAssertedRtsSafely() {
        val port = assertedRtsPort ?: return
        assertedRtsPort = null
        val snapshot = deviceSession.currentState.snapshot ?: return
        // 若 RTS 已被映射给键控，不再触碰该控制线，由固件和键控模块独立管理。
        if (snapshot.config.rtsMapped(port)) return
        try {
            withTimeoutOrNull(config.commandTimeoutMillis) {
                if (snapshot.connection !== currentRoute?.connection || snapshot.status.port(port).target != currentRoute?.target) {
                    return@withTimeoutOrNull
                }
                deviceSession.handshakeRts(snapshot, port, asserted = false) { true }
            }
        } catch (_: BridgeException) {
            // 断开或端口未就绪时固件会自动撤销 WebSocket 控制线请求。
        } catch (_: CancellationException) {
            // 忽略取消时的清理中断。
        }
    }

    private fun maybeLockCivAddress(route: RouteContext, sourceCivAddress: Int?) {
        if (route.profile.protocol != RigProtocolFamily.ICOM_CIV) return
        if (sourceCivAddress == null || civAddressLocked) return
        val addr = sourceCivAddress and 0xFF
        if (civCandidates.isNotEmpty() && addr !in civCandidates) return
        civCandidates = listOf(addr)
        civCandidateIndex = 0
        civAddressLocked = true
        val existing = codec
        if (existing is CivProtocolCodec) {
            existing.lockRigAddress(addr)
        } else {
            codec = RigProtocolCodecs.create(
                profile = route.profile,
                civAddress = addr,
            )
        }
    }

    private fun rotateCivCandidateIfApplicable(route: RouteContext) {
        if (route.profile.protocol != RigProtocolFamily.ICOM_CIV) return
        if (civAddressLocked || civCandidates.size <= 1) return
        civCandidateIndex = (civCandidateIndex + 1) % civCandidates.size
        val nextAddr = civCandidates[civCandidateIndex]
        val existing = codec
        if (existing is CivProtocolCodec) {
            existing.selectTargetAddress(nextAddr)
        } else {
            codec = RigProtocolCodecs.create(
                profile = route.profile,
                civAddress = nextAddr,
                acceptedCivRigAddresses = civCandidates.toSet(),
            )
        }
    }

    private fun applyConfirmedRigReading(
        route: RouteContext,
        reading: RigEvent.FrequencyReading,
        reason: FrequencyRecordReason,
    ) {
        val now = clock()
        consecutivePollFailures = 0
        rigFreqHz = reading.freqHz
        rigFreqLive = true
        rigFreqUpdatedAtUtcMillis = now
        if (reading.activeVfo != ActiveVfo.UNKNOWN) {
            activeVfo = reading.activeVfo
        }
        recordEffectiveFrequencyIfChanged(
            freqHz = reading.freqHz,
            source = FrequencySource.RIG,
            radioName = route.radioName,
            nowUtcMillis = now,
            reason = reason,
        )
        publishState()
    }

    private fun onPollFailed(route: RouteContext) {
        consecutivePollFailures++
        rotateCivCandidateIfApplicable(route)
        if (consecutivePollFailures >= config.maxConsecutivePollFailures) {
            rigFreqLive = false
            selectedFreqHz?.let { sel ->
                recordEffectiveFrequencyIfChanged(
                    freqHz = sel,
                    source = FrequencySource.MANUAL_FALLBACK,
                    radioName = route.radioName,
                    nowUtcMillis = clock(),
                    reason = FrequencyRecordReason.FALLBACK_TO_MANUAL,
                )
            }
        }
        publishState()
    }

    private fun onSetCommunicationFailed(route: RouteContext, requestedFreqHz: Long) {
        val now = clock()
        consecutivePollFailures = maxOf(consecutivePollFailures + 1, config.maxConsecutivePollFailures)
        rigFreqLive = false
        rotateCivCandidateIfApplicable(route)
        lastControlResult = FrequencyControlResult(
            requestedFreqHz = requestedFreqHz,
            actualRigFreqHz = null,
            outcome = FrequencyControlOutcome.FALLBACK_MANUAL,
            atUtcMillis = now,
        )
        selectedFreqHz?.let { sel ->
            recordEffectiveFrequencyIfChanged(
                freqHz = sel,
                source = FrequencySource.MANUAL_FALLBACK,
                radioName = route.radioName,
                nowUtcMillis = now,
                reason = FrequencyRecordReason.FALLBACK_TO_MANUAL,
            )
        }
        publishState()
    }

    private fun endEffectiveFrequency(nowUtcMillis: Long) {
        val current = historyRing.firstOrNull() ?: return
        if (current.validUntilUtcMillis == null) {
            historyRing[0] = current.copy(validUntilUtcMillis = nowUtcMillis)
        }
    }

    private fun recordEffectiveFrequencyIfChanged(
        freqHz: Long,
        source: FrequencySource,
        radioName: RadioName,
        nowUtcMillis: Long,
        reason: FrequencyRecordReason,
    ) {
        if (freqHz <= 0L) return
        val latest = historyRing.firstOrNull()
        if (latest != null && latest.validUntilUtcMillis == null &&
            latest.freqHz == freqHz && latest.source == source && latest.radioName == radioName
        ) {
            return
        }
        endEffectiveFrequency(nowUtcMillis)
        historyRing.addFirst(
            FrequencyRecord(
                sequenceId = nextRecordSeq++,
                freqHz = freqHz,
                band = AdifBand.fromFreqHz(freqHz),
                source = source,
                radioName = radioName,
                recordedAtUtcMillis = nowUtcMillis,
                reason = reason,
            )
        )
        while (historyRing.size > config.maxHistorySize) {
            historyRing.removeLast()
        }
    }

    private fun publishState() {
        val route = currentRoute
        val sessionState = lastSessionState
        val snapshot = sessionState.snapshot
        val profile = route?.profile ?: RadioRigProfiles.forName(RadioName.UNKNOWN)

        val status = resolveControlStatus(sessionState, route)
        val effectivePair = resolveEffectiveFrequency(route)
        if (effectivePair.second == FrequencySource.NONE) endEffectiveFrequency(clock())

        val activeCiv = if (profile.supportsCivAddress) {
            civCandidates.getOrNull(civCandidateIndex) ?: config.civAddressOverride ?: profile.defaultCivAddress
        } else {
            null
        }

        mutableState.value = RigFrequencyState(
            active = running,
            canSelectFrequency = running && foreground && route != null && pendingSetRequest == null &&
                sessionState.connection == Connection.CONNECTED && !isTransmittingNow(sessionState) &&
                sessionState.modelChange != ChangeState.APPLYING && !sessionState.saving,
            changingFrequency = pendingSetRequest != null,
            radioName = route?.radioName ?: RadioName.UNKNOWN,
            modelId = route?.modelId ?: 0,
            protocol = profile.protocol,
            supportsFrequencyControl = profile.supportsFrequencyControl,
            controlPort = route?.port,
            activeCoding = activeCoding,
            baudRateOverride = config.baudRateOverride,
            stopBitsOverride = config.stopBitsOverride,
            activeCivAddress = activeCiv,
            defaultCivAddress = profile.defaultCivAddress,
            civAddressOverride = config.civAddressOverride,
            suggestedCivAddresses = profile.suggestedCivAddresses,
            controlStatus = status,
            effectiveFreqHz = effectivePair.first,
            source = effectivePair.second,
            rigFreqHz = rigFreqHz,
            rigFreqUpdatedAtUtcMillis = rigFreqUpdatedAtUtcMillis,
            selectedFreqHz = selectedFreqHz,
            activeVfo = activeVfo,
            consecutivePollFailures = consecutivePollFailures,
            lastControlResult = lastControlResult,
            supportedSegments = profile.supportedSegments,
            availableBaudRates = RadioRigProfiles.availableBaudRates(snapshot, route?.port, profile),
            history = historyRing.toList(),
        )
    }

    private fun resolveControlStatus(sessionState: SessionState, route: RouteContext?): RigControlStatus {
        val snapshot = sessionState.snapshot
        if (route == null || snapshot == null || !isDeviceReachable(sessionState)) {
            return RigControlStatus.DISCONNECTED
        }
        if (!route.profile.supportsFrequencyControl) {
            return RigControlStatus.UNSUPPORTED
        }
        val port = route.port ?: return RigControlStatus.PORT_NOT_READY
        if (!snapshot.status.port(port).ready || portEndpointConnection(sessionState, port) != Connection.CONNECTED) {
            return RigControlStatus.PORT_NOT_READY
        }
        return when {
            rigFreqLive -> RigControlStatus.SYNCED
            consecutivePollFailures >= config.maxConsecutivePollFailures -> RigControlStatus.CONTROL_FAILED
            else -> RigControlStatus.SYNCING
        }
    }

    private fun resolveEffectiveFrequency(route: RouteContext?): Pair<Long?, FrequencySource> {
        val liveRig = rigFreqHz?.takeIf { rigFreqLive }
        if (liveRig != null) {
            return liveRig to FrequencySource.RIG
        }
        val manual = selectedFreqHz
        if (manual != null) {
            return manual to resolveManualSource(route)
        }
        return null to FrequencySource.NONE
    }

    private fun resolveManualSource(route: RouteContext?): FrequencySource = when {
        route != null && !route.profile.supportsFrequencyControl -> FrequencySource.MANUAL
        else -> FrequencySource.MANUAL_FALLBACK
    }

    private fun isDeviceReachable(sessionState: SessionState): Boolean =
        sessionState.connection == Connection.CONNECTED || sessionState.connection == Connection.RETRYING

    private fun isTransmittingNow(sessionState: SessionState): Boolean {
        if (sessionState.transmitting || sessionState.direction == Direction.TX) return true
        val status = sessionState.snapshot?.status ?: return false
        return status.outputs != 0 || status.playingTx
    }

    private fun canProceed(startGen: Long, route: RouteContext): Boolean =
        running && foreground && routeGeneration == startGen && canUseSerialNow(lastSessionState, route)

    private fun canUseSerialNow(sessionState: SessionState, route: RouteContext): Boolean {
        if (!route.profile.supportsFrequencyControl) return false
        val port = route.port ?: return false
        val snapshot = sessionState.snapshot ?: return false
        if (!isDeviceReachable(sessionState)) return false
        if (sessionState.modelChange == ChangeState.APPLYING || sessionState.configChange == ChangeState.APPLYING) return false
        if (isTransmittingNow(sessionState)) return false
        if (!snapshot.status.port(port).ready) return false
        return portEndpointConnection(sessionState, port) == Connection.CONNECTED
    }

    private fun portEndpointConnection(sessionState: SessionState, port: Port): Connection =
        if (port == Port.A) sessionState.a.connection else sessionState.b.connection

    private companion object {
        const val CAP_RTS_HANDSHAKE = 4
        const val BUSY_RETRY_DELAY_MS = 20L
    }
}
