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

/** 时隙解码、报文去重与回环过滤。信号相消和跨时隙软合并由同一个原生解码器管理。 */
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
        deepBudgetMillis: Long = 3500L,
        onPassDecoded: ((passIndex: Int, newMessages: List<Ft8Message>, isDeep: Boolean) -> Unit)? = null,
    ): Ft8SlotResult = decodeSlotCancellable(
        samples = samples,
        utcMillis = utcMillis,
        depth = depth,
        ownCallsign = ownCallsign,
        deepBudgetMillis = deepBudgetMillis,
        onPassDecoded = onPassDecoded,
        isCancelled = { false },
    )

    internal fun decodeSlotCancellable(
        samples: FloatArray,
        utcMillis: Long,
        depth: Ft8DecodeDepth = Ft8DecodeDepth.DEEP,
        ownCallsign: String = "",
        deepBudgetMillis: Long = 3500L,
        onPassDecoded: ((passIndex: Int, newMessages: List<Ft8Message>, isDeep: Boolean) -> Unit)? = null,
        isCancelled: () -> Boolean,
    ): Ft8SlotResult {
        check(!closed) { "Ft8SlotDecoder is closed" }
        if (ownCallsign.isNotBlank()) seedCallsign(ownCallsign)

        val seenPayloads = LinkedHashSet<PayloadKey>()
        val allDecoded = ArrayList<Ft8Message>()
        var passCount = 0

        fun runPass(level: Ft8DecodeDepth) {
            if (isCancelled()) return
            val isDeep = level != Ft8DecodeDepth.FAST
            val count = native.decode(
                samples, utcMillis, level.nativeCode,
                budgetMillis = if (isDeep) deepBudgetMillis else 0L,
                commitHistory = level == depth && samples.size >= Ft8Constants.SLOT_SECONDS * Ft8Constants.SAMPLE_RATE,
            )
            val newlyDecoded = ArrayList<Ft8Message>()
            for (i in 0 until count) {
                if (isCancelled()) break
                val raw = native.result(i) ?: continue
                if (!seenPayloads.add(PayloadKey(raw.payload))) continue
                val msg = hashMap.toMessage(raw, utcMillis, dsp, isWeakSignal = isDeep || raw.softCombined)
                allDecoded += msg
                newlyDecoded += msg
            }
            passCount++
            if (!isCancelled() && (newlyDecoded.isNotEmpty() || passCount == 1)) {
                onPassDecoded?.invoke(passCount - 1, newlyDecoded, isDeep)
            }
        }

        runPass(Ft8DecodeDepth.FAST)
        if (depth != Ft8DecodeDepth.FAST) runPass(depth)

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
