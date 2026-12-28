package com.bg5geb.usbmobile.shared.bridge

import java.io.File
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
            with open_ws("a") as probe:
                port = probe.remote_address[1]
                if sys.argv[3] != "busy":
                    probe.close()
                print("PORT", port, flush=True)
                sys.stdin.readline()
    """.trimIndent()

    private class Connections(private val client: WebSocketTransport) : Transport by client {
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
        streaming: Boolean = true,
        test: suspend DeviceSession.(Connections) -> Unit,
    ) {
        val elf = System.getenv("BRIDGE_ELF")
        assumeNotNull(elf)
        val process = ProcessBuilder("python", "-B", "-u", "-c", launcher, requireNotNull(elf), fault, if (busy) "busy" else "")
            .directory(File(requireNotNull(System.getProperty("bridge.fixtures"))))
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()
        try {
            val lines = process.inputStream.bufferedReader()
            val port = lines.lineSequence().first { it.startsWith("PORT ") }.substringAfter(' ').toInt()
            val transport = Connections(WebSocketTransport("ws://127.0.0.1:$port"))
            val session = DeviceSession(transport)
            runBlocking {
                try {
                    withTimeout(15_000) {
                        session.connect()
                        val result = session.state.first { it.connection == Connection.CONNECTED || it.connection == Connection.FAILED }
                        assertEquals(Connection.CONNECTED, result.connection, result.toString())
                        if (streaming) {
                            session.audioDirection()
                            for (id in Port.entries) session.lines(id)
                        }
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
    fun coldStartSelectApplyAndReadBack() = firmware("factory", streaming = false) { network ->
        val initial = refresh()
        assertEquals(0, initial.status.model)
        assertEquals(7, initial.status.slot)
        assertTrue(initial.status.txDisabled)
        assertEquals(listOf(1, 2, 3, 4), initial.models.map { it.id })
        val selected = selectModel(initial, 4)
        assertTrue(selected.status.txDisabled)
        val edited = selected.config.copy(
            a = selected.config.a.copy(writer = Writer.WEBSOCKET),
            digital = Gain(-360, 15, false, true),
        )
        val applied = applyConfig(selected, edited)
        assertEquals(edited, applied.config)
        assertEquals(Storage.SAVED, applied.status.storage)
        assertEquals(ResultCode.STALE, assertFailsWith<BridgeException> { applyConfig(selected, selected.config) }.code)
        assertEquals(edited, refresh().config)
        assertEquals(setOf(Endpoint.CONTROL), network.sockets.keys)
        requestReception()
        state.first { it.connection == Connection.CONNECTED && it.reception == Reception.RECEIVING }
        assertEquals(Direction.RX, audioDirection())
        assertEquals(ResultCode.DENIED, assertFailsWith<BridgeException> { write(Port.A, byteArrayOf(1)) }.code)
    }

    @Test
    fun settingsRoundTripAfterReconnectWithoutOpeningStreamEndpoints() = firmware(streaming = false) { network ->
        val snapshot = refresh()
        val edit = snapshot.settings.withPreset(Preset.DIGITAL).withAdc(Adc.HIGH)
            .withDb10(Preset.DIGITAL, false, -123).withMute(Preset.VOICE, true, true)
            .withWriter(Port.A, Writer.USB).withMapping(Contact.CW, Writer.USB, Mapping.A_DTR)
            .withUsage(Contact.CW, 0xe3).withLimit(Contact.PTT, 90)
            .withMode(KeyMode.IAMBIC_B).withSpeed(24).withSwap(true)
        editConfig(edit)
        submitConfig(edit)
        val applied = state.first { !it.saving }
        assertFalse(applied.showSaveActions)
        assertEquals(edit.config, applied.snapshot?.config)
        assertEquals(snapshot.status.txDisabled, applied.snapshot?.status?.txDisabled)
        disconnect()
        state.first { it.connection == Connection.CLOSED }
        connect()
        val restored = state.first { it.connection == Connection.CONNECTED || it.connection == Connection.FAILED }
        assertEquals(edit.config, restored.snapshot?.config)
        assertEquals(setOf(Endpoint.CONTROL), network.sockets.keys)
    }

    @Test
    fun confirmedModelIsReadBackWithTxInhibitedAndReceptionRestored() = firmware {
        val initial = refresh()
        assertFalse(initial.status.txDisabled)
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
        assertTrue(snapshot.status.txDisabled)
        assertEquals(Storage.SAVED, snapshot.status.storage)
        assertTrue(pcm.first { it.stream != stream }.stream > stream)
        disconnect()
        state.first { it.connection == Connection.CLOSED }
        connect()
        val restored = state.first { it.connection == Connection.CONNECTED || it.connection == Connection.FAILED }
        assertEquals(Connection.CONNECTED, restored.connection, restored.toString())
        assertEquals(snapshot.config, restored.snapshot?.config)
        assertTrue(restored.snapshot!!.status.txDisabled)
    }

    @Test
    fun fourLiveEndpointsAndStreaming() = firmware { transport ->
        val snapshot = refresh()
        assertEquals(4, snapshot.status.model)
        assertFalse(snapshot.status.txDisabled)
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
        val locked = disableTx()
        assertTrue(locked.status.txDisabled)
        assertFalse(confirmEnableTx(locked).status.txDisabled)
    }

    @Test
    fun occupiedPortAllowsConfigurationUntilSerialIsRequested() = firmware(busy = true, streaming = false) { network ->
        val base = refresh()
        editConfig(base.settings.withSpeed(25))
        submitConfig(requireNotNull(currentState.draft))
        val applied = state.first { it.configChange != ChangeState.APPLYING }
        assertEquals(25, applied.snapshot?.config?.wpm)
        assertEquals(setOf(Endpoint.CONTROL), network.sockets.keys)
        assertFailsWith<BridgeException> { lines(Port.A) }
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
                state.first { (if (id == Endpoint.AUDIO) it.audio else it.control).connection == Connection.RETRYING }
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
