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

import com.bg5geb.usbmobile.shared.ft8.Ft8CallsignHashMap
import com.bg5geb.usbmobile.shared.ft8.Ft8CapturedSlot
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.ft8.Ft8Dsp
import com.bg5geb.usbmobile.shared.ft8.Ft8DspUnavailable
import com.bg5geb.usbmobile.shared.ft8.Ft8EchoFilter
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8SlotDecoder
import com.bg5geb.usbmobile.shared.ft8.Ft8SlotResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/**
 * 串行 FT8 解码调度器。
 *
 * - 解码运行在独立单线程调度器上，绝不阻塞 48 kHz 音频采集与实时频谱计算。
 * - 支持 13.5 s 提前解（FAST）与 15.0 s 完整解（按配置深度），并通过渐进回调实时吐出每轮新解出的报文。
 * - 有界合并队列防止低算力设备积压音频缓冲：同一时隙的完整解覆盖未开始的提前解，新时隙到来时丢弃积压的陈旧待解任务。
 */
internal class Ft8DecodeScheduler(
    private val dsp: Ft8Dsp,
    private val hashMap: Ft8CallsignHashMap = Ft8CallsignHashMap(),
    decoderDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    parent: Job? = null,
    private val maxSubtractPasses: Int = 16,
    private val deepBudgetMillis: Long = 3500L,
    private val onDecodingChanged: (slotUtcMillis: Long?) -> Unit,
    private val onPassUpdate: (sequenceId: Long, slotUtcMillis: Long, messages: List<Ft8Message>, isFinal: Boolean, hadSignal: Boolean) -> Unit,
    private val onSlotFinished: (sequenceId: Long, result: Ft8SlotResult, isFullSlot: Boolean, hadSignal: Boolean, hash10: Map<Long, String>) -> Unit,
    private val onJobDropped: () -> Unit,
    private val onUnavailable: () -> Unit = {},
) : AutoCloseable {

    data class DecodeRequest(
        val sequenceId: Long,
        val slot: Ft8CapturedSlot,
        val depth: Ft8DecodeDepth,
        val ownCallsign: String,
        val hadSignal: Boolean,
        val generation: Long,
    )

    private val scope = CoroutineScope(SupervisorJob(parent) + decoderDispatcher)
    private val queueLock = Mutex()
    private val wakeup = Channel<Unit>(Channel.CONFLATED)

    private var pending: DecodeRequest? = null
    private var clearXslotPending = false
    private var pendingSeedCallsign: String? = null

    @Volatile
    private var generation = 0L

    @Volatile
    private var closed = false

    private val worker: Job = scope.launch {
        val decoder = try {
            Ft8SlotDecoder(dsp, hashMap = hashMap)
        } catch (_: Ft8DspUnavailable) {
            onUnavailable()
            return@launch
        }
        try {
            for (signal in wakeup) {
                while (!closed) {
                    val (shouldClearXslot, seedCall, next) = queueLock.withLock {
                        val clear = clearXslotPending
                        clearXslotPending = false
                        val call = pendingSeedCallsign
                        pendingSeedCallsign = null
                        val job = pending
                        pending = null
                        Triple(clear, call, job)
                    }
                    if (shouldClearXslot) {
                        decoder.clearCrossSlotHistory()
                    }
                    if (!seedCall.isNullOrBlank()) {
                        decoder.seedCallsign(seedCall)
                    }
                    val request = next ?: break
                    if (request.generation != generation) continue
                    runDecode(decoder, request)
                }
            }
        } finally {
            onDecodingChanged(null)
            decoder.close()
        }
    }

    fun seedCallsign(callsign: String) {
        if (closed || callsign.isBlank()) return
        scope.launch {
            queueLock.withLock { pendingSeedCallsign = callsign }
            wakeup.trySend(Unit)
        }
    }

    fun submit(
        sequenceId: Long,
        slot: Ft8CapturedSlot,
        depth: Ft8DecodeDepth,
        ownCallsign: String,
        hadSignal: Boolean,
    ) {
        if (closed) return
        val req = DecodeRequest(
            sequenceId = sequenceId,
            slot = slot,
            depth = if (slot.isFullSlot) depth else Ft8DecodeDepth.FAST,
            ownCallsign = ownCallsign,
            hadSignal = hadSignal,
            generation = generation,
        )
        scope.launch {
            var dropped = false
            queueLock.withLock {
                val existing = pending
                if (existing != null) {
                    // 同一接收时段的完整解直接取代尚未开始的提前解，不计作过载丢弃。
                    val replacingSameSlotEarly = existing.sequenceId == req.sequenceId &&
                        !existing.slot.isFullSlot && req.slot.isFullSlot
                    if (!replacingSameSlotEarly) {
                        dropped = true
                    }
                }
                pending = req
            }
            if (dropped) onJobDropped()
            wakeup.trySend(Unit)
        }
    }

    /** 切换机型、时钟跳变或断线重连时清空跨时隙缓存并取消陈旧待解任务。 */
    fun resetAndClearCrossSlot(cancelRunning: Boolean) {
        if (closed) return
        if (cancelRunning) generation++
        scope.launch {
            queueLock.withLock {
                clearXslotPending = true
                if (cancelRunning) pending = null
            }
            wakeup.trySend(Unit)
        }
    }

    private fun runDecode(decoder: Ft8SlotDecoder, request: DecodeRequest) {
        val utcMillis = request.slot.slotStartUtcMillis
        onDecodingChanged(utcMillis)
        try {
            val result = decoder.decodeSlotCancellable(
                samples = request.slot.samples12k,
                utcMillis = utcMillis,
                depth = request.depth,
                ownCallsign = request.ownCallsign,
                maxSubtractPasses = maxSubtractPasses,
                deepBudgetMillis = deepBudgetMillis,
                onPassDecoded = { _, newMessages, _ ->
                    if (newMessages.isNotEmpty()) {
                        val filtered = Ft8EchoFilter.filter(newMessages, request.ownCallsign).kept
                        if (filtered.isNotEmpty()) {
                            onPassUpdate(request.sequenceId, utcMillis, filtered, false, request.hadSignal)
                        }
                    }
                },
                isCancelled = { closed || request.generation != generation },
            )
            if (!closed && request.generation == generation) {
                val hash10 = decoder.hashMap.snapshot()[10].orEmpty()
                onSlotFinished(request.sequenceId, result, request.slot.isFullSlot, request.hadSignal, hash10)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            // NOTE: 单次解码异常不得拖垮解码调度器或中断连续音频接收。
        } finally {
            onDecodingChanged(null)
        }
    }

    internal suspend fun awaitIdle() {
        while (!closed) {
            val empty = queueLock.withLock { pending == null && !clearXslotPending }
            if (empty) break
            kotlinx.coroutines.yield()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        generation++
        wakeup.close()
        scope.cancel()
    }

    internal suspend fun awaitClosed() {
        worker.join()
    }
}

/** 合并同一时隙的提前解与完整解报文，按 77-bit payload 去重并优先采用完整解的 SNR/DT。 */
internal fun mergeFt8Messages(existing: List<Ft8Message>, incoming: List<Ft8Message>, preferIncoming: Boolean): List<Ft8Message> {
    if (existing.isEmpty()) return incoming
    if (incoming.isEmpty()) return existing
    val result = LinkedHashMap<MessageKey, Ft8Message>(existing.size + incoming.size)
    for (msg in existing) {
        result[MessageKey.of(msg)] = msg
    }
    for (msg in incoming) {
        val key = MessageKey.of(msg)
        if (preferIncoming || key !in result) {
            result[key] = msg
        }
    }
    return result.values.toList()
}

private class MessageKey private constructor(
    private val payload: ByteArray,
    private val fallback: String?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MessageKey) return false
        return if (fallback == null && other.fallback == null) {
            payload.contentEquals(other.payload)
        } else {
            fallback == other.fallback
        }
    }

    override fun hashCode(): Int = fallback?.hashCode() ?: payload.contentHashCode()

    companion object {
        fun of(msg: Ft8Message): MessageKey =
            if (msg.payload.isNotEmpty()) MessageKey(msg.payload, null)
            else MessageKey(ByteArray(0), "${msg.i3}|${msg.n3}|${msg.callsignTo}|${msg.callsignFrom}|${msg.extraInfo}")
    }
}
