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

internal fun ByteArray.u8(i: Int) = this[i].toInt() and 255
internal fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
internal fun ByteArray.i16(i: Int) = u16(i).toShort().toInt()
internal fun ByteArray.u32(i: Int) = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
internal fun ByteArray.put16(i: Int, value: Int) {
    this[i] = value.toByte()
    this[i + 1] = (value shr 8).toByte()
}

internal inline fun <reified T : Enum<T>> enumValue(index: Int) =
    kotlin.enums.enumEntries<T>().getOrNull(index) ?: throw BridgeException(Failure.MALFORMED)

private fun ByteArray.bit(i: Int): Boolean {
    expectFrame(u8(i) <= 1)
    return u8(i) != 0
}

internal const val CONFIG_VERSION = 3

private fun ByteArray.target(i: Int) =
    SerialTarget(enumValue(u8(i)), u8(i + 1), u8(i + 2), u16(i + 3), u16(i + 5))

private fun ByteArray.gain(i: Int): Gain {
    expectFrame(u8(i + 4) <= 3)
    return Gain(i16(i), i16(i + 2), u8(i + 4) and 1 != 0, u8(i + 4) and 2 != 0)
}

private fun ByteArray.key(i: Int) =
    KeyBinding(enumValue(u8(5 + i)), enumValue(u8(7 + i)), u8(9 + i), u16(16 + 2 * i))

internal fun decodeConfig(bytes: ByteArray): DeviceConfig = with(bytes) {
    // NOTE: 版本 3 收紧了键盘直键映射范围，配置和状态仍各保留两个零字节。
    expectFrame(size == 44 && u8(0) == CONFIG_VERSION && u16(3) == 0)
    DeviceConfig(
        u8(1), u8(2), target(30), target(37), key(0), key(1),
        enumValue(u8(11)), u8(12), bit(13), enumValue(u8(14)), enumValue(u8(15)), gain(20), gain(25),
    ).also { expectFrame(it.valid()) }
}

internal fun DeviceConfig.encode(): ByteArray {
    if (!valid()) reject(ResultCode.INVALID)
    val bytes = ByteArray(44)
    fun put(i: Int, value: Int) { bytes[i] = value.toByte() }
    fun putTarget(i: Int, target: SerialTarget) = with(target) {
        val offset = 30 + 7 * i
        put(offset, kind.ordinal)
        put(offset + 1, hubPort)
        put(offset + 2, interfaceNumber)
        bytes.put16(offset + 3, vid)
        bytes.put16(offset + 5, pid)
    }
    fun putKey(i: Int, key: KeyBinding) {
        put(5 + i, key.usb.ordinal)
        put(7 + i, key.webSocket.ordinal)
        put(9 + i, key.usage)
        bytes.put16(16 + 2 * i, key.limitSeconds)
    }
    fun putGain(i: Int, gain: Gain) {
        bytes.put16(i, gain.rxDb10)
        bytes.put16(i + 2, gain.txDb10)
        put(i + 4, (if (gain.rxMuted) 1 else 0) or (if (gain.txMuted) 2 else 0))
    }
    put(0, CONFIG_VERSION)
    put(1, slot)
    put(2, model)
    putTarget(0, a)
    putTarget(1, b)
    putKey(0, ptt)
    putKey(1, cw)
    put(11, keyMode.ordinal)
    put(12, wpm)
    put(13, if (swap) 1 else 0)
    put(14, preset.ordinal)
    put(15, adc.ordinal)
    putGain(20, voice)
    putGain(25, digital)
    return bytes
}

private fun ByteArray.port(i: Int) = PortStatus(
    target(34 + 7 * i), u8(7) and (1 shl i) != 0, u32(26 + 4 * i),
    u8(48 + i), enumValue(u8(50 + i)),
).also {
    expectFrame(it.target.valid() && it.capabilities <= 7 &&
        (!it.ready || (it.target.kind != TargetKind.NONE && it.error == ResultCode.OK)))
}

// NOTE: 状态和机型列表共用偏移 2 的标志位，最低位保留为零。
private fun ByteArray.statusFlags() = u8(2).also { expectFrame(it and 1 == 0) }

internal fun decodeStatus(bytes: ByteArray): DeviceStatus = with(bytes) {
    expectFrame(size == 56 && u16(11) == 0 && u8(0) <= 8 && u8(1) < 32 && (7..10).all { u8(it) <= 3 })
    fun peak(i: Int) = i16(i).takeUnless { it == Short.MIN_VALUE.toInt() }
    DeviceStatus(
        u8(0), u8(1), statusFlags(), u32(3), u8(8), u8(9), u8(10), port(0), port(1),
        Meters(enumValue(u8(13)), peak(14), peak(16), u32(18), u32(22)), u32(52),
    ).also { s ->
        expectFrame(s.outputs and s.readyKeys == s.outputs && !s.a.target.overlaps(s.b.target))
        if (s.model == 0) {
            expectFrame(s.readyKeys == 0 && s.timedOut == 0 && !s.playingTx)
            expectFrame(s.a.target.kind == TargetKind.NONE && s.b.target.kind == TargetKind.NONE)
        } else {
            expectFrame(!s.slotFault && s.modelMask and (1L shl s.model) != 0L)
        }
    }
}

internal data class Catalog(val slot: Int, val model: Int, val flags: Int, val models: List<RadioModel>)

internal fun decodeCatalog(bytes: ByteArray): Catalog = with(bytes) {
    expectFrame(size >= 4 && size == 4 + 17 * u8(3) && u8(0) <= 8)
    var last = 0
    val models = List(u8(3)) { index ->
        val i = 4 + 17 * index
        expectFrame(u8(i) in last + 1..31 && u8(i + 5) <= 3 && u8(i + 7) <= 3)
        last = u8(i)
        RadioModel(
            last, u8(i + 1), enumValue(u8(i + 2)), enumValue(u8(i + 3)), enumValue(u8(i + 4)),
            u8(i + 5), enumValue(u8(i + 6)), u8(i + 7), bit(i + 8),
            List(4) { u16(i + 9 + 2 * it) }.filter { it != 0 },
        ).also { expectFrame(it.supports(it.defaultA) && it.supports(it.defaultB)) }
    }
    Catalog(u8(0), u8(1), statusFlags(), models)
}

internal enum class Op(val id: Int) {
    STATUS(2), CONFIG(3), APPLY(4), KEYS(6), MODELS(0x40), SELECT(0x41);

    fun request(payload: ByteArray = byteArrayOf()): ByteArray {
        if (payload.size > 128) reject(ResultCode.INVALID)
        return byteArrayOf(id.toByte()) + payload
    }

    fun reply(data: ByteArray): Reply {
        expectFrame(data.size in 6..1024 && data.u8(0) == (id or 0x80))
        val result = enumValue<ResultCode>(data.u8(1))
        if (result != ResultCode.OK || this !in listOf(STATUS, CONFIG, MODELS)) expectFrame(data.size == 6)
        if (result != ResultCode.OK) reject(result)
        return Reply(data.u32(2), data.copyOfRange(6, data.size))
    }
}

internal data class Reply(val epoch: Long, val body: ByteArray)

internal fun epochBytes(epoch: Long) = ByteArray(4) { (epoch ushr (8 * it)).toByte() }
