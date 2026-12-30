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

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock

/** 各端点的等待队列相互独立。只有还未交给 socket 的操作可跨重连，队满时明确拒绝。 */
internal class EndpointLink(
    val id: Endpoint,
    private val transport: Transport,
    private val handshake: DeviceHandshake,
    private val publish: (EndpointState) -> Unit,
) {
    private data class Slot(val peer: SocketPeer? = null, val closed: Boolean = false)
    private val slot = MutableStateFlow(Slot())
    private val capacity = Semaphore(32)
    private val fifo = Mutex()
    val current get() = slot.value.peer?.takeUnless { it.lost.isCompleted }

    suspend fun <T : Any> use(block: suspend (SocketPeer) -> T): T {
        if (!capacity.tryAcquire()) throw BridgeException(Failure.OVERFLOW)
        try {
            return fifo.withLock {
                // NOTE: 等待轮询退出事务锁时也可能掉线。只在事务尚未开始时换用新连接。
                var result: T? = null
                while (result == null) {
                    val ready = slot.first { it.closed || it.peer?.lost?.isCompleted == false }
                    val peer = ready.peer ?: throw BridgeException(Failure.DISCONNECTED)
                    result = peer.tryTransaction { block(peer) }
                }
                result
            }
        } finally {
            capacity.release()
        }
    }

    fun close() {
        val peer = slot.value.peer
        slot.value = Slot(closed = true)
        peer?.close()
    }

    private suspend fun withPeer(retrying: Boolean, block: suspend (SocketPeer) -> Unit): Nothing = coroutineScope {
        if (retrying) handshake.verify()
        val timeout = launch {
            delay(3000)
            throw BridgeException(Failure.TIMEOUT)
        }
        transport.withSocket(id) { socket ->
            timeout.cancel()
            val peer = SocketPeer(socket, id)
            try {
                handshake.afterOpen(retrying)
                peer.welcome()
                block(peer)
            } finally {
                peer.close()
                slot.compareAndSet(Slot(peer), Slot())
            }
        }
        throw BridgeException(Failure.DISCONNECTED)
    }

    suspend fun run(
        established: () -> Boolean,
        initialize: suspend (SocketPeer) -> Unit,
        onData: (ByteArray) -> Unit,
        receiving: () -> Boolean,
        onLoss: () -> Unit,
    ) {
        var retries = 0
        publish(EndpointState(Connection.CONNECTING))
        while (true) {
            var connected = false
            val fault = try {
                withPeer(retrying = retries > 0) { peer ->
                    coroutineScope {
                        launch { peer.read(onData, receiving) }
                        initialize(peer)
                        if (peer.lost.isCompleted) throw peer.lost.await()
                        if (!slot.compareAndSet(Slot(), Slot(peer))) throw BridgeException(Failure.DISCONNECTED)
                        connected = true
                        retries = 0
                        publish(EndpointState(Connection.CONNECTED))
                        throw peer.lost.await()
                    }
                }
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                error.asBridgeError(Failure.UNREACHABLE)
            }
            if (connected) onLoss()
            if (!established() || retries == 3 || fault.failure == Failure.DEVICE_CHANGED ||
                fault.failure == Failure.DEVICE_INFO_UNAVAILABLE
            ) throw fault
            if (!handshake.canReconnect) throw BridgeException(Failure.DEVICE_INFO_UNAVAILABLE)
            publish(EndpointState(Connection.RETRYING, fault.failure, fault.code))
            delay(250L shl retries++)
        }
    }
}
