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

package com.bg5geb.usbmobile.shared.ft8

import kotlin.time.TimeSource

/**
 * FT8 多轮解码编排器（Fast -> Deep + OSD + Fine-sync + Cross-slot -> 相干时域减法重解）。
 * 行为与最新 FT8AF FT8SignalListener + ft8_decode_jni.cpp 保持一致。
 */
class Ft8SlotDecoder(
    private val dsp: Ft8Dsp,
    val hashMap: Ft8CallsignHashMap = Ft8CallsignHashMap(),
    sampleRate: Int = Ft8Constants.SAMPLE_RATE,
    maxSamples: Int = Ft8Constants.SLOT_SECONDS * Ft8Constants.SAMPLE_RATE,
    minFreqHz: Int = Ft8Constants.MIN_FREQ_HZ,
    maxFreqHz: Int = Ft8Constants.MAX_FREQ_HZ,
) : AutoCloseable {
    private val native: Ft8NativeDecoder = dsp.createDecoder(sampleRate, maxSamples, minFreqHz, maxFreqHz)
        ?: throw Ft8DspUnavailable()
    private var closed = false

    fun seedCallsign(callsign: String) {
        if (closed) return
        hashMap.seedCallsign(callsign, dsp)
        native.seedCallsign(callsign)
    }

    /** 切换波段、频率或时钟跳变时清空跨时隙缓存。 */
    fun clearCrossSlotHistory() {
        if (!closed) native.clearXslot()
    }

    /** 对单时隙 12 kHz 浮点音频执行多轮解码并输出过滤后的报文。 */
    fun decodeSlot(
        samples: FloatArray,
        utcMillis: Long,
        depth: Ft8DecodeDepth = Ft8DecodeDepth.DEEP,
        ownCallsign: String = "",
        maxSubtractPasses: Int = 16,
        deepBudgetMillis: Long = 3500L,
        onPassDecoded: ((passIndex: Int, newMessages: List<Ft8Message>, isDeep: Boolean) -> Unit)? = null,
    ): Ft8SlotResult = decodeSlotCancellable(
        samples = samples,
        utcMillis = utcMillis,
        depth = depth,
        ownCallsign = ownCallsign,
        maxSubtractPasses = maxSubtractPasses,
        deepBudgetMillis = deepBudgetMillis,
        onPassDecoded = onPassDecoded,
        isCancelled = { false },
    )

    internal fun decodeSlotCancellable(
        samples: FloatArray,
        utcMillis: Long,
        depth: Ft8DecodeDepth = Ft8DecodeDepth.DEEP,
        ownCallsign: String = "",
        maxSubtractPasses: Int = 16,
        deepBudgetMillis: Long = 3500L,
        onPassDecoded: ((passIndex: Int, newMessages: List<Ft8Message>, isDeep: Boolean) -> Unit)? = null,
        isCancelled: () -> Boolean,
    ): Ft8SlotResult {
        check(!closed) { "Ft8SlotDecoder is closed" }
        if (ownCallsign.isNotBlank()) seedCallsign(ownCallsign)

        native.reset(utcMillis)
        native.feedFloat(samples)

        val seenPayloads = LinkedHashSet<PayloadKey>()
        val allDecoded = ArrayList<Ft8Message>()
        val pendingSubtract = ArrayList<Ft8RawDecode>()
        var passCount = 0

        fun runPass(isDeep: Boolean, markWeak: Boolean): List<Ft8Message> {
            if (isCancelled()) return emptyList()
            native.setDeep(isDeep)
            val candidates = native.findSync()
            val newlyDecoded = ArrayList<Ft8Message>()
            for (i in 0 until candidates) {
                if (isCancelled()) break
                val raw = native.analyze(i) ?: continue
                val key = PayloadKey(raw.payload)
                if (!seenPayloads.add(key)) continue
                val msg = hashMap.toMessage(raw, utcMillis, dsp, isWeakSignal = markWeak)
                allDecoded += msg
                newlyDecoded += msg
                pendingSubtract += raw
            }
            passCount++
            if (!isCancelled() && (newlyDecoded.isNotEmpty() || passCount == 1)) {
                onPassDecoded?.invoke(passCount - 1, newlyDecoded, isDeep)
            }
            return newlyDecoded
        }

        // Pass 0: Fast pass (20 LDPC iters, min_score=10, no OSD)
        runPass(isDeep = false, markWeak = false)

        if (!isCancelled() && depth.runsDeepPass) {
            // Pass 1: Deep pass (30 LDPC iters, min_score=5, OSD-2, fine-sync, cross-slot)
            runPass(isDeep = true, markWeak = true)

            // Pass 2+: Coherent time-domain subtraction + re-decode loop
            if (!isCancelled() && depth.runsSubtractLoop) {
                val startMark = TimeSource.Monotonic.markNow()
                var loop = 0
                while (loop < maxSubtractPasses && !isCancelled()) {
                    if (deepBudgetMillis > 0L && startMark.elapsedNow().inWholeMilliseconds >= deepBudgetMillis) {
                        break
                    }
                    if (pendingSubtract.isEmpty()) break
                    var subtractedAny = false
                    for (raw in pendingSubtract) {
                        if (isCancelled()) break
                        if (raw.a91.size >= Ft8Constants.PAYLOAD_BYTES &&
                            native.subtract(raw.a91, raw.freqHz, raw.timeSec)
                        ) {
                            subtractedAny = true
                        }
                    }
                    pendingSubtract.clear()
                    if (!subtractedAny || isCancelled()) break
                    val found = runPass(isDeep = true, markWeak = true)
                    loop++
                    if (found.isEmpty()) break
                }
            }
        }

        val filtered = Ft8EchoFilter.filter(allDecoded, ownCallsign)
        return Ft8SlotResult(
            utcMillis = utcMillis,
            messages = filtered.kept,
            echoes = filtered.echoes,
            junkDropped = filtered.junkCount,
            meanTimeOffsetSec = filtered.meanTimeOffsetSec,
            replyToMePresent = filtered.replyToMePresent,
            passes = passCount,
        )
    }

    override fun close() {
        if (!closed) {
            closed = true
            native.close()
        }
    }

    private class PayloadKey(val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean = other is PayloadKey && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }
}
