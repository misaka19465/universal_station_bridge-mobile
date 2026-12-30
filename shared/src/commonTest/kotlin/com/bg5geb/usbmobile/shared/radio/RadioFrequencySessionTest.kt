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

import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.Endpoint
import com.bg5geb.usbmobile.shared.bridge.LineCoding
import com.bg5geb.usbmobile.shared.bridge.Mapping
import com.bg5geb.usbmobile.shared.bridge.Op
import com.bg5geb.usbmobile.shared.bridge.Port
import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.bridge.ResultCode
import com.bg5geb.usbmobile.shared.bridge.Rs232
import com.bg5geb.usbmobile.shared.bridge.SerialTarget
import com.bg5geb.usbmobile.shared.bridge.Socket
import com.bg5geb.usbmobile.shared.bridge.TargetKind
import com.bg5geb.usbmobile.shared.bridge.TestAudio
import com.bg5geb.usbmobile.shared.bridge.Transport
import com.bg5geb.usbmobile.shared.bridge.epochBytes
import com.bg5geb.usbmobile.shared.bridge.put16
import com.bg5geb.usbmobile.shared.bridge.testDeviceInfo
import com.bg5geb.usbmobile.shared.bridge.u8
import com.bg5geb.usbmobile.shared.log.AdifBand
import com.bg5geb.usbmobile.shared.reception.DialNotice
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.SlotSyncState
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RadioFrequencySessionTest {
    private class SerialPortState(
        var target: SerialTarget = SerialTarget(TargetKind.NONE),
        var ready: Boolean = false,
        var capabilities: Int = 0,
        var coding: LineCoding? = null,
        var wsSignals: Int = 0,
        var lineOutputs: Int = 0,
        var pendingLinesPolls: Int = 0,
        var pendingLinesAfterConfig: Int = 0,
        var busyCodingResponses: Int = 0,
        var busyWriteResponses: Int = 0,
        var unconfirmedBusy: Boolean = false,
    )

    private class FakeBridgeTransport(
        var slot: Int,
        var model: RadioName,
        var defaultA: TargetKind,
        var defaultB: TargetKind = TargetKind.NONE,
        var rs232: Rs232 = Rs232.GENERAL,
        var stopMask: Int = 0,
        var baudRates: List<Int> = emptyList(),
        val portA: SerialPortState = SerialPortState(),
        val portB: SerialPortState = SerialPortState(),
        var pttUsb: Mapping = Mapping.OFF,
        var pttWs: Mapping = Mapping.OFF,
    ) : Transport {
        var epoch = 10L
        var outputs = 0
        var playingTx = false
        var onSerialWrite: (Port, ByteArray) -> ByteArray? = { _, _ -> null }
        val codingCommands = mutableListOf<Pair<Port, String>>()
        val signalCommands = mutableListOf<Pair<Port, String>>()
        val writeHistory = mutableListOf<Pair<Port, ByteArray>>()
        val sockets = mutableMapOf<Endpoint, FakeSocket>()

        fun port(port: Port) = if (port == Port.A) portA else portB

        fun pushIncoming(port: Port, bytes: ByteArray) {
            val ep = if (port == Port.A) Endpoint.A else Endpoint.B
            sockets[ep]?.messages?.trySend(Frame.Binary(true, bytes))
        }

        fun switchModel(
            nextModel: RadioName,
            nextDefaultA: TargetKind,
            nextDefaultB: TargetKind = TargetKind.NONE,
            nextPortA: SerialPortState,
            nextPortB: SerialPortState = SerialPortState(),
        ) {
            model = nextModel
            defaultA = nextDefaultA
            defaultB = nextDefaultB
            portA.target = nextPortA.target
            portA.ready = nextPortA.ready
            portA.capabilities = nextPortA.capabilities
            portA.coding = nextPortA.coding
            portA.wsSignals = nextPortA.wsSignals
            portB.target = nextPortB.target
            portB.ready = nextPortB.ready
            portB.capabilities = nextPortB.capabilities
            portB.coding = nextPortB.coding
            portB.wsSignals = nextPortB.wsSignals
            epoch++
        }

        override suspend fun deviceInfo() = testDeviceInfo

        override suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit) {
            val socket = FakeSocket(endpoint)
            sockets[endpoint] = socket
            block(socket)
        }

        override fun close() {
            sockets.values.forEach { it.close() }
        }

        private fun encodeTarget(dst: ByteArray, offset: Int, target: SerialTarget) {
            dst[offset] = target.kind.ordinal.toByte()
            dst[offset + 1] = target.hubPort.toByte()
            dst[offset + 2] = target.interfaceNumber.toByte()
            dst.put16(offset + 3, target.vid)
            dst.put16(offset + 5, target.pid)
        }

        private fun buildConfigBytes(): ByteArray {
            val b = ByteArray(44)
            b[0] = 3
            b[1] = slot.toByte()
            b[2] = model.ordinal.toByte()
            b[5] = pttUsb.ordinal.toByte()
            b[7] = pttWs.ordinal.toByte()
            b[12] = 20
            b.put16(16, 180)
            b.put16(18, 30)
            encodeTarget(b, 30, portA.target)
            encodeTarget(b, 37, portB.target)
            return b
        }

        private fun buildStatusBytes(): ByteArray {
            val b = ByteArray(56)
            b[0] = slot.toByte()
            b[1] = model.ordinal.toByte()
            b[2] = (2 or 128 or (if (playingTx) 32 else 0)).toByte() // wsActive | audioActive | playingTx
            val mask = 1L shl model.ordinal
            b.put16(3, (mask and 0xFFFF).toInt())
            b.put16(5, ((mask ushr 16) and 0xFFFF).toInt())
            b[7] = ((if (portA.ready) 1 else 0) or (if (portB.ready) 2 else 0)).toByte()
            b[8] = 3
            b[9] = outputs.toByte()
            b.put16(14, Short.MIN_VALUE.toInt())
            b.put16(16, Short.MIN_VALUE.toInt())
            encodeTarget(b, 34, portA.target)
            encodeTarget(b, 41, portB.target)
            b[48] = portA.capabilities.toByte()
            b[49] = portB.capabilities.toByte()
            return b
        }

        private fun buildCatalogBytes(): ByteArray {
            val b = ByteArray(4 + 17)
            b[0] = slot.toByte()
            b[1] = model.ordinal.toByte()
            b[2] = 2
            b[3] = 1
            val i = 4
            b[i] = model.ordinal.toByte()
            b[i + 1] = 0x1F
            b[i + 2] = defaultA.ordinal.toByte()
            b[i + 3] = defaultB.ordinal.toByte()
            b[i + 4] = 1
            b[i + 5] = 3
            b[i + 6] = rs232.ordinal.toByte()
            b[i + 7] = stopMask.toByte()
            b[i + 8] = 0
            baudRates.take(4).forEachIndexed { idx, rate ->
                b.put16(i + 9 + 2 * idx, rate)
            }
            return b
        }

        inner class FakeSocket(val endpoint: Endpoint) : Socket {
            private val audio = TestAudio()
            val messages = Channel<Frame>(Channel.UNLIMITED)
            var closed = false

            init {
                if (endpoint == Endpoint.AUDIO) {
                    messages.trySend(Frame.Text("direction rx 0"))
                }
            }

            override suspend fun receive(): Frame =
                if (endpoint == Endpoint.AUDIO) audio.receive(messages) else messages.receive()

            override suspend fun send(frame: Frame) {
                check(!closed)
                when (endpoint) {
                    Endpoint.CONTROL -> {
                        val op = frame.data.u8(0)
                        val body = when (op) {
                            Op.STATUS.id -> buildStatusBytes()
                            Op.CONFIG.id -> buildConfigBytes()
                            Op.MODELS.id -> buildCatalogBytes()
                            Op.KEYS.id -> {
                                outputs = frame.data.u8(1)
                                byteArrayOf()
                            }
                            else -> error("Unexpected control op $op")
                        }
                        messages.send(Frame.Binary(true, byteArrayOf((op or 0x80).toByte(), 0) + epochBytes(epoch) + body))
                    }
                    Endpoint.AUDIO -> {
                        if (frame is Frame.Text) {
                            messages.send(audio.reply(frame.readText()))
                        }
                    }
                    Endpoint.A, Endpoint.B -> {
                        val port = if (endpoint == Endpoint.A) Port.A else Port.B
                        val p = port(port)
                        if (frame is Frame.Text) {
                            val text = frame.readText()
                            when {
                                text == "lines" -> {
                                    val c = p.coding
                                    val pending = p.pendingLinesPolls > 0
                                    if (pending) p.pendingLinesPolls--
                                    val outBits = p.lineOutputs or (if (pending) 16 else 0)
                                    val credit = if (pending) 0 else 123
                                    val reply = if (c == null) {
                                        "lines 0 0 0 0 0 0 ${p.wsSignals} $outBits 0 $credit"
                                    } else {
                                        "lines 0 ${c.baud} ${c.bits} ${c.parity} ${c.stop} 0 ${p.wsSignals} $outBits 0 $credit"
                                    }
                                    messages.send(Frame.Text(reply))
                                }
                                text.startsWith("coding ") -> {
                                    if (p.busyCodingResponses > 0) {
                                        p.busyCodingResponses--
                                        messages.send(Frame.Text("coding ${ResultCode.BUSY.ordinal}"))
                                    } else {
                                        codingCommands += port to text
                                        val parts = text.split(' ')
                                        p.coding = LineCoding(parts[1].toInt(), parts[2].toInt(), parts[3].toInt(), parts[4].toInt())
                                        if (p.pendingLinesAfterConfig > 0) {
                                            p.pendingLinesPolls = p.pendingLinesAfterConfig
                                        }
                                        messages.send(Frame.Text("coding 0"))
                                    }
                                }
                                text.startsWith("signals ") -> {
                                    signalCommands += port to text
                                    p.wsSignals = text.substringAfter(' ').toInt()
                                    val rtsLine = if (port == Port.A) Mapping.A_RTS else Mapping.B_RTS
                                    val rtsMapped = pttUsb == rtsLine || pttWs == rtsLine
                                    if ((p.capabilities and 4) != 0 && !rtsMapped) {
                                        p.lineOutputs = p.wsSignals and 2
                                    }
                                    if (p.pendingLinesAfterConfig > 0) {
                                        p.pendingLinesPolls = p.pendingLinesAfterConfig
                                    }
                                    messages.send(Frame.Text("signals 0"))
                                }
                                else -> messages.send(Frame.Text("error ${ResultCode.INVALID.ordinal}"))
                            }
                        } else if (frame is Frame.Binary) {
                            if (p.unconfirmedBusy) {
                                p.unconfirmedBusy = false
                                writeHistory += port to frame.data.copyOf()
                                messages.send(Frame.Text("error ${ResultCode.BUSY.ordinal}"))
                            } else if (p.pendingLinesPolls > 0 || p.busyWriteResponses > 0) {
                                if (p.busyWriteResponses > 0) p.busyWriteResponses--
                                messages.send(Frame.Text("write ${ResultCode.BUSY.ordinal} 0"))
                            } else {
                                val bytes = frame.data.copyOf()
                                writeHistory += port to bytes
                                val reply = onSerialWrite(port, bytes)
                                if (reply != null && reply.isNotEmpty()) {
                                    messages.send(Frame.Binary(true, reply))
                                }
                                messages.send(Frame.Text("write 0 ${bytes.size}"))
                            }
                        }
                    }
                }
            }

            override fun close() {
                closed = true
                messages.close()
            }
        }
    }

    private suspend fun TestScope.withRigSession(
        transport: FakeBridgeTransport,
        config: RigControlConfig = RigControlConfig(
            pollIntervalMillis = 1_000L,
            commandTimeoutMillis = 300L,
            settleDelayMillis = 50L,
            maxConsecutivePollFailures = 3,
        ),
        clock: () -> Long = { testScheduler.currentTime },
        block: suspend (DeviceSession, RadioFrequencySession) -> Unit,
    ) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val device = DeviceSession(transport, dispatcher, clock = clock, timeSource = testScheduler.timeSource)
        val rig = RadioFrequencySession(device, dispatcher, clock = clock, timeSource = testScheduler.timeSource, initialConfig = config)
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            block(device, rig)
        } finally {
            rig.close()
            rig.awaitClosed()
            device.close()
            device.awaitClosed()
        }
    }

    @Test
    fun ft891ControlsCp2105EnhancedPollsFaithfullyAndHandlesRejection() = runTest {
        var radioFreqHz = 7_074_000L
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.FT891,
            defaultA = TargetKind.USB_CP2105,
            defaultB = TargetKind.USB_CP2105,
            portA = SerialPortState(
                target = SerialTarget(TargetKind.USB_CP2105, 0, 0, 0x10C4, 0xEA70),
                ready = true,
                capabilities = 7, // DTR | RTS | CAP_RTS_HANDSHAKE
                coding = null, // 模拟隔离 USB 刚枚举尚未配置波特率
            ),
            portB = SerialPortState(
                target = SerialTarget(TargetKind.USB_CP2105, 0, 1, 0x10C4, 0xEA70),
                ready = true,
                capabilities = 3,
                coding = null,
            ),
        )
        transport.onSerialWrite = { port, bytes ->
            assertEquals(Port.A, port, "FT-891 CAT must only target CP2105 Enhanced on Port A")
            val cmd = bytes.decodeToString()
            when {
                cmd == "IF;" -> "IF001${radioFreqHz.toString().padStart(9, '0')}+000000200000;".encodeToByteArray()
                cmd.startsWith("FA") && cmd.length == 12 -> {
                    val requested = cmd.substring(2, 11).toLong()
                    if (requested in 30_000L..56_000_000L) {
                        radioFreqHz = requested
                        null
                    } else {
                        "?;".encodeToByteArray()
                    }
                }
                else -> "?;".encodeToByteArray()
            }
        }

        withRigSession(transport) { _, rig ->
            // 离线/启动前预选 14.074 MHz：上线后不得自动把电台从 7.074 改走，而应忠实回读 7.074。
            rig.selectFrequency(14_074_000L)
            runCurrent()
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.MANUAL_FALLBACK, rig.currentState.source)

            rig.start()
            runCurrent()

            // 自动初始化了 CP2105 线路编码 4800 8N2 并置位 RTS 硬件握手。
            assertEquals(listOf(Port.A to "coding 4800 8 0 2"), transport.codingCommands)
            assertEquals(listOf(Port.A to "signals 2"), transport.signalCommands)

            // 首次回读忠实表达电台上的 7.074 MHz，而不是预选的 14.074 MHz。
            val synced = rig.currentState
            assertTrue(synced.canSelectFrequency)
            assertEquals(RigControlStatus.SYNCED, synced.controlStatus)
            assertEquals(7_074_000L, synced.effectiveFreqHz)
            assertEquals(7_074_000L, synced.rigFreqHz)
            assertEquals(14_074_000L, synced.selectedFreqHz)
            assertEquals(FrequencySource.RIG, synced.source)
            assertEquals(AdifBand.BAND_40M, synced.effectiveBand)
            assertFalse(synced.matchesSelection)
            val tAt40m = testScheduler.currentTime
            fun notice() = ReceptionState(
                active = true, sync = SlotSyncState(utcMillis = testScheduler.currentTime),
            ).dialNotice(rig.currentState)

            // 主动选频 20m FT8 -> 下发 FA014074000; 并回读确认。
            advanceTimeBy(100)
            rig.selectFt8Frequency(Ft8Frequencies.defaultFrequency)
            runCurrent()
            assertTrue(rig.currentState.changingFrequency)
            assertFalse(rig.currentState.canSelectFrequency)
            assertEquals(DialNotice.NONE, notice())
            assertEquals("7.074", rig.currentState.effectiveFreqMhzString)
            advanceTimeBy(100)
            runCurrent()

            val afterSet = rig.currentState
            assertFalse(afterSet.changingFrequency)
            assertTrue(afterSet.canSelectFrequency)
            assertEquals(DialNotice.NONE, notice())
            assertEquals(14_074_000L, afterSet.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, afterSet.source)
            assertEquals(AdifBand.BAND_20M, afterSet.effectiveBand)
            assertTrue(afterSet.matchesSelection)
            assertEquals(FrequencyControlOutcome.APPLIED, afterSet.lastControlResult?.outcome)
            val tAt20m = testScheduler.currentTime

            // 用户在电台面板上手拧飞梭到 14.0765 MHz -> 定时回读忠实更新 effectiveFreqHz。
            radioFreqHz = 14_076_500L
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(14_076_500L, rig.currentState.effectiveFreqHz)
            assertEquals(DialNotice.NONE, notice())
            assertEquals(14_074_000L, rig.currentState.selectedFreqHz)
            assertEquals(FrequencySource.RIG, rig.currentState.source)
            assertFalse(rig.currentState.matchesSelection)

            // 尝试切换到超频段的 2m 144.174 MHz -> 电台回复 `?;` 拒绝，但串口仍在线，权威频率必须忠实保留 14.0765 MHz。
            advanceTimeBy(100)
            rig.selectFrequency(144_174_000L)
            advanceTimeBy(100)
            runCurrent()
            assertEquals(FrequencyControlOutcome.REJECTED_BY_RADIO, rig.currentState.lastControlResult?.outcome)
            assertEquals(DialNotice.REJECTED, notice())
            assertEquals(14_076_500L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, rig.currentState.source)
            assertEquals(144_174_000L, rig.currentState.selectedFreqHz)

            // 频率时间线可按时间戳准确回溯历史电台频率。
            assertEquals(7_074_000L, rig.frequencyAt(tAt40m)?.freqHz)
            assertEquals(14_074_000L, rig.frequencyAt(tAt20m)?.freqHz)
            assertEquals(14_076_500L, rig.frequencyAt(testScheduler.currentTime)?.freqHz)
        }
    }

    @Test
    fun pendingHandshakeRechecksMappingBeforeTheNextControlPoll() = runTest {
        val transport = FakeBridgeTransport(
            slot = 7, model = RadioName.FT450D, defaultA = TargetKind.RS232, rs232 = Rs232.FT450D,
            portA = SerialPortState(SerialTarget(TargetKind.RS232), ready = true, capabilities = 7,
                coding = LineCoding(4800, 8, 0, 2), pendingLinesPolls = 1),
        )
        withRigSession(transport) { device, rig ->
            rig.start()
            runCurrent()
            assertEquals(0, transport.portA.pendingLinesPolls)
            transport.pttWs = Mapping.A_RTS
            transport.epoch++
            advanceTimeBy(100)
            assertEquals(Mapping.A_RTS, device.currentState.snapshot?.config?.ptt?.webSocket)
            assertTrue(transport.signalCommands.isEmpty())
        }
    }

    @Test
    fun rtsMappedToPttPreventsAssertingHardwareHandshakeRts() = runTest {
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.FT450D,
            defaultA = TargetKind.RS232,
            rs232 = Rs232.FT450D,
            portA = SerialPortState(
                target = SerialTarget(TargetKind.RS232),
                ready = true,
                capabilities = 7,
                coding = LineCoding(4800, 8, 0, 2),
            ),
            pttWs = Mapping.A_RTS, // WebSocket A_RTS 已映射给 PTT，严禁置位 RTS！
        )
        transport.onSerialWrite = { _, bytes ->
            if (bytes.decodeToString() == "IF;") "IF00114074000+000000200000;".encodeToByteArray() else null
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
            assertTrue(transport.signalCommands.isEmpty(), "Must not assert RTS when RTS is mapped to PTT")
        }
    }

    @Test
    fun auxModelNeverWritesSerialAndUsesManualSelection() = runTest {
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.AUX,
            defaultA = TargetKind.NONE,
        )
        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(RigControlStatus.UNSUPPORTED, rig.currentState.controlStatus)
            assertFalse(rig.currentState.supportsFrequencyControl)
            assertEquals(FrequencySource.NONE, rig.currentState.source)
            assertNull(rig.currentState.effectiveFreqHz)

            rig.selectFrequency(7_074_000L)
            runCurrent()
            assertEquals(7_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.MANUAL, rig.currentState.source)
            assertEquals(FrequencyControlOutcome.MANUAL_ONLY, rig.currentState.lastControlResult?.outcome)
            assertTrue(transport.writeHistory.isEmpty())
            assertTrue(transport.codingCommands.isEmpty())
            assertTrue(transport.signalCommands.isEmpty())
        }
    }

    @Test
    fun communicationFailureFallsBackToManualAndRecoversWhenRigReturns() = runTest {
        var responding = true
        var radioFreqHz = 21_074_000L
        val transport = FakeBridgeTransport(
            slot = 2,
            model = RadioName.IC718,
            defaultA = TargetKind.SLOT_UART,
            stopMask = 1,
            baudRates = listOf(9600, 1200, 4800, 19200),
            portA = SerialPortState(
                target = SerialTarget(TargetKind.SLOT_UART),
                ready = true,
                capabilities = 0,
                coding = LineCoding(9600, 8, 0, 1),
            ),
        )
        transport.onSerialWrite = { _, bytes ->
            if (!responding) {
                null
            } else {
                val cmd = bytes[4].toInt() and 0xFF
                when (cmd) {
                    0x03 -> bytes + civFreqReply(0x5E, radioFreqHz, bcdBytes = 5)
                    0x05 -> {
                        radioFreqHz = decodeLeBcd(bytes, 5, 5)
                        bytes + byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0xE0.toByte(), 0x5E, 0xFB.toByte(), 0xFD.toByte())
                    }
                    else -> bytes
                }
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(21_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, rig.currentState.source)

            // 模拟电台断电/掉线后用户手动选频 14.074 MHz -> 写频与回读均超时，立即回退至手动选择。
            responding = false
            rig.selectFrequency(14_074_000L)
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(RigControlStatus.CONTROL_FAILED, rig.currentState.controlStatus)
            assertEquals(FrequencyControlOutcome.FALLBACK_MANUAL, rig.currentState.lastControlResult?.outcome)
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.MANUAL_FALLBACK, rig.currentState.source)

            // 电台重新通电（实际在 28.074 MHz）-> 后续定时回读自动恢复同步，忠实表达 28.074 MHz。
            responding = true
            radioFreqHz = 28_074_000L
            advanceTimeBy(1_500)
            runCurrent()
            assertEquals(RigControlStatus.SYNCED, rig.currentState.controlStatus)
            assertEquals(28_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, rig.currentState.source)
            assertEquals(AdifBand.BAND_10M, rig.currentState.effectiveBand)
        }
    }

    @Test
    fun consecutivePollTimeoutsFallBackToManualSelection() = runTest {
        var responding = true
        val transport = FakeBridgeTransport(
            slot = 1,
            model = RadioName.FT817ND,
            defaultA = TargetKind.SLOT_UART,
            stopMask = 2,
            baudRates = listOf(4800, 9600, 38400),
            portA = SerialPortState(
                target = SerialTarget(TargetKind.SLOT_UART),
                ready = true,
                capabilities = 0,
                coding = LineCoding(4800, 8, 0, 2),
            ),
        )
        var rigFreq10Hz = 1_407_400L // 14.07400 MHz
        transport.onSerialWrite = { _, bytes ->
            if (!responding) {
                null
            } else {
                when (bytes[4].toInt() and 0xFF) {
                    0x03 -> encodeBeBcd4(rigFreq10Hz) + byteArrayOf(0x01)
                    0x01 -> {
                        rigFreq10Hz = decodeBeBcd4(bytes)
                        // 模拟部分 FT-817/857 固件写频后回单个 0x00 ACK 字节。
                        byteArrayOf(0x00)
                    }
                    else -> null
                }
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)

            // 10 Hz 分辨率测试：请求 14_074_125 Hz，电台四舍五入至 14_074_130 Hz，回读忠实表达 14_074_130 Hz 且判为 APPLIED。
            rig.selectFrequency(14_074_125L)
            advanceTimeBy(100)
            runCurrent()
            assertEquals(14_074_130L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencyControlOutcome.APPLIED, rig.currentState.lastControlResult?.outcome)
            assertTrue(rig.currentState.matchesSelection)

            // 拔线：连续 3 次定时回读超时后从 RIG 回退至手动选择的 14_074_125 Hz。
            responding = false
            advanceTimeBy(1_000 + 300) // 第 1 次超时
            runCurrent()
            assertEquals(FrequencySource.RIG, rig.currentState.source)
            assertEquals(1, rig.currentState.consecutivePollFailures)

            advanceTimeBy(1_000 + 300) // 第 2 次超时
            runCurrent()
            assertEquals(FrequencySource.RIG, rig.currentState.source)
            assertEquals(2, rig.currentState.consecutivePollFailures)

            advanceTimeBy(1_000 + 300) // 第 3 次超时 -> 触发回退
            runCurrent()
            assertEquals(RigControlStatus.CONTROL_FAILED, rig.currentState.controlStatus)
            assertEquals(FrequencySource.MANUAL_FALLBACK, rig.currentState.source)
            assertEquals(14_074_125L, rig.currentState.effectiveFreqHz)
        }
    }

    @Test
    fun ic735FourByteCivHandlesEchoTransceiveAndOutOfRange() = runTest {
        val transport = FakeBridgeTransport(
            slot = 2,
            model = RadioName.IC735,
            defaultA = TargetKind.SLOT_UART,
            stopMask = 1,
            baudRates = listOf(1200),
            portA = SerialPortState(
                target = SerialTarget(TargetKind.SLOT_UART),
                ready = true,
                coding = LineCoding(1200, 8, 0, 1),
            ),
        )
        transport.onSerialWrite = { _, bytes ->
            // 单线总线回显 + IC-735 4 字节 BCD 应答。
            if (bytes[4].toInt() == 0x03) bytes + civFreqReply(0x04, 14_074_000L, bcdBytes = 4) else bytes
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(0x04, rig.currentState.activeCivAddress)

            // 被动收到 IC-735 的 CI-V Transceive 广播（旋钮切到 7.074 MHz）立即生效。
            transport.pushIncoming(
                Port.A,
                byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0x00, 0x04, 0x00, 0x00, 0x40, 0x07, 0x07, 0xFD.toByte()),
            )
            runCurrent()
            assertEquals(7_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, rig.currentState.source)

            // 144.174 MHz 超出 IC-735 4 字节 BCD 编码上限 -> 不发无效字节，保持电台实测频率。
            val writesBefore = transport.writeHistory.size
            rig.selectFrequency(144_174_000L)
            runCurrent()
            assertEquals(writesBefore, transport.writeHistory.size)
            assertEquals(FrequencyControlOutcome.OUT_OF_RANGE, rig.currentState.lastControlResult?.outcome)
            assertEquals(7_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, rig.currentState.source)
        }
    }

    @Test
    fun xieguG90sProbesAlternateCivAddressAndLocksOntoRespondingAddress() = runTest {
        var g90FreqHz = 7_074_000L
        val transport = FakeBridgeTransport(
            slot = 4,
            model = RadioName.G90S,
            defaultA = TargetKind.SLOT_UART,
            stopMask = 1,
            baudRates = listOf(19200),
            portA = SerialPortState(
                target = SerialTarget(TargetKind.SLOT_UART),
                ready = true,
                coding = LineCoding(19200, 8, 0, 1),
            ),
        )
        // 模拟只响应 0x88 地址的新版固件 G90S（默认首试 0x70 会超时）。
        transport.onSerialWrite = { _, bytes ->
            val targetAddr = bytes[2].toInt() and 0xFF
            if (targetAddr != 0x88) {
                null
            } else {
                when (bytes[4].toInt() and 0xFF) {
                    0x03 -> civFreqReply(0x88, g90FreqHz, bcdBytes = 5)
                    0x05 -> {
                        g90FreqHz = decodeLeBcd(bytes, 5, 5)
                        byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0xE0.toByte(), 0x88.toByte(), 0xFB.toByte(), 0xFD.toByte())
                    }
                    else -> null
                }
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            // 未锁址期间若收到共享总线上其他控制器（0xE1）的广播，必须忽略，不得误锁到非候选地址。
            transport.pushIncoming(
                Port.A,
                byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0x00, 0xE1.toByte(), 0x00, 0x00, 0x40, 0x07, 0x28, 0x00, 0xFD.toByte()),
            )
            // 第 1 次探针发往 0x70 超时，自动轮换至 0x88 并成功锁定。
            advanceTimeBy(1_500)
            runCurrent()
            assertEquals(RigControlStatus.SYNCED, rig.currentState.controlStatus)
            assertEquals(0x88, rig.currentState.activeCivAddress)
            assertEquals(0x70, rig.currentState.defaultCivAddress)
            assertNull(rig.currentState.civAddressOverride)
            assertEquals(7_074_000L, rig.currentState.effectiveFreqHz)

            // 锁定后直接向 0x88 下发 14.074 MHz。
            rig.selectFrequency(14_074_000L)
            advanceTimeBy(100)
            runCurrent()
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencyControlOutcome.APPLIED, rig.currentState.lastControlResult?.outcome)
        }
    }

    @Test
    fun kenwoodReboundToPortBTracksVfoBAndIgnoresStaleVfoAPassivePoll() = runTest {
        var vfoBFreq = 10_136_000L
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.TS480SAT,
            defaultA = TargetKind.RS232,
            rs232 = Rs232.TS480SAT,
            portA = SerialPortState(SerialTarget(TargetKind.NONE), ready = false),
            portB = SerialPortState(
                target = SerialTarget(TargetKind.RS232),
                ready = true,
                capabilities = 7,
                coding = LineCoding(4800, 8, 0, 2),
            ),
        )
        transport.onSerialWrite = { port, bytes ->
            assertEquals(Port.B, port)
            val cmd = bytes.decodeToString()
            when {
                cmd == "IF;" -> "IF${vfoBFreq.toString().padStart(11, '0')}     +00000000002100000 ;".encodeToByteArray()
                cmd.startsWith("FB") && cmd.length == 14 -> {
                    vfoBFreq = cmd.substring(2, 13).toLong()
                    null
                }
                else -> "?;".encodeToByteArray()
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(Port.B, rig.currentState.controlPort)
            assertEquals(ActiveVfo.VFO_B, rig.currentState.activeVfo)
            assertEquals(10_136_000L, rig.currentState.effectiveFreqHz)

            // 共享串口上电脑轮询 VFO A 返回 28.074 MHz，不得覆盖当前处于 VFO B 的 10.136 MHz。
            transport.pushIncoming(Port.B, "FA00028074000;".encodeToByteArray())
            runCurrent()
            assertEquals(10_136_000L, rig.currentState.effectiveFreqHz)

            // 主动选频应发送 FB 而不是 FA。
            rig.selectFrequency(18_100_000L)
            advanceTimeBy(100)
            runCurrent()
            assertTrue(transport.writeHistory.any { (p, data) -> p == Port.B && data.decodeToString() == "FB00018100000;" })
            assertEquals(18_100_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencyControlOutcome.APPLIED, rig.currentState.lastControlResult?.outcome)
        }
    }

    @Test
    fun sameFrequencyAfterPortLossDoesNotFillTheOfflineInterval() = runTest {
        val transport = FakeBridgeTransport(
            slot = 7, model = RadioName.FT450D, defaultA = TargetKind.RS232, rs232 = Rs232.FT450D,
            portA = SerialPortState(SerialTarget(TargetKind.RS232), ready = true, coding = LineCoding(4800, 8, 0, 2)),
        )
        transport.onSerialWrite = { _, _ -> "IF00114074000+000000200000;".encodeToByteArray() }
        withRigSession(transport) { device, rig ->
            rig.start()
            runCurrent()
            val start = testScheduler.currentTime
            advanceTimeBy(100)
            transport.portA.ready = false
            transport.epoch++
            device.refresh()
            runCurrent()
            val lost = testScheduler.currentTime
            assertNull(rig.currentState.effectiveFreqHz)
            assertNull(rig.frequencyAt(lost))
            advanceTimeBy(100)
            transport.portA.ready = true
            transport.epoch++
            device.refresh()
            runCurrent()
            assertEquals(14_074_000L, rig.frequencyAt(start)?.freqHz)
            assertNull(rig.frequencyAt(lost + 50))
            assertEquals(14_074_000L, rig.frequencyAt(testScheduler.currentTime)?.freqHz)
            assertEquals(2, rig.currentState.history.size)
        }
    }

    @Test
    fun switchingFromCatModelToAuxClearsStaleRigFrequency() = runTest {
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.FT450D,
            defaultA = TargetKind.RS232,
            rs232 = Rs232.FT450D,
            portA = SerialPortState(SerialTarget(TargetKind.RS232), ready = true, capabilities = 6, coding = LineCoding(4800, 8, 0, 2)),
        )
        transport.onSerialWrite = { _, bytes ->
            if (bytes.decodeToString() == "IF;") "IF00150313000+000000200000;".encodeToByteArray() else null
        }

        withRigSession(transport) { device, rig ->
            rig.selectFrequency(14_074_000L)
            rig.start()
            runCurrent()
            assertEquals(50_313_000L, rig.currentState.effectiveFreqHz)
            assertEquals(setOf(BandSegment.HF, BandSegment.BAND_6M), rig.currentState.supportedSegments)

            // 切换到 AUX 通用音频后，旧的 50.313 MHz 实测频率立即清零，转为手动选择的 14.074 MHz。
            transport.switchModel(
                nextModel = RadioName.AUX,
                nextDefaultA = TargetKind.NONE,
                nextPortA = SerialPortState(SerialTarget(TargetKind.NONE), ready = false),
            )
            device.refresh()
            runCurrent()

            val auxState = rig.currentState
            assertEquals(RadioName.AUX, auxState.radioName)
            assertEquals(RigControlStatus.UNSUPPORTED, auxState.controlStatus)
            assertNull(auxState.rigFreqHz)
            assertEquals(14_074_000L, auxState.effectiveFreqHz)
            assertEquals(FrequencySource.MANUAL, auxState.source)
            assertEquals(Ft8Frequencies.standardSegments, auxState.supportedSegments)
        }
    }

    @Test
    fun pausesPollingAndDefersSetFrequencyDuringTransmission() = runTest {
        var txActive = false
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.FT450D,
            defaultA = TargetKind.RS232,
            rs232 = Rs232.FT450D,
            portA = SerialPortState(SerialTarget(TargetKind.RS232), ready = true, capabilities = 6, coding = LineCoding(4800, 8, 0, 2)),
        )
        transport.onSerialWrite = { _, bytes ->
            assertFalse(txActive, "Must not send serial CAT commands while TX is active")
            if (bytes.decodeToString() == "IF;") "IF00114074000+000000200000;".encodeToByteArray() else null
        }

        withRigSession(transport) { device, rig ->
            rig.start()
            runCurrent()
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)

            // 通过真实的 DeviceSession.transmit 进入 TX 状态（约 2.5 秒），期间不得发送串口命令。
            val snapshot = assertNotNull(device.currentState.snapshot)
            val txJob = launch {
                device.transmit(snapshot, ShortArray(480 * 250))
            }
            device.state.first { it.transmitting }
            txActive = true
            val writesAtTxStart = transport.writeHistory.size

            rig.selectFrequency(7_074_000L)
            advanceTimeBy(1_800)
            runCurrent()
            assertEquals(writesAtTxStart, transport.writeHistory.size)
            assertEquals(FrequencyControlOutcome.DEFERRED_TX, rig.currentState.lastControlResult?.outcome)
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, rig.currentState.source)

            // 发射结束后自动回到 RX 并恢复定时回读。
            txActive = false
            advanceTimeBy(1_000)
            txJob.join()
            advanceTimeBy(1_200)
            runCurrent()
            assertTrue(transport.writeHistory.size > writesAtTxStart)
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
        }
    }

    @Test
    fun asciiProtocolFallsBackFromIfToFaAndAppliesConfigOverrides() = runTest {
        var radioFreqHz = 3_573_000L
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.TS480SAT,
            defaultA = TargetKind.RS232,
            rs232 = Rs232.TS480SAT,
            portA = SerialPortState(SerialTarget(TargetKind.RS232), ready = true, capabilities = 6, coding = LineCoding(4800, 8, 0, 2)),
        )
        transport.onSerialWrite = { _, bytes ->
            when (val cmd = bytes.decodeToString()) {
                // 模拟仅响应 FA; 而不响应 IF; 的情况，验证自动退回 FA;。
                "IF;" -> "?;".encodeToByteArray()
                "FA;" -> "FA${radioFreqHz.toString().padStart(11, '0')};".encodeToByteArray()
                else -> {
                    if (cmd.startsWith("FA") && cmd.length == 14) {
                        radioFreqHz = cmd.substring(2, 13).toLong()
                        null
                    } else {
                        "?;".encodeToByteArray()
                    }
                }
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(3_573_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, rig.currentState.source)

            // 在线覆盖波特率到 57600 -> TS-480SAT 自动按固件规则切换为 1 位停止位（57600 8N1）。
            rig.updateConfig(
                RigControlConfig(
                    pollIntervalMillis = 1_000L,
                    commandTimeoutMillis = 300L,
                    settleDelayMillis = 50L,
                    baudRateOverride = 57600,
                )
            )
            runCurrent()
            assertEquals(listOf(Port.A to "coding 57600 8 0 1"), transport.codingCommands)
            assertEquals(LineCoding(57600, 8, 0, 1), rig.currentState.activeCoding)
        }
    }

    @Test
    fun busyWithoutWriteCountOnlyTriggersReadback() = runTest {
        val transport = FakeBridgeTransport(
            slot = 7, model = RadioName.FT450D, defaultA = TargetKind.RS232, rs232 = Rs232.FT450D,
            portA = SerialPortState(SerialTarget(TargetKind.RS232), ready = true, coding = LineCoding(4800, 8, 0, 2)),
        )
        transport.onSerialWrite = { _, bytes ->
            if (bytes.decodeToString() == "IF;") "IF00114074000+000000200000;".encodeToByteArray() else null
        }
        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            transport.writeHistory.clear()
            transport.portA.unconfirmedBusy = true
            rig.selectFrequency(7_074_000L)
            advanceTimeBy(200)
            assertEquals(listOf("FA07074000;", "IF;"), transport.writeHistory.map { it.second.decodeToString() })
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, rig.currentState.source)
        }
    }

    @Test
    fun waitsForLinePendingAndRetriesTransientBusyOnIsolatedUsb() = runTest {
        var radioFreqHz = 7_074_000L
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.FT891,
            defaultA = TargetKind.USB_CP2105,
            defaultB = TargetKind.USB_CP2105,
            portA = SerialPortState(
                target = SerialTarget(TargetKind.USB_CP2105, 0, 0, 0x10C4, 0xEA70),
                ready = true,
                capabilities = 7,
                coding = null,
                pendingLinesAfterConfig = 2, // 模拟 EP0 异步执行期间前 2 次 lines 返回 LINE_PENDING & credit=0
                busyCodingResponses = 1, // 模拟 coding 首次遇到瞬态 BUSY
                busyWriteResponses = 1, // 模拟 write 首次遇到瞬态 BUSY
            ),
            portB = SerialPortState(
                target = SerialTarget(TargetKind.USB_CP2105, 0, 1, 0x10C4, 0xEA70),
                ready = true,
                capabilities = 3,
                coding = null,
            ),
        )
        transport.onSerialWrite = { _, bytes ->
            val cmd = bytes.decodeToString()
            when {
                cmd == "IF;" -> "IF001${radioFreqHz.toString().padStart(9, '0')}+000000200000;".encodeToByteArray()
                cmd.startsWith("FA") && cmd.length == 12 -> {
                    radioFreqHz = cmd.substring(2, 11).toLong()
                    null
                }
                else -> "?;".encodeToByteArray()
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            advanceTimeBy(200)
            runCurrent()
            assertEquals(RigControlStatus.SYNCED, rig.currentState.controlStatus)
            assertEquals(7_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(LineCoding(4800, 8, 0, 2), rig.currentState.activeCoding)

            // 模拟写频时遇到瞬态 BUSY，应自动重试并成功 APPLIED，不得误判 CONTROL_FAILED。
            transport.portA.busyWriteResponses = 2
            rig.selectFrequency(14_074_000L)
            advanceTimeBy(200)
            runCurrent()
            assertEquals(RigControlStatus.SYNCED, rig.currentState.controlStatus)
            assertEquals(FrequencyControlOutcome.APPLIED, rig.currentState.lastControlResult?.outcome)
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
        }
    }

    @Test
    fun stopCancelsInFlightPollReleasesRtsAndKeepsStateHistoryConsistent() = runTest {
        var respond = true
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.FT450D,
            defaultA = TargetKind.RS232,
            rs232 = Rs232.FT450D,
            portA = SerialPortState(
                target = SerialTarget(TargetKind.RS232),
                ready = true,
                capabilities = 6,
                coding = LineCoding(4800, 8, 0, 2),
            ),
        )
        transport.onSerialWrite = { _, bytes ->
            if (respond && bytes.decodeToString() == "IF;") {
                "IF00114074000+000000200000;".encodeToByteArray()
            } else {
                null
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(RigControlStatus.SYNCED, rig.currentState.controlStatus)
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)
            assertEquals(2, transport.portA.wsSignals)

            // 后台状态下在线持有实测频率时调用 selectFrequency，不得往 history 写入与 effectiveFreqHz 冲突的回退记录。
            rig.setForeground(false)
            runCurrent()
            rig.selectFrequency(7_074_000L)
            runCurrent()
            val bgState = rig.currentState
            assertEquals(14_074_000L, bgState.effectiveFreqHz)
            assertEquals(FrequencySource.RIG, bgState.source)
            assertEquals(14_074_000L, bgState.history.first().freqHz)
            assertEquals(FrequencySource.RIG, bgState.history.first().source)

            // 回到前台触发一次无应答的在途轮询，随后立即 stop()：必须取消在途轮询、释放 RTS，且不会在超时后误记 CONTROL_FAILED。
            respond = false
            rig.setForeground(true)
            advanceTimeBy(50)
            runCurrent()
            rig.stop()
            advanceTimeBy(1_000)
            runCurrent()

            val stopped = rig.currentState
            assertFalse(stopped.active)
            assertEquals(0, transport.portA.wsSignals)
            assertEquals(0, stopped.consecutivePollFailures)
            assertEquals(FrequencySource.MANUAL_FALLBACK, stopped.source)
            assertEquals(7_074_000L, stopped.effectiveFreqHz)
            assertEquals(7_074_000L, stopped.history.first().freqHz)
            assertEquals(FrequencySource.MANUAL_FALLBACK, stopped.history.first().source)
        }
    }

    @Test
    fun reassertsHardwareHandshakeRtsAfterPttMappingRemoved() = runTest {
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.FT450D,
            defaultA = TargetKind.RS232,
            rs232 = Rs232.FT450D,
            portA = SerialPortState(
                target = SerialTarget(TargetKind.RS232),
                ready = true,
                capabilities = 6,
                coding = LineCoding(4800, 8, 0, 2),
            ),
        )
        transport.onSerialWrite = { _, bytes ->
            if (bytes.decodeToString() == "IF;") "IF00114074000+000000200000;".encodeToByteArray() else null
        }

        withRigSession(transport) { device, rig ->
            rig.start()
            runCurrent()
            assertEquals(2, transport.portA.lineOutputs)
            assertEquals(listOf(Port.A to "signals 2"), transport.signalCommands)

            // 模拟固件收到电脑 USB 将 A_RTS 映射给 PTT：执行 DROP_TX 清零物理 lineOutputs，但保留 inputs[WS]（wsSignals=2）。
            transport.pttUsb = Mapping.A_RTS
            transport.portA.lineOutputs = 0
            transport.epoch++
            device.refresh()
            runCurrent()

            // 随后取消 RTS 键控映射恢复硬件握手：即使 wsSignals 仍为 2，也必须重新下发 signals 2 以恢复物理 RTS。
            transport.pttUsb = Mapping.OFF
            transport.portA.lineOutputs = 0
            transport.epoch++
            device.refresh()
            advanceTimeBy(1_100)
            runCurrent()

            assertEquals(2, transport.portA.lineOutputs)
            assertEquals(2, transport.signalCommands.count { it == (Port.A to "signals 2") })
        }
    }

    @Test
    fun defersPollingAndSetFrequencyDuringExternalOutputsOrPlayingTx() = runTest {
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.FT450D,
            defaultA = TargetKind.RS232,
            rs232 = Rs232.FT450D,
            portA = SerialPortState(
                target = SerialTarget(TargetKind.RS232),
                ready = true,
                capabilities = 6,
                coding = LineCoding(4800, 8, 0, 2),
            ),
        )
        transport.onSerialWrite = { _, bytes ->
            if (bytes.decodeToString() == "IF;") "IF00114074000+000000200000;".encodeToByteArray() else null
        }

        withRigSession(transport) { device, rig ->
            rig.start()
            runCurrent()
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)

            // 电脑 USB 或电键闭合 PTT/CW（status.outputs != 0）：必须暂停串口轮询并推迟选频。
            transport.outputs = 1
            transport.epoch++
            device.refresh()
            runCurrent()
            val writesWhileKeyed = transport.writeHistory.size

            rig.selectFrequency(7_074_000L)
            advanceTimeBy(1_500)
            runCurrent()
            assertEquals(writesWhileKeyed, transport.writeHistory.size)
            assertEquals(FrequencyControlOutcome.DEFERRED_TX, rig.currentState.lastControlResult?.outcome)

            // 松开触点但电脑 USB 正在播发射音频（status.playingTx == true）：同样禁止串口发令。
            transport.outputs = 0
            transport.playingTx = true
            transport.epoch++
            device.refresh()
            runCurrent()
            advanceTimeBy(1_500)
            runCurrent()
            assertEquals(writesWhileKeyed, transport.writeHistory.size)

            // 发射全部结束后自动恢复定时回读。
            transport.playingTx = false
            transport.epoch++
            device.refresh()
            advanceTimeBy(100)
            runCurrent()
            assertTrue(transport.writeHistory.size > writesWhileKeyed)
        }
    }

    @Test
    fun recoversCodingAfterPortBounceBeforeFirstSync() = runTest {
        var respond = false
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.FT891,
            defaultA = TargetKind.USB_CP2105,
            defaultB = TargetKind.USB_CP2105,
            portA = SerialPortState(
                target = SerialTarget(TargetKind.USB_CP2105, 0, 0, 0x10C4, 0xEA70),
                ready = true,
                capabilities = 7,
                coding = null,
            ),
            portB = SerialPortState(
                target = SerialTarget(TargetKind.USB_CP2105, 0, 1, 0x10C4, 0xEA70),
                ready = true,
                capabilities = 3,
                coding = null,
            ),
        )
        transport.onSerialWrite = { _, bytes ->
            if (respond && bytes.decodeToString() == "IF;") "IF001007074000+000000200000;".encodeToByteArray() else null
        }

        withRigSession(transport) { device, rig ->
            rig.start()
            advanceTimeBy(400)
            runCurrent()
            assertEquals(1, transport.codingCommands.size)
            assertFalse(rig.currentState.isRigFrequencyAuthoritative)

            // 首次同步尚未成功（rigFreqLive == false）时 USB 线拔插，编码归零并重新就绪：必须重新下发 coding 和 signals。
            transport.portA.ready = false
            transport.portA.coding = null
            transport.portA.wsSignals = 0
            transport.portA.lineOutputs = 0
            transport.epoch++
            device.refresh()
            runCurrent()
            assertNull(rig.currentState.activeCoding)

            respond = true
            transport.portA.ready = true
            transport.epoch++
            device.refresh()
            runCurrent()
            assertEquals(2, transport.codingCommands.size)
            assertEquals(RigControlStatus.SYNCED, rig.currentState.controlStatus)
            assertEquals(7_074_000L, rig.currentState.effectiveFreqHz)
        }
    }

    @Test
    fun activeIfQueryIgnoresConcurrentPassiveFaReplyOnSharedSerial() = runTest {
        val transport = FakeBridgeTransport(
            slot = 7,
            model = RadioName.TS480SAT,
            defaultA = TargetKind.RS232,
            rs232 = Rs232.TS480SAT,
            portA = SerialPortState(
                target = SerialTarget(TargetKind.RS232),
                ready = true,
                capabilities = 6,
                coding = LineCoding(4800, 8, 0, 2),
            ),
        )
        transport.onSerialWrite = { _, bytes ->
            if (bytes.decodeToString() == "IF;") {
                // 共享串口上电脑轮询 VFO A 的 FA 应答恰好抢在 IF 应答之前到达，必须等待真正的 IF 应答（VFO B 10.136 MHz）。
                ("FA00028074000;" + "IF00010136000     +00000000002100000 ;").encodeToByteArray()
            } else {
                null
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(RigControlStatus.SYNCED, rig.currentState.controlStatus)
            assertEquals(ActiveVfo.VFO_B, rig.currentState.activeVfo)
            assertEquals(10_136_000L, rig.currentState.effectiveFreqHz)
        }
    }

    @Test
    fun switchingCivTargetInvalidatesLiveFrequencyAndPendingWrite() = runTest {
        val transport = FakeBridgeTransport(
            slot = 2, model = RadioName.IC7000, defaultA = TargetKind.SLOT_UART,
            stopMask = 1, baudRates = listOf(9600, 1200, 4800, 19200),
            portA = SerialPortState(SerialTarget(TargetKind.SLOT_UART), ready = true, coding = LineCoding(9600, 8, 0, 1)),
        )
        transport.onSerialWrite = { _, _ -> civFreqReply(0x70, 14_074_000L, 5) }
        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(14_074_000L, rig.currentState.rigFreqHz)
            transport.writeHistory.clear()
            transport.portA.busyWriteResponses = 1
            rig.selectFrequency(7_074_000L)
            runCurrent()
            assertEquals(0, transport.portA.busyWriteResponses)
            rig.setCivAddressOverride(0x72)
            advanceTimeBy(100)
            assertEquals(0x72, rig.currentState.activeCivAddress)
            assertNull(rig.currentState.rigFreqHz)
            assertNull(rig.currentState.rigFreqUpdatedAtUtcMillis)
            assertEquals(FrequencySource.MANUAL_FALLBACK, rig.currentState.source)
            assertNull(rig.currentState.lastControlResult)
            val probe = transport.writeHistory.single().second
            assertEquals(0x72, probe[2].toInt())
            assertEquals(0x03, probe[4].toInt())
        }
    }

    @Test
    fun uiCivAddressOverrideUpdatesLiveSessionAndRestoresDefault() = runTest {
        var rigCivAddress = 0x70
        var radioFreqHz = 14_074_000L
        val transport = FakeBridgeTransport(
            slot = 2,
            model = RadioName.IC7000,
            defaultA = TargetKind.SLOT_UART,
            stopMask = 1,
            baudRates = listOf(9600, 1200, 4800, 19200),
            portA = SerialPortState(
                target = SerialTarget(TargetKind.SLOT_UART),
                ready = true,
                coding = LineCoding(9600, 8, 0, 1),
            ),
        )
        transport.onSerialWrite = { _, bytes ->
            val target = bytes[2].toInt() and 0xFF
            if (target != rigCivAddress) {
                bytes // 仅单线总线回显，无电台应答
            } else if ((bytes[4].toInt() and 0xFF) == 0x03) {
                bytes + civFreqReply(rigCivAddress, radioFreqHz, bcdBytes = 5)
            } else {
                bytes
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertTrue(rig.currentState.supportsCivAddress)
            assertEquals(0x70, rig.currentState.defaultCivAddress)
            assertEquals("70", rig.currentState.defaultCivAddressHex)
            assertNull(rig.currentState.civAddressOverride)
            assertEquals(0x70, rig.currentState.activeCivAddress)
            assertEquals(14_074_000L, rig.currentState.effectiveFreqHz)

            // 用户在电台菜单把 CI-V 地址改为 0x72，并在 App 设置界面调用 setCivAddressOverride(0x72)。
            rigCivAddress = 0x72
            radioFreqHz = 21_074_000L
            rig.setCivAddressOverride(0x72)
            runCurrent()
            assertEquals(0x72, rig.currentState.civAddressOverride)
            assertEquals("72", rig.currentState.civAddressOverrideHex)
            assertEquals(0x72, rig.currentState.activeCivAddress)
            assertEquals("72", rig.currentState.activeCivAddressHex)
            assertEquals(21_074_000L, rig.currentState.effectiveFreqHz)

            // 恢复自动/默认地址（传 null）。
            rigCivAddress = 0x70
            radioFreqHz = 7_074_000L
            rig.setCivAddressOverride(null)
            runCurrent()
            assertNull(rig.currentState.civAddressOverride)
            assertEquals(0x70, rig.currentState.activeCivAddress)
            assertEquals(7_074_000L, rig.currentState.effectiveFreqHz)
        }
    }

    @Test
    fun ft817ReadbackOffByFullStepIsMismatchNotApplied() = runTest {
        val transport = FakeBridgeTransport(
            slot = 1,
            model = RadioName.FT817ND,
            defaultA = TargetKind.SLOT_UART,
            stopMask = 2,
            baudRates = listOf(4800, 9600, 38400),
            portA = SerialPortState(
                target = SerialTarget(TargetKind.SLOT_UART),
                ready = true,
                coding = LineCoding(4800, 8, 0, 2),
            ),
        )
        // 模拟锁定/存储模式：忽略 0x01 写频，电台固定停在 14_074_010 Hz（与 14_074_000 Hz 差整 10 Hz）。
        transport.onSerialWrite = { _, bytes ->
            when (bytes[4].toInt() and 0xFF) {
                0x03 -> encodeBeBcd4(1_407_401L) + byteArrayOf(0x01)
                else -> null
            }
        }

        withRigSession(transport) { _, rig ->
            rig.start()
            runCurrent()
            assertEquals(14_074_010L, rig.currentState.effectiveFreqHz)

            rig.selectFrequency(14_074_000L)
            advanceTimeBy(100)
            runCurrent()
            assertEquals(FrequencyControlOutcome.READBACK_MISMATCH, rig.currentState.lastControlResult?.outcome)
            assertFalse(rig.currentState.matchesSelection)
            assertEquals(14_074_010L, rig.currentState.effectiveFreqHz)
        }
    }

    private fun civFreqReply(fromAddr: Int, freqHz: Long, bcdBytes: Int): ByteArray {
        val out = ByteArray(6 + bcdBytes)
        out[0] = 0xFE.toByte()
        out[1] = 0xFE.toByte()
        out[2] = 0xE0.toByte()
        out[3] = fromAddr.toByte()
        out[4] = 0x03
        var rem = freqHz
        for (i in 0 until bcdBytes) {
            val lo = (rem % 10L).toInt()
            rem /= 10L
            val hi = (rem % 10L).toInt()
            rem /= 10L
            out[5 + i] = ((hi shl 4) or lo).toByte()
        }
        out[5 + bcdBytes] = 0xFD.toByte()
        return out
    }

    private fun decodeLeBcd(bytes: ByteArray, offset: Int, len: Int): Long {
        var value = 0L
        var mul = 1L
        for (i in 0 until len) {
            val b = bytes[offset + i].toInt() and 0xFF
            value += (b and 0x0F) * mul
            mul *= 10L
            value += (b ushr 4) * mul
            mul *= 10L
        }
        return value
    }

    private fun encodeBeBcd4(units10Hz: Long): ByteArray {
        val out = ByteArray(4)
        var rem = units10Hz
        for (i in 3 downTo 0) {
            val lo = (rem % 10L).toInt()
            rem /= 10L
            val hi = (rem % 10L).toInt()
            rem /= 10L
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun decodeBeBcd4(bytes: ByteArray): Long {
        var value = 0L
        for (i in 0..3) {
            val b = bytes[i].toInt() and 0xFF
            value = value * 100L + (b ushr 4) * 10L + (b and 0x0F)
        }
        return value
    }
}
