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

package com.bg5geb.usbmobile.shared.reception

import com.bg5geb.usbmobile.shared.DigitalMode
import com.bg5geb.usbmobile.shared.bridge.AudioBlock
import com.bg5geb.usbmobile.shared.bridge.AudioDiscontinuity
import com.bg5geb.usbmobile.shared.bridge.ChangeState
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.Direction
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.bridge.Subscription
import com.bg5geb.usbmobile.shared.ft8.Ft8AudioPipeline
import com.bg5geb.usbmobile.shared.ft8.Ft8CallsignHashMap
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.ft8.Ft8Dsp
import com.bg5geb.usbmobile.shared.ft8.Ft8DspUnavailable
import com.bg5geb.usbmobile.shared.ft8.Ft8FftAveraging
import com.bg5geb.usbmobile.shared.ft8.Ft8FftWindow
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8SlotResult
import com.bg5geb.usbmobile.shared.ft8.Ft8SpectrumFrame
import com.bg5geb.usbmobile.shared.ft8.PlatformFt8Dsp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * 音频与接收会话：接入 [DeviceSession] 的 48 kHz 单声道 USB 音频流，统一负责：
 * - 按需启动：仅配置设备时不占用 DSP/解码资源；首次进入「频谱」或「解码」后启动，切栏持续接收。
 * - 时隙同步：基于手机 UTC 时钟与单调时钟对齐时隙边界，不拼接中断前后的残缺样本。
 * - 解码调度：将提前解（13.5 s）与完整解（15.0 s）卸载至独立单线程调度器，避免阻塞音频流。
 * - 异常处理：准确区分离线、端点占用、静音、无声、断流、机型切换、时钟跳变、挂起恢复与无有效信号。
 * - 模式切换：默认解码 FT8，可只接收频谱，按模式保留独立结果且不重建音频连接。
 */
