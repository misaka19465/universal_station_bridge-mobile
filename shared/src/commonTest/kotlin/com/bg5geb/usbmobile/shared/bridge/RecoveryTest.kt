package com.bg5geb.usbmobile.shared.bridge

import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RecoveryTest {
    private class Wire(val id: Endpoint) : Socket {
        val messages = Channel<Frame>(Channel.UNLIMITED)
        val sent = mutableListOf<Frame>()
        var closed = false
        var noReply = false
        var epoch = 7L
        var pressed = false
        var selectionResult = ResultCode.STALE

        init {
            if (id == Endpoint.AUDIO) messages.trySend(Frame.Text("direction rx 0"))
        }

        override suspend fun receive(): Frame {
            if (id == Endpoint.AUDIO && messages.isEmpty) {
                delay(10)
                if (!closed && messages.isEmpty) return Frame.Binary(true, ByteArray(960))
            }
            return messages.receive()
        }

        override fun close() {
            closed = true
            messages.close()
        }

        override suspend fun send(frame: Frame) {
            check(!closed)
            sent.add(frame)
            if (noReply) return
            val reply = when (id) {
                Endpoint.CONTROL -> {
                    val op = frame.data.u8(0)
                    if (op == Op.SELECT.id) {
                        epoch++
                        messages.send(Frame.Binary(true, byteArrayOf(0xc1.toByte(), selectionResult.ordinal.toByte()) + epochBytes(epoch)))
                        return
                    }
                    val body = when (op) {
                        2 -> statusBytes.copyOf().apply { this[9] = if (pressed) 1 else 0 }
                        3 -> configBytes
                        64 -> catalogBytes
                        6 -> { pressed = frame.data.u8(1) != 0; byteArrayOf() }
                        else -> error("unexpected control write")
                    }
                    Frame.Binary(true, byteArrayOf((op or 128).toByte(), 0) + epochBytes(epoch) + body)
                }
                Endpoint.AUDIO -> when (frame) {
                    is Frame.Text -> Frame.Text(if (frame.readText() == "direction") "direction rx 0" else frame.readText() + " 0")
                    else -> return
                }
                else -> if (frame is Frame.Binary) Frame.Text("write 0 ${frame.data.size}") else Frame.Text("lines 0 9600 8 0 1 0 0 0 0 123")
            }
            messages.send(reply)
        }
    }

    private class Network : Transport {
        val sockets = mutableMapOf<Endpoint, Wire>()
        val attempts = mutableListOf<Endpoint>()
        val blocked = mutableSetOf<Endpoint>()
        override suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit) {
            attempts.add(endpoint)
            if (endpoint in blocked) throw BridgeException(Failure.UNREACHABLE)
            block(Wire(endpoint).also { sockets[endpoint] = it })
        }
        override fun close() = Unit
    }

    private suspend fun TestScope.device(block: suspend (DeviceSession, Network) -> Unit) {
        val network = Network()
        val session = DeviceSession(network, StandardTestDispatcher(testScheduler))
        try {
            session.connect()
            session.state.first { it.connection == Connection.CONNECTED }
            assertEquals(Endpoint.entries.toSet(), network.sockets.keys)
            block(session, network)
        } finally {
            session.close()
            session.awaitClosed()
            assertTrue(network.sockets.values.all { it.closed })
        }
    }

    @Test
    fun onlyFailedEndpointQueuesAndDrainsInOrder() = runTest {
        device { session, network ->
            val original = network.sockets.toMap()
            original.getValue(Endpoint.A).close()
            session.state.first { it.a.connection == Connection.RETRYING }
            val bytes = byteArrayOf(1)
            val writes = (1..3).map {
                bytes[0] = it.toByte()
                async(start = CoroutineStart.UNDISPATCHED) { session.write(Port.A, bytes) }
            }
            bytes[0] = 4
            assertEquals(1, session.write(Port.B, bytes))
            assertEquals(7L, session.refresh().epoch)
            assertEquals(Direction.RX, session.audioDirection())
            assertTrue(writes.none { it.isCompleted })
            writes.forEach { assertEquals(1, it.await()) }
            val frames = network.sockets.getValue(Endpoint.A).sent
            assertEquals(listOf(1, 2, 3), frames.map { it.data.u8(0) })
            assertEquals(Connection.CONNECTED, session.currentState.connection)
            for (id in listOf(Endpoint.B, Endpoint.AUDIO, Endpoint.CONTROL)) {
                assertTrue(original[id] === network.sockets[id])
            }
        }
    }

    @Test
    fun controlAndAudioDrainSeparatelyWhileBothSerialPortsStayOnline() = runTest {
        device { session, network ->
            val originals = network.sockets.toMap()
            network.blocked.add(Endpoint.CONTROL)
            originals.getValue(Endpoint.CONTROL).close()
            originals.getValue(Endpoint.AUDIO).close()
            session.state.first { it.control.connection == Connection.RETRYING && it.audio.connection == Connection.RETRYING }
            val status = async(start = CoroutineStart.UNDISPATCHED) { session.refresh() }
            val audio = async(start = CoroutineStart.UNDISPATCHED) { session.audioDirection() }
            assertNull(session.currentState.snapshot)
            for (port in Port.entries) assertEquals(1, session.write(port, byteArrayOf(42)))
            advanceTimeBy(300)
            assertTrue(audio.isCompleted)
            assertEquals(Direction.RX, audio.await())
            assertFalse(status.isCompleted)
            assertEquals(Connection.RETRYING, session.currentState.connection)
            network.blocked.clear()
            assertEquals(7L, status.await().epoch)
            assertEquals(Connection.CONNECTED, session.currentState.connection)
            for (id in listOf(Endpoint.A, Endpoint.B)) assertTrue(originals[id] === network.sockets[id])
        }
    }

    @Test
    fun waitingForControlDoesNotReserveAudioOrPressPttAfterCancellation() = runTest {
        device { session, network ->
            val snapshot = session.refresh()
            network.sockets.getValue(Endpoint.CONTROL).close()
            session.state.first { it.control.connection == Connection.RETRYING }
            val tx = async {
                assertFailsWith<BridgeException> { session.transmit(snapshot, ShortArray(480)) }.failure
            }
            runCurrent()
            assertEquals(Direction.RX, session.audioDirection())
            assertEquals(Connection.RETRYING, session.currentState.control.connection)
            session.stopTransmission()
            assertEquals(Failure.INTERRUPTED, tx.await())
            session.state.first { it.connection == Connection.CONNECTED }
            assertFalse(network.sockets.getValue(Endpoint.CONTROL).pressed)
            assertTrue(network.sockets.getValue(Endpoint.AUDIO).sent.none { it is Frame.Binary })
        }
    }

    @Test
    fun rapidResumeStartsFreshAndManualDisconnectStaysClosed() = runTest {
        device { session, network ->
            val originals = network.sockets.toMap()
            val before = session.refresh()
            originals.getValue(Endpoint.A).close()
            session.state.first { it.a.connection == Connection.RETRYING }
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                assertFailsWith<BridgeException> { session.write(Port.A, byteArrayOf(42)) }
            }
            session.setForeground(false)
            session.setForeground(true)
            assertEquals(Failure.DISCONNECTED, pending.await().failure)
            session.state.first { it.connection == Connection.CONNECTED }
            assertTrue(originals.values.all { it.closed })
            assertTrue(network.sockets.getValue(Endpoint.A).sent.isEmpty())
            assertEquals(ResultCode.STALE, assertFailsWith<BridgeException> { session.confirmEnableTx(before) }.code)
            session.disconnect()
            session.state.first { it.connection == Connection.CLOSED }
            session.setForeground(false)
            session.setForeground(true)
            advanceTimeBy(2000)
            assertEquals(Connection.CLOSED, session.currentState.connection)
            assertEquals(8, network.attempts.size)
        }
    }

    @Test
    fun modelConfirmationUsesTheOriginalCatalogAndDoesNotReplayOnStaleOrRejection() = runTest {
        device { session, network ->
            val control = network.sockets.getValue(Endpoint.CONTROL)
            val base = session.refresh()
            assertTrue(session.currentState.canChooseModel)
            session.confirmModel(base, 4)
            assertEquals(ModelChange.IDLE, session.currentState.modelChange)
            assertEquals(ResultCode.UNSUPPORTED, assertFailsWith<BridgeException> { session.selectModel(base, 8) }.code)
            assertTrue(control.sent.none { it.data.u8(0) == Op.SELECT.id })

            session.confirmModel(base, 2)
            session.confirmModel(base, 3)
            assertEquals(ModelChange.APPLYING, session.currentState.modelChange)
            assertFalse(session.currentState.canChooseModel)
            val stale = session.state.first { it.modelChange == ModelChange.STALE }
            val latest = requireNotNull(stale.snapshot)
            assertEquals(8L, latest.epoch)
            assertEquals(4, latest.status.model)
            assertContentEquals("41070000000702".hexToByteArray(), control.sent.single { it.data.u8(0) == Op.SELECT.id }.data)
            assertEquals(ResultCode.STALE, assertFailsWith<BridgeException> { session.selectModel(base, 2) }.code)

            control.selectionResult = ResultCode.NOT_READY
            session.confirmModel(latest, 2)
            val rejected = session.state.first { it.modelChange == ModelChange.REJECTED }
            assertEquals(9L, rejected.snapshot?.epoch)
            assertEquals(4, rejected.snapshot?.currentModel?.id)
            assertEquals(2, control.sent.count { it.data.u8(0) == Op.SELECT.id })
            assertTrue(control.sent.none { it.data.u8(0) in 4..6 })
        }
    }

    @Test
    fun selectionTimeoutAndSameEpochReconnectRequireNewConfirmation() = runTest {
        device { session, network ->
            val first = network.sockets.getValue(Endpoint.CONTROL)
            val base = session.refresh()
            first.noReply = true
            session.confirmModel(base, 2)
            session.state.first { it.control.connection == Connection.RETRYING }
            session.state.first { it.modelChange == ModelChange.UNCONFIRMED && it.connection == Connection.CONNECTED }
            val second = network.sockets.getValue(Endpoint.CONTROL)
            assertTrue(second !== first)
            assertEquals(base.epoch, session.currentState.snapshot?.epoch)
            session.confirmModel(base, 2)
            session.state.first { it.modelChange == ModelChange.STALE }
            assertEquals(1, first.sent.count { it.data.u8(0) == Op.SELECT.id })
            assertTrue(second.sent.none { it.data.u8(0) == Op.SELECT.id })
        }
    }

    @Test
    fun enableRequiresCurrentEpochEvenBeforeNextPoll() = runTest {
        device { session, network ->
            val base = session.refresh()
            val control = network.sockets.getValue(Endpoint.CONTROL)
            control.epoch++
            assertEquals(ResultCode.STALE, assertFailsWith<BridgeException> { session.confirmEnableTx(base) }.code)
            assertEquals(8L, session.currentState.snapshot?.epoch)
            assertTrue(control.sent.none { it.data.u8(0) == Op.DISABLE.id })
        }
    }

    @Test
    fun threeFailuresCloseEverythingAndClearPendingAndCancelledWork() = runTest {
        device { session, network ->
            network.blocked.add(Endpoint.B)
            network.sockets.getValue(Endpoint.B).close()
            session.state.first { it.b.connection == Connection.RETRYING }
            val pending = (1..31).map {
                async(start = CoroutineStart.UNDISPATCHED) {
                    assertFailsWith<BridgeException> { session.write(Port.B, byteArrayOf(1)) }.failure
                }
            }
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) { session.lines(Port.B) }
            assertEquals(Failure.OVERFLOW, assertFailsWith<BridgeException> { session.lines(Port.B) }.failure)
            cancelled.cancel()
            advanceTimeBy(900)
            assertEquals(1, session.write(Port.A, byteArrayOf(0)))
            assertTrue(cancelled.isCancelled)
            assertTrue(pending.none { it.isCompleted })
            session.state.first { it.connection == Connection.FAILED && it.snapshot == null }
            assertEquals(4, network.attempts.count { it == Endpoint.B })
            assertTrue(network.sockets.values.all { it.closed })
            pending.forEach { assertEquals(Failure.DISCONNECTED, it.await()) }
            network.blocked.clear()
            session.connect()
            session.state.first { it.connection == Connection.CONNECTED }
            assertTrue(network.sockets.getValue(Endpoint.B).sent.isEmpty())
        }
    }

    @Test
    fun noReplayOnTimeoutAndExplicitDisconnectCancelsRecovery() = runTest {
        device { session, network ->
            val a = network.sockets.getValue(Endpoint.A)
            a.noReply = true
            val error = assertFailsWith<BridgeException> { session.write(Port.A, byteArrayOf(2)) }
            assertEquals(Failure.TIMEOUT, error.failure)
            assertNull(error.confirmedBytes)
            session.state.first { it.connection == Connection.RETRYING }
            session.state.first { it.connection == Connection.CONNECTED }
            assertTrue(network.sockets.getValue(Endpoint.A).sent.isEmpty())
            network.sockets.getValue(Endpoint.CONTROL).close()
            session.state.first { it.control.connection == Connection.RETRYING }
            assertNull(session.currentState.outputs)
            assertEquals(9600, session.lines(Port.A).coding?.baud)
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                assertFailsWith<BridgeException> { session.refresh() }
            }
            session.disconnect()
            advanceTimeBy(3000)
            assertEquals(Failure.DISCONNECTED, pending.await().failure)
            assertEquals(Connection.CLOSED, session.currentState.connection)
            assertEquals(1, network.attempts.count { it == Endpoint.CONTROL })
        }
    }

    @Test
    fun losingAudioReleasesPttAndLosingControlLeavesTxOnSurvivor() = runTest {
        for (lost in listOf(Endpoint.AUDIO, Endpoint.CONTROL)) {
            device { session, network ->
                val control = network.sockets.getValue(Endpoint.CONTROL)
                val audio = network.sockets.getValue(Endpoint.AUDIO)
                val result = async {
                    assertFailsWith<BridgeException> { session.transmit(session.refresh(), ShortArray(48000)) }
                }
                session.state.first { it.transmitting }
                assertTrue(control.pressed)
                network.sockets.getValue(lost).close()
                runCurrent()
                result.await()
                if (lost == Endpoint.AUDIO) {
                    assertFalse(control.pressed)
                    assertEquals(0, session.currentState.outputs)
                } else {
                    assertEquals("direction rx", (audio.sent.last() as Frame.Text).readText())
                    assertNull(session.currentState.outputs)
                }
                session.state.first { it.connection == Connection.CONNECTED }
                assertFalse(session.currentState.transmitting)
                assertFalse(network.sockets.getValue(Endpoint.CONTROL).pressed)
            }
        }
    }
}
