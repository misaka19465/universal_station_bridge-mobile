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

import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import io.ktor.websocket.Frame
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// NOTE: PCM3060 群延迟 ADC 17.4 帧、DAC 20 帧。AT32 按 216 帧水位和 48 帧输出 DMA 对齐。
//       RX 的 EOF 还要回退一整包。
private const val BRIDGE_NS = (216L + 48) * 1_000_000_000 / SAMPLE_RATE
internal const val RX_TO_EOF_NS = BRIDGE_NS + 174L * 100_000_000 / SAMPLE_RATE +
    BLOCK_SAMPLES * 1_000_000_000L / SAMPLE_RATE
private const val TX_FROM_BUS_US = (BRIDGE_NS + 20L * 1_000_000_000 / SAMPLE_RATE + 500) / 1000

/** 一次音频连接内的单调计时器映射。最短往返的中点估算仍有半个往返的不确定度。 */
internal class AudioClock private constructor(
    private val sent: TimeMark,
    private val deviceAtSendUs: Long,
    private val roundTripUs: Long,
) {
    fun nowUs() = deviceAtSendUs + sent.elapsedNow().inWholeMicroseconds

    companion object {
        suspend fun probe(peer: SocketPeer, source: TimeSource): AudioClock {
            var best: AudioClock? = null
            repeat(5) {
                val request = Frame.Text("timing")
                val sent = source.markNow()
                val reply = peer.request(request)
                val elapsed = sent.elapsedNow().inWholeMicroseconds
                val (received, replied) = timingReply(reply.text())
                // NOTE: 固件处理时间既不属于上行也不属于下行，计时分辨率可能使差值略小于零。
                val rtt = (elapsed - (replied - received)).coerceAtLeast(0)
                if (rtt < (best?.roundTripUs ?: Long.MAX_VALUE)) {
                    best = AudioClock(sent, received - rtt / 2, rtt)
                }
            }
            return checkNotNull(best)
        }
    }
}

/** 所有截止点使用同一次 UTC 读数和单调计时器。时隙由调用者选定，过期不得顺延。 */
internal class Ft8Transmission(
    slotStartMillis: Long,
    samples: Int,
    private val utcNanos: () -> Long,
    source: TimeSource,
) {
    private val started = source.markNow()
    private val utc = utcNanos()
    private val targetUs: Long
    val keyingFrames = KEYING_LEAD_MS * SAMPLE_RATE / 1000

    init {
        if (slotStartMillis !in 0..Long.MAX_VALUE / 1_000_000 || slotStartMillis % Ft8Constants.SLOT_MILLIS != 0L ||
            samples != Ft8Constants.NUM_TONES * (SAMPLE_RATE * Ft8Constants.SYMBOL_PERIOD_SEC).roundToInt()
        ) reject(ResultCode.INVALID)
        targetUs = slotStartMillis * 1000 + 500_000 - utc / 1000
        checkLead()
    }

    private fun remainingUs(): Long {
        val elapsed = started.elapsedNow().inWholeMicroseconds
        if ((utcNanos() - utc) / 1000 - elapsed !in -10_000L..10_000L) throw BridgeException(Failure.CLOCK_CHANGED)
        return targetUs - elapsed
    }

    private suspend fun waitFor(leadUs: Long) {
        val wait = remainingUs() - leadUs
        if (wait > 0) delay(wait.microseconds)
    }

    suspend fun prepare() {
        waitFor(450_000)
        checkLead()
    }

    fun checkLead() {
        // NOTE: 首包应在目标前约 61 ms 发出，另留一条调度命令的往返余量。设备还会复核截止点。
        if (remainingUs() < 75_000) throw BridgeException(Failure.TIMEOUT)
    }

    suspend fun beforeKeying() {
        waitFor(KEYING_LEAD_MS * 1000L)
        checkLead()
    }

    suspend fun schedule(peer: SocketPeer, device: AudioClock, frames: Int) {
        checkLead()
        val target = device.nowUs() + remainingUs() - TX_FROM_BUS_US
        scheduleReply(peer.request(Frame.Text("schedule $target $frames")).text())
    }

    suspend fun waitForBlock(index: Int) {
        // NOTE: 提前 55 ms 供 FIFO 预装，播放点仍由 DMA 帧号决定。
        val lead = TX_FROM_BUS_US + 55_000 - index * 10_000L
        waitFor(lead)
        if (lead - remainingUs() > 20_000) throw BridgeException(Failure.TIMEOUT)
    }

    suspend fun finish(peer: SocketPeer, frames: Int) {
        waitFor(-frames * 1_000_000L / SAMPLE_RATE - 15_000)
        remainingUs()
        checkPlayed(peer.request(Frame.Text("played")).text(), frames)
    }

    private companion object {
        // NOTE: 包含控制口复核、换向、按键和回读，计算 PTT 限时也要计入这段预算。
        const val KEYING_LEAD_MS = 250
    }
}
