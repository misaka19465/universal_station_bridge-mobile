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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/** 只允许操作者主动连接时选择新的 USB 或使用不支持设备信息查询的旧固件。 */
internal suspend fun Transport.identify(expectedMac: String?): DeviceInfo? {
    val info = try {
        withTimeout(3000) { deviceInfo() }
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        throw error.asBridgeError(if (error is TimeoutCancellationException) Failure.TIMEOUT else Failure.UNREACHABLE)
    }
    if (expectedMac != null) {
        if (info == null) throw BridgeException(Failure.DEVICE_INFO_UNAVAILABLE)
        if (info.apMac != expectedMac) throw BridgeException(Failure.DEVICE_CHANGED)
    }
    return info
}

/** 首次连接共用一次复核。独立恢复的端点在握手前后各核对一次，再放行排队的操作。 */
internal class DeviceHandshake(
    private val transport: Transport,
    private val expectedMac: String?,
    private val onVerified: (DeviceInfo) -> Unit,
) {
    private val checks = Mutex()
    private var opened = 0
    private val confirmed = CompletableDeferred<Unit>()

    val canReconnect get() = expectedMac != null

    suspend fun verify() {
        val mac = expectedMac ?: throw BridgeException(Failure.DEVICE_INFO_UNAVAILABLE)
        // NOTE: C3 的 HTTP 与四条 WebSocket 共用连接槽，多个端点一起掉线时串行查询。
        checks.withLock { onVerified(checkNotNull(transport.identify(mac))) }
    }

    suspend fun afterOpen(retrying: Boolean) {
        if (retrying) return verify()
        if (expectedMac == null) return
        // NOTE: 四条路径可能在切换热点时先后建连。全部握手后再比对，之前不能读写业务数据。
        if (checks.withLock { ++opened } == Endpoint.entries.size) {
            verify()
            confirmed.complete(Unit)
        }
        confirmed.await()
    }
}
