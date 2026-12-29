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

import io.ktor.websocket.Frame
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.TimeSource

/** 音频流边界变化原因，供接收会话区分首包启动、丢包断流与时钟跳变。 */
enum class AudioDiscontinuity { NONE, STREAM_START, STREAM_GAP, CLOCK_JUMP }

/** stream 变化或 index 不连续时，消费者须舍弃不完整时隙。索引只反映手机实际收到的包。 */
class AudioBlock internal constructor(
    val stream: Long,
    val index: Long,
    val receivedAtMillis: Long,
    val samples: ShortArray,
    val discontinuity: AudioDiscontinuity = AudioDiscontinuity.NONE,
)

internal class AudioClient(
    val link: EndpointLink,
    private val control: ControlClient,
    private val state: MutableStateFlow<SessionState>,
    private val incoming: MutableSharedFlow<AudioBlock>,
    private val nextStream: () -> Long,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val tx = MutableStateFlow<Job?>(null)
    private var stream = 0L
    private var index = 0L
    private var start = timeSource.markNow()
    private var utc = 0L
    private var zeroFrames = 0

    fun direction(direction: Direction) {
        state.update {
            it.copy(direction = direction, reception = if (direction == Direction.RX) Reception.WAITING else Reception.IDLE)
        }
    }

    fun receive(data: ByteArray) {
        if (state.value.direction != Direction.RX) return
        val samples = decodePcm(data)
        val now = clock()
        val elapsed = start.elapsedNow().inWholeMilliseconds
        // NOTE: 固件没有序号或采集时间戳。按样本数和两种时钟划分明显中断，不估算精确丢包位置。
        val discontinuity = when {
            state.value.reception == Reception.WAITING -> AudioDiscontinuity.STREAM_START
            now - utc - elapsed !in -250..250 -> AudioDiscontinuity.CLOCK_JUMP
            elapsed - index * 10 !in -200..200 -> AudioDiscontinuity.STREAM_GAP
            else -> AudioDiscontinuity.NONE
        }
        if (discontinuity != AudioDiscontinuity.NONE) {
            stream = nextStream()
            index = 0
            start = timeSource.markNow()
            utc = now
            zeroFrames = 0
        }
        zeroFrames = if (samples.any { it != 0.toShort() }) 0 else (zeroFrames + 1).coerceAtMost(50)
        state.update {
            val reception = when {
                zeroFrames < 50 -> Reception.RECEIVING
                it.snapshot?.config?.gain?.rxMuted == true -> Reception.MUTED
                else -> Reception.SILENT
            }
            if (it.direction == Direction.RX && it.reception != reception) it.copy(reception = reception) else it
        }
        incoming.tryEmit(AudioBlock(stream, index++, now, samples, discontinuity))
    }

    suspend fun setReceiving(enabled: Boolean) {
        stop()
        link.use { peer ->
            val target = if (enabled) Direction.RX else Direction.OFF
            peer.changeDirection(target)
            direction(target)
        }
    }

    suspend fun query(): Direction = link.use { peer ->
        audioReply(peer.request(Frame.Text("direction")).text())
    }

    fun interrupt() = tx.value?.cancel()

    suspend fun stop() {
        tx.value?.cancelAndJoin()
    }

    suspend fun transmit(base: DeviceSnapshot, samples: ShortArray) = supervisorScope {
        if (samples.isEmpty()) reject(ResultCode.INVALID)
        val waveform = samples.copyOf()
        val job = async(start = CoroutineStart.LAZY) {
            // NOTE: 等待控制口恢复时不能占用在线音频口，进入 TX 前还会回读并复核配置。
            if (control.link.current == null) control.link.use { control.checkBase(base) }
            link.use { audio -> play(audio, base, waveform) }
        }
        if (!tx.compareAndSet(null, job)) {
            job.cancel()
            reject(ResultCode.BUSY)
        }
        try {
            job.await()
        } catch (error: kotlinx.coroutines.CancellationException) {
            currentCoroutineContext().ensureActive()
            throw BridgeException(Failure.INTERRUPTED)
        } finally {
            tx.compareAndSet(job, null)
        }
    }

    private fun checkReady(snapshot: DeviceSnapshot, sampleCount: Int) {
        val status = snapshot.status
        if (snapshot.config.gain.txMuted || status.playingTx || status.outputs != 0)
            reject(ResultCode.DENIED)
        if (status.model == 0 || status.readyKeys and PTT == 0 || status.timedOut and PTT != 0 ||
            sampleCount.toLong() + SAMPLE_RATE / 10 >= snapshot.config.ptt.limitSeconds.toLong() * SAMPLE_RATE
        ) reject(ResultCode.NOT_READY)
    }

    private suspend fun play(audio: SocketPeer, base: DeviceSnapshot, samples: ShortArray) {
        var keys: SocketPeer? = null
        var changed = false
        try {
            control.link.use { peer ->
                val fresh = control.sync(peer, full = true)
                control.checkBase(base)
                checkReady(fresh, samples.size)
                val released = control.release(peer)
                control.checkBase(base)
                checkReady(released, samples.size)
                changed = true
                direction(Direction.OFF)
                audio.changeDirection(Direction.TX)
                direction(Direction.TX)
                if (audio.lost.isCompleted) throw audio.lost.await()
                keys = peer
                peer.keys(PTT)
                val pressed = control.sync(peer)
                control.checkBase(base)
                if (pressed.status.outputs != PTT || pressed.status.timedOut != 0) reject(ResultCode.NOT_READY)
                state.update { it.copy(transmitting = true) }
            }
            val start = timeSource.markNow()
            val utc = clock()
            val blocks = maxOf(2, (samples.size - 1) / BLOCK_SAMPLES + 1)
            repeat(blocks) { i ->
                delay(i * 10L - start.elapsedNow().inWholeMilliseconds)
                currentCoroutineContext().ensureActive()
                val elapsed = start.elapsedNow().inWholeMilliseconds
                if (clock() - utc - elapsed !in -250..250)
                    throw BridgeException(Failure.CLOCK_CHANGED)
                if (elapsed - i * 10L > 60) throw BridgeException(Failure.TIMEOUT)
                control.checkBase(base)
                if (control.link.current !== keys) throw BridgeException(Failure.DISCONNECTED)
                audio.pcm(encodePcm(samples, i * BLOCK_SAMPLES))
            }
            // NOTE: 固件预缓冲 20 ms，FIFO 最多 60 ms。结束时给尾音留出整个 FIFO 的播放时间。
            delay(60)
        } finally {
            withContext(NonCancellable) {
                state.update { it.copy(transmitting = false) }
                try {
                    val peer = keys
                    if (peer != null && !peer.lost.isCompleted) {
                        try {
                            peer.transaction { control.release(peer) }
                        } catch (error: BridgeException) {
                            // NOTE: 无法确认松开时必须让固件撤销此连接的直控来源。
                            peer.close(error)
                            throw error
                        }
                    }
                } finally {
                    if (changed && !audio.lost.isCompleted) {
                        try {
                            audio.changeDirection(Direction.RX)
                            direction(Direction.RX)
                        } catch (error: BridgeException) {
                            audio.close(error)
                            throw error
                        }
                    }
                }
            }
        }
    }
}
