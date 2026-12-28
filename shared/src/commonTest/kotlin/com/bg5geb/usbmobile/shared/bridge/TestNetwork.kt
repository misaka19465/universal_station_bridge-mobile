package com.bg5geb.usbmobile.shared.bridge

import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
internal class Wire(val id: Endpoint) : Socket {
    val messages = Channel<Frame>(Channel.UNLIMITED)
    val sent = mutableListOf<Frame>()
    var closed = false
    var noReply = false
    var dropReply: Op? = null
    var epoch = 7L
    var pressed = false
    var selectionResult = ResultCode.STALE
    var applyResult = ResultCode.OK
    var acceptConfig = true
    var config = configBytes
    var inhibited = false
    var storage = 0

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
                    2 -> statusBytes.copyOf().apply {
                        this[9] = if (pressed) 1 else 0
                        if (inhibited) this[2] = (u8(2) or 1).toByte()
                        config.copyInto(this, 11, 3, 5)
                        config.copyInto(this, 34, 30, 44)
                        this[13] = config[15]
                        put16(52, storage)
                    }
                    3 -> config
                    4 -> {
                        val result = if (frame.data.copyOfRange(1, 5).contentEquals(epochBytes(epoch))) applyResult else ResultCode.STALE
                        if (result != ResultCode.OK) {
                            messages.send(Frame.Binary(true, byteArrayOf(0x84.toByte(), result.ordinal.toByte()) + epochBytes(epoch)))
                            return
                        }
                        if (acceptConfig) config = frame.data.copyOfRange(5, 49)
                        epoch++
                        byteArrayOf()
                    }
                    5 -> {
                        inhibited = frame.data.u8(1) == 1
                        epoch++
                        byteArrayOf()
                    }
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
        if (id != Endpoint.CONTROL || dropReply?.id != frame.data.u8(0)) messages.send(reply)
    }
}

internal class Network : Transport {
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

internal suspend fun TestScope.device(streaming: Boolean = true, block: suspend (DeviceSession, Network) -> Unit) {
    val network = Network()
    val session = DeviceSession(network, StandardTestDispatcher(testScheduler))
    try {
        session.connect()
        session.state.first { it.connection == Connection.CONNECTED }
        assertEquals(setOf(Endpoint.CONTROL), network.sockets.keys)
        if (streaming) {
            session.audioDirection()
            for (port in Port.entries) session.lines(port)
            assertEquals(Endpoint.entries.toSet(), network.sockets.keys)
            network.sockets.values.forEach { it.sent.clear() }
        }
        block(session, network)
    } finally {
        session.close()
        session.awaitClosed()
        assertTrue(network.sockets.values.all { it.closed })
    }
}
