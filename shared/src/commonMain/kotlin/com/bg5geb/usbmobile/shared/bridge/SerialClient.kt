package com.bg5geb.usbmobile.shared.bridge

import io.ktor.websocket.Frame
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** 同一串口可在回执前后异步返回任意分块。连接或路由变化后应丢弃未解析完的帧。 */
class SerialChunk internal constructor(val port: Port, val stream: Long, val bytes: ByteArray)

internal class SerialClient(
    private val port: Port,
    val link: EndpointLink,
    private val state: MutableStateFlow<SessionState>,
    private val incoming: MutableSharedFlow<SerialChunk>,
    private val nextStream: () -> Long,
) {
    private var stream = 0L
    private var route: Routing? = null

    fun opened() {
        stream = nextStream()
        route = state.value.snapshot?.status?.port(port)?.routing
    }

    fun receive(bytes: ByteArray) {
        val routing = state.value.snapshot?.status?.port(port)?.routing
        if (routing != null && route != routing) opened()
        if (!incoming.tryEmit(SerialChunk(port, stream, bytes))) throw BridgeException(Failure.OVERFLOW)
    }

    suspend fun lines() = link.use { peer ->
        serialReply(peer.request(Frame.Text("lines")).text(), "lines")!!
    }

    suspend fun coding(coding: LineCoding) {
        send(Frame.Text(coding.command()), "coding")
    }

    suspend fun signals(value: Int) {
        if (value !in 0..3) reject(ResultCode.INVALID)
        send(Frame.Text("signals $value"), "signals", release = value == 0)
    }

    suspend fun write(bytes: ByteArray): Int {
        if (bytes.size !in 1..1024) reject(ResultCode.INVALID)
        send(Frame.Binary(true, bytes.copyOf()), "write")
        return bytes.size
    }

    private suspend fun send(frame: Frame, command: String, release: Boolean = false) {
        val before = state.value.snapshot
        link.use<Unit> { peer ->
            val now = state.value.snapshot
            if (!release && now != null) {
                if (before != null && !before.matches(now)) reject(ResultCode.STALE)
                val status = now.status.port(port)
                if (!status.ready) reject(ResultCode.NOT_READY)
                if (now.status.txDisabled || status.routing.writer != Writer.WEBSOCKET) reject(ResultCode.DENIED)
            }
            // NOTE: 控制口恢复期间其余端点仍可用。固件对每条串口命令独立核对实际路由和写端。
            serialReply(peer.request(frame).text(), command, frame.data.size)
        }
    }
}
