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

package com.bg5geb.usbmobile.shared.reception

import com.bg5geb.usbmobile.shared.DigitalMode
import com.bg5geb.usbmobile.shared.bridge.AudioBlock
import com.bg5geb.usbmobile.shared.bridge.BridgeException
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.Endpoint
import com.bg5geb.usbmobile.shared.bridge.Failure
import com.bg5geb.usbmobile.shared.bridge.KeyBinding
import com.bg5geb.usbmobile.shared.bridge.Mapping
import com.bg5geb.usbmobile.shared.bridge.Op
import com.bg5geb.usbmobile.shared.bridge.ResultCode
import com.bg5geb.usbmobile.shared.bridge.SerialTarget
import com.bg5geb.usbmobile.shared.bridge.Socket
import com.bg5geb.usbmobile.shared.bridge.TestAudio
import com.bg5geb.usbmobile.shared.bridge.Transport
import com.bg5geb.usbmobile.shared.bridge.catalogBytes
import com.bg5geb.usbmobile.shared.bridge.configBytes
import com.bg5geb.usbmobile.shared.bridge.decodeCatalog
import com.bg5geb.usbmobile.shared.bridge.decodeConfig
import com.bg5geb.usbmobile.shared.bridge.encode
import com.bg5geb.usbmobile.shared.bridge.epochBytes
import com.bg5geb.usbmobile.shared.bridge.put16
import com.bg5geb.usbmobile.shared.bridge.statusBytes
import com.bg5geb.usbmobile.shared.bridge.testDeviceInfo
import com.bg5geb.usbmobile.shared.bridge.u8
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.ft8.Ft8Dsp
import com.bg5geb.usbmobile.shared.ft8.Ft8FftAveraging
import com.bg5geb.usbmobile.shared.ft8.Ft8FftWindow
import com.bg5geb.usbmobile.shared.ft8.Ft8NativeDecimator
import com.bg5geb.usbmobile.shared.ft8.Ft8NativeDecoder
import com.bg5geb.usbmobile.shared.ft8.Ft8NativeSpectrum
import com.bg5geb.usbmobile.shared.ft8.Ft8RawDecode
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ReceptionSessionCommonTest {

    private class FakeWire(val id: Endpoint, now: () -> Long) : Socket {
        private val audio = TestAudio(now)
        val incoming = Channel<Frame>(Channel.UNLIMITED)
        val sent = mutableListOf<Frame>()
        var closed = false
        var epoch = 7L
        var config = configBytes.copyOf()
        var model = 4

        init {
            if (id == Endpoint.AUDIO) incoming.trySend(Frame.Text("direction rx 0"))
        }

        override suspend fun receive(): Frame = incoming.receive()

        override fun close() {
            closed = true
            incoming.close()
        }

        fun pushPcm(samples: ShortArray) {
            incoming.trySend(audio.packet(samples))
        }

        override suspend fun send(frame: Frame) {
            check(!closed)
            sent.add(frame)
            val reply = when (id) {
                Endpoint.CONTROL -> {
                    val op = frame.data.u8(0)
                    when (op) {
                        Op.SELECT.id -> {
                            model = frame.data.u8(6)
                            val targetModel = decodeCatalog(catalogBytes).models.first { it.id == model }
                            val updated = decodeConfig(config).copy(
                                model = model,
                                a = SerialTarget(targetModel.defaultA),
                                b = SerialTarget(targetModel.defaultB),
                                ptt = KeyBinding(Mapping.OFF, Mapping.OFF, 0, 180),
                                cw = KeyBinding(Mapping.OFF, Mapping.OFF, 0, 30),
                            )
                            config = updated.encode()
                            epoch++
                            Frame.Binary(true, byteArrayOf(0xc1.toByte(), ResultCode.OK.ordinal.toByte()) + epochBytes(epoch))
                        }
                        2 -> {
                            val body = statusBytes.copyOf().apply {
                                this[1] = model.toByte()
                                config.copyInto(this, 34, 30, 44)
                                this[13] = config[15]
                                // 无目标端口不能标为 ready
                                var readyMask = 0
                                if (this[34].toInt() != 0) readyMask = readyMask or 1
                                if (this[41].toInt() != 0) readyMask = readyMask or 2
                                this[7] = readyMask.toByte()
                                put16(52, 0)
                            }
                            Frame.Binary(true, byteArrayOf((op or 128).toByte(), 0) + epochBytes(epoch) + body)
                        }
                        3 -> Frame.Binary(true, byteArrayOf((op or 128).toByte(), 0) + epochBytes(epoch) + config)
                        64 -> {
                            val body = catalogBytes.copyOf().apply { this[1] = model.toByte() }
                            Frame.Binary(true, byteArrayOf((op or 128).toByte(), 0) + epochBytes(epoch) + body)
                        }
                        else -> Frame.Binary(true, byteArrayOf((op or 128).toByte(), 0) + epochBytes(epoch))
                    }
                }
                Endpoint.AUDIO -> when (frame) {
                    is Frame.Text -> audio.reply(frame.readText())
                    else -> return
                }
                else -> if (frame is Frame.Binary) Frame.Text("write 0 ${frame.data.size}") else Frame.Text("lines 0 9600 8 0 1 0 0 0 0 123")
            }
            incoming.send(reply)
        }
    }

    private class FakeTransport(private val now: () -> Long) : Transport {
        override suspend fun deviceInfo() = testDeviceInfo

        val sockets = mutableMapOf<Endpoint, FakeWire>()
        val openCounts = mutableMapOf<Endpoint, Int>()
        var failEndpoint: Pair<Endpoint, Failure>? = null

        override suspend fun withSocket(endpoint: Endpoint, block: suspend (Socket) -> Unit) {
            openCounts[endpoint] = (openCounts[endpoint] ?: 0) + 1
            val fail = failEndpoint
            if (fail != null && fail.first == endpoint) throw BridgeException(fail.second)
            val wire = FakeWire(endpoint, now)
            sockets[endpoint] = wire
            block(wire)
        }

        override fun close() = Unit
    }

    private class FakeFt8Dsp(
        private val decodeHandler: (utcMillis: Long, sampleCount: Int, isDeep: Boolean) -> List<Ft8RawDecode> = { _, _, _ -> emptyList() },
    ) : Ft8Dsp {
        var createdCount = 0
        var clearXslotCalls = 0
        var lastSpectrumDenoise = false
        var decodeCalls = mutableListOf<Triple<Long, Int, Boolean>>()

        override fun hash22(callsign: String): Int = callsign.uppercase().hashCode() and 0x3FFFFF
        override fun hash12(callsign: String): Int = hash22(callsign) ushr 10
        override fun hash10(callsign: String): Int = hash22(callsign) ushr 12
        override fun looksLikeGrid(text: String): Boolean = text.length == 4
        override fun pack77(message: String): ByteArray? = ByteArray(10)
        override fun packFreeText(text: String): ByteArray? = ByteArray(10)
        override fun addCrc(payload: ByteArray): ByteArray = ByteArray(12)
        override fun encodeTones(payload: ByteArray): ByteArray = ByteArray(79)
        override fun waveformSampleCount(sampleRate: Int): Int = 79 * (sampleRate * 160 / 1000)
        override fun synthGfsk(tones: ByteArray, freqHz: Float, sampleRate: Int): FloatArray = FloatArray(waveformSampleCount(sampleRate))
        override fun synthGfskPcm16(tones: ByteArray, freqHz: Float, sampleRate: Int, amplitude: Float): ShortArray =
            ShortArray(waveformSampleCount(sampleRate))
        override fun resampleOneshotLen(inputLength: Int, fromRate: Int, toRate: Int): Int = inputLength * toRate / fromRate
        override fun resampleOneshotFloat(input: FloatArray, fromRate: Int, toRate: Int): FloatArray = FloatArray(resampleOneshotLen(input.size, fromRate, toRate))

        override fun createDecoder(sampleRate: Int, maxSamples: Int, minFreqHz: Int, maxFreqHz: Int): Ft8NativeDecoder {
            createdCount++
            return object : Ft8NativeDecoder {
                private var utc = 0L
                private var fed = 0
                private var deep = false
                private var results: List<Ft8RawDecode> = emptyList()

                override fun seedCallsign(callsign: String) = Unit
                override fun clearXslot() { clearXslotCalls++ }
                override fun reset(utcMillis: Long) { utc = utcMillis; fed = 0 }
                override fun feedFloat(samples: FloatArray, count: Int): Int { fed = count; return count }
                override fun feedInt16(samples: ShortArray, count: Int): Int { fed = count; return count }
                override fun setDeep(deep: Boolean) { this.deep = deep }
                override fun findSync(): Int {
                    decodeCalls.add(Triple(utc, fed, deep))
                    results = decodeHandler(utc, fed, deep)
                    return results.size
                }
                override fun analyze(candidateIndex: Int): Ft8RawDecode? = results.getOrNull(candidateIndex)
                override fun subtract(a91: ByteArray, freqHz: Float, timeSec: Float): Boolean = false
                override fun close() = Unit
            }
        }

        override fun createSpectrum(window: Ft8FftWindow, averaging: Ft8FftAveraging): Ft8NativeSpectrum =
            object : Ft8NativeSpectrum {
                override fun setParams(window: Ft8FftWindow, averaging: Ft8FftAveraging) = Unit
                override fun reset() = Unit
                override fun computeFloat(samples: FloatArray, count: Int, denoise: Boolean): IntArray {
                    lastSpectrumDenoise = denoise
                    return IntArray(count / 2) { 64 }
                }
                override fun computeInt16(samples: ShortArray, count: Int, denoise: Boolean): IntArray = IntArray(count / 2)
                override fun close() = Unit
            }

        override fun createDecimator(ratio: Int, tapsPerRatio: Int): Ft8NativeDecimator =
            object : Ft8NativeDecimator {
                override fun reset() = Unit
                override fun processInt16(samples: ShortArray, count: Int): FloatArray =
                    FloatArray(count / ratio) { i -> samples[i * ratio] / 32768f }
                override fun processFloat(samples: FloatArray, count: Int): FloatArray =
                    FloatArray(count / ratio) { i -> samples[i * ratio] }
                override fun close() = Unit
            }
    }

    private fun rawDecode(
        id: Byte,
        from: String,
        to: String = "CQ",
        extra: String = "PM01",
        snr: Int = -8,
        freqHz: Float = 1500f,
    ): Ft8RawDecode = Ft8RawDecode(
        snr = snr,
        timeSec = 0.5f,
        timeOffsetSec = 0.1f,
        freqHz = freqHz,
        score = 40,
        messageHash = id.toInt(),
        i3 = 1,
        n3 = 0,
        report = Ft8Constants.REPORT_NONE,
        payload = ByteArray(10) { id },
        a91 = ByteArray(12) { id },
        rttyTu = 0,
        rFlag = 0,
        euSerial = 0,
        callFromHash10 = 0,
        callFromHash12 = 0,
        callFromHash22 = 0,
        callToHash10 = 0,
        callToHash12 = 0,
        callToHash22 = 0,
        callsignFrom = from,
        callsignTo = to,
        extraInfo = extra,
        maidenGrid = extra,
        rttyState = "",
        arrlClass = "",
        arrlRac = "",
        dxCallTo2 = "",
    )

    // NOTE: 模拟首包 DMA 在时隙开始后 17 ms 完成，覆盖 16.467 ms 接收延迟。
    private companion object {
        const val FIRST_PACKET_MS = 17L
    }

    private class VirtualClock(initialUtcMillis: Long, private val testTimeMillis: () -> Long) {
        private var offset = initialUtcMillis + FIRST_PACKET_MS - testTimeMillis()
        fun now(): Long = testTimeMillis() + offset
        fun jumpBy(deltaMillis: Long) { offset += deltaMillis }
    }

    private fun TestScope.streamBlocks(
        wire: FakeWire,
        count: Int,
        samples: ShortArray = ShortArray(480) { 1000 },
    ) {
        repeat(count) {
            wire.pushPcm(samples)
            advanceTimeBy(10)
            runCurrent()
        }
    }

    private suspend fun TestScope.assertUnavailable(dsp: Ft8Dsp) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val device = DeviceSession(FakeTransport { testScheduler.currentTime }, dispatcher)
        val reception = ReceptionSession(device, { dsp }, pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher, tickIntervalMillis = 0)
        try {
            reception.activate()
            runCurrent()
            assertEquals(ReceptionStatus.DSP_UNAVAILABLE, reception.currentState.status)
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun spectrumAllocationFailureReleasesDecimatorOnce() = runTest {
        val backend = FakeFt8Dsp()
        var closed = 0
        assertUnavailable(object : Ft8Dsp by backend {
            override fun createDecimator(ratio: Int, tapsPerRatio: Int) =
                object : Ft8NativeDecimator by backend.createDecimator(ratio, tapsPerRatio) {
                    override fun close() { closed++ }
                }
            override fun createSpectrum(window: Ft8FftWindow, averaging: Ft8FftAveraging) = null
        })
        assertEquals(1, closed)
    }

    @Test
    fun decoderAllocationFailureReportsUnavailable() = runTest {
        assertUnavailable(object : Ft8Dsp by FakeFt8Dsp() {
            override fun createDecoder(sampleRate: Int, maxSamples: Int, minFreqHz: Int, maxFreqHz: Int) = null
        })
    }

    @Test
    fun inactiveDuringDeviceOnlySessionAndActivatesOnDemand() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp()
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)

            // 仅配置设备时，音频流不启动 DSP 处理。
            streamBlocks(audioWire, 30)
            assertFalse(reception.currentState.active)
            assertEquals(ReceptionStatus.INACTIVE, reception.currentState.status)
            assertEquals(0L, reception.currentState.totalPackets)
            assertEquals(0, dsp.createdCount)

            // 首次进入频谱或解码页后才激活；重复调用幂等。
            reception.activate()
            runCurrent()
            assertTrue(reception.currentState.active)
            streamBlocks(audioWire, 20)
            assertEquals(20L, reception.currentState.totalPackets)
            assertEquals(1, dsp.createdCount)

            reception.activate()
            runCurrent()
            streamBlocks(audioWire, 10)
            assertEquals(30L, reception.currentState.totalPackets)
            assertEquals(1, dsp.createdCount)
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun continuousReceptionAcrossSameModeReselectAndPreferenceUpdatesMergesEarlyAndFull() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { utc, samples, isDeep ->
            if (samples < 180_000) {
                listOf(rawDecode(1, "BG5GEB", snr = -10))
            } else if (!isDeep) {
                listOf(rawDecode(1, "BG5GEB", snr = -7))
            } else {
                listOf(rawDecode(1, "BG5GEB", snr = -7), rawDecode(2, "JA1XYZ", snr = -16, freqHz = 2100f))
            }
        }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)

            val toBoundary = (FIRST_PACKET_MS - clock.now()).mod(15_000L)
            advanceTimeBy(toBoundary)
            runCurrent()

            // 前 5 秒接收中切换设置并重新选择 FT8，不能打断当前时隙。
            streamBlocks(audioWire, 500)
            assertEquals(ReceptionStatus.RECEIVING, reception.currentState.status)
            assertTrue(reception.currentState.sync.aligned)
            reception.selectMode(DigitalMode.FT8)
            reception.updatePreferences(ownCallsign = "W1AW", noiseReduction = true, decodeDepth = Ft8DecodeDepth.DEEP)
            reception.setTxFreqHz(1750)
            runCurrent()

            // 流至 13.6 s，触发提前解（FAST）。
            streamBlocks(audioWire, 860)
            assertEquals(1, reception.currentState.ft8Slots.size)
            assertEquals(listOf("BG5GEB"), reception.currentState.ft8Slots[0].messages.map { it.callsignFrom })
            assertFalse(reception.currentState.ft8Slots[0].isFinal)
            assertTrue(dsp.lastSpectrumDenoise)
            assertEquals(1750, reception.currentState.txFreqHz)

            // 流完剩余 1.4 s 至 15.0 s，触发完整解（DEEP）并合并去重。
            streamBlocks(audioWire, 140)
            val slot = reception.currentState.ft8Slots.single()
            assertTrue(slot.isFinal)
            assertEquals(2, slot.messages.size)
            assertEquals(setOf("BG5GEB", "JA1XYZ"), slot.messages.map { it.callsignFrom }.toSet())
            // 完整解更新已有报文的 SNR
            assertEquals(-7, slot.messages.first { it.callsignFrom == "BG5GEB" }.snr)
            assertTrue(reception.currentState.interruptions.isEmpty())
            assertTrue(reception.recentSpectrumFrames().isNotEmpty())
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun lateStartZeroPadsAndDecodesCurrentCycle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(3_000L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { utc, _, _ -> listOf(rawDecode((utc / 15_000L + 1).toByte(), "K1JT")) }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)

            // 处于 0..15s 中段（第 3 秒接入），立即开始采集，不等待下一边界。
            streamBlocks(audioWire, 100)
            assertEquals(ReceptionStatus.RECEIVING, reception.currentState.status)
            assertTrue(reception.currentState.sync.aligned)

            // 走完至 15_000 ms 边界后，前 3 秒补零并仍尝试解码 0..15s 周期。
            streamBlocks(audioWire, 1110)
            assertEquals(listOf(0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })

            // 完整走完 15_000..30_000 ms 周期后继续正常解码。
            streamBlocks(audioWire, 1500)
            assertEquals(listOf(15_000L, 0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun distinguishesMutedSilentOccupiedAndNoDecodesAfterCompleteSlot() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { _, _, _ -> emptyList() }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
        )
        try {
            // 1. 端点被占用
            transport.failEndpoint = Endpoint.AUDIO to Failure.OCCUPIED
            reception.activate()
            device.connect()
            device.state.first { it.connection == Connection.FAILED }
            runCurrent()
            assertEquals(ReceptionStatus.OCCUPIED, reception.currentState.status)

            // 2. 正常连接，先送 55 块全零 + rxMuted=false -> SILENT
            transport.failEndpoint = null
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)
            val zeros = ShortArray(480)
            streamBlocks(audioWire, 55, zeros)
            assertEquals(ReceptionStatus.SILENT, reception.currentState.status)
            assertFalse(reception.currentState.noDecodesAfterCompleteSlot)

            // 3. 切换配置为 rxMuted=true -> MUTED
            val controlWire = transport.sockets.getValue(Endpoint.CONTROL)
            val mutedCfg = decodeConfig(controlWire.config).let { c ->
                c.copy(
                    voice = c.voice.copy(rxMuted = true),
                    digital = c.digital.copy(rxMuted = true),
                )
            }
            controlWire.config = mutedCfg.encode()
            controlWire.epoch++
            device.refresh()
            streamBlocks(audioWire, 55, zeros)
            assertEquals(ReceptionStatus.MUTED, reception.currentState.status)
            assertFalse(reception.currentState.noDecodesAfterCompleteSlot)

            // 4. 解除静音并送入非零噪声完成一个完整 15s 时隙，但解出 0 条报文 -> noDecodesAfterCompleteSlot=true
            val unmutedCfg = decodeConfig(controlWire.config).let { c ->
                c.copy(
                    voice = c.voice.copy(rxMuted = false),
                    digital = c.digital.copy(rxMuted = false),
                )
            }
            controlWire.config = unmutedCfg.encode()
            controlWire.epoch++
            device.refresh()
            val toBoundary = ((15_000L - (clock.now() % 15_000L)) % 15_000L).toInt()
            streamBlocks(audioWire, toBoundary / 10 + 1, ShortArray(480) { 800 })
            streamBlocks(audioWire, 1505, ShortArray(480) { 800 })
            assertEquals(ReceptionStatus.RECEIVING, reception.currentState.status)
            assertTrue(reception.currentState.noDecodesAfterCompleteSlot)
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun audioDisconnectAbandonsIncompleteSlotWithoutStitchingAndPreservesHistory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { utc, _, _ ->
            listOf(rawDecode((utc / 15_000L + 1).toByte(), "BG5GEB"))
        }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val firstAudio = transport.sockets.getValue(Endpoint.AUDIO)

            // 完整解出时隙 0 (0..15s)
            streamBlocks(firstAudio, 1500)
            assertEquals(listOf(0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })

            // 周期 1 (15..30s) 采集到一半 (5s) 时音频端点断开并重连
            streamBlocks(firstAudio, 500)
            firstAudio.close()
            device.state.first { it.audio.connection == Connection.RETRYING }
            runCurrent()
            assertEquals(ReceptionStatus.RECONNECTING, reception.currentState.status)
            // 既有结果保留
            assertEquals(listOf(0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })

            // 音频重连并送完 15..30s 剩余时间：缺失区间补零后仍尝试解码周期 1
            device.state.first { it.connection == Connection.CONNECTED }
            runCurrent()
            val secondAudio = transport.sockets.getValue(Endpoint.AUDIO)
            val remainingTo30s = ((30_000L - clock.now()) / 10L).toInt().coerceAtLeast(1) + 5
            streamBlocks(secondAudio, remainingTo30s)
            assertEquals(listOf(15_000L, 0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })

            // 下一个完整周期 2 (30..45s) 继续正常解码
            streamBlocks(secondAudio, 1505)
            assertEquals(listOf(30_000L, 15_000L, 0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun clockJumpCancelsPendingTxAbandonsSlotClearsXslotAndRealigns() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { utc, _, _ -> listOf(rawDecode((utc / 15_000L + 1).toByte(), "W1AW")) }
        var txCancelled = 0
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
            onCancelPendingTx = { txCancelled++ },
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)

            // 在时隙 0 采集 6 秒
            streamBlocks(audioWire, 600)
            assertEquals(ReceptionStatus.RECEIVING, reception.currentState.status)

            // UTC 时钟向前跳变 +4000 ms（处于新时间 10_000 ms）
            clock.jumpBy(4_000L)
            streamBlocks(audioWire, 10)
            assertEquals(1, txCancelled)
            assertEquals(InterruptionReason.CLOCK_JUMP, reception.currentState.lastInterruption?.reason)
            assertEquals(0L, reception.currentState.lastInterruption?.affectedSlotUtcMillis)
            assertTrue(dsp.clearXslotCalls >= 1)

            // 走完至 15_000 ms 后再进入 15_000..30_000 ms，均按新 UTC 正常接收与解码
            streamBlocks(audioWire, 2000)
            assertEquals(ReceptionStatus.RECEIVING, reception.currentState.status)
            assertTrue(15_000L in reception.currentState.ft8Slots.map { it.slotUtcMillis })
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun modelSwitchMarksAffectedSlotClearsXslotAndSeparatesSamples() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { utc, _, _ -> listOf(rawDecode((utc / 15_000L + 1).toByte(), "BG5GEB")) }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)

            streamBlocks(audioWire, 500)
            val snap = requireNotNull(device.currentState.snapshot)
            device.confirmModel(snap, 2)
            device.state.first { it.snapshot?.status?.model == 2 }
            runCurrent()

            assertEquals(InterruptionReason.MODEL_CHANGED, reception.currentState.lastInterruption?.reason)
            assertEquals(0L, reception.currentState.lastInterruption?.affectedSlotUtcMillis)
            assertTrue(dsp.clearXslotCalls >= 1)

            // 换机型已清空旧缓冲，新机型音频从当前 UTC 位置独立采集并在下一周期继续正常解码
            streamBlocks(audioWire, 2510)
            assertTrue(15_000L in reception.currentState.ft8Slots.map { it.slotUtcMillis })
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun backgroundSuspendRecordsIntervalPreservesHistoryAndRespectsManualDisconnect() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { utc, _, _ -> listOf(rawDecode((utc / 15_000L + 1).toByte(), "BG5GEB")) }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val wire1 = transport.sockets.getValue(Endpoint.AUDIO)

            // 完成时隙 0 并进入时隙 1
            streamBlocks(wire1, 1800)
            assertEquals(listOf(0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })

            // 退到后台 6 秒再回前台
            val suspendedAt = clock.now()
            reception.setForeground(false)
            device.setForeground(false)
            runCurrent()
            advanceTimeBy(6_000)
            runCurrent()
            val resumedAt = clock.now()
            device.setForeground(true)
            reception.setForeground(true)
            device.state.first { it.connection == Connection.CONNECTED }
            runCurrent()

            val bgInterruption = reception.currentState.interruptions.first { it.reason == InterruptionReason.BACKGROUNDED }
            assertEquals(suspendedAt, bgInterruption.startedAtUtcMillis)
            assertEquals(resumedAt, bgInterruption.endedAtUtcMillis)
            assertEquals(15_000L, bgInterruption.affectedSlotUtcMillis)
            assertEquals(listOf(0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })

            // 主动断开后，再经历前后台切换不得自动重连
            device.disconnect()
            device.state.first { it.connection == Connection.CLOSED }
            runCurrent()
            val attemptsBefore = transport.openCounts.values.sum()
            reception.setForeground(false)
            device.setForeground(false)
            advanceTimeBy(1_000)
            device.setForeground(true)
            reception.setForeground(true)
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(Connection.CLOSED, device.currentState.connection)
            assertEquals(ReceptionStatus.OFFLINE, reception.currentState.status)
            assertEquals(attemptsBefore, transport.openCounts.values.sum())
            assertEquals(listOf(0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun noneKeepsSpectrumContinuousAndDropsPendingDecodesWithoutLosingHistory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val decoder = HoldableDispatcher(dispatcher)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { _, _, _ -> listOf(rawDecode(1, "BG5GEB")) }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = decoder,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            val audio = transport.sockets.getValue(Endpoint.AUDIO)
            assertEquals(ReceptionModeId.FT8, reception.currentState.activeModeId)
            assertEquals(DigitalMode.entries.map { it.name }, reception.currentState.availableModes.map { it.id.id })
            reception.selectModeById("NONE")
            reception.activate()
            runCurrent()
            streamBlocks(audio, 8)
            assertEquals(0, dsp.createdCount)
            assertEquals(NONE_MODE_DESCRIPTOR, reception.currentState.activeMode)
            assertFalse(reception.currentState.activeMode.supportsTransmit)
            assertFalse(reception.currentState.activeMode.hasFixedPeriod)

            // 两个模式各收到半个 FFT 窗口，切换不应造成丢帧。
            reception.selectMode(DigitalMode.FT8)
            runCurrent()
            streamBlocks(audio, 8)
            assertEquals(1L, reception.currentState.spectrumFrameCount)
            streamBlocks(audio, 1484)
            val history = reception.currentState.activeFt8Slots
            assertTrue(history.single().isFinal)
            val calls = dsp.decodeCalls.size

            // 挂起下一轮提前解，切到「无」后再放行，并持续输入一个完整周期。
            decoder.held = true
            streamBlocks(audio, 1350)
            reception.selectMode(DigitalMode.NONE)
            reception.updatePreferences(ownCallsign = "", noiseReduction = true)
            runCurrent()
            decoder.release()
            streamBlocks(audio, 1500)
            with(reception.currentState) {
                assertEquals(ReceptionStatus.RECEIVING, status)
                assertFalse(sync.hasFixedPeriod)
                assertFalse(sync.aligned)
                assertNull(sync.currentSlotUtcMillis)
                assertNull(sync.nextBoundaryUtcMillis)
                assertFalse(isDecoding)
                assertNull(decodingSlotUtcMillis)
                assertFalse(noDecodesAfterCompleteSlot)
                assertNull(activeOutput)
                assertFalse(activeModeHasResults)
                assertTrue(activeFt8Slots.isEmpty())
                assertEquals(history, ft8Slots)
                assertEquals(43_500L / 160, spectrumFrameCount)
                assertNotNull(audioLevel)
                assertNotNull(audioPeakDbfs)
            }
            assertTrue(dsp.lastSpectrumDenoise)
            assertEquals(calls, dsp.decodeCalls.size)
            assertEquals(1, transport.openCounts[Endpoint.AUDIO])
            assertFalse(audio.closed)

            // 当前周期只剩 1.5 秒，不能拼入停用前或停用期间的音频。
            reception.selectMode(DigitalMode.FT8)
            runCurrent()
            streamBlocks(audio, 150)
            assertEquals(calls, dsp.decodeCalls.size)
            assertEquals(history, reception.currentState.activeFt8Slots)
            streamBlocks(audio, 1500)
            assertEquals(listOf(45_000L, 0L), reception.currentState.activeFt8Slots.map { it.slotUtcMillis })
        } finally {
            decoder.release()
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun clearingDuringEarlyDecodeRejectsBothLatePassesButKeepsNextSlot() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTransport { testScheduler.currentTime }
        val clock = { testScheduler.currentTime + FIRST_PACKET_MS }
        val device = DeviceSession(transport, dispatcher, clock, testScheduler.timeSource)
        lateinit var reception: ReceptionSession
        var clear = true
        val dsp = FakeFt8Dsp { _, _, _ ->
            if (clear) {
                clear = false
                reception.clearHistory()
            }
            listOf(rawDecode(1, "JA1XYZ"))
        }
        reception = ReceptionSession(device, { dsp }, clock, testScheduler.timeSource,
            dispatcher, dispatcher, tickIntervalMillis = 0)
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val wire = transport.sockets.getValue(Endpoint.AUDIO)
            streamBlocks(wire, 1500)
            assertFalse(clear)
            assertTrue(reception.currentState.ft8Slots.isEmpty())
            assertEquals(ModeOutput.Ft8Output(), reception.currentState.modeOutputs[ReceptionModeId.FT8])
            streamBlocks(wire, 1500)
            assertTrue(reception.currentState.ft8Slots.single().isFinal)
            val output = reception.currentState.modeOutputs[ReceptionModeId.FT8] as ModeOutput.Ft8Output
            assertEquals(1, output.completedSlots)
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun switchingThroughNoneIgnoresLateResultsEvenAfterReturningToFt8() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTransport { testScheduler.currentTime }
        val clock = { testScheduler.currentTime + FIRST_PACKET_MS }
        val device = DeviceSession(transport, dispatcher, clock, testScheduler.timeSource)
        lateinit var reception: ReceptionSession
        val dsp = FakeFt8Dsp { _, _, _ ->
            // 将两次模式切换排在本轮解码的报文和完成回调之前。
            reception.selectMode(DigitalMode.NONE)
            reception.selectMode(DigitalMode.FT8)
            listOf(rawDecode(1, "JA1XYZ"))
        }
        reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            streamBlocks(transport.sockets.getValue(Endpoint.AUDIO), 1350)
            assertEquals(1, dsp.decodeCalls.size)
            with(reception.currentState) {
                assertEquals(ReceptionModeId.FT8, activeModeId)
                assertFalse(isDecoding)
                assertNull(decodingSlotUtcMillis)
                assertTrue(ft8Slots.isEmpty())
            }
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun modeExtensionKeepsAudioConnectedAndIsolatesResultsPerMode() = runTest {
        val textModeId = ReceptionModeId("FT4_TEST")
        val imageModeId = ReceptionModeId("SSTV_TEST")

        class FakeTextEngine : ReceptionModeEngine {
            override val descriptor = ReceptionModeDescriptor(
                id = textModeId,
                name = "FT4",
                periodSeconds = 8,
                resultKind = ModeResultKind.TEXT_MESSAGES,
                supportsTransmit = true,
            )
            private var blocks = 0
            private val items = mutableListOf<TextDecodeItem>()
            override val activeSlotUtcMillis: Long? get() = if (blocks > 0) 0L else null
            override fun onPreferencesChanged(preferences: ReceptionPreferences) = Unit
            override fun resetCapture(reason: InterruptionReason?): Long? {
                val prev = activeSlotUtcMillis
                blocks = 0
                return prev
            }
            override fun onAudioBlock(block: AudioBlock, hadSignal: Boolean): ModeStepResult {
                blocks++
                if (blocks == 5) {
                    items += TextDecodeItem(block.receivedAtMillis, "CQ FT4 TEST")
                }
                return ModeStepResult(
                    aligned = true,
                    currentSlotUtcMillis = 0L,
                    nextBoundaryUtcMillis = 8_000L,
                    elapsedMillis = blocks * 10L,
                    remainingMillis = 8_000L - blocks * 10L,
                    output = currentOutput(),
                )
            }
            override fun currentOutput(): ModeOutput = ModeOutput.TextOutput(items.toList(), items.size)
            override fun clearHistory() { items.clear() }
            override fun close() = Unit
        }

        class FakeImageEngine : ReceptionModeEngine {
            override val descriptor = ReceptionModeDescriptor(
                id = imageModeId,
                name = "SSTV",
                periodSeconds = 36,
                resultKind = ModeResultKind.IMAGE,
                supportsTransmit = false,
            )
            private var lines = 0
            override val activeSlotUtcMillis: Long? get() = if (lines > 0) 0L else null
            override fun onPreferencesChanged(preferences: ReceptionPreferences) = Unit
            override fun resetCapture(reason: InterruptionReason?): Long? = null
            override fun onAudioBlock(block: AudioBlock, hadSignal: Boolean): ModeStepResult {
                lines++
                return ModeStepResult(
                    aligned = true,
                    currentSlotUtcMillis = 0L,
                    nextBoundaryUtcMillis = 36_000L,
                    elapsedMillis = lines * 10L,
                    remainingMillis = 36_000L - lines * 10L,
                    output = currentOutput(),
                )
            }
            override fun currentOutput(): ModeOutput = ModeOutput.ImageOutput(
                width = 320, height = 256, completedLines = lines, totalLines = 256, complete = lines >= 256, revision = lines.toLong(),
            )
            override fun clearHistory() { lines = 0 }
            override fun close() = Unit
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { _, _, _ -> listOf(rawDecode(1, "BG5GEB")) }
        var txCancelCount = 0
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
            extraModes = listOf(FakeTextEngine(), FakeImageEngine()),
            onCancelPendingTx = { txCancelCount++ },
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)
            val audioOpensBefore = transport.openCounts.getValue(Endpoint.AUDIO)

            // 1. FT8 解出 1 条报文
            streamBlocks(audioWire, 1500)
            assertEquals(1, reception.currentState.ft8Slots.size)

            // 2. 切到文本模式：连接保持不断开，且取消待发任务
            reception.selectMode(textModeId)
            runCurrent()
            assertEquals(1, txCancelCount)
            assertEquals(audioOpensBefore, transport.openCounts.getValue(Endpoint.AUDIO))
            assertFalse(audioWire.closed)
            streamBlocks(audioWire, 5)
            val textOut = reception.currentState.modeOutputs[textModeId] as? ModeOutput.TextOutput
            assertNotNull(textOut)
            assertEquals(listOf("CQ FT4 TEST"), textOut.items.map { it.text })

            // 3. 切到图像模式：连接保持，图像逐步成形
            reception.selectMode(imageModeId)
            runCurrent()
            assertEquals(2, txCancelCount)
            assertEquals(audioOpensBefore, transport.openCounts.getValue(Endpoint.AUDIO))
            streamBlocks(audioWire, 4)
            val imgOut = reception.currentState.modeOutputs[imageModeId] as? ModeOutput.ImageOutput
            assertNotNull(imgOut)
            assertEquals(4, imgOut.completedLines)

            // 4. 切回 FT8：原有结果分模式保留
            reception.selectMode(ReceptionModeId.FT8)
            runCurrent()
            assertEquals(1, reception.currentState.ft8Slots.size)
            assertNotNull(reception.currentState.modeOutputs[textModeId])
            assertNotNull(reception.currentState.modeOutputs[imageModeId])
            assertEquals(audioOpensBefore, transport.openCounts.getValue(Endpoint.AUDIO))
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun decodeSchedulerReplacesSameSlotEarlyAndDropsStaleBacklog() = runTest {
        val decoderDispatcher = StandardTestDispatcher(testScheduler)
        val dsp = FakeFt8Dsp { utc, _, _ -> listOf(rawDecode((utc / 15_000L + 1).toByte(), "BG5GEB")) }
        val finished = mutableListOf<Pair<Long, Boolean>>()
        var dropped = 0
        val scheduler = Ft8DecodeScheduler(
            dsp = dsp,
            decoderDispatcher = decoderDispatcher,
            onDecodingChanged = {},
            onPassUpdate = { _, _, _, _, _ -> },
            onSlotFinished = { _, res, isFull, _, _ -> finished += res.utcMillis to isFull },
            onJobDropped = { dropped++ },
        )
        try {
            // 在 worker 尚未执行前连续提交同一接收时段的提前解和完整解 -> 完整解直接取代提前解，不计作过载丢弃。
            scheduler.submit(
                1L,
                com.bg5geb.usbmobile.shared.ft8.Ft8CapturedSlot(0L, FloatArray(162_000), isFullSlot = false),
                Ft8DecodeDepth.DEEP, "", true,
            )
            scheduler.submit(
                1L,
                com.bg5geb.usbmobile.shared.ft8.Ft8CapturedSlot(0L, FloatArray(180_000), isFullSlot = true),
                Ft8DecodeDepth.DEEP, "", true,
            )
            // 再提交更新时隙的完整解覆盖未开始的旧时隙 -> 计作 1 次过载丢弃。
            scheduler.submit(
                2L,
                com.bg5geb.usbmobile.shared.ft8.Ft8CapturedSlot(15_000L, FloatArray(180_000), isFullSlot = true),
                Ft8DecodeDepth.DEEP, "", true,
            )
            runCurrent()
            assertEquals(1, dropped)
            assertEquals(listOf(15_000L to true), finished)
        } finally {
            scheduler.close()
            scheduler.awaitClosed()
        }
    }

    private class HoldableDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        var held = false
        private val backlog = ArrayDeque<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (held) backlog.addLast(context to block)
            else delegate.dispatch(context, block)
        }

        fun release() {
            held = false
            while (backlog.isNotEmpty()) {
                val (ctx, block) = backlog.removeFirst()
                delegate.dispatch(ctx, block)
            }
        }
    }

    @Test
    fun closeWaitsForNativeDecoderRetiredByModeSwitch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val decoder = HoldableDispatcher(dispatcher)
        val device = DeviceSession(FakeTransport { testScheduler.currentTime }, dispatcher)
        val backend = FakeFt8Dsp()
        val reception = ReceptionSession(device, { backend }, pipelineDispatcher = dispatcher,
            decoderDispatcher = decoder, tickIntervalMillis = 0)
        try {
            reception.activate()
            runCurrent()
            assertEquals(1, backend.createdCount)
            decoder.held = true
            reception.selectMode(DigitalMode.NONE)
            runCurrent()
            reception.close()
            val closed = async { reception.awaitClosed() }
            runCurrent()
            assertFalse(closed.isCompleted)
            decoder.release()
            closed.await()
        } finally {
            decoder.release()
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun processingDelayDoesNotTriggerFalseClockJump() = runTest {
        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val pipelineDispatcher = HoldableDispatcher(baseDispatcher)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { _, _, _ -> listOf(rawDecode(1, "BG5GEB")) }
        var txCancelled = 0
        val device = DeviceSession(transport, baseDispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = pipelineDispatcher,
            decoderDispatcher = baseDispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
            onCancelPendingTx = { txCancelled++ },
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)

            // 正常接收前 5 秒
            streamBlocks(audioWire, 500)
            assertEquals(ReceptionStatus.RECEIVING, reception.currentState.status)

            // 模拟接收会话线程积压 400 ms（超过 250 ms 阈值），期间系统 UTC 与单调时钟同步前进
            pipelineDispatcher.held = true
            streamBlocks(audioWire, 40)
            pipelineDispatcher.release()
            runCurrent()

            assertEquals(0, txCancelled)
            assertEquals(0, dsp.clearXslotCalls)
            assertTrue(reception.currentState.interruptions.isEmpty())
            assertEquals(ReceptionStatus.RECEIVING, reception.currentState.status)

            // 补齐剩余 9.6 秒，完整时隙正常解出且未被误中断
            streamBlocks(audioWire, 960)
            assertEquals(listOf(0L), reception.currentState.ft8Slots.map { it.slotUtcMillis })
            assertTrue(reception.currentState.interruptions.isEmpty())
        } finally {
            pipelineDispatcher.release()
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun clockRollbackKeepsSeparateHistoryOrderedByReceptionEvenWhenFull() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val baseUtc = 1_800_000L // 00:30:00
        val clock = VirtualClock(baseUtc) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        var era = 0
        val dsp = FakeFt8Dsp { utc, _, _ ->
            val idx = ((utc - baseUtc) / 15_000L).toInt()
            val call = when (era) {
                0 -> "OLD$idx"
                1 -> "NEWRETRY"
                else -> "NEWEARLY"
            }
            listOf(rawDecode((era * 64 + (idx and 63) + 1).toByte(), call))
        }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)

            // 填满 60 条历史记录（baseUtc .. baseUtc + 59 * 15s）
            val signal = ShortArray(480) { 1000 }
            repeat(MAX_FT8_SLOT_HISTORY) {
                streamBlocks(audioWire, 1500, signal)
            }
            assertEquals(MAX_FT8_SLOT_HISTORY, reception.currentState.ft8Slots.size)
            val oldLast = reception.currentState.ft8Slots.first()
            assertEquals(baseUtc + (MAX_FT8_SLOT_HISTORY - 1) * 15_000L, oldLast.slotUtcMillis)

            // 1. 回拨 15 分钟回到与旧历史第 2 条相同的 UTC（baseUtc + 15_000L），不能与旧记录合并
            era = 1
            val targetSameUtc = baseUtc + 15_000L
            clock.jumpBy(targetSameUtc + FIRST_PACKET_MS - clock.now())
            streamBlocks(audioWire, 1500, signal)

            val afterSameUtc = reception.currentState.ft8Slots
            assertEquals(MAX_FT8_SLOT_HISTORY, afterSameUtc.size)
            assertEquals(targetSameUtc, afterSameUtc[0].slotUtcMillis)
            assertEquals(listOf("NEWRETRY"), afterSameUtc[0].messages.map { it.callsignFrom })
            // 旧记录仍在历史中且内容未被新结果污染合并
            val oldSameUtc = afterSameUtc.drop(1).single { it.slotUtcMillis == targetSameUtc }
            assertEquals(listOf("OLD1"), oldSameUtc.messages.map { it.callsignFrom })
            assertTrue(afterSameUtc[0].sequenceId > oldSameUtc.sequenceId)

            // 2. 继续回拨超过 15 分钟到比全部历史都早的 UTC（baseUtc - 900_000L），新结果必须排在最前而非被截断丢弃
            era = 2
            val muchEarlierUtc = baseUtc - 900_000L
            clock.jumpBy(muchEarlierUtc + FIRST_PACKET_MS - clock.now())
            streamBlocks(audioWire, 1500, signal)

            val afterEarlier = reception.currentState.ft8Slots
            assertEquals(MAX_FT8_SLOT_HISTORY, afterEarlier.size)
            assertEquals(muchEarlierUtc, afterEarlier[0].slotUtcMillis)
            assertEquals(listOf("NEWEARLY"), afterEarlier[0].messages.map { it.callsignFrom })
            assertEquals(listOf("NEWRETRY"), afterEarlier[1].messages.map { it.callsignFrom })
            assertTrue(afterEarlier.zipWithNext().all { (a, b) -> a.sequenceId > b.sequenceId })
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun fullSlotRetainsSignalHistoryWhenFinalBlockIsSilent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { _, _, _ -> emptyList() }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.activate()
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)

            // 前 14.99 秒有非零信号，最后 10 ms 为全零且无解码，仍须判定本时隙有信号并触发无有效信号提示
            streamBlocks(audioWire, 1499, ShortArray(480) { 900 })
            streamBlocks(audioWire, 1, ShortArray(480))
            assertEquals(ReceptionStatus.RECEIVING, reception.currentState.status)
            assertTrue(reception.currentState.noDecodesAfterCompleteSlot)
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun noDecodesFlagUpdatesIndependentlyWithHistoryAndEchoOnlySlots() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = VirtualClock(0L) { testScheduler.currentTime }
        val transport = FakeTransport { testScheduler.currentTime }
        val dsp = FakeFt8Dsp { utc, _, _ ->
            when (utc) {
                0L -> listOf(rawDecode(1, "JA1XYZ"))
                15_000L -> listOf(rawDecode(2, "BG5GEB", to = "JA1XYZ")) // 仅本台回声
                30_000L -> emptyList() // 无任何解码
                else -> listOf(rawDecode(3, "W1AW"))
            }
        }
        val device = DeviceSession(transport, dispatcher, clock::now, testScheduler.timeSource)
        val reception = ReceptionSession(
            deviceSession = device,
            dspProvider = { dsp },
            clock = clock::now,
            timeSource = testScheduler.timeSource,
            pipelineDispatcher = dispatcher,
            decoderDispatcher = dispatcher,
            tickIntervalMillis = 0L,
            emitEarlyWindow = false,
        )
        try {
            device.connect()
            device.state.first { it.connection == Connection.CONNECTED }
            reception.updatePreferences(ownCallsign = "BG5GEB", noiseReduction = false)
            reception.activate()
            runCurrent()
            val audioWire = transport.sockets.getValue(Endpoint.AUDIO)
            val signal = ShortArray(480) { 1000 }

            // 时隙 0：正常解出 JA1XYZ
            streamBlocks(audioWire, 1500, signal)
            assertEquals(listOf(0L), reception.currentState.visibleFt8Slots.map { it.slotUtcMillis })
            assertFalse(reception.currentState.noDecodesAfterCompleteSlot)

            // 时隙 1：仅本台回声 -> 历史保留时隙 0，不新增空可见分组，且立起无解码提示
            streamBlocks(audioWire, 1500, signal)
            assertEquals(listOf(0L), reception.currentState.visibleFt8Slots.map { it.slotUtcMillis })
            assertTrue(reception.currentState.noDecodesAfterCompleteSlot)

            // 时隙 2：无任何解码 -> 历史仍保留时隙 0，继续保持无解码提示
            streamBlocks(audioWire, 1500, signal)
            assertEquals(listOf(0L), reception.currentState.visibleFt8Slots.map { it.slotUtcMillis })
            assertTrue(reception.currentState.noDecodesAfterCompleteSlot)

            // 时隙 3：再次解出有效报文 W1AW -> 清除无解码提示并追加历史
            streamBlocks(audioWire, 1500, signal)
            assertEquals(listOf(45_000L, 0L), reception.currentState.visibleFt8Slots.map { it.slotUtcMillis })
            assertFalse(reception.currentState.noDecodesAfterCompleteSlot)
        } finally {
            reception.close()
            device.close()
            reception.awaitClosed()
            device.awaitClosed()
        }
    }

    @Test
    fun formatsUtcTimeBoundariesCorrectly() {
        assertEquals("00:00:00", formatUtcTime(0L))
        assertEquals("00:00:15", formatUtcTime(15_000L))
        assertEquals("12:34:45", formatUtcTime(((12 * 3600 + 34 * 60 + 45) * 1000L)))
        assertEquals("23:59:59", formatUtcTime(((23 * 3600 + 59 * 60 + 59) * 1000L)))
        assertNull(ReceptionState().lastInterruption)
    }
}
