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

import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.Endpoint
import com.bg5geb.usbmobile.shared.bridge.Socket
import com.bg5geb.usbmobile.shared.bridge.TestAudio
import com.bg5geb.usbmobile.shared.bridge.Transport
import com.bg5geb.usbmobile.shared.bridge.catalogBytes
import com.bg5geb.usbmobile.shared.bridge.configBytes
import com.bg5geb.usbmobile.shared.bridge.epochBytes
import com.bg5geb.usbmobile.shared.bridge.put16
import com.bg5geb.usbmobile.shared.bridge.statusBytes
import com.bg5geb.usbmobile.shared.bridge.testDeviceInfo
import com.bg5geb.usbmobile.shared.bridge.u8
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8MessagePacker
import com.bg5geb.usbmobile.shared.ft8.PlatformFt8Dsp
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ReceptionSessionNativeHostTest {

    private class NativeWire(val id: Endpoint, now: () -> Long) : Socket {
        private val audio = TestAudio(now)
        val incoming = Channel<Frame>(Channel.UNLIMITED)
        var closed = false
        private val epoch = 7L

        init {
            if (id == Endpoint.AUDIO) incoming.trySend(Frame.Text("direction rx 0"))
        }

        override suspend fun receive(): Frame = incoming.receive()

        override fun close() {
            closed = true
            incoming.close()
        }

        fun pushPcm(samples: ShortArray) {
            incoming.trySend(audio.packet(samples))
        }

        override suspend fun send(frame: Frame) {
            check(!closed)
            val reply = when (id) {
                Endpoint.CONTROL -> {
                    val op = frame.data.u8(0)
                    val body = when (op) {
                        2 -> statusBytes.copyOf().apply {
                            configBytes.copyInto(this, 34, 30, 44)
                            this[13] = configBytes[15]
                            put16(52, 0)
                        }
                        3 -> configBytes
                        64 -> catalogBytes
                        else -> byteArrayOf()
                    }
                    Frame.Binary(true, byteArrayOf((op or 128).toByte(), 0) + epochBytes(epoch) + body)
                }
                Endpoint.AUDIO -> when (frame) {
                    is Frame.Text -> audio.reply(frame.readText())
                    else -> return
                }
                else -> if (frame is Frame.Binary) Frame.Text("write 0 ${frame.data.size}") else Frame.Text("lines 0 9600 8 0 1 0 0 0 0 123")
            }
            incoming.send(reply)
        }
    }

    private class NativeTransport(private val now: () -> Long) : Transport {
        override suspend fun deviceInfo() = testDeviceInfo

        val sockets = mutableMapOf<Endpoint, NativeWire>()
        override suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit) {
            val wire = NativeWire(endpoint, now)
            sockets[endpoint] = wire
            block(wire)
        }
        override fun close() = Unit
    }

    @Test
    fun endToEnd48kUsbAudioDecodesRealFt8SignalsFiltersOwnEchoAndMergesEarlyFull() = runTest {
        val dsp = requireNotNull(PlatformFt8Dsp.current())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = NativeTransport { testScheduler.currentTime }

        val msgCq = Ft8Message(i3 = 1, callsignTo = "CQ", callsignFrom = "JA1XYZ", extraInfo = "PM95")
        val msgReply = Ft8Message(i3 = 1, callsignTo = "BG5GEB", callsignFrom = "W1AW", extraInfo = "-10")
        val msgEcho = Ft8Message(i3 = 1, callsignTo = "W1AW", callsignFrom = "BG5GEB", extraInfo = "R-08")

        val waveCq = assertNotNull(Ft8MessagePacker.encodeWaveform48kPcm16(msgCq, 1200f, dsp, amplitude = 0.25f))
        val waveReply = assertNotNull(Ft8MessagePacker.encodeWaveform48kPcm16(msgReply, 1750f, dsp, amplitude = 0.25f))
        val waveEcho = assertNotNull(Ft8MessagePacker.encodeWaveform48kPcm16(msgEcho, 2200f, dsp, amplitude = 0.25f))

        val slot48k = ShortArray(Ft8Constants.SLOT_SECONDS * Ft8Constants.USB_SAMPLE_RATE)
        for (i in waveCq.indices) {
            val sum = waveCq[i].toInt() + waveReply[i].toInt() + waveEcho[i].toInt()
            slot48k[24_000 + i] = sum.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        // NOTE: 模拟首包在时隙起点之后到达，包含组包和设备处理时间。
        val clock = { testScheduler.currentTime + 17L }
        val device = DeviceSession(transport, dispatcher, clock, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = true,
            deepBudgetMillis = 5000L,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.updatePreferences(ownCallsign = "BG5GEB", noiseReduction = false, decodeDepth = Ft8DecodeDepth.DEEP)
            reception.activate()
            runCurrent()

            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)
            val blockSize = 480
            val totalBlocks = slot48k.size / blockSize

            // 喂入前 13.6 秒（1360 块），触发提前解。
            for (i in 0 until 1360) {
                audioWire.pushPcm(slot48k.copyOfRange(i * blockSize, (i + 1) * blockSize))
                advanceTimeBy(10)
                runCurrent()
            }
            val earlySlot = reception.currentState.ft8Slots.firstOrNull { it.slotUtcMillis == 0L }
            assertNotNull(earlySlot, "Expected early decode at 13.5 s")
            assertFalse(earlySlot.isFinal)
            val earlyTexts = earlySlot.messages.map { reception.formatMessage(it) }
            assertTrue("CQ JA1XYZ PM95" in earlyTexts, "earlyTexts=$earlyTexts")
            assertTrue("BG5GEB W1AW -10" in earlyTexts, "earlyTexts=$earlyTexts")
            assertTrue(earlyTexts.none { "BG5GEB R-08" in it }, "Own TX echo must be filtered: $earlyTexts")

            // 喂入剩余 1.4 秒至 15.0 秒，触发完整解并去重合并。
            for (i in 1360 until totalBlocks) {
                audioWire.pushPcm(slot48k.copyOfRange(i * blockSize, (i + 1) * blockSize))
                advanceTimeBy(10)
                runCurrent()
            }
            val finalSlot = reception.currentState.ft8Slots.single { it.slotUtcMillis == 0L }
            assertTrue(finalSlot.isFinal)
            assertTrue(finalSlot.replyToMePresent)
            assertEquals(1, finalSlot.echoes.size)
            assertEquals("BG5GEB", finalSlot.echoes[0].plainCallsignFrom)

            val finalTexts = finalSlot.messages.map { reception.formatMessage(it) }
            assertEquals(1, finalTexts.count { it == "CQ JA1XYZ PM95" }, "Must deduplicate CQ early+full: $finalTexts")
            assertEquals(1, finalTexts.count { it == "BG5GEB W1AW -10" }, "Must deduplicate reply early+full: $finalTexts")
            assertTrue(finalTexts.none { "BG5GEB R-08" in it }, "Own TX echo must be filtered: $finalTexts")

            val replyMsg = finalSlot.messages.single { it.callsignFrom == "W1AW" }
            assertTrue(abs(replyMsg.freqHz - 1750f) < 3f, "freqHz=${replyMsg.freqHz}")
            assertFalse(reception.currentState.noDecodesAfterCompleteSlot)

            // 确认实时频谱帧持续产出并在 1750 Hz 处有峰值（bin ~ 280）。
            val frames = reception.recentSpectrumFrames()
            assertTrue(frames.size >= 90, "Expected >=90 spectrum frames, got ${frames.size}")
            val peak1750 = (275..288).maxOf { frames[frames.size / 2].bins[it] }
            assertTrue(peak1750 >= 180, "Expected strong FT8 peak near 1750 Hz, got $peak1750")
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }
}
