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

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// NOTE: ESP-IDF Linux test_bridge.elf 默认配置，去掉控制头的固定测试向量。
internal val configBytes = "0307040000040304033a3b0014000000b4001e0000000000000000000000040000c41070ea040001c41070ea".hexToByteArray()
internal val statusBytes = "07049e1e000000030300000000000080008000000000000000000000000000000000040000c41070ea040001c41070ea0703000000000000".hexToByteArray()
internal val catalogBytes = ("07049e04010a000000030000000000000000000000020a010001030100000000000000000000" +
    "030a010001030200000000000000000000041a040401030000000000000000000000").hexToByteArray()

class ProtocolTest {
    @Test
    fun unsignedEpochAndCountersSignedPeaksAndStorage() {
        val data = statusBytes.copyOf()
        data.put16(14, -245)
        data.fill(-1, 18, 22)
        data.put16(52, 0x10c)
        val reply = Op.STATUS.reply("8200785634fe".hexToByteArray() + data)
        assertEquals(0xfe345678L, reply.epoch)
        assertContentEquals("785634fe".hexToByteArray(), epochBytes(reply.epoch))
        val status = decodeStatus(reply.body)
        assertEquals(-245, status.meters.rxPeakDb10)
        assertNull(status.meters.txPeakDb10)
        assertEquals(0xffffffffL, status.meters.rxClips)
        assertEquals(Storage.SAVING, status.storage)
        data.fill(-1, 52)
        assertEquals(Storage.FAILED, decodeStatus(data).storage)
        assertEquals(0xffffffffL, decodeStatus(data).storageCode)
        assertTrue(status.audioActive && status.usbConnected && status.keyPlugged)
        assertEquals(7, status.a.capabilities)
        assertEquals(1, status.b.target.interfaceNumber)
    }

    @Test
    fun unselectedModelHasNoActiveOutputsOrRoutes() {
        val data = ByteArray(56).apply {
            this[0] = 7
            this[2] = 2
            this[3] = 30
        }
        assertEquals(0, decodeStatus(data).model)
        for ((offset, value) in listOf(2 to 32, 8 to PTT, 9 to CW, 10 to PTT, 34 to TargetKind.RS232.ordinal)) {
            val invalid = data.copyOf().apply { this[offset] = value.toByte() }
            assertEquals(Failure.MALFORMED, assertFailsWith<BridgeException> { decodeStatus(invalid) }.failure)
        }
    }

    @Test
    fun completeConfigRoundTripAndHardwareConstraints() {
        val catalog = decodeCatalog(catalogBytes)
        val model = catalog.models.last()
        assertEquals(4, model.id)
        assertEquals(Rs232.FT450D, catalog.models[1].rs232)
        val config = decodeConfig(configBytes)
        assertContentEquals(configBytes, config.encode())
        assertTrue(config.isValidFor(model))
        val edited = config.copy(
            digital = Gain(-900, 240, true, false), preset = Preset.DIGITAL,
            cw = config.cw.copy(usage = 0xe7, limitSeconds = 3600), swap = true, wpm = 60,
        )
        assertEquals(edited, decodeConfig(edited.encode()))
        val rts = edited.copy(ptt = edited.ptt.copy(usb = Mapping.A_RTS))
        assertTrue(rts.isValidFor(model))
        assertEquals(rts, decodeConfig(rts.encode()))
        assertFalse(edited.copy(a = edited.b.copy(hubPort = 2)).isValidFor(model))
        assertFalse(edited.copy(ptt = edited.cw).isValidFor(model))
        assertFalse(edited.copy(wpm = 61).isValidFor(model))
        assertFalse(edited.copy(digital = edited.digital.copy(txDb10 = 241)).isValidFor(model))
        assertTrue(edited.copy(a = SerialTarget(TargetKind.NONE)).isValidFor(model))
    }

    @Test
    fun errorsAndMalformedFramesStayDistinct() {
        fun malformed(block: () -> Unit) = assertEquals(Failure.MALFORMED, assertFailsWith<BridgeException> { block() }.failure)
        malformed { Op.CONFIG.reply("820000000000".hexToByteArray()) }
        malformed { Op.STATUS.reply("8200".hexToByteArray()) }
        malformed { Op.KEYS.reply("86000000000002".hexToByteArray()) }
        malformed { decodeConfig(configBytes.copyOf(43)) }
        for (version in listOf(1, 2, 4)) {
            malformed { decodeConfig(configBytes.copyOf().apply { this[0] = version.toByte() }) }
        }
        for (i in 0..1) {
            malformed { decodeConfig(configBytes.copyOf().apply { this[9 + i] = 0x04 }) }
            malformed { decodeConfig(configBytes.copyOf().apply { this[3 + i] = 1 }) }
            malformed { decodeStatus(statusBytes.copyOf().apply { this[11 + i] = 1 }) }
        }
        malformed { decodeCatalog(catalogBytes.copyOf(catalogBytes.size - 1)) }
        malformed { decodeStatus(statusBytes.copyOf(55)) }
        malformed { decodeStatus(statusBytes.copyOf().apply { this[2] = 1 }) }
        malformed { decodeCatalog(catalogBytes.copyOf().apply { this[2] = 1 }) }
        malformed { decodePcm(ByteArray(958)) }
        malformed { serialReply("lines 0 9600 8 0 1 0 0 0 0 124", "lines") }
        malformed { serialReply("write 0 2", "write", 3) }
        malformed { serialReply("write 6 4", "write", 3) }
        malformed { audioReply("direction RX 0") }
        assertEquals(ResultCode.STALE, assertFailsWith<BridgeException> {
            Op.APPLY.reply("840300000000".hexToByteArray())
        }.code)
        val busy = assertFailsWith<BridgeException> { serialReply("write 6 123", "write", 300) }
        assertEquals(123, busy.confirmedBytes)
        assertEquals(ResultCode.BUSY, busy.code)
        assertEquals(ResultCode.NOT_READY, assertFailsWith<BridgeException> { audioReply("direction off 5") }.code)
        assertEquals(ResultCode.DENIED, assertFailsWith<BridgeException> { audioReply("pcm 4") }.code)
        assertNull(serialReply("lines 0 0 0 0 0 0 0 0 0 0", "lines")!!.coding)
        val samples = ShortArray(480) { if (it % 2 == 0) -32768 else 32767 }
        assertContentEquals(samples, decodePcm(capturePacket(samples, 1, 0, 10_000).data))
    }
}
