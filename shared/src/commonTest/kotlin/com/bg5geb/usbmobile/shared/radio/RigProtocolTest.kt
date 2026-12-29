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

package com.bg5geb.usbmobile.shared.radio

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RigProtocolTest {
    @Test
    fun yaesuNewCatEncodes8DigitFt450dAnd9DigitFt891AndParsesSplitFrames() {
        val ft450 = YaesuNewCatCodec(8)
        assertEquals("IF;", ft450.encodeReadFrequency().decodeToString())
        assertEquals("FA;", ft450.encodeFallbackReadFrequency().decodeToString())
        assertEquals("FA14074000;", ft450.encodeSetFrequency(14_074_000L)?.decodeToString())
        assertEquals("FA07074000;", ft450.encodeSetFrequency(7_074_000L)?.decodeToString())
        assertNull(ft450.encodeSetFrequency(144_174_000L))

        // 分块到达的 FT-450D IF 帧（8 位频率）+ 拒绝帧 `?;`。
        assertTrue(ft450.parseIncoming("IF0011407".encodeToByteArray(), true).isEmpty())
        val ft450Events = ft450.parseIncoming("4000+000000200000;?;".encodeToByteArray(), true)
        assertEquals(
            listOf(
                RigEvent.FrequencyReading(14_074_000L, ActiveVfo.VFO_A, fromActiveStatus = true),
                RigEvent.CommandRejected(),
            ),
            ft450Events,
        )

        val ft891 = YaesuNewCatCodec(9)
        assertEquals("FA014074000;", ft891.encodeSetFrequency(14_074_000L)?.decodeToString())
        assertEquals("FA050313000;", ft891.encodeSetFrequency(50_313_000L)?.decodeToString())
        val ft891Mem = ft891.parseIncoming("IF001050313000+000000210000;".encodeToByteArray(), true)
        assertEquals(
            listOf(RigEvent.FrequencyReading(50_313_000L, ActiveVfo.MEMORY, fromActiveStatus = true)),
            ft891Mem,
        )
        val ft891Fa = ft891.parseIncoming("FA007074000;".encodeToByteArray(), false)
        assertEquals(
            listOf(RigEvent.FrequencyReading(7_074_000L, ActiveVfo.VFO_A, fromActiveStatus = false)),
            ft891Fa,
        )
    }

    @Test
    fun kenwoodAsciiSupports11DigitFaFbAnd38ByteIfStatus() {
        val codec = KenwoodAsciiCodec()
        assertEquals("IF;", codec.encodeReadFrequency().decodeToString())
        assertEquals("FA00014074000;", codec.encodeSetFrequency(14_074_000L, ActiveVfo.VFO_A)?.decodeToString())
        assertEquals("FB00007074000;", codec.encodeSetFrequency(7_074_000L, ActiveVfo.VFO_B)?.decodeToString())

        val ifVfoB = "IF00007074000     +00000000002100000 ;"
        val ifMem = "IF00021074000     +00000000002200000 ;"
        val events = codec.parseIncoming((ifVfoB + ifMem + "?;E;").encodeToByteArray(), true)
        assertEquals(
            listOf(
                RigEvent.FrequencyReading(7_074_000L, ActiveVfo.VFO_B, fromActiveStatus = true),
                RigEvent.FrequencyReading(21_074_000L, ActiveVfo.MEMORY, fromActiveStatus = true),
                RigEvent.CommandRejected(),
                RigEvent.CommandRejected(),
            ),
            events,
        )
    }

    @Test
    fun yaesuBinary5ByteEncodes10HzBigEndianBcdAndIgnoresStrayBytesWhenIdle() {
        val codec = YaesuBinary5ByteCodec()
        assertContentEquals(byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x03), codec.encodeReadFrequency())
        assertContentEquals(byteArrayOf(0x01, 0x40, 0x74, 0x00, 0x01), codec.encodeSetFrequency(14_074_000L))
        assertContentEquals(byteArrayOf(0x00, 0x70, 0x74, 0x00, 0x01), codec.encodeSetFrequency(7_074_000L))
        assertContentEquals(byteArrayOf(0x43, 0x21, 0x74, 0x00, 0x01), codec.encodeSetFrequency(432_174_000L))
        // 四舍五入到最近 10 Hz：14_074_125 Hz -> 14_074_130 Hz。
        assertContentEquals(byteArrayOf(0x01, 0x40, 0x74, 0x13, 0x01), codec.encodeSetFrequency(14_074_125L))

        // 非主动读取期间收到的杂散 ACK（0x00）必须忽略，不能导致后续 5 字节错位。
        assertTrue(codec.parseIncoming(byteArrayOf(0x00), awaitingReadReply = false).isEmpty())

        // 拆成 2 + 3 字节的 432.174 MHz 应答。
        assertTrue(codec.parseIncoming(byteArrayOf(0x43, 0x21), awaitingReadReply = true).isEmpty())
        val reply = codec.parseIncoming(byteArrayOf(0x74, 0x00, 0x01), awaitingReadReply = true)
        assertEquals(listOf(RigEvent.FrequencyReading(432_174_000L)), reply)

        // 非法 BCD 半字节应被丢弃。
        assertTrue(codec.parseIncoming(byteArrayOf(0xAF.toByte(), 0x00, 0x00, 0x00, 0x01), awaitingReadReply = true).isEmpty())
    }

    @Test
    fun civHandles5ByteAnd4ByteBcdEchoFilteringCollisionsAndTransceive() {
        // IC-7000（5 字节小端 BCD，地址 0x70）
        val ic7000 = CivProtocolCodec(rigAddress = 0x70, bcdBytes = 5)
        assertContentEquals(
            byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0x70, 0xE0.toByte(), 0x03, 0xFD.toByte()),
            ic7000.encodeReadFrequency(),
        )
        assertContentEquals(
            byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0x70, 0xE0.toByte(), 0x05, 0x00, 0x40, 0x07, 0x14, 0x00, 0xFD.toByte()),
            ic7000.encodeSetFrequency(14_074_000L),
        )
        assertContentEquals(
            byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0x70, 0xE0.toByte(), 0x05, 0x00, 0x40, 0x17, 0x32, 0x04, 0xFD.toByte()),
            ic7000.encodeSetFrequency(432_174_000L),
        )

        // 单线总线回显 + 电台应答 + 冲突中止 + Transceive 广播 + FB/FA 连发。
        val stream = byteArrayOf(
            // 回显（from = E0）：应过滤
            0xFE.toByte(), 0xFE.toByte(), 0x70, 0xE0.toByte(), 0x03, 0xFD.toByte(),
            // 冲突半帧（以 0xFC 中止）：应丢弃
            0xFE.toByte(), 0xFE.toByte(), 0xE0.toByte(), 0x70, 0x03, 0x00, 0xFC.toByte(),
            // 额外唤醒前导 FE + 正常回读应答 14.074 MHz
            0xFE.toByte(), 0xFE.toByte(), 0xFE.toByte(), 0xE0.toByte(), 0x70, 0x03, 0x00, 0x40, 0x07, 0x14, 0x00, 0xFD.toByte(),
            // Transceive 广播（to = 0x00, cmd = 0x00）432.174 MHz
            0xFE.toByte(), 0xFE.toByte(), 0x00, 0x70, 0x00, 0x00, 0x40, 0x17, 0x32, 0x04, 0xFD.toByte(),
            // OK 与 NG 应答
            0xFE.toByte(), 0xFE.toByte(), 0xE0.toByte(), 0x70, 0xFB.toByte(), 0xFD.toByte(),
            0xFE.toByte(), 0xFE.toByte(), 0xE0.toByte(), 0x70, 0xFA.toByte(), 0xFD.toByte(),
        )
        // 按逐字节喂入验证流式解析无边界依赖。
        val parsed = mutableListOf<RigEvent>()
        for (b in stream) {
            parsed += ic7000.parseIncoming(byteArrayOf(b), awaitingReadReply = false)
        }
        assertEquals(
            listOf(
                RigEvent.FrequencyReading(14_074_000L, ActiveVfo.UNKNOWN, fromActiveStatus = true, sourceCivAddress = 0x70),
                RigEvent.FrequencyReading(432_174_000L, ActiveVfo.UNKNOWN, fromActiveStatus = true, sourceCivAddress = 0x70),
                RigEvent.CommandAck(sourceCivAddress = 0x70),
                RigEvent.CommandRejected(sourceCivAddress = 0x70),
            ),
            parsed,
        )

        // IC-735（4 字节小端 BCD，地址 0x04）
        val ic735 = CivProtocolCodec(rigAddress = 0x04, bcdBytes = 4)
        assertContentEquals(
            byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0x04, 0xE0.toByte(), 0x05, 0x00, 0x40, 0x07, 0x14, 0xFD.toByte()),
            ic735.encodeSetFrequency(14_074_000L),
        )
        assertNull(ic735.encodeSetFrequency(144_174_000L))
        val ic735Reply = ic735.parseIncoming(
            byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0xE0.toByte(), 0x04, 0x03, 0x00, 0x40, 0x07, 0x14, 0xFD.toByte()),
            awaitingReadReply = true,
        )
        assertEquals(
            listOf(RigEvent.FrequencyReading(14_074_000L, ActiveVfo.UNKNOWN, fromActiveStatus = true, sourceCivAddress = 0x04)),
            ic735Reply,
        )

        // 协谷探测白名单：只接受候选地址内的帧（忽略其他控制器 0xE1 广播），且原地锁址/轮换不丢弃已缓冲的半帧。
        val xiegu = CivProtocolCodec(rigAddress = 0x70, bcdBytes = 5, acceptedRigAddresses = setOf(0x70, 0x88, 0xA4))
        assertTrue(
            xiegu.parseIncoming(
                byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0x00, 0xE1.toByte(), 0x00, 0x00, 0x40, 0x07, 0x14, 0x00, 0xFD.toByte()),
                awaitingReadReply = false,
            ).isEmpty(),
        )
        // 先喂入 0x88 应答的前半帧，再原地切换/锁址，剩余半帧应完整解析。
        assertTrue(
            xiegu.parseIncoming(
                byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0xE0.toByte(), 0x88.toByte(), 0x03, 0x00),
                awaitingReadReply = true,
            ).isEmpty(),
        )
        xiegu.lockRigAddress(0x88)
        val remainder = xiegu.parseIncoming(
            byteArrayOf(0x40, 0x07, 0x14, 0x00, 0xFD.toByte()),
            awaitingReadReply = true,
        )
        assertEquals(
            listOf(RigEvent.FrequencyReading(14_074_000L, ActiveVfo.UNKNOWN, fromActiveStatus = true, sourceCivAddress = 0x88)),
            remainder,
        )

        // 验证协议匹配容差（1 Hz 协议为 0 Hz，10 Hz 协议为 5 Hz）。
        assertEquals(0L, ic7000.matchToleranceHz)
        assertEquals(0L, YaesuNewCatCodec(9).matchToleranceHz)
        assertEquals(0L, KenwoodAsciiCodec().matchToleranceHz)
        assertEquals(5L, YaesuBinary5ByteCodec().matchToleranceHz)
    }
}
