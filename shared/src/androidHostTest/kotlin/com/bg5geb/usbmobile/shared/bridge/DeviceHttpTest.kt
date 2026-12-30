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

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DeviceHttpTest {
    private data class Reply(
        val code: Int,
        val type: String = "application/json",
        val body: String = "",
        val chunked: Boolean = false,
    )

    @Test
    fun requiresSuccessfulDeviceInfoResponse() = runBlocking {
        val valid = """
            {"api_version":2,"product":"USB","chip":"esp32c3","ap_mac":"02:A0:05:00:1A:2B",
             "ssid":"USB-001A2B","firmware_version":"dev","firmware_build":"1234abcd","config_version":3}
        """.trimIndent()
        // NOTE: 超长部分是合法尾随空白，单靠 JSON 解析无法检测到。
        val oversized = valid + " ".repeat(MAX_DEVICE_INFO_BYTES)
        val invalid = listOf(
            Reply(302), Reply(404), Reply(409), Reply(500), Reply(200, "text/html", valid),
            Reply(200, body = oversized), Reply(200, body = oversized, chunked = true),
        )
        val replies = ConcurrentLinkedQueue(listOf(Reply(200, body = valid)) + invalid)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/info") { request ->
            request.use {
                val reply = replies.remove()
                if (reply.code == 302) it.responseHeaders.add("Location", "/other")
                it.responseHeaders.add("Content-Type", reply.type)
                val body = reply.body.encodeToByteArray()
                it.sendResponseHeaders(reply.code, if (reply.chunked) 0L else body.size.toLong())
                it.responseBody.write(body)
            }
        }
        server.start()
        val transport = BridgeTransport("127.0.0.1:${server.address.port}")
        try {
            assertEquals(testDeviceInfo, transport.identify(null))
            for (reply in invalid) {
                val error = assertFailsWith<BridgeException> { transport.identify(null) }
                assertEquals(Failure.DEVICE_INFO_UNAVAILABLE, error.failure, reply.toString())
            }
            assertEquals(0, replies.size)
        } finally {
            transport.close()
            server.stop(0)
        }
    }
}
