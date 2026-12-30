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

import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8MessagePacker
import com.bg5geb.usbmobile.shared.ft8.PlatformFt8Dsp
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeNotNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FirmwareTest {
    private val launcher = """
        import sys
        from ws_fixture import server
        with server(sys.argv[2]) as open_ws:
            from contextlib import nullcontext
            with open_ws("a") if sys.argv[3] == "busy" else nullcontext():
                print("PORT", open_ws.port, flush=True)
                sys.stdin.readline()
    """.trimIndent()

    private class Connections(private val client: BridgeTransport) : Transport by client {
        val sockets = ConcurrentHashMap<Endpoint, Socket>()

        override suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit) =
            client.withSocket(endpoint) { socket ->
                sockets[endpoint] = socket
                block(socket)
            }

        fun drop(endpoint: Endpoint) = sockets.getValue(endpoint).close()
    }

    private fun firmware(
        fault: String = "",
        busy: Boolean = false,
        timeout: Long = 15_000,
        dac: File? = null,
        test: suspend DeviceSession.(Connections) -> Unit,
    ) {
        val elf = System.getenv("BRIDGE_ELF")
        assumeNotNull(elf)
        val process = ProcessBuilder("python", "-B", "-u", "-c", launcher, requireNotNull(elf), fault, if (busy) "busy" else "")
            .directory(File(requireNotNull(System.getProperty("bridge.fixtures"))))
            .apply { if (dac != null) environment()["PCM_TRACE"] = dac.absolutePath }
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()
        try {
            val lines = process.inputStream.bufferedReader()
            val port = lines.lineSequence().first { it.startsWith("PORT ") }.substringAfter(' ').toInt()
            val transport = Connections(BridgeTransport("127.0.0.1:$port"))
            val session = DeviceSession(transport)
            runBlocking {
                try {
                    withTimeout(timeout) {
                        session.connect()
                        val result = session.state.first { it.connection == Connection.CONNECTED || it.connection == Connection.FAILED }
                        if (!busy) assertEquals(Connection.CONNECTED, result.connection, result.toString())
                        session.test(transport)
                    }
                } finally {
                    session.close()
                    withTimeout(5000) { session.awaitClosed() }
                }
            }
        } finally {
            process.outputStream.close()
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
            assertEquals(0, process.exitValue())
        }
    }

    @Test
    fun coldStartSelectApplyAndReadBack() = firmware("factory") {
        val info = requireNotNull(currentState.deviceInfo)
        assertEquals(2, info.apiVersion)
        assertEquals("02:A0:05:00:1A:2B", info.apMac)
        assertEquals("USB-001A2B", info.ssid)
        assertEquals("linux", info.chip)
        assertEquals(3, info.configVersion)
        val initial = refresh()
        assertEquals(0, initial.status.model)
        assertEquals(7, initial.status.slot)
        assertEquals(0, initial.status.outputs)
        assertEquals(ResultCode.NOT_READY, assertFailsWith<BridgeException> { write(Port.A, byteArrayOf(1)) }.code)
        assertEquals(ResultCode.NOT_READY, assertFailsWith<BridgeException> { transmit(initial, ShortArray(480)) }.code)
        assertEquals(listOf(1, 2, 3, 4), initial.models.map { it.id })
        val selected = selectModel(initial, 4)
        assertEquals(4, selected.status.model)
        val edited = selected.config.copy(
            a = selected.config.a.copy(hubPort = 1),
            digital = Gain(-360, 15, false, true),
        )
        val applied = applyConfig(selected, edited)
        assertEquals(edited, applied.config)
        assertEquals(Storage.SAVED, applied.status.storage)
        assertEquals(ResultCode.STALE, assertFailsWith<BridgeException> { applyConfig(selected, selected.config) }.code)
        assertEquals(edited, refresh().config)
        state.first { it.connection == Connection.CONNECTED && it.reception == Reception.RECEIVING }
        assertEquals(Direction.RX, audioDirection())
        assertEquals(1, write(Port.A, byteArrayOf(1)))
        transmit(refresh(), ShortArray(480 * 3))
        assertEquals(0, refresh().status.outputs)
    }

    @Test
    fun enhancedRtsCanKeyAndReturnToNormalSerialUse() = firmware {
        val initial = refresh()
        val mapped = initial.settings.withMapping(Contact.PTT, LineSource.WEBSOCKET, Mapping.A_RTS)
            .withMapping(Contact.CW, LineSource.USB, Mapping.A_RTS)
        assertEquals(mapped.config, applyConfig(initial, mapped.config).config)
        setSignals(Port.A, 0)
        setSignals(Port.A, 2)
        val pressed = refresh()
        assertEquals(PTT, pressed.status.outputs)
        assertEquals(0, applyConfig(pressed, initial.config).status.outputs)
        setSignals(Port.A, 0)
        setSignals(Port.A, 2)
        assertEquals(0, refresh().status.outputs)
        setSignals(Port.A, 0)
    }

    @Test
    fun settingsRoundTripAfterReconnect() = firmware { network ->
        val snapshot = refresh()
        val edit = snapshot.settings.withPreset(Preset.DIGITAL).withAdc(Adc.HIGH)
            .withDb10(Preset.DIGITAL, false, -123).withMute(Preset.VOICE, true, true)
            .withHub(Port.A, 1).withMapping(Contact.CW, LineSource.USB, Mapping.A_DTR)
            .withUsage(Contact.CW, 0xe3).withLimit(Contact.PTT, 90)
            .withMode(KeyMode.IAMBIC_B).withSpeed(24).withSwap(true)
        editConfig(edit)
        submitConfig(edit)
        val applied = state.first { !it.saving }
        assertFalse(applied.showSaveActions)
        assertEquals(edit.config, applied.snapshot?.config)
        disconnect()
        state.first { it.connection == Connection.CLOSED }
        connect()
        val restored = state.first { it.connection == Connection.CONNECTED || it.connection == Connection.FAILED }
        assertEquals(edit.config, restored.snapshot?.config)
        assertEquals(Endpoint.entries.toSet(), network.sockets.keys)
    }

    @Test
    fun confirmedModelIsReadBackAndReceptionRestored() = firmware {
        val initial = refresh()
        assertEquals(4, initial.currentModel?.id)
        val stream = pcm.first().stream
        confirmModel(initial, 2)
        val selected = state.first {
            it.modelChange != ChangeState.APPLYING && it.connection == Connection.CONNECTED && it.receivingAudio
        }
        assertEquals(ChangeState.IDLE, selected.modelChange)
        val snapshot = requireNotNull(selected.snapshot)
        assertEquals("FT-450D", snapshot.currentModel?.radioName?.designation)
        assertEquals(2, snapshot.config.model)
        assertEquals(0, snapshot.status.outputs)
        assertEquals(Storage.SAVED, snapshot.status.storage)
        assertTrue(pcm.first { it.stream != stream }.stream > stream)
        disconnect()
        state.first { it.connection == Connection.CLOSED }
        connect()
        val restored = state.first { it.connection == Connection.CONNECTED || it.connection == Connection.FAILED }
        assertEquals(Connection.CONNECTED, restored.connection, restored.toString())
        assertEquals(snapshot.config, restored.snapshot?.config)
        assertEquals(1, write(Port.A, byteArrayOf(1)))
    }

    @Test
    fun timedFt8PlaysACompleteWaveformAndReleasesPtt() {
        val dac = Files.createTempFile("ft8-dac", ".raw").toFile()
        try {
            firmware(timeout = 35_000, dac = dac) {
                val message = Ft8Message(i3 = 1, callsignTo = "W1AW", callsignFrom = "BG5GEB", extraInfo = "-08")
                val wave = requireNotNull(Ft8MessagePacker.encodeWaveform48kPcm16(
                    message, 1750f, requireNotNull(PlatformFt8Dsp.current()),
                ))
                assertEquals(606720, wave.size)
                val base = refresh()
                val slot = (System.currentTimeMillis() / 15_000 + 1) * 15_000
                transmitFt8(base, wave, slot)
                assertTrue(System.currentTimeMillis() >= slot + 13_140)
                assertEquals(0, refresh().status.outputs)
                assertEquals(Direction.RX, audioDirection())
                assertEquals(480, pcm.first().samples.size)

                // NOTE: 模拟器两路时钟等速、增益为 0 dB，扣除前导静音后波形应逐点一致。
                val buffer = ByteBuffer.wrap(dac.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val out = ShortArray(buffer.remaining()).also { buffer.get(it) }
                val start = out.indexOfFirst { it != 0.toShort() } - wave.indexOfFirst { it != 0.toShort() }
                assertTrue(start >= 0 && start + wave.size <= out.size)
                assertTrue(wave.contentEquals(out.copyOfRange(start, start + wave.size)))
            }
        } finally {
            dac.delete()
        }
    }

    @Test
    fun fourLiveEndpointsAndStreaming() = firmware { transport ->
        val snapshot = refresh()
        assertEquals(4, snapshot.status.model)
        assertTrue(snapshot.status.usbConnected)
        assertEquals(Direction.RX, audioDirection())
        val pcm = pcm.first { it.samples[0] == Short.MIN_VALUE }
        assertEquals(480, pcm.samples.size)
        assertEquals(16384, pcm.samples[1].toInt())
        for (id in Endpoint.entries) {
            val failure = assertFailsWith<BridgeException> { transport.withSocket(id) {} }
            assertEquals(Failure.OCCUPIED, failure.failure)
        }
        delay(1800)
        for (port in Port.entries) {
            val coding = LineCoding(9600, 8, 0, 1)
            setCoding(port, coding)
            assertEquals(coding, lines(port).coding)
            setSignals(port, 0)
        }
        coroutineScope {
            Port.entries.map { port ->
                async {
                    val pattern = ByteArray(1024) { (it * 13 + port.ordinal).toByte() }
                    val received = mutableListOf<Byte>()
                    val stream = async(start = CoroutineStart.UNDISPATCHED) {
                        serialData.takeWhile {
                            if (it.port == port) received.addAll(it.bytes.toList())
                            received.size < pattern.size
                        }.collect {}
                    }
                    assertEquals(pattern.size, write(port, pattern))
                    stream.await()
                    assertEquals(pattern.toList(), received)
                }
            }.forEach { it.await() }
        }
        transmit(refresh(), ShortArray(480 * 15) { 123 })
        assertEquals(0, refresh().status.outputs)
        assertEquals(Direction.RX, audioDirection())
    }

    @Test
    fun occupiedPortRejectsEntireSession() = firmware(busy = true) { network ->
        val result = state.first { it.connection == Connection.FAILED && it.control.connection == Connection.CLOSED }
        assertEquals(Failure.OCCUPIED, result.a.failure)
        assertEquals(null, result.snapshot)
        delay(200)
        for (id in listOf(Endpoint.CONTROL, Endpoint.AUDIO, Endpoint.B)) network.withSocket(id) {}
    }

    @Test
    fun serialQueuesDuringReconnectWhileOtherEndpointsRemainUsable() = firmware { network ->
        val originals = network.sockets.toMap()
        network.drop(Endpoint.A)
        state.first { it.a.connection == Connection.RETRYING }
        coroutineScope {
            val received = mutableListOf<Byte>()
            val reader = async(start = CoroutineStart.UNDISPATCHED) {
                serialData.takeWhile {
                    if (it.port == Port.A) received.addAll(it.bytes.toList())
                    received.size < 4
                }.collect {}
            }
            val queued = (1..4).map { n ->
                async(start = CoroutineStart.UNDISPATCHED) { write(Port.A, byteArrayOf(n.toByte())) }
            }
            assertEquals(1, write(Port.B, byteArrayOf(7)))
            assertEquals(4, refresh().status.model)
            assertEquals(Direction.RX, audioDirection())
            pcm.first()
            queued.forEach { assertEquals(1, it.await()) }
            reader.await()
            assertEquals(listOf<Byte>(1, 2, 3, 4), received)
        }
        for (id in Endpoint.entries) assertEquals(id == Endpoint.A, originals[id] !== network.sockets[id])
    }

    @Test
    fun failedReconnectionsReleaseEveryPathAndDiscardQueuedWrites() = firmware { network ->
        network.drop(Endpoint.B)
        state.first { it.b.connection == Connection.RETRYING }
        network.withSocket(Endpoint.B) {
            coroutineScope {
                val pending = async(start = CoroutineStart.UNDISPATCHED) {
                    assertFailsWith<BridgeException> { write(Port.B, byteArrayOf(9)) }
                }
                state.first { it.b.failure == Failure.OCCUPIED }
                assertEquals(1, write(Port.A, byteArrayOf(8)))
                val end = state.first { it.connection == Connection.FAILED && it.snapshot == null }
                assertEquals(Failure.OCCUPIED, end.b.failure)
                assertEquals(Failure.DISCONNECTED, pending.await().failure)
            }
        }
        delay(100)
        connect()
        state.first { it.connection == Connection.CONNECTED }
        coroutineScope {
            val read = async(start = CoroutineStart.UNDISPATCHED) { serialData.first { it.port == Port.B } }
            write(Port.B, byteArrayOf(10))
            assertEquals(listOf<Byte>(10), read.await().bytes.toList())
        }
    }

    @Test
    fun interruptedTxReleasesSurvivingSide() {
        for (id in listOf(Endpoint.CONTROL, Endpoint.AUDIO)) firmware { network ->
            coroutineScope {
                val send = async {
                    assertFailsWith<BridgeException> { transmit(refresh(), ShortArray(SAMPLE_RATE * 2) { 2000 }) }
                }
                state.first { it.transmitting && it.outputs == PTT }
                network.drop(id)
                state.first { it.connection == Connection.RETRYING }
                send.await()
                if (id == Endpoint.CONTROL) assertEquals(Direction.RX, audioDirection())
                else assertEquals(0, refresh().status.outputs)
                state.first { it.connection == Connection.CONNECTED && it.reception == Reception.RECEIVING }
                assertEquals(0, refresh().status.outputs)
                assertFalse(currentState.transmitting)
            }
        }
    }

    @Test
    fun lostSerialAcknowledgementIsNotRetried() = firmware("lost_write") {
        val error = assertFailsWith<BridgeException> { write(Port.A, ByteArray(360) { 11 }) }
        assertEquals(ResultCode.SESSION, error.code)
        assertEquals(0, error.confirmedBytes)
        state.first { it.reception == Reception.RECEIVING && it.connection == Connection.CONNECTED }
        assertEquals(1, write(Port.A, byteArrayOf(42)))
    }

    @Test
    fun audioDriverFaultsDoNotLeavePttAsserted() {
        for (fault in listOf("i2s_failed", "i2s_stall", "lost_audio")) firmware(fault) {
            assertFailsWith<BridgeException> { transmit(refresh(), ShortArray(SAMPLE_RATE)) }
            state.first { it.connection == Connection.CONNECTED && it.reception == Reception.RECEIVING }
            assertEquals(0, refresh().status.outputs)
            assertEquals(Direction.RX, audioDirection())
        }
    }
}
