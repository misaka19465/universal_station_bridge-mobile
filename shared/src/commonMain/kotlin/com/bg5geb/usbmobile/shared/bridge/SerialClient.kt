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
    private var target: SerialTarget? = null

    fun opened() {
        stream = nextStream()
        target = state.value.snapshot?.status?.port(port)?.target
    }

    fun receive(bytes: ByteArray) {
        val current = state.value.snapshot?.status?.port(port)?.target
        if (current != null && target != current) opened()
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
                if (!now.status.port(port).ready) reject(ResultCode.NOT_READY)
            }
            // NOTE: 控制口恢复期间其余端点仍可用。固件对每条串口命令独立核对实际路由和端口就绪状态。
            serialReply(peer.request(frame).text(), command, frame.data.size)
        }
    }
}
