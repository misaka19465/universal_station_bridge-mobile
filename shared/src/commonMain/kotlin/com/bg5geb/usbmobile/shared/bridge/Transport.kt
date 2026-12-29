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

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpResponseValidator
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.pingInterval
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.http.HttpStatusCode
import io.ktor.websocket.Frame
import kotlinx.coroutines.cancel
import kotlin.time.Duration.Companion.milliseconds

enum class Endpoint { CONTROL, AUDIO, A, B }

internal interface Socket {
    suspend fun receive(): Frame
    suspend fun send(frame: Frame)
    fun close()
}

internal interface Transport {
    suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit)
    fun close()
}

internal class WebSocketTransport(private val address: String) : Transport {
    private val client = HttpClient(CIO) {
        followRedirects = false
        install(WebSockets) {
            maxFrameSize = 1024
            // NOTE: 串口可以长时间没有业务数据，主动探测才能发现单向断流。
            pingInterval = 750.milliseconds
        }
        HttpResponseValidator {
            validateResponse { response ->
                if (response.status == HttpStatusCode.Conflict) throw BridgeException(Failure.OCCUPIED)
            }
        }
    }

    override suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit) {
        // NOTE: webSocketSession 在 HttpClient 中独立握手，取消等待仍会占用路径。
        // NOTE: 使用作用域式握手，让端点协程同时拥有升级请求和后续会话。
        client.webSocket("$address/ws/${endpoint.name.lowercase()}") {
            val session = this
            block(object : Socket {
                override suspend fun receive() = session.incoming.receive()
                override suspend fun send(frame: Frame) = session.send(frame)
                override fun close() = session.cancel()
            })
        }
    }

    override fun close() = client.close()
}

internal fun Throwable.asBridgeError(fallback: Failure = Failure.DISCONNECTED): BridgeException =
    this as? BridgeException ?: BridgeException(fallback, cause = this)