class ReceptionSession internal constructor(
    private val deviceSession: DeviceSession,
    dspProvider: () -> Ft8Dsp? = { PlatformFt8Dsp.current() },
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val timeSource: TimeSource = TimeSource.Monotonic,
    pipelineDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val decoderDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val tickIntervalMillis: Long = 200L,
    private val emitEarlyWindow: Boolean = true,
    private val deepBudgetMillis: Long = 3500L,
    extraModes: List<ReceptionModeEngine> = emptyList(),
    private val onCancelPendingTx: () -> Unit = {},
) : AutoCloseable {

    constructor(deviceSession: DeviceSession) : this(
        deviceSession = deviceSession,
        dspProvider = { PlatformFt8Dsp.current() },
    )

    private val scope = CoroutineScope(SupervisorJob() + pipelineDispatcher)
    private val events = Channel<Event>(Channel.UNLIMITED)
    private val mutableState = MutableStateFlow(
        ReceptionState(
            availableModes = BUILT_IN_MODES + extraModes.map { it.descriptor },
            sync = computeSlotSync(clock(), FT8_MODE_DESCRIPTOR.periodSeconds),
        )
    )
    private val mutableSpectrum = MutableSharedFlow<Ft8SpectrumFrame>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val mutableLatestSpectrum = MutableStateFlow<Ft8SpectrumFrame?>(null)
    private val spectrumRing = ArrayDeque<Ft8SpectrumFrame>(MAX_SPECTRUM_HISTORY)
    private val audioLevelAccumulator = AudioLevelWindowAccumulator()
    private var nextSpectrumSequence: Long = 1L

    @Volatile
    private var spectrumSnapshot: List<Ft8SpectrumFrame> = emptyList()

    private val hashMap = Ft8CallsignHashMap()
    private val customEngines = extraModes.associateBy { it.descriptor.id }

    @Volatile
    private var hash10Snapshot: Map<Long, String> = emptyMap()

    val state = mutableState.asStateFlow()
    val currentState: ReceptionState get() = state.value
    val spectrumFrames = mutableSpectrum.asSharedFlow()
    val latestSpectrumFrame = mutableLatestSpectrum.asStateFlow()

    private val dsp by lazy(dspProvider)
    private var ft8Pipeline: Ft8AudioPipeline? = null
    private var ft8Scheduler: Ft8DecodeScheduler? = null
    private var decoderGeneration = 0L
    private var activeMode = FT8_MODE_DESCRIPTOR
    private val activeModeId get() = activeMode.id
    private val usesBuiltInPipeline get() = activeMode in BUILT_IN_MODES
    private var preferences = ReceptionPreferences()
    private var activated = false
    private var foreground = true
    private var closed = false

    private var collectorsJob: Job? = null
    private var tickerJob: Job? = null

    private var lastDeviceState: SessionState = deviceSession.currentState
    private var lastPreset: Pair<Int, Int>? = null
    private var modelSwitchRecorded = false
    private var wasReceivingAudio = false
    private var currentSlotHadSignal = false
    private var currentSlotUtcForSignal: Long = -1L
    private var nextSlotSequenceId: Long = 1L
    private var firstVisibleSlotSequenceId = 1L
    private var activeCaptureSequenceId: Long = 0L
    private var activeCaptureSlotUtc: Long = -1L
    private var completedFt8Slots = 0

    private var anchorUtcMillis: Long = clock()
    private var anchorMark: TimeMark = timeSource.markNow()
    private var lastClockJumpMark: TimeMark? = null
    private var suspendedAtUtcMillis: Long? = null
    private var suspendedMark: TimeMark? = null
    private var suspendedAbandonedSlot: Long? = null
    private var clockJumpedPendingAlign = false

    private sealed interface Event {
        data object Activate : Event
        data class Foreground(val isForeground: Boolean) : Event
        data class DeviceUpdated(val sessionState: SessionState) : Event
        data class AudioArrived(val block: AudioBlock) : Event
        data class PreferencesUpdated(val prefs: ReceptionPreferences) : Event
        data class ModeSelected(val modeId: ReceptionModeId) : Event
        data class TxFreqUpdated(val freqHz: Int) : Event
        data object ClearHistory : Event
        data object Tick : Event
        data class FromDecoder(val generation: Long, val update: DecoderUpdate) : Event
    }

    private sealed interface DecoderUpdate {
        data class DecodingChanged(val slotUtcMillis: Long?) : DecoderUpdate
        data class PassUpdated(
            val sequenceId: Long,
            val slotUtcMillis: Long,
            val messages: List<Ft8Message>,
            val isFinal: Boolean,
        ) : DecoderUpdate
        data class SlotDecoded(
            val sequenceId: Long,
            val result: Ft8SlotResult,
            val isFullSlot: Boolean,
            val hadSignal: Boolean,
            val hash10: Map<Long, String>,
        ) : DecoderUpdate
        data object DecodeJobDropped : DecoderUpdate
        data object Unavailable : DecoderUpdate
    }

    private val actor: Job = scope.launch {
        try {
            for (event in events) {
                handleEvent(event)
            }
        } finally {
            stopCollectors()
            ft8Pipeline?.close()
            ft8Pipeline = null
            ft8Scheduler?.close()
            ft8Scheduler = null
            customEngines.values.forEach { it.close() }
        }
    }

    /** 首次进入「频谱」或「解码」时调用；重复调用幂等，不中断正在进行的接收。 */
    fun activate() {
        if (!closed) events.trySend(Event.Activate)
    }

    /** 配合应用前后台切换调用；挂起时放弃不完整时隙，返回时标示中断区间并保留既有解码结果。 */
    fun setForeground(foreground: Boolean) {
        if (!closed) events.trySend(Event.Foreground(foreground))
    }

    fun updatePreferences(preferences: ReceptionPreferences) {
        if (!closed) events.trySend(Event.PreferencesUpdated(preferences))
    }

    /** 便于两端直接同步常用设置，不中断正在进行的时隙采集。 */
    fun updatePreferences(
        ownCallsign: String,
        noiseReduction: Boolean,
        decodeDepth: Ft8DecodeDepth = Ft8DecodeDepth.DEEP,
    ) {
        updatePreferences(
            preferences.copy(
                ownCallsign = ownCallsign,
                noiseReduction = noiseReduction,
                decodeDepth = decodeDepth,
            )
        )
    }

    fun selectMode(mode: DigitalMode) = selectMode(ReceptionModeId(mode.name))

    fun selectModeById(modeId: String) = selectMode(ReceptionModeId(modeId))

    fun selectMode(modeId: ReceptionModeId) {
        if (!closed) events.trySend(Event.ModeSelected(modeId))
    }

    /** 仅更新数字模式发射音频频点，不写串口、不触发 PTT，不打断接收。 */
    fun setTxFreqHz(freqHz: Int) {
        if (!closed) events.trySend(Event.TxFreqUpdated(freqHz))
    }

    fun clearHistory() {
        if (!closed) events.trySend(Event.ClearHistory)
    }

    fun recentSpectrumFrames(): List<Ft8SpectrumFrame> = spectrumSnapshot

    fun formatMessage(message: Ft8Message, showWeakPrefix: Boolean = false): String {
        if (message.i3 == 0 && message.n3 == 1) {
            val fox = hash10Snapshot[message.callFromHash10]?.let { "<$it>" } ?: "<...>"
            val sign = if (message.report >= 0) "+" else "-"
            val core = "${message.callsignTo} RR73; ${message.dxCallTo2} $fox $sign${abs(message.report)}"
            return if (message.isWeakSignal && showWeakPrefix) "*$core" else core
        }
        return message.formattedText(null, showWeakPrefix)
    }

    /** 解析 FT8 报文的发方呼号（包含 DXpedition `i3=0, n3=1` 已还原的 10-bit 哈希呼号）。 */
    fun resolveSenderCallsign(message: Ft8Message): String {
        if (message.i3 == 0 && message.n3 == 1) {
            return hash10Snapshot[message.callFromHash10]?.trim().orEmpty()
        }
        return message.plainCallsignFrom.trim()
    }

    /** 在主线程向原生界面交付接收状态，停止观察时调用 [Subscription.cancel]。 */
    fun observe(observer: (ReceptionState) -> Unit): Subscription =
        Subscription(scope.launch(Dispatchers.Main.immediate) { state.collect(observer) })

    /** 在主线程向原生界面交付实时频谱帧，停止观察时调用 [Subscription.cancel]。 */
    fun observeSpectrum(observer: (Ft8SpectrumFrame) -> Unit): Subscription =
        Subscription(scope.launch(Dispatchers.Main.immediate) { spectrumFrames.collect(observer) })

    override fun close() {
        if (closed) return
        closed = true
        events.close()
        scope.cancel()
    }

    internal suspend fun awaitClosed() {
        // NOTE: 历次解码器均为 actor 的子任务，模式切换时已撤销但尚未退出的 worker 也需完成释放。
        actor.join()
    }

    private suspend fun handleEvent(event: Event) {
        when (event) {
            Event.Activate -> onActivate()
            is Event.Foreground -> onForeground(event.isForeground)
            is Event.DeviceUpdated -> onDeviceUpdated(event.sessionState)
            is Event.AudioArrived -> onAudioArrived(event.block)
            is Event.PreferencesUpdated -> onPreferencesUpdated(event.prefs)
            is Event.ModeSelected -> onModeSelected(event.modeId)
            is Event.TxFreqUpdated -> onTxFreqUpdated(event.freqHz)
            Event.ClearHistory -> onClearHistory()
            Event.Tick -> onTick()
            is Event.FromDecoder -> {
                // NOTE: 切换后旧解码器可能还有回调在排队，即使马上切回 FT8 也不能接收。
                if (event.generation == decoderGeneration) onDecoderUpdate(event.update)
            }
        }
    }

    private fun onActivate() {
        if (activated) return
        activated = true
        anchorUtcMillis = clock()
        anchorMark = timeSource.markNow()

        dsp?.let { backend ->
            ft8Pipeline = try {
                Ft8AudioPipeline(
                    dsp = backend,
                    window = preferences.fftWindow,
                    averaging = preferences.fftAveraging,
                    denoiseSpectrum = preferences.noiseReduction,
                    emitEarlyWindow = emitEarlyWindow,
                )
            } catch (_: Ft8DspUnavailable) {
                null
            }
            updateFt8Decoder()
        }

        lastDeviceState = deviceSession.currentState
        lastPreset = lastDeviceState.snapshot?.let { it.status.slot to it.status.model }
        wasReceivingAudio = lastDeviceState.receivingAudio

        startCollectors()
        if (foreground) startTicker()

        mutableState.update {
            it.copy(
                active = true,
                status = resolveStatus(lastDeviceState, aligned = false),
                sync = computeSlotSyncMillis(clock(), activeMode.periodMillis),
            )
        }
    }

    private fun updateFt8Decoder() {
        val pipeline = ft8Pipeline ?: return
        val enabled = activeModeId == ReceptionModeId.FT8
        pipeline.slotCaptureEnabled = enabled
        if (!enabled) {
            decoderGeneration++
            ft8Scheduler?.close()
            ft8Scheduler = null
            return
        }
        val generation = decoderGeneration
        fun post(update: DecoderUpdate) {
            events.trySend(Event.FromDecoder(generation, update))
        }
        ft8Scheduler = Ft8DecodeScheduler(
            dsp = checkNotNull(dsp),
            hashMap = hashMap,
            decoderDispatcher = decoderDispatcher,
            parent = actor,
            deepBudgetMillis = deepBudgetMillis,
            onDecodingChanged = { post(DecoderUpdate.DecodingChanged(it)) },
            onPassUpdate = { seqId, utc, msgs, final, _ ->
                post(DecoderUpdate.PassUpdated(seqId, utc, msgs, final))
            },
            onSlotFinished = { seqId, result, full, hadSignal, hash10 ->
                post(DecoderUpdate.SlotDecoded(seqId, result, full, hadSignal, hash10))
            },
            onJobDropped = { post(DecoderUpdate.DecodeJobDropped) },
            onUnavailable = { post(DecoderUpdate.Unavailable) },
        )
        ft8Scheduler?.seedCallsign(preferences.ownCallsign)
    }

    private fun onDecoderUpdate(update: DecoderUpdate) {
        when (update) {
            is DecoderUpdate.DecodingChanged -> mutableState.update {
                it.copy(isDecoding = update.slotUtcMillis != null, decodingSlotUtcMillis = update.slotUtcMillis)
            }
            is DecoderUpdate.PassUpdated -> onPassUpdated(update)
            is DecoderUpdate.SlotDecoded -> onSlotDecoded(update)
            DecoderUpdate.Unavailable -> {
                ft8Scheduler?.close()
                ft8Scheduler = null
                ft8Pipeline?.slotCaptureEnabled = false
                mutableState.update { it.copy(status = ReceptionStatus.DSP_UNAVAILABLE) }
            }
            DecoderUpdate.DecodeJobDropped -> mutableState.update { it.copy(droppedDecodeJobs = it.droppedDecodeJobs + 1) }
        }
    }

    private fun startCollectors() {
        if (collectorsJob != null) return
        collectorsJob = scope.launch {
            launch {
                deviceSession.state.collect { sessionState ->
                    events.trySend(Event.DeviceUpdated(sessionState))
                }
            }
            launch {
                deviceSession.pcm.collect { block ->
                    events.trySend(Event.AudioArrived(block))
                }
            }
        }
    }

    private fun stopCollectors() {
        collectorsJob?.cancel()
        collectorsJob = null
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun startTicker() {
        if (tickerJob != null || tickIntervalMillis <= 0L) return
        tickerJob = scope.launch {
            while (isActive) {
                delay(tickIntervalMillis)
                events.trySend(Event.Tick)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun onForeground(isForeground: Boolean) {
        if (foreground == isForeground) return
        foreground = isForeground
        if (!activated) return

        val now = clock()
        if (!isForeground) {
            stopTicker()
            val abandoned = resetActiveCapture(InterruptionReason.BACKGROUNDED, clearCrossSlot = false)
            suspendedAtUtcMillis = now
            suspendedMark = timeSource.markNow()
            suspendedAbandonedSlot = abandoned
            wasReceivingAudio = false
            audioLevelAccumulator.reset()
            mutableState.update {
                it.copy(
                    sync = computeSlotSyncMillis(now, activeMode.periodMillis),
                    audioPeakDbfs = null,
                    audioLevel = null,
                )
            }
        } else {
            val startedAt = suspendedAtUtcMillis
            val mark = suspendedMark
            val abandoned = suspendedAbandonedSlot
            suspendedAtUtcMillis = null
            suspendedMark = null
            suspendedAbandonedSlot = null

            if (startedAt != null) {
                recordInterruption(
                    SlotInterruption(
                        reason = InterruptionReason.BACKGROUNDED,
                        startedAtUtcMillis = startedAt,
                        endedAtUtcMillis = now,
                        affectedSlotUtcMillis = abandoned,
                    )
                )
                val monoElapsed = mark?.elapsedNow()?.inWholeMilliseconds
                if (monoElapsed != null && abs((now - startedAt) - monoElapsed) > CLOCK_JUMP_THRESHOLD_MS) {
                    ft8Scheduler?.resetAndClearCrossSlot(cancelRunning = true)
                    clockJumpedPendingAlign = true
                    recordInterruption(
                        SlotInterruption(
                            reason = InterruptionReason.CLOCK_JUMP,
                            startedAtUtcMillis = startedAt,
                            endedAtUtcMillis = now,
                            affectedSlotUtcMillis = abandoned,
                        )
                    )
                }
            }
            anchorUtcMillis = now
            anchorMark = timeSource.markNow()
            startTicker()
            lastDeviceState = deviceSession.currentState
            mutableState.update {
                it.copy(
                    status = resolveStatus(lastDeviceState, aligned = false),
                    sync = computeSlotSyncMillis(now, activeMode.periodMillis),
                )
            }
        }
    }

    private fun onDeviceUpdated(sessionState: SessionState) {
        val previous = lastDeviceState
        lastDeviceState = sessionState
        if (!activated) return

        val now = clock()
        val currentPreset = sessionState.snapshot?.let { it.status.slot to it.status.model }
        val modelSwitching = sessionState.modelChange == ChangeState.APPLYING
        val presetChanged = lastPreset != null && currentPreset != null && currentPreset != lastPreset
        if (currentPreset != null) lastPreset = currentPreset

        // 1. 机型切换：立即隔开新旧音频并标记受影响的时隙（同一次选型不重复记录中断）。
        if ((modelSwitching && previous.modelChange != ChangeState.APPLYING) || presetChanged) {
            val abandoned = resetActiveCapture(InterruptionReason.MODEL_CHANGED, clearCrossSlot = true)
            if (!modelSwitchRecorded || abandoned != null) {
                recordInterruption(
                    SlotInterruption(
                        reason = InterruptionReason.MODEL_CHANGED,
                        startedAtUtcMillis = now,
                        affectedSlotUtcMillis = abandoned,
                    )
                )
            }
            modelSwitchRecorded = modelSwitching
            wasReceivingAudio = false
            audioLevelAccumulator.reset()
            mutableState.update {
                it.copy(
                    status = resolveStatus(sessionState, aligned = false),
                    sync = computeSlotSyncMillis(now, activeMode.periodMillis),
                    audioPeakDbfs = null,
                    audioLevel = null,
                    noDecodesAfterCompleteSlot = false,
                )
            }
            return
        }
        if (!modelSwitching) modelSwitchRecorded = false

        // 2. 切入发射：平滑暂停 RX 采集，不计入异常错误。
        if (sessionState.transmitting || sessionState.direction == Direction.TX) {
            if (wasReceivingAudio || activeCapturingSlotUtc() != null) {
                resetActiveCapture(InterruptionReason.TRANSMITTED, clearCrossSlot = false)
                wasReceivingAudio = false
            }
            audioLevelAccumulator.reset()
            mutableState.update {
                it.copy(
                    status = ReceptionStatus.TRANSMITTING,
                    sync = computeSlotSyncMillis(now, activeMode.periodMillis),
                    audioPeakDbfs = null,
                    audioLevel = null,
                )
            }
            return
        }

        // 3. 音频连接或整机会话掉线/重连：FT8 保留当前周期已采样本（重连后补零仍尝试解码），仅更新在线状态。
        val audioOnline = sessionState.audio.connection == Connection.CONNECTED && sessionState.direction == Direction.RX
        if (!audioOnline) {
            val wasOnline = previous.audio.connection == Connection.CONNECTED && previous.direction == Direction.RX
            if (wasOnline || wasReceivingAudio || activeCapturingSlotUtc() != null) {
                if (activeModeId != ReceptionModeId.FT8) {
                    resetActiveCapture(InterruptionReason.DISCONNECTED, clearCrossSlot = true)
                }
                wasReceivingAudio = false
            }
            audioLevelAccumulator.reset()
            mutableState.update {
                it.copy(
                    status = resolveStatus(sessionState, aligned = false),
                    sync = computeSlotSyncMillis(now, activeMode.periodMillis),
                    audioPeakDbfs = null,
                    audioLevel = null,
                )
            }
            return
        }

        // 4. 在线接收状态变化（如静音 / 无声 / 等待音频 / 正常接收）。
        if (sessionState.reception == Reception.MUTED || sessionState.reception == Reception.SILENT) {
            mutableState.update {
                it.copy(
                    status = resolveStatus(sessionState, aligned = it.sync.aligned),
                    noDecodesAfterCompleteSlot = false,
                )
            }
        } else {
            mutableState.update {
                it.copy(status = resolveStatus(sessionState, aligned = it.sync.aligned))
            }
        }
    }

    private fun onAudioArrived(block: AudioBlock) {
        if (!activated || !foreground) return
        val latest = deviceSession.currentState
        if (latest != lastDeviceState) onDeviceUpdated(latest)
        val sessionState = lastDeviceState
        if (sessionState.audio.connection != Connection.CONNECTED ||
            sessionState.direction != Direction.RX ||
            sessionState.transmitting ||
            sessionState.modelChange == ChangeState.APPLYING
        ) return

        // 优先检测时钟跳变：始终比较同一时刻采样的 UTC 与单调时钟，音频包时间戳仅用于样本对齐。
        val jumpedNow = checkClockJump()
        val duplicateTickJump = block.discontinuity == AudioDiscontinuity.CLOCK_JUMP &&
            jumpedNow == null &&
            clockJumpedPendingAlign &&
            activeCapturingSlotUtc() == null &&
            lastClockJumpMark?.elapsedNow()?.inWholeMilliseconds?.let { it <= CLOCK_JUMP_THRESHOLD_MS } == true
        if (jumpedNow != null) {
            handleClockJump(jumpedNow)
        } else if (block.discontinuity == AudioDiscontinuity.CLOCK_JUMP && !duplicateTickJump) {
            handleClockJump(clock())
        }
        // NOTE: STREAM_GAP 不丢弃当前周期缓冲，由音频管线在缺失区间补零后继续尝试解码。

        val nextAudioLevel = audioLevelAccumulator.pushPcm16(block.samples)
        if (nextAudioLevel != null) {
            mutableState.update { it.copy(audioLevel = nextAudioLevel) }
        }
        wasReceivingAudio = true

        val hasNonZero = activeModeId != ReceptionModeId.NONE && block.samples.any { it != 0.toShort() }
        if (usesBuiltInPipeline) {
            processBuiltInAudio(block, hasNonZero)
        } else {
            processCustomModeAudio(block, hasNonZero)
        }
    }

    private fun processBuiltInAudio(block: AudioBlock, hasNonZero: Boolean) {
        val pipeline = ft8Pipeline
        if (pipeline == null) {
            mutableState.update {
                it.copy(
                    status = ReceptionStatus.DSP_UNAVAILABLE,
                    totalPackets = it.totalPackets + 1,
                )
            }
            return
        }

        val step = pipeline.push(block)

        for (frame in step.spectrumFrames) {
            publishSpectrumFrame(frame)
        }

        val sync = if (activeModeId == ReceptionModeId.NONE) {
            clockJumpedPendingAlign = false
            computeSlotSyncMillis(block.receivedAtMillis, activeMode.periodMillis)
        } else {
            processFt8Slots(step, block.receivedAtMillis, hasNonZero)
        }
        mutableState.update {
            it.copy(
                status = resolveStatus(lastDeviceState, aligned = sync.aligned, receivingBlock = true),
                sync = sync,
                audioPeakDbfs = step.peakDbfs,
                totalPackets = it.totalPackets + 1,
            )
        }
    }

    private fun processFt8Slots(
        step: Ft8AudioPipeline.StepOutput,
        receivedAtMillis: Long,
        hasNonZero: Boolean,
    ): SlotSyncState {
        // NOTE: 先结算本包触发输出的时隙统计，再初始化下一时隙，避免被最后一包的全零样本覆盖。
        val scheduler = ft8Scheduler
        for (captured in step.capturedSlots) {
            val slotHadSignal = if (captured.slotStartUtcMillis == currentSlotUtcForSignal) {
                currentSlotHadSignal || hasNonZero
            } else {
                hasNonZero || captured.samples12k.any { it != 0f }
            }
            if (activeCaptureSequenceId == 0L || activeCaptureSlotUtc != captured.slotStartUtcMillis) {
                activeCaptureSequenceId = nextSlotSequenceId++
                activeCaptureSlotUtc = captured.slotStartUtcMillis
            }
            val sequenceId = activeCaptureSequenceId
            scheduler?.submit(
                sequenceId = sequenceId,
                slot = captured,
                depth = preferences.decodeDepth,
                ownCallsign = preferences.ownCallsign,
                hadSignal = slotHadSignal,
            )
            if (captured.isFullSlot) {
                currentSlotUtcForSignal = -1L
                currentSlotHadSignal = false
                activeCaptureSequenceId = 0L
                activeCaptureSlotUtc = -1L
            }
        }

        if (!step.waitingForBoundary && step.slotStartUtcMillis >= 0L) {
            if (currentSlotUtcForSignal != step.slotStartUtcMillis) {
                currentSlotUtcForSignal = step.slotStartUtcMillis
                currentSlotHadSignal = false
            }
            if (hasNonZero && step.slotElapsedMillis > 0L) {
                currentSlotHadSignal = true
            }
            clockJumpedPendingAlign = false
        }

        val aligned = !step.waitingForBoundary && step.slotStartUtcMillis >= 0L
        val periodMs = Ft8Constants.SLOT_MILLIS
        return if (step.slotStartUtcMillis >= 0L) {
            val currentStart = if (aligned) step.slotStartUtcMillis else step.slotStartUtcMillis - periodMs
            val nextBoundary = if (aligned) step.slotStartUtcMillis + periodMs else step.slotStartUtcMillis
            val elapsed = if (aligned) step.slotElapsedMillis else (periodMs - step.waitingRemainingMillis).coerceIn(0L, periodMs)
            val remaining = if (aligned) (periodMs - step.slotElapsedMillis).coerceIn(0L, periodMs) else step.waitingRemainingMillis
            SlotSyncState(
                utcMillis = receivedAtMillis,
                periodSeconds = Ft8Constants.SLOT_SECONDS,
                aligned = aligned,
                currentSlotUtcMillis = currentStart,
                nextBoundaryUtcMillis = nextBoundary,
                elapsedMillis = elapsed,
                remainingMillis = remaining,
                progress = (elapsed.toFloat() / periodMs.toFloat()).coerceIn(0f, 1f),
                isEvenSlot = ((currentStart / periodMs) and 1L) == 0L,
            )
        } else {
            computeSlotSync(receivedAtMillis, Ft8Constants.SLOT_SECONDS)
        }
    }

    private fun processCustomModeAudio(block: AudioBlock, hasNonZero: Boolean) {
        val engine = customEngines[activeModeId] ?: return
        val step = engine.onAudioBlock(block, hasNonZero)

        if (step.interrupted && !clockJumpedPendingAlign && block.discontinuity == AudioDiscontinuity.NONE) {
            recordInterruption(
                SlotInterruption(
                    reason = InterruptionReason.AUDIO_DROPOUT,
                    startedAtUtcMillis = block.receivedAtMillis,
                    affectedSlotUtcMillis = step.abandonedSlotUtcMillis,
                )
            )
        }
        if (step.aligned) {
            clockJumpedPendingAlign = false
        }
        for (frame in step.spectrumFrames) {
            publishSpectrumFrame(frame)
        }
        val periodMs = engine.descriptor.periodMillis.coerceAtLeast(0L)
        val periodSec = if (periodMs > 0L) ((periodMs + 500L) / 1000L).toInt().coerceAtLeast(1) else 0
        val sync = SlotSyncState(
            utcMillis = block.receivedAtMillis,
            periodSeconds = periodSec,
            aligned = step.aligned,
            currentSlotUtcMillis = step.currentSlotUtcMillis,
            nextBoundaryUtcMillis = step.nextBoundaryUtcMillis,
            elapsedMillis = step.elapsedMillis,
            remainingMillis = step.remainingMillis,
            progress = if (periodMs > 0L) (step.elapsedMillis.toFloat() / periodMs.toFloat()).coerceIn(0f, 1f) else 0f,
            isEvenSlot = if (periodMs > 0L) {
                step.currentSlotUtcMillis?.let { ((it / periodMs) and 1L) == 0L } ?: true
            } else {
                true
            },
            explicitPeriodMillis = periodMs,
        )
        val output = step.output ?: engine.currentOutput()
        mutableState.update {
            it.copy(
                status = resolveStatus(lastDeviceState, aligned = step.aligned, receivingBlock = true),
                sync = sync,
                audioPeakDbfs = step.peakDbfs ?: it.audioPeakDbfs,
                totalPackets = it.totalPackets + 1,
                modeOutputs = it.modeOutputs + (activeModeId to output),
            )
        }
    }

    private fun onPreferencesUpdated(next: ReceptionPreferences) {
        preferences = next
        ft8Pipeline?.setSpectrumOptions(next.fftWindow, next.fftAveraging, next.noiseReduction)
        if (next.ownCallsign.isNotBlank()) {
            ft8Scheduler?.seedCallsign(next.ownCallsign)
        }
        customEngines.values.forEach { it.onPreferencesChanged(next) }
    }

    private suspend fun onModeSelected(target: ReceptionModeId) {
        if (target == activeModeId) return
        val nextMode = currentState.availableModes.firstOrNull { it.id == target } ?: return

        // NOTE: 切换模式前先撤销待发任务并确保释放手机 PTT，但保持音频 WebSocket 连接不重建。
        onCancelPendingTx()
        try {
            deviceSession.stopTransmission()
        } catch (_: Throwable) {
            // 未发射或已断线时忽略
        }

        resetActiveCapture(reason = null, clearCrossSlot = false, keepSpectrum = nextMode in BUILT_IN_MODES)
        activeMode = nextMode
        updateFt8Decoder()
        clockJumpedPendingAlign = false

        val now = clock()
        val targetOutput = if (target == ReceptionModeId.FT8) {
            ModeOutput.Ft8Output(mutableState.value.ft8Slots, completedFt8Slots)
        } else {
            customEngines[target]?.currentOutput()
        }

        mutableState.update {
            it.copy(
                activeModeId = target,
                status = if (activated) resolveStatus(lastDeviceState, aligned = false) else it.status,
                isDecoding = false,
                decodingSlotUtcMillis = null,
                sync = computeSlotSyncMillis(now, activeMode.periodMillis),
                noDecodesAfterCompleteSlot = false,
                modeOutputs = if (targetOutput != null) it.modeOutputs + (target to targetOutput) else it.modeOutputs,
            )
        }
    }

    private fun onTxFreqUpdated(freqHz: Int) {
        val clamped = freqHz.coerceIn(Ft8Constants.MIN_FREQ_HZ, Ft8Constants.MAX_FREQ_HZ)
        mutableState.update { it.copy(txFreqHz = clamped) }
    }

    private fun onClearHistory() {
        if (activeModeId == ReceptionModeId.FT8) {
            // NOTE: 提前解和完整解共用序号，清空后两种延迟回调都不得恢复旧时隙。
            firstVisibleSlotSequenceId = nextSlotSequenceId
            completedFt8Slots = 0
            mutableState.update {
                it.copy(
                    ft8Slots = emptyList(),
                    interruptions = emptyList(),
                    lastInterruption = null,
                    noDecodesAfterCompleteSlot = false,
                    modeOutputs = it.modeOutputs + (ReceptionModeId.FT8 to ModeOutput.Ft8Output()),
                )
            }
        } else {
            val engine = customEngines[activeModeId] ?: return
            engine.clearHistory()
            mutableState.update {
                it.copy(
                    interruptions = emptyList(),
                    lastInterruption = null,
                    modeOutputs = it.modeOutputs + (activeModeId to engine.currentOutput()),
                )
            }
        }
    }

    private fun onTick() {
        if (!activated || !foreground) return
        val jumpedNow = checkClockJump()
        if (jumpedNow != null) {
            handleClockJump(jumpedNow)
            return
        }
        val now = clock()
        if (activeModeId == ReceptionModeId.FT8 && !lastDeviceState.receivingAudio) {
            val expired = ft8Pipeline?.flushExpired(now)
            if (expired != null) {
                val hadSignal = if (expired.slotStartUtcMillis == currentSlotUtcForSignal) {
                    currentSlotHadSignal
                } else {
                    expired.samples12k.any { it != 0f }
                }
                val sequenceId = if (activeCaptureSequenceId != 0L && activeCaptureSlotUtc == expired.slotStartUtcMillis) {
                    activeCaptureSequenceId
                } else {
                    nextSlotSequenceId++
                }
                ft8Scheduler?.submit(
                    sequenceId = sequenceId,
                    slot = expired,
                    depth = preferences.decodeDepth,
                    ownCallsign = preferences.ownCallsign,
                    hadSignal = hadSignal,
                )
                currentSlotUtcForSignal = -1L
                currentSlotHadSignal = false
                activeCaptureSequenceId = 0L
                activeCaptureSlotUtc = -1L
            }
        }
        val periodMs = activeMode.periodMillis
        val sync = computeSlotSyncMillis(now, periodMs)
        mutableState.update { current ->
            // 若已有精确样本对齐信息且最近收过包，仅刷新时钟显示而不破坏对齐标记。
            val updatedSync = if (current.sync.aligned && current.status == ReceptionStatus.RECEIVING) {
                if (periodMs > 0L) {
                    val slotStart = current.sync.currentSlotUtcMillis ?: sync.currentSlotUtcMillis ?: 0L
                    val elapsed = (now - slotStart).coerceIn(0L, periodMs)
                    current.sync.copy(
                        utcMillis = now,
                        elapsedMillis = elapsed,
                        remainingMillis = (periodMs - elapsed).coerceIn(0L, periodMs),
                        progress = (elapsed.toFloat() / periodMs.toFloat()).coerceIn(0f, 1f),
                    )
                } else {
                    current.sync.copy(utcMillis = now)
                }
            } else {
                sync
            }
            current.copy(sync = updatedSync)
        }
    }

    /** 比较同一时刻采样的 UTC 时钟与单调时钟，避免处理延迟被误判为时钟跳变。 */
    private fun checkClockJump(): Long? {
        val nowUtc = clock()
        val elapsedMono = anchorMark.elapsedNow().inWholeMilliseconds
        val drift = abs((nowUtc - anchorUtcMillis) - elapsedMono)
        return if (drift > CLOCK_JUMP_THRESHOLD_MS) nowUtc else null
    }

    private fun handleClockJump(nowUtc: Long) {
        val nowMark = timeSource.markNow()
        val oldUtc = anchorUtcMillis + anchorMark.elapsedNow().inWholeMilliseconds
        anchorUtcMillis = nowUtc
        anchorMark = nowMark
        lastClockJumpMark = nowMark

        // 时钟跳变：立即取消待发任务、放弃当前不完整时隙、清空跨时隙缓存并按新 UTC 重对齐。
        onCancelPendingTx()
        scope.launch {
            try {
                deviceSession.stopTransmission()
            } catch (_: Throwable) {
            }
        }

        val abandoned = resetActiveCapture(InterruptionReason.CLOCK_JUMP, clearCrossSlot = true)
        clockJumpedPendingAlign = true
        recordInterruption(
            SlotInterruption(
                reason = InterruptionReason.CLOCK_JUMP,
                startedAtUtcMillis = oldUtc,
                endedAtUtcMillis = nowUtc,
                affectedSlotUtcMillis = abandoned,
            )
        )
        mutableState.update {
            it.copy(
                status = ReceptionStatus.CLOCK_JUMPED,
                sync = computeSlotSyncMillis(nowUtc, activeMode.periodMillis),
                noDecodesAfterCompleteSlot = false,
            )
        }
    }

    private fun onPassUpdated(event: DecoderUpdate.PassUpdated) {
        if (event.sequenceId < firstVisibleSlotSequenceId) return
        mutableState.update { current ->
            val updatedSlots = upsertFt8Slot(
                existing = current.ft8Slots,
                sequenceId = event.sequenceId,
                slotUtcMillis = event.slotUtcMillis,
                incomingMessages = event.messages,
                preferIncoming = false,
                isFinal = event.isFinal,
            )
            current.copy(
                ft8Slots = updatedSlots,
                noDecodesAfterCompleteSlot = if (event.messages.isNotEmpty()) false else current.noDecodesAfterCompleteSlot,
                modeOutputs = current.modeOutputs + (ReceptionModeId.FT8 to ModeOutput.Ft8Output(updatedSlots, completedFt8Slots)),
            )
        }
    }

    private fun onSlotDecoded(event: DecoderUpdate.SlotDecoded) {
        if (event.sequenceId < firstVisibleSlotSequenceId) return
        hash10Snapshot = event.hash10
        val res = event.result
        if (event.isFullSlot) completedFt8Slots++

        mutableState.update { current ->
            val updatedSlots = upsertFt8SlotFinal(
                existing = current.ft8Slots,
                sequenceId = event.sequenceId,
                result = res,
                isFinal = event.isFullSlot,
            )
            val mergedSlot = updatedSlots.firstOrNull { it.sequenceId == event.sequenceId }
            val hasAnyInSlot = mergedSlot?.messages?.isNotEmpty() == true
            val noDecodes = when {
                hasAnyInSlot -> false
                event.isFullSlot && event.hadSignal &&
                    lastDeviceState.reception == Reception.RECEIVING -> true
                else -> current.noDecodesAfterCompleteSlot
            }
            current.copy(
                ft8Slots = updatedSlots,
                noDecodesAfterCompleteSlot = noDecodes,
                modeOutputs = current.modeOutputs + (ReceptionModeId.FT8 to ModeOutput.Ft8Output(updatedSlots, completedFt8Slots)),
            )
        }
    }

    private fun upsertFt8Slot(
        existing: List<Ft8SlotRecord>,
        sequenceId: Long,
        slotUtcMillis: Long,
        incomingMessages: List<Ft8Message>,
        preferIncoming: Boolean,
        isFinal: Boolean,
    ): List<Ft8SlotRecord> {
        val list = existing.toMutableList()
        val idx = list.indexOfFirst { it.sequenceId == sequenceId }
        if (idx >= 0) {
            val prev = list[idx]
            val merged = mergeFt8Messages(prev.messages, incomingMessages, preferIncoming)
            list[idx] = prev.copy(messages = merged, isFinal = prev.isFinal || isFinal)
        } else if (incomingMessages.isNotEmpty()) {
            list.add(
                Ft8SlotRecord(
                    slotUtcMillis = slotUtcMillis,
                    messages = incomingMessages,
                    isFinal = isFinal,
                    sequenceId = sequenceId,
                )
            )
        }
        return list.sortedByDescending { it.sequenceId }.take(MAX_FT8_SLOT_HISTORY)
    }

    private fun upsertFt8SlotFinal(
        existing: List<Ft8SlotRecord>,
        sequenceId: Long,
        result: Ft8SlotResult,
        isFinal: Boolean,
    ): List<Ft8SlotRecord> {
        val list = existing.toMutableList()
        val idx = list.indexOfFirst { it.sequenceId == sequenceId }
        if (idx >= 0) {
            val prev = list[idx]
            val merged = mergeFt8Messages(prev.messages, result.messages, preferIncoming = true)
            list[idx] = prev.copy(
                messages = merged,
                echoes = result.echoes,
                junkDropped = result.junkDropped,
                meanTimeOffsetSec = result.meanTimeOffsetSec,
                replyToMePresent = prev.replyToMePresent || result.replyToMePresent,
                passes = maxOf(prev.passes, result.passes),
                isFinal = prev.isFinal || isFinal,
            )
        } else if (result.messages.isNotEmpty() || result.echoes.isNotEmpty()) {
            list.add(
                Ft8SlotRecord(
                    slotUtcMillis = result.utcMillis,
                    messages = result.messages,
                    echoes = result.echoes,
                    junkDropped = result.junkDropped,
                    meanTimeOffsetSec = result.meanTimeOffsetSec,
                    replyToMePresent = result.replyToMePresent,
                    passes = result.passes,
                    isFinal = isFinal,
                    sequenceId = sequenceId,
                )
            )
        }
        return list.sortedByDescending { it.sequenceId }.take(MAX_FT8_SLOT_HISTORY)
    }

    private fun activeCapturingSlotUtc(): Long? =
        if (usesBuiltInPipeline) ft8Pipeline?.activeSlotUtcMillis
        else customEngines[activeModeId]?.activeSlotUtcMillis

    private fun resetActiveCapture(
        reason: InterruptionReason?,
        clearCrossSlot: Boolean,
        keepSpectrum: Boolean = false,
    ): Long? {
        currentSlotHadSignal = false
        currentSlotUtcForSignal = -1L
        activeCaptureSequenceId = 0L
        activeCaptureSlotUtc = -1L
        val abandoned = if (usesBuiltInPipeline) {
            val slot = ft8Pipeline?.activeSlotUtcMillis
            if (!keepSpectrum) ft8Pipeline?.reset()
            if (clearCrossSlot) {
                ft8Scheduler?.resetAndClearCrossSlot(cancelRunning = reason == InterruptionReason.CLOCK_JUMP || reason == InterruptionReason.MODEL_CHANGED)
            }
            slot
        } else {
            customEngines[activeModeId]?.resetCapture(reason)
        }
        return abandoned
    }

    private fun recordInterruption(event: SlotInterruption) {
        mutableState.update { current ->
            val updated = (listOf(event) + current.interruptions).take(MAX_INTERRUPTION_HISTORY)
            current.copy(interruptions = updated, lastInterruption = event)
        }
    }

    private fun publishSpectrumFrame(frame: Ft8SpectrumFrame) {
        val seq = nextSpectrumSequence++
        val sequenced = Ft8SpectrumFrame(
            timestampMillis = frame.timestampMillis,
            sampleRateHz = frame.sampleRateHz,
            fftSize = frame.fftSize,
            bins = frame.bins,
            sequence = seq,
        )
        if (spectrumRing.size >= MAX_SPECTRUM_HISTORY) spectrumRing.removeFirst()
        spectrumRing.addLast(sequenced)
        spectrumSnapshot = spectrumRing.toList()
        mutableLatestSpectrum.value = sequenced
        mutableSpectrum.tryEmit(sequenced)
        mutableState.update { it.copy(spectrumFrameCount = seq) }
    }

    private fun resolveStatus(
        sessionState: SessionState,
        aligned: Boolean,
        receivingBlock: Boolean = false,
    ): ReceptionStatus {
        if (!activated) return ReceptionStatus.INACTIVE
        if (usesBuiltInPipeline && ft8Pipeline == null) return ReceptionStatus.DSP_UNAVAILABLE
        if (activeModeId == ReceptionModeId.FT8 && ft8Scheduler == null) return ReceptionStatus.DSP_UNAVAILABLE
        if (sessionState.occupied) return ReceptionStatus.OCCUPIED
        if (sessionState.connection == Connection.CLOSED || sessionState.connection == Connection.FAILED) {
            return ReceptionStatus.OFFLINE
        }
        if (sessionState.connection == Connection.CONNECTING) return ReceptionStatus.CONNECTING
        if (sessionState.modelChange == ChangeState.APPLYING) return ReceptionStatus.MODEL_SWITCHING
        if (sessionState.transmitting || sessionState.direction == Direction.TX) return ReceptionStatus.TRANSMITTING
        if (sessionState.audio.connection == Connection.RETRYING ||
            sessionState.connection == Connection.RETRYING ||
            sessionState.audio.connection != Connection.CONNECTED ||
            sessionState.direction != Direction.RX
        ) {
            return ReceptionStatus.RECONNECTING
        }
        if (clockJumpedPendingAlign && !aligned) return ReceptionStatus.CLOCK_JUMPED
        val ready = aligned || activeModeId == ReceptionModeId.NONE
        return when (sessionState.reception) {
            Reception.IDLE, Reception.WAITING ->
                if (receivingBlock) {
                    if (ready) ReceptionStatus.RECEIVING else ReceptionStatus.WAITING_SLOT
                } else {
                    ReceptionStatus.WAITING_AUDIO
                }
            Reception.MUTED -> ReceptionStatus.MUTED
            Reception.SILENT -> ReceptionStatus.SILENT
            Reception.RECEIVING -> if (ready) ReceptionStatus.RECEIVING else ReceptionStatus.WAITING_SLOT
        }
    }

    companion object {
        private const val CLOCK_JUMP_THRESHOLD_MS = 250L
    }
}
