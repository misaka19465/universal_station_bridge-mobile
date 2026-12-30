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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/** 从首次四路握手到整机断联。重连只替换各自的 SocketPeer。 */
internal class LiveDevice(
    transport: Transport,
    apMac: String,
    private val state: MutableStateFlow<SessionState>,
    pcm: MutableSharedFlow<AudioBlock>,
    incoming: MutableSharedFlow<SerialChunk>,
    streams: MutableStateFlow<Long>,
    utcNanos: () -> Long,
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val nextStream = { streams.updateAndGet { it + 1 } }
    private val handshake = DeviceHandshake(transport, apMac) { info -> state.update { it.copy(deviceInfo = info) } }
    private val links = Endpoint.entries.associateWith { id ->
        EndpointLink(id, transport, handshake) { endpoint -> state.update { it.withEndpoint(id, endpoint) } }
    }
    val control = ControlClient(links.getValue(Endpoint.CONTROL), state)
    val audio = AudioClient(links.getValue(Endpoint.AUDIO), control, state, pcm, nextStream, utcNanos, timeSource)
    private val a = SerialClient(Port.A, links.getValue(Endpoint.A), state, incoming, nextStream)
    private val b = SerialClient(Port.B, links.getValue(Endpoint.B), state, incoming, nextStream)

    fun serial(port: Port) = if (port == Port.A) a else b

    suspend fun run() {
        val ended = CompletableDeferred<Pair<Endpoint, BridgeException>>()
        // NOTE: 停止发送时仍要借助健在的连接松键和退出 TX，随后统一结束读协程。
        val workers = SupervisorJob()
        val scope = CoroutineScope(currentCoroutineContext().minusKey(Job) + workers)
        var failure: Pair<Endpoint, BridgeException>? = null
        try {
            for ((id, link) in links) scope.launch {
                try {
                    link.run(
                        established = { state.value.connection in listOf(Connection.CONNECTED, Connection.RETRYING) },
                        initialize = { peer ->
                            when (id) {
                                Endpoint.CONTROL -> control.sync(peer, full = true)
                                Endpoint.AUDIO -> audio.opened(peer)
                                Endpoint.A -> a.opened()
                                Endpoint.B -> b.opened()
                            }
                        },
                        onData = { bytes ->
                            when (id) {
                                Endpoint.AUDIO -> audio.receive(bytes)
                                Endpoint.A -> a.receive(bytes)
                                Endpoint.B -> b.receive(bytes)
                                Endpoint.CONTROL -> throw BridgeException(Failure.MALFORMED)
                            }
                        },
                        receiving = { state.value.direction == Direction.RX },
                        onLoss = {
                            if (id == Endpoint.AUDIO || id == Endpoint.CONTROL) {
                                audio.interrupt()
                                if (id == Endpoint.CONTROL) state.update { it.copy(snapshot = null, draft = null) }
                                else audio.direction(Direction.OFF)
                            }
                        },
                    )
                } catch (error: Exception) {
                    if (isActive) ended.complete(id to error.asBridgeError())
                }
            }
            scope.launch { monitor() }
            scope.launch {
                while (true) {
                    delay(30_000)
                    audio.refreshTiming()
                }
            }
            failure = ended.await()
        } finally {
            withContext(NonCancellable) {
                audio.interrupt()
                audio.stop()
                links.values.forEach { it.close() }
                workers.cancelAndJoin()
                state.update {
                    if (failure == null) it.reset() else {
                        val (id, error) = failure
                        it.reset().withEndpoint(id, EndpointState(Connection.FAILED, error.failure, error.code))
                    }
                }
            }
        }
    }

    private suspend fun monitor() {
        while (true) {
            delay(if (state.value.transmitting) 100 else 400)
            val peer = control.link.current ?: continue
            try {
                peer.transaction {
                    val before = state.value.snapshot
                    val snapshot = control.sync(peer)
                    val status = snapshot.status
                    if (state.value.transmitting &&
                        (before?.matches(snapshot) != true || status.outputs != PTT ||
                            status.timedOut != 0 || !status.audioActive || snapshot.config.gain.txMuted)
                    ) audio.interrupt()
                }
            } catch (error: BridgeException) {
                peer.close(error)
            }
        }
    }
}
