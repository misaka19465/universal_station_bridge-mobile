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
import io.ktor.websocket.Frame
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AudioTimingTest {
    private class Audio(private val now: () -> Long) : Socket {
        val replies = Channel<Frame>(Channel.UNLIMITED)
        val commands = mutableListOf<String>()
        val sentAt = mutableListOf<Long>()
        var wallJump = 0L
        var rejectTiming = false
        var scheduleCode = 0
        var probes = 0

        init {
            replies.trySend(Frame.Text("direction rx 0"))
        }

        override suspend fun receive() = replies.receive()
        override fun close() { replies.close() }
        override suspend fun send(frame: Frame) {
            if (frame is Frame.Binary) {
                assertEquals(960, frame.data.size)
                sentAt.add(now())
                return
            }
            val command = frame.text()
            commands.add(command)
            val answer = when {
                command == "timing" && rejectTiming -> "error 2"
                command == "timing" -> {
                    // 首次探测上行拥塞。其余请求上下行各 1 ms，固件排队 4 ms。
                    val received = 3_000_000 + (now() + 1) * 1000
                    delay(if (probes++ % 5 == 0) 16 else 6)
                    "timing $received ${received + 4000}"
                }
                command.startsWith("schedule ") -> "schedule $scheduleCode"
                command == "played" -> "played 4294967280 606704"
                else -> "$command 0"
            }
            replies.send(Frame.Text(answer))
        }
    }

    private suspend fun TestScope.connected(
        block: suspend (DeviceSession, Audio, Wire) -> Unit,
    ) {
        val network = Network()
        val audio = Audio { testScheduler.currentTime }
        val transport = object : Transport by network {
            override suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit) {
                if (endpoint == Endpoint.AUDIO) block(audio) else network.withSocket(endpoint, block)
            }
        }
        val session = DeviceSession(transport, StandardTestDispatcher(testScheduler),
            { 15_000L + testScheduler.currentTime + audio.wallJump }, testScheduler.timeSource)
        try {
            session.connect()
            session.state.first { it.connection == Connection.CONNECTED }
            block(session, audio, network.sockets.getValue(Endpoint.CONTROL))
        } finally {
            session.close()
            session.awaitClosed()
        }
    }

    @Test
    fun timestampsSurviveJitterOneMissingPacketAndFrameCounterWrap() = runTest {
        connected { session, audio, _ ->
            suspend fun packet(route: Long, frame: Long, eof: Long): AudioBlock {
                val result = async(start = CoroutineStart.UNDISPATCHED) { session.pcm.first() }
                audio.replies.send(capturePacket(ShortArray(BLOCK_SAMPLES), route, frame, eof))
                return result.await()
            }
            val first = packet(1, 0xfffffe20L, 3_030_000)
            assertEquals(15_040L, first.receivedAtMillis)
            assertEquals(15_014_137_500L, first.firstSampleUtcNanos)
            assertEquals(180_000L + 360 - 198, Ft8AudioPipeline.decimatedStart(first.firstSampleUtcNanos))
            delay(350)
            val next = packet(1, 0, 3_040_000)
            assertEquals(first.stream, next.stream)
            assertEquals(first.firstSampleUtcNanos + 10_000_000, next.firstSampleUtcNanos)
            val gap = packet(1, 960, 3_060_000)
            assertEquals(AudioDiscontinuity.STREAM_GAP, gap.discontinuity)
            assertEquals(next.firstSampleUtcNanos + 20_000_000, gap.firstSampleUtcNanos)
            assertTrue(gap.stream > next.stream)
            assertEquals(AudioDiscontinuity.STREAM_GAP, packet(2, 1440, 3_070_000).discontinuity)
        }
    }

    @Test
    fun schedulesBusFrameWithoutChargingPreloadTwiceAndWaitsForPlayback() = runTest {
        connected { session, audio, ctl ->
            session.transmitFt8(session.refresh(), ShortArray(606720), 15_000)
            assertEquals("schedule 3494083 606720", audio.commands.single { it.startsWith("schedule") })
            assertEquals(1264, audio.sentAt.size)
            audio.sentAt.forEachIndexed { i, at -> assertTrue(at - i * 10L in 439L..440L) }
            assertEquals(listOf("played", "direction rx"), audio.commands.takeLast(2))
            assertTrue(testScheduler.currentTime >= 13_155)
            assertFalse(ctl.pressed)
            assertEquals(Direction.RX, session.currentState.direction)
        }
    }

    @Test
    fun rejectedClockProbeStopsFt8BeforeChangingDirectionOrPressingPtt() = runTest {
        connected { session, audio, ctl ->
            audio.rejectTiming = true
            val error = assertFailsWith<BridgeException> {
                session.transmitFt8(session.refresh(), ShortArray(606720), 15_000)
            }
            assertEquals(ResultCode.UNSUPPORTED, error.code)
            assertFalse("direction tx" in audio.commands)
            assertTrue(ctl.sent.none { it.data.u8(0) == Op.KEYS.id })
            assertTrue(audio.sentAt.isEmpty())
            assertEquals(Direction.RX, session.currentState.direction)
        }
    }

    @Test
    fun invalidOrExpiredSlotAndCancelledWaitNeverPressPtt() = runTest {
        connected { session, audio, ctl ->
            val base = session.refresh()
            val wave = ShortArray(606720)
            suspend fun invalid(slot: Long, samples: ShortArray = wave) =
                assertFailsWith<BridgeException> { session.transmitFt8(base, samples, slot) }
            assertEquals(ResultCode.INVALID, invalid(15_001).code)
            assertEquals(ResultCode.INVALID, invalid(15_000, ShortArray(480)).code)
            assertEquals(Failure.TIMEOUT, invalid(0).failure)
            val tx = async { invalid(30_000) }
            advanceTimeBy(100)
            session.stopTransmission()
            assertEquals(Failure.INTERRUPTED, tx.await().failure)
            assertTrue(ctl.sent.none { it.data.u8(0) == Op.KEYS.id && it.data.u8(1) != 0 })
            assertTrue(audio.sentAt.isEmpty())
        }
    }

    @Test
    fun shortPttLimitRejectsBeforeSwitchingAudioDirection() = runTest {
        connected { session, audio, ctl ->
            ctl.config = ctl.config.copyOf().apply { put16(16, 12) }
            val error = assertFailsWith<BridgeException> {
                session.transmitFt8(session.refresh(), ShortArray(606720), 15_000)
            }
            assertEquals(ResultCode.NOT_READY, error.code)
            assertFalse("direction tx" in audio.commands)
            assertTrue(ctl.sent.none { it.data.u8(0) == Op.KEYS.id })
            assertTrue(audio.sentAt.isEmpty())
        }
    }

    @Test
    fun rejectedScheduleAndWallJumpRestoreReceivingAndReleasePtt() = runTest {
        connected { session, audio, ctl ->
            val wave = ShortArray(606720)
            audio.scheduleCode = 5
            val rejected = assertFailsWith<BridgeException> { session.transmitFt8(session.refresh(), wave, 15_000) }
            assertEquals(ResultCode.NOT_READY, rejected.code)
            assertTrue(audio.sentAt.isEmpty())
            assertFalse(ctl.pressed)
            assertEquals(Direction.RX, session.currentState.direction)
            audio.scheduleCode = 0
            val tx = async {
                assertFailsWith<BridgeException> { session.transmitFt8(session.refresh(), wave, 15_000) }
            }
            session.state.first { it.transmitting }
            audio.wallJump = 20
            assertEquals(Failure.CLOCK_CHANGED, tx.await().failure)
            assertFalse(ctl.pressed)
            assertTrue(audio.sentAt.isEmpty())
            assertEquals(Direction.RX, session.currentState.direction)
        }
    }

    @Test
    fun malformedTimestampsAndIncompletePlaybackAreRejected() {
        assertFailsWith<BridgeException> { timingReply("timing 123 122") }
        assertFailsWith<BridgeException> { timingReply("timing -1 123") }
        assertFailsWith<BridgeException> { decodePcm(ByteArray(960)) }
        assertFailsWith<BridgeException> { decodeStamp(ByteArray(960)) }
        assertFailsWith<BridgeException> { decodeStamp(ByteArray(976) { -1 }) }
        assertFailsWith<BridgeException> { checkPlayed("played 1 606720", 606720) }
    }
}
