package com.bg5geb.usbmobile.shared.bridge

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class ControlClient(
    val link: EndpointLink,
    private val state: MutableStateFlow<SessionState>,
) {
    private val session = Any()

    suspend fun refresh() = link.use { sync(it, full = true) }

    suspend fun sync(peer: SocketPeer, full: Boolean = false): DeviceSnapshot {
        // NOTE: 端口上线等事件也会改变 epoch。只重试读取，不能把跨代次的响应合成快照。
        repeat(3) {
            val reply = peer.control(Op.STATUS)
            val status = decodeStatus(reply.body)
            val cached = state.value.snapshot
            val snapshot = if (!full && cached != null && reply.epoch == cached.epoch &&
                status.slot == cached.status.slot && status.model == cached.status.model
            ) {
                DeviceSnapshot(session, reply.epoch, status, cached.config, cached.models)
            } else {
                val config = peer.control(Op.CONFIG)
                val directory = peer.control(Op.MODELS)
                if (reply.epoch != config.epoch || reply.epoch != directory.epoch) return@repeat
                val catalog = decodeCatalog(directory.body)
                val settings = decodeConfig(config.body)
                expectFrame(catalog.slot == status.slot && catalog.model == status.model)
                expectFrame(catalog.models.sumOf { 1L shl it.id } == status.modelMask)
                expectFrame(settings.slot == status.slot && settings.model == status.model)
                expectFrame(settings.a == status.a.routing && settings.b == status.b.routing)
                if (settings.model != 0) {
                    expectFrame(catalog.models.any { settings.isValidFor(it) })
                }
                DeviceSnapshot(session, config.epoch, status, settings, catalog.models)
            }
            if (peer.lost.isCompleted) throw peer.lost.await()
            state.update { it.copy(snapshot = snapshot) }
            return snapshot
        }
        reject(ResultCode.STALE)
    }

    fun checkBase(base: DeviceSnapshot) {
        if (state.value.snapshot?.matches(base) != true) reject(ResultCode.STALE)
    }

    private suspend fun change(base: DeviceSnapshot?, op: Op, payload: ByteArray) = link.use { peer ->
        // NOTE: 解除禁发指令不携带 epoch，必须在同一事务内重新核对操作者确认的配置。
        if (op == Op.DISABLE && base != null) sync(peer, full = true)
        if (base != null) checkBase(base)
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

    suspend fun select(base: DeviceSnapshot, model: Int): DeviceSnapshot {
        if (base.models.none { it.id == model }) reject(ResultCode.UNSUPPORTED)
        val snapshot = change(base, Op.SELECT, epochBytes(base.epoch) + byteArrayOf(base.status.slot.toByte(), model.toByte()))
        if (snapshot.status.slot != base.status.slot || snapshot.status.model != model) reject(ResultCode.STALE)
        return snapshot
    }

    suspend fun disable(base: DeviceSnapshot?): DeviceSnapshot {
        val disable = base == null
        if (!disable && base.status.model == 0) reject(ResultCode.NOT_READY)
        val snapshot = change(base, Op.DISABLE, byteArrayOf(if (disable) 1 else 0))
        if (snapshot.status.txDisabled != disable) reject(ResultCode.STALE)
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
