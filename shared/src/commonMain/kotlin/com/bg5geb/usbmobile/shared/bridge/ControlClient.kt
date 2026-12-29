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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class ControlClient(
    val link: EndpointLink,
    private val state: MutableStateFlow<SessionState>,
) {
    suspend fun refresh() = link.use { sync(it, full = true) }

    suspend fun sync(peer: SocketPeer, full: Boolean = false): DeviceSnapshot {
        // NOTE: 端口上线等事件也会改变 epoch。只重试读取，不能把跨代次的响应合成快照。
        repeat(3) {
            val reply = peer.control(Op.STATUS)
            val status = decodeStatus(reply.body)
            val cached = state.value.snapshot
            val snapshot = if (!full && cached != null && cached.connection === peer.identity &&
                reply.epoch == cached.epoch && status.slot == cached.status.slot &&
                status.model == cached.status.model && status.modelMask == cached.status.modelMask
            ) {
                cached.copy(status = status)
            } else {
                val config = peer.control(Op.CONFIG)
                val directory = peer.control(Op.MODELS)
                if (reply.epoch != config.epoch || reply.epoch != directory.epoch) return@repeat
                val catalog = decodeCatalog(directory.body)
                val settings = decodeConfig(config.body)
                expectFrame(catalog.slot == status.slot && catalog.model == status.model)
                expectFrame(catalog.models.sumOf { 1L shl it.id } == status.modelMask)
                expectFrame(settings.slot == status.slot && settings.model == status.model)
                expectFrame(settings.a == status.a.target && settings.b == status.b.target)
                if (settings.model != 0) {
                    expectFrame(catalog.models.any { settings.isValidFor(it) })
                }
                DeviceSnapshot(peer.identity, config.epoch, status, settings, catalog.models)
            }
            if (peer.lost.isCompleted) throw peer.lost.await()
            state.update {
                val failed = status.storage == Storage.FAILED && it.configChange != ChangeState.APPLYING &&
                    it.snapshot?.status?.storageCode != status.storageCode
                it.copy(snapshot = snapshot, saveNotice = if (failed) SaveNotice(storageFailed = true) else it.saveNotice).syncEdits()
            }
            return snapshot
        }
        reject(ResultCode.STALE)
    }

    fun checkBase(base: DeviceSnapshot) {
        if (state.value.snapshot?.matches(base) != true) reject(ResultCode.STALE)
    }

    private suspend fun change(base: DeviceSnapshot, op: Op, payload: ByteArray) = link.use { peer ->
        checkBase(base)
        try {
            peer.control(op, payload)
        } catch (error: BridgeException) {
            if (error.failure == Failure.REJECTED) sync(peer, full = true)
            throw error
        }
        sync(peer, full = true)
    }

    suspend fun apply(base: DeviceSnapshot, config: DeviceConfig): DeviceSnapshot {
        if (config.slot != base.status.slot || config.model != base.status.model ||
            base.models.none { config.isValidFor(it) }
        ) reject(ResultCode.INVALID)
        val snapshot = change(base, Op.APPLY, epochBytes(base.epoch) + config.encode())
        if (snapshot.config != config) reject(ResultCode.STALE)
        return snapshot
    }

    /** 在同一连接中处理保存与轮询的竞争。只有固件明确拒绝过期代次时才重试写入。 */
    suspend fun submit(draft: ConfigDraft): DeviceSnapshot = link.use { peer ->
        if (peer.identity !== draft.base.connection) throw BridgeException(Failure.DISCONNECTED)
        var latest = state.value.snapshot ?: throw BridgeException(Failure.DISCONNECTED)
        repeat(3) {
            if (!draft.samePreset(latest) || latest.presetState != PresetState.SELECTED) reject(ResultCode.STALE)
            val merged = draft.merged(latest)
            if (merged.problem != null) reject(ResultCode.INVALID)
            if (merged.config == latest.config && latest.status.storage != Storage.FAILED) return@use latest
            try {
                peer.control(Op.APPLY, epochBytes(latest.epoch) + merged.config.encode())
            } catch (error: BridgeException) {
                if (error.failure != Failure.REJECTED) throw error
                latest = sync(peer, full = true)
                if (error.code != ResultCode.STALE) throw error
                return@repeat
            }
            return@use sync(peer, full = true)
        }
        reject(ResultCode.STALE)
    }

    suspend fun select(base: DeviceSnapshot, model: Int): DeviceSnapshot {
        val snapshot = change(base, Op.SELECT, epochBytes(base.epoch) + byteArrayOf(base.status.slot.toByte(), model.toByte()))
        if (snapshot.status.slot != base.status.slot || snapshot.status.model != model) reject(ResultCode.STALE)
        return snapshot
    }

    suspend fun release(peer: SocketPeer): DeviceSnapshot {
        try {
            peer.keys(0)
        } catch (error: BridgeException) {
            if (error.code != ResultCode.STALE) throw error
            sync(peer, full = true)
            peer.keys(0)
        }
        return sync(peer)
    }
}
