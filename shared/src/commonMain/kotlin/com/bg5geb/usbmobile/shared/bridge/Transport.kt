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
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.utils.io.readBuffer
import io.ktor.websocket.Frame
import kotlinx.coroutines.cancel
import kotlinx.io.readByteArray
import kotlin.time.Duration.Companion.milliseconds

enum class Endpoint { CONTROL, AUDIO, A, B }

internal interface Socket {
    suspend fun receive(): Frame
    suspend fun send(frame: Frame)
    fun close()
}

internal interface Transport {
    /** 仅在固件明确返回 HTTP 404 时返回 null。 */
    suspend fun deviceInfo(): DeviceInfo?
    suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit)
    fun close()
}

internal class BridgeTransport(private val hostPort: String) : Transport {
    private val client = HttpClient(CIO) {
        followRedirects = false
        install(WebSockets) {
            maxFrameSize = 1024
            // NOTE: 串口可以长时间没有业务数据，主动探测才能发现单向断流。
            pingInterval = 750.milliseconds
        }
        HttpResponseValidator {
            validateResponse { response ->
                if (response.status == HttpStatusCode.Conflict && response.call.request.url.encodedPath.startsWith("/ws/")) {
                    throw BridgeException(Failure.OCCUPIED)
                }
            }
        }
    }

    override suspend fun deviceInfo(): DeviceInfo? =
        client.prepareGet("http://$hostPort/api/info") {
            header(HttpHeaders.CacheControl, "no-cache")
        }.execute { response ->
            if (response.status == HttpStatusCode.NotFound) return@execute null
            if (response.status != HttpStatusCode.OK || response.contentType()?.match(ContentType.Application.Json) != true ||
                (response.contentLength() ?: 0) !in 0..MAX_DEVICE_INFO_BYTES.toLong()
            ) throw BridgeException(Failure.DEVICE_INFO_UNAVAILABLE)
            // NOTE: 固件当前响应不超过 255 字节。即使未声明长度，也只读取到上限后的第一个字节。
            val bytes = response.bodyAsChannel().readBuffer(MAX_DEVICE_INFO_BYTES + 1L).readByteArray()
            decodeDeviceInfo(bytes)
        }

    override suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit) {
        // NOTE: webSocketSession 在 HttpClient 中独立握手，取消等待仍会占用路径。
        // NOTE: 使用作用域式握手，让端点协程同时拥有升级请求和后续会话。
        client.webSocket("ws://$hostPort/ws/${endpoint.name.lowercase()}") {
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
