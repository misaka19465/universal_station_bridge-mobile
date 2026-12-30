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

import com.bg5geb.usbmobile.shared.ft8.Ft8AudioPipeline
import com.bg5geb.usbmobile.shared.ft8.PlatformFt8Dsp
import io.ktor.websocket.Frame
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TimedReceptionTest {
    @Test
    fun fastClockAndLostPacketPreserveBothMarkersAfterTenMinutes() = reception(ppm = 20, drop = true)

    @Test
    fun slowClockDoesNotAccumulateDriftAcrossSlots() = reception(ppm = -20, drop = false)

    // NOTE: 设备微秒计时器和 DMA 共用时钟，和手机相差 20 ppm，十分钟共相差 144 个 12 kHz 样点。
    private fun reception(ppm: Int, drop: Boolean) = runTest {
        val epoch = 1_800_000_000_000L
        val lastSlot = epoch + 600_000L
        val network = Network()
        val rx = Channel<Frame>(Channel.UNLIMITED)
        rx.trySend(Frame.Text("direction rx 0"))
        val socket = object : Socket {
            override suspend fun receive(): Frame = rx.receive()
            override fun close() { rx.close() }
            override suspend fun send(frame: Frame) {
                assertEquals("timing", frame.text())
                val t = 3_000_000L + testScheduler.currentTime * (1_000_000L + ppm) / 1000
                rx.send(Frame.Text("timing $t $t"))
            }
        }
        val transport = object : Transport by network {
            override suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit) {
                if (endpoint == Endpoint.AUDIO) block(socket) else network.withSocket(endpoint, block)
            }
        }
        val device = DeviceSession(transport, StandardTestDispatcher(testScheduler),
            { epoch + testScheduler.currentTime }, testScheduler.timeSource)
        val pipeline = Ft8AudioPipeline(requireNotNull(PlatformFt8Dsp.current()))
        var gapCount = 0
        var out: FloatArray? = null
        val collection = launch(start = CoroutineStart.UNDISPATCHED) {
            device.pcm.collect { block ->
                if (block.discontinuity == AudioDiscontinuity.STREAM_GAP) ++gapCount
                for (slot in pipeline.push(block).capturedSlots) {
                    if (slot.isFullSlot && slot.slotStartUtcMillis == lastSlot) out = slot.samples12k
                }
            }
        }
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            // NOTE: 第 41 个时隙在第 2 秒和第 8 秒各放一个脉冲，中间可选丢失一包。
            val silence = ShortArray(BLOCK_SAMPLES)
            val pulse = ShortArray(BLOCK_SAMPLES).apply { this[3] = 30000 }
            repeat(61_510) { i ->
                if (drop && i == 60_500) return@repeat
                val eof = 16_467 + i * 10_000L
                val arrival = eof * 1000 / (1_000_000L + ppm) + 2
                delay(arrival - testScheduler.currentTime)
                val samples = if (i == 60_200 || i == 60_800) pulse else silence
                rx.send(capturePacket(samples, 1, i * 480L, 3_000_000L + eof))
            }
            runCurrent()
            assertEquals(if (drop) 1 else 0, gapCount)
            val pcm = requireNotNull(out)
            fun checkPulse(range: IntRange, packet: Int) {
                val peak = range.maxBy { abs(pcm[it]) }
                // NOTE: 输入下标 3 的脉冲在抽取后下标 8 达峰。按实际采样率独立计算 UTC 位置。
                val expected = packet * 120L * 1_000_000 / (1_000_000 + ppm) - 600 * 12_000 + 8
                assertTrue(abs(pcm[peak]) > 0.1f, "Missing pulse at $expected")
                assertTrue(abs(peak - expected) <= 8, "Expected peak near $expected, found $peak")
            }
            checkPulse(0 until 60_000, 60_200)
            checkPulse(60_000 until pcm.size, 60_800)
        } finally {
            collection.cancelAndJoin()
            device.close()
            device.awaitClosed()
            pipeline.close()
        }
    }
}
