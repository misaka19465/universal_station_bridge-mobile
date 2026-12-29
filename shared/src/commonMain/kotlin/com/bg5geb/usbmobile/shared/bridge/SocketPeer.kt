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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun <T : Any> timed(ms: Long, block: suspend () -> T): T =
    withTimeoutOrNull(ms) { block() } ?: throw BridgeException(Failure.TIMEOUT)

internal fun Frame.text(): String {
    expectFrame(this is Frame.Text)
    return (this as Frame.Text).readText()
}

/** 一个握手周期内每次只允许一条待确认命令。回执不带序号，超时后必须丢弃整个连接。 */
internal class SocketPeer(private val socket: Socket, private val endpoint: Endpoint) {
    // NOTE: 重连到其他 USB 时可能读到相同的代次和配置，旧确认不能在新连接上生效。
    val identity = Any()
    private val commands = Mutex()
    private val pending = MutableStateFlow<CompletableDeferred<Frame>?>(null)
    val lost = CompletableDeferred<BridgeException>()

    /** 每次事务可包含多条相关命令。松键和轮询直接绑定原连接，不能进入下一次握手的队列。 */
    suspend fun <T : Any> transaction(block: suspend () -> T): T =
        tryTransaction(block) ?: throw lost.await()

    suspend fun <T : Any> tryTransaction(block: suspend () -> T): T? = commands.withLock {
        if (lost.isCompleted) return@withLock null
        try {
            block()
        } catch (error: BridgeException) {
            if (error.failure == Failure.MALFORMED) close(error)
            throw error
        }
    }

    fun close(error: BridgeException = BridgeException(Failure.DISCONNECTED)) {
        if (lost.complete(error)) {
            pending.value?.completeExceptionally(error)
            socket.close()
        }
    }

    suspend fun welcome() {
        if (endpoint == Endpoint.AUDIO) {
            val first = timed(2000) { socket.receive() }
            expectFrame(audioReply(first.text()) == Direction.RX)
        }
    }

    suspend fun read(onData: (ByteArray) -> Unit, receiving: () -> Boolean) {
        try {
            while (true) {
                val frame = if (endpoint == Endpoint.AUDIO) {
                    withTimeoutOrNull(1000) { socket.receive() } ?: run {
                        if (receiving()) throw BridgeException(Failure.TIMEOUT)
                        continue
                    }
                } else socket.receive()
                expectFrame(frame.fin && frame.data.size in 1..1024)
                if (endpoint != Endpoint.CONTROL && frame is Frame.Binary) {
                    onData(frame.data)
                } else {
                    val waiter = pending.value
                    if (waiter == null && endpoint == Endpoint.AUDIO) audioReply(frame.text())
                    expectFrame(waiter != null && pending.compareAndSet(waiter, null) && waiter.complete(frame))
                }
            }
        } catch (error: Exception) {
            close(error.asBridgeError())
        }
    }

    suspend fun request(frame: Frame): Frame {
        currentCoroutineContext().ensureActive()
        // NOTE: 调用者取消时也要收完已发送请求的回执，防止下一条指令误用旧回执。
        return withContext(NonCancellable) {
            val waiter = CompletableDeferred<Frame>()
            pending.value = waiter
            try {
                if (lost.isCompleted) throw lost.await()
                timed(1500) {
                    socket.send(frame)
                    waiter.await()
                }
            } catch (error: Exception) {
                throw error.asBridgeError().also(::close)
            } finally {
                pending.compareAndSet(waiter, null)
            }
        }
    }

    suspend fun pcm(bytes: ByteArray) {
        if (bytes.size !in 2..1024 || bytes.size % 2 != 0) reject(ResultCode.INVALID)
        if (lost.isCompleted) throw lost.await()
        try {
            timed(100) { socket.send(Frame.Binary(true, bytes)) }
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            throw error.asBridgeError().also(::close)
        }
    }

    suspend fun control(op: Op, data: ByteArray = byteArrayOf()): Reply {
        val frame = request(Frame.Binary(true, op.request(data)))
        expectFrame(frame is Frame.Binary)
        return op.reply(frame.data)
    }

    suspend fun keys(mask: Int) {
        if (mask !in 0..(PTT or CW)) reject(ResultCode.INVALID)
        control(Op.KEYS, byteArrayOf(mask.toByte()))
    }

    suspend fun changeDirection(direction: Direction) {
        val response = request(Frame.Text("direction ${direction.name.lowercase()}"))
        expectFrame(audioReply(response.text()) == direction)
    }
}
