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

import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal fun capturePacket(samples: ShortArray, route: Long, frame: Long, eofUs: Long): Frame.Binary {
    val stamp = epochBytes(route) + epochBytes(frame) + epochBytes(eofUs) + epochBytes(eofUs ushr 32)
    return Frame.Binary(true, encodePcm(samples, 0) + stamp)
}

internal class TestAudio(private val nowMillis: (() -> Long)? = null) {
    private var frame = 0L
    private fun nowUs() = 1_000_000L + (nowMillis?.invoke()?.times(1000) ?: frame * 1_000_000 / SAMPLE_RATE)

    fun reply(command: String) = Frame.Text(when (command) {
        "direction" -> "direction rx 0"
        "timing" -> nowUs().let { "timing $it $it" }
        else -> "$command 0"
    })

    fun packet(samples: ShortArray = ShortArray(BLOCK_SAMPLES)): Frame.Binary {
        val data = capturePacket(samples, 1, frame, nowUs())
        frame += BLOCK_SAMPLES
        return data
    }

    // NOTE: 命令回执可随时到达，只有 PCM 按 10 ms 节拍产生。
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun receive(messages: Channel<Frame>): Frame = select {
        messages.onReceive { it }
        onTimeout(10) { packet() }
    }
}

internal class Wire(val id: Endpoint) : Socket {
    private val audio = TestAudio()
    val messages = Channel<Frame>(Channel.UNLIMITED)
    val sent = mutableListOf<Frame>()
    var closed = false
    var noReply = false
    var epoch = 7L
    var pressed = false
    var selectionResult = ResultCode.STALE
    var applyResult = ResultCode.OK
    var acceptConfig = true
    var config = configBytes
    var storage = 0

    init {
        if (id == Endpoint.AUDIO) messages.trySend(Frame.Text("direction rx 0"))
    }

    override suspend fun receive(): Frame =
        if (id == Endpoint.AUDIO) audio.receive(messages) else messages.receive()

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
                    64 -> catalogBytes
                    6 -> { pressed = frame.data.u8(1) != 0; byteArrayOf() }
                    else -> error("unexpected control write")
                }
                Frame.Binary(true, byteArrayOf((op or 128).toByte(), 0) + epochBytes(epoch) + body)
            }
            Endpoint.AUDIO -> when (frame) {
                is Frame.Text -> audio.reply(frame.readText())
                else -> return
            }
            else -> if (frame is Frame.Binary) Frame.Text("write 0 ${frame.data.size}") else Frame.Text("lines 0 9600 8 0 1 0 0 0 0 123")
        }
        messages.send(reply)
    }
}

internal val testDeviceInfo = DeviceInfo(2, "USB", "esp32c3", "02:A0:05:00:1A:2B", "USB-001A2B", "dev", "1234abcd", 3)

internal class Network : Transport {
    var info = testDeviceInfo
    var queries = 0
    var onQuery: suspend (Int) -> Unit = {}
    override suspend fun deviceInfo(): DeviceInfo {
        onQuery(++queries)
        return info
    }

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

internal suspend fun TestScope.device(block: suspend (DeviceSession, Network) -> Unit) {
    val network = Network()
    val session = DeviceSession(network, StandardTestDispatcher(testScheduler))
    try {
        session.connect()
        session.state.first { it.connection == Connection.CONNECTED }
        assertEquals(Endpoint.entries.toSet(), network.sockets.keys)
        network.sockets.values.forEach { it.sent.clear() }
        block(session, network)
    } finally {
        session.close()
        session.awaitClosed()
        assertTrue(network.sockets.values.all { it.closed })
    }
}
