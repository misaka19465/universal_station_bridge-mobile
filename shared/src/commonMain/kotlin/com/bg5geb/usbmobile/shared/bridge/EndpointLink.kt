package com.bg5geb.usbmobile.shared.bridge

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock

/** 各端点的等待队列相互独立。只有还未交给 socket 的操作可跨重连，队满时明确拒绝。 */
internal class EndpointLink(
    val id: Endpoint,
    private val transport: Transport,
    private val publish: (EndpointState) -> Unit,
) {
    private data class Slot(
        val peer: SocketPeer? = null,
        val requested: Boolean = true,
        val failure: BridgeException? = null,
        val closed: Boolean = false,
    )
    private val slot = MutableStateFlow(Slot(requested = id == Endpoint.CONTROL))
    private val capacity = Semaphore(32)
    private val fifo = Mutex()
    val current get() = slot.value.peer?.takeUnless { it.lost.isCompleted }

    fun request() {
        slot.update { if (it.closed || it.requested) it else Slot() }
    }

    suspend fun <T : Any> use(block: suspend (SocketPeer) -> T): T {
        if (!capacity.tryAcquire()) throw BridgeException(Failure.OVERFLOW)
        try {
            request()
            return fifo.withLock {
                // NOTE: 等待轮询退出事务锁时也可能掉线。只在事务尚未开始时换用新连接。
                var result: T? = null
                while (result == null) {
                    val ready = slot.first { it.closed || it.failure != null || it.peer?.lost?.isCompleted == false }
                    ready.failure?.let { throw it }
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

    private suspend fun withPeer(block: suspend (SocketPeer) -> Unit): Nothing = coroutineScope {
        val timeout = launch {
            delay(3000)
            throw BridgeException(Failure.TIMEOUT)
        }
        transport.withSocket(id) { socket ->
            timeout.cancel()
            val peer = SocketPeer(socket, id)
            try {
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
        initialize: suspend (SocketPeer) -> Unit,
        onData: (ByteArray) -> Unit,
        receiving: () -> Boolean,
        onLoss: () -> Unit,
    ) {
        var retries = 0
        var established = false
        slot.first { it.requested && !it.closed }
        publish(EndpointState(Connection.CONNECTING))
        while (true) {
            var connected = false
            val fault = try {
                withPeer { peer ->
                    coroutineScope {
                        launch { peer.read(onData, receiving) }
                        initialize(peer)
                        if (peer.lost.isCompleted) throw peer.lost.await()
                        if (!slot.compareAndSet(Slot(), Slot(peer))) throw BridgeException(Failure.DISCONNECTED)
                        connected = true
                        established = true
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
            if (!established || retries == 3) {
                if (id != Endpoint.AUDIO) throw fault
                // NOTE: 音频口独占或故障不影响控制口。等待接收页显式重试，不能持续抢占。
                if (!slot.compareAndSet(Slot(), Slot(requested = false, failure = fault))) throw fault
                publish(EndpointState(Connection.FAILED, fault.failure, fault.code))
                slot.first { it.requested && !it.closed }
                established = false
                retries = 0
                publish(EndpointState(Connection.CONNECTING))
                continue
            }
            publish(EndpointState(Connection.RETRYING, fault.failure, fault.code))
            delay(250L shl retries++)
        }
    }
}
