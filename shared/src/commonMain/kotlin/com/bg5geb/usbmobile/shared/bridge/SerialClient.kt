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

internal const val SIGNAL_RTS = 2
internal const val LINE_PENDING = 16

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

    /** 自动握手必须绑定原始控制快照。普通 signals 仍允许操作者显式键控。 */
    suspend fun handshakeRts(
        control: ControlClient,
        base: DeviceSnapshot,
        asserted: Boolean,
        valid: (SessionState) -> Boolean,
    ) {
        val serialPeer = link.current ?: reject(ResultCode.NOT_READY)
        val controlPeer = control.link.current ?: reject(ResultCode.NOT_READY)
        if (base.connection !== controlPeer.identity) reject(ResultCode.STALE)
        serialPeer.transaction {
            val lines = serialReply(serialPeer.request(Frame.Text("lines")).text(), "lines")!!
            if (asserted && (lines.outputs and LINE_PENDING != 0 || lines.credit == 0)) reject(ResultCode.BUSY)
            // NOTE: 锁内回读配置，把自动握手和本机的配置写入串行化，避免等待期间映射已切换。
            controlPeer.transaction {
                val latest = control.sync(controlPeer)
                val current = state.value
                if (!base.matches(latest) || current.snapshot?.matches(latest) != true ||
                    current.configChange == ChangeState.APPLYING || current.modelChange == ChangeState.APPLYING ||
                    latest.config.rtsMapped(port) || !latest.status.port(port).ready || !valid(current)
                ) reject(ResultCode.STALE)
                val value = if (asserted) lines.webSocket or SIGNAL_RTS else lines.webSocket and SIGNAL_RTS.inv()
                serialReply(serialPeer.request(Frame.Text("signals $value")).text(), "signals")
                Unit
            }
        }
    }

    suspend fun write(bytes: ByteArray, valid: ((SessionState) -> Boolean)? = null): Int {
        if (bytes.size !in 1..1024) reject(ResultCode.INVALID)
        send(Frame.Binary(true, bytes.copyOf()), "write", valid = valid)
        return bytes.size
    }

    private suspend fun send(
        frame: Frame,
        command: String,
        release: Boolean = false,
        valid: ((SessionState) -> Boolean)? = null,
    ) {
        val before = state.value.snapshot
        link.use<Unit> { peer ->
            val latest = state.value
            if (valid != null && !valid(latest)) reject(ResultCode.STALE)
            val now = latest.snapshot
            if (!release && now != null) {
                if (before != null && !before.matches(now)) reject(ResultCode.STALE)
                if (!now.status.port(port).ready) reject(ResultCode.NOT_READY)
            }
            // NOTE: 控制口恢复期间其余端点仍可用。固件对每条串口命令独立核对实际路由和端口就绪状态。
            serialReply(peer.request(frame).text(), command, frame.data.size)
        }
    }
}
