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
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.qso.Ft8Problem
import com.bg5geb.usbmobile.shared.qso.Ft8QsoSession
import com.bg5geb.usbmobile.shared.qso.Ft8Tuning
import com.bg5geb.usbmobile.shared.radio.FrequencySource
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.DecodeColors
import com.bg5geb.usbmobile.shared.reception.DecodeHighlighter
import com.bg5geb.usbmobile.shared.reception.MessageEntry
import com.bg5geb.usbmobile.shared.reception.Ft8SlotRecord
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import io.ktor.websocket.Frame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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

    private fun TestScope.keepReceiving(device: DeviceSession, audio: Audio) = backgroundScope.launch {
        // NOTE: 等待下次发射期间也必须像真实设备一样持续送入 RX 数据，否则音频连接会超时。
        while (true) {
            delay(10)
            val t = testScheduler.currentTime
            if (device.currentState.direction == Direction.RX) {
                audio.replies.send(capturePacket(ShortArray(BLOCK_SAMPLES), 1, t * 48, 3_000_000 + t * 1000))
            }
        }
    }

    @Test
    fun dxRetunesQueuedWaveformOnlyWhenLinkedAndMaintainsThePlannedStart() = runTest {
        connected { device, audio, control ->
            val dispatcher = StandardTestDispatcher(testScheduler)
            val rx = MutableStateFlow(ReceptionState())
            val radio = MutableStateFlow(
                RigFrequencyState(active = true, source = FrequencySource.RIG, effectiveFreqHz = 14_074_000L),
            )
            val encoded = mutableListOf<Float>()
            val session = Ft8QsoSession(device, rx, radio, dispatcher, dispatcher,
                sender = { it.plainCallsignFrom }, clock = { 15_000 + testScheduler.currentTime },
                encode = { encoded += it.freqHz; ShortArray(606720) },
            )
            val stream = keepReceiving(device, audio)
            var tuning = Ft8Tuning(1200, 1900, false, true, 3500)
            val follow = session.observeDx({ tuning }) { tuning = it }
            fun receive(sequence: Long, hz: Int) {
                val message = Ft8Message(callsignTo = "CQ", callsignFrom = "JA1ABC", freqHz = hz.toFloat())
                rx.value = ReceptionState(ft8Slots = listOf(Ft8SlotRecord(sequence * 15_000, listOf(message), sequenceId = sequence)))
                runCurrent()
            }
            try {
                device.state.first { it.direction == Direction.RX }
                session.setStation("BG5GEB", "OL97")
                session.setTarget("JA1ABC", "PM95")
                session.start(tuning)
                runCurrent()
                receive(1, 1360)
                assertEquals(1360, tuning.rxHz)
                assertEquals(1900, tuning.txHz)
                assertEquals(listOf(1900f), encoded)
                session.stop()
                runCurrent()
                tuning = tuning.toggleLink()
                session.start(tuning)
                runCurrent()
                receive(2, 1490)
                assertEquals(1490, tuning.rxHz)
                assertEquals(1490, tuning.txHz)
                assertEquals(listOf(1900f, 1360f, 1490f), encoded)
                advanceTimeBy(30_000)
                assertFalse(control.pressed)
                assertEquals(1490f, session.currentState.sent.single().freqHz)
                assertEquals(30_000L, session.currentState.sent.single().utcMillis)
            } finally {
                follow.cancel()
                stream.cancel()
                session.close()
            }
        }
    }

    @Test
    fun correctingPredictedDoubleTapCancelsOnlyItsPendingTransmission() = runTest {
        connected { device, audio, control ->
            val dispatcher = StandardTestDispatcher(testScheduler)
            val rig = RigFrequencyState(active = true, source = FrequencySource.RIG, effectiveFreqHz = 14_074_000L)
            val session = Ft8QsoSession(device, MutableStateFlow(ReceptionState()), MutableStateFlow(rig),
                dispatcher, dispatcher, sender = { it.plainCallsignFrom },
                clock = { 15_000 + testScheduler.currentTime }, encode = { ShortArray(606720) })
            val stream = keepReceiving(device, audio)
            val tuning = Ft8Tuning(1200, 1900, false, true, 3500)
            val colors = DecodeHighlighter(DecodeColors(""), false, "BG5GEB", null, rig, "FT8")
            val other = Ft8Message(callsignFrom = "JA1ABC", callsignTo = "K1ABC", freqHz = 1200f)
            val a = MessageEntry("a", 15000, "", message = other)
            val b = MessageEntry("b", 15000, "", message = other.copy(callsignFrom = "HL2XYZ", callsignTo = "CQ", freqHz = 1250f))
            fun tap() = session.press(a, null, b, .95, colors)
            fun startPrediction() {
                val first = checkNotNull(tap())
                val second = checkNotNull(session.press(b, a, null, .1, colors))
                assertTrue(checkNotNull(session.reply(first, second, tuning)).openQso)
                runCurrent()
                assertTrue(session.currentState.armed)
                assertEquals("HL2XYZ", session.currentState.dxCall)
            }
            try {
                device.state.first { it.direction == Direction.RX }
                session.setStation("BG5GEB", "OL97")
                startPrediction()
                val correction = checkNotNull(tap())
                assertTrue(correction.immediate)
                assertFalse(checkNotNull(session.reply(correction, null, tuning)).openQso)
                runCurrent()
                assertEquals("JA1ABC", session.currentState.dxCall)
                assertFalse(session.currentState.armed)
                advanceTimeBy(16000)
                assertTrue(audio.sentAt.isEmpty())
                assertFalse(control.pressed)

                session.setStation("BG5GEB", "OL98")
                startPrediction()
                session.stop()
                runCurrent()
                session.start(tuning)
                runCurrent()
                assertEquals(null, tap())
                session.stop()
                runCurrent()

                session.setStation("BG5GEB", "OL97")
                startPrediction()
                val queued = checkNotNull(tap())
                device.state.first { it.transmitting }
                assertTrue(control.pressed)
                assertEquals(null, tap())
                assertEquals(null, session.reply(queued, null, tuning))
                assertEquals("HL2XYZ", session.currentState.dxCall)
                assertTrue(control.pressed)
            } finally {
                session.close()
                stream.cancel()
            }
        }
    }

    @Test
    fun qsoCancelsOnDialChangeOrStopAndOnlyRecordsCompletedPlayback() = runTest {
        connected { device, audio, control ->
            val dispatcher = StandardTestDispatcher(testScheduler)
            val rx = MutableStateFlow(ReceptionState())
            val radio = MutableStateFlow(
                RigFrequencyState(active = true, source = FrequencySource.RIG, effectiveFreqHz = 14_074_000L),
            )
            val tuning = Ft8Tuning(1200, 1900, false, true, 3500)
            var expected = "CQ BG5GEB OL97"
            val session = Ft8QsoSession(device, rx, radio, dispatcher, dispatcher,
                sender = { it.plainCallsignFrom }, clock = { 15_000 + testScheduler.currentTime },
                encode = {
                    assertEquals(expected, it.formattedText())
                    assertEquals(1900f, it.freqHz)
                    ShortArray(606720)
                },
            )
            val stream = keepReceiving(device, audio)
            try {
                device.state.first { it.direction == Direction.RX }
                session.setStation("bg5geb", "ol97")
                session.start(tuning)
                runCurrent()
                assertTrue(session.currentState.armed)
                radio.value = radio.value.copy(effectiveFreqHz = 7_074_000L)
                runCurrent()
                assertFalse(session.currentState.armed)
                assertEquals(Ft8Problem.INTERRUPTED, session.currentState.problem)
                session.start(tuning)
                runCurrent()
                session.stop()
                advanceTimeBy(16_000)
                assertFalse(control.pressed)
                assertTrue(audio.sentAt.isEmpty())
                assertTrue(session.currentState.sent.isEmpty())
                session.start(tuning)
                advanceTimeBy(30_000)
                assertTrue(control.pressed)
                session.stop()
                runCurrent()
                assertFalse(control.pressed)
                assertTrue(session.currentState.sent.isEmpty())
                session.start(tuning)
                advanceTimeBy(45_000)
                assertFalse(session.currentState.armed)
                assertFalse(control.pressed)
                assertEquals(90_000L, session.currentState.sent.single().utcMillis)
                session.selectCustom("tnx 73")
                expected = "TNX 73"
                assertFalse(session.currentState.armed)
                session.start(tuning)
                advanceTimeBy(45_000)
                assertFalse(session.currentState.armed)
                assertFalse(control.pressed)
                assertEquals(listOf("CQ BG5GEB OL97", expected), session.currentState.sent.map { it.formattedText() })
                assertEquals(0, session.currentState.sent.last().i3)
            } finally {
                stream.cancel()
                session.close()
            }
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
