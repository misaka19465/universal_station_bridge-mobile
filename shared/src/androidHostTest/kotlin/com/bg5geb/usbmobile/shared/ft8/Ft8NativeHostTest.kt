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

package com.bg5geb.usbmobile.shared.ft8

import com.bg5geb.usbmobile.shared.bridge.AudioBlock
import com.bg5geb.usbmobile.shared.bridge.RX_TO_EOF_NS
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Ft8NativeHostTest {
    private val dsp: Ft8Dsp = requireNotNull(PlatformFt8Dsp.current())

    @Test
    fun jniPreservesArrayBoundsExceptionsAndRemainsUsable() {
        assertFailsWith<ArrayIndexOutOfBoundsException> {
            Ft8Jni.addCrc(ByteArray(0), ByteArray(12))
        }
        assertFailsWith<ArrayIndexOutOfBoundsException> {
            Ft8Jni.pack("CQ BG5GEB PM01", false, ByteArray(0))
        }
        assertTrue(Ft8Jni.pack("CQ BG5GEB PM01", false, ByteArray(10)))
        assertTrue(Ft8Jni.pack("TNX 73", true, ByteArray(10)))
    }

    @Test
    fun usbPacketEndAndDecimatorPhaseLocateImpulseOnTheSampleGrid() {
        val slot = 1_800_000_000_000L
        val silence = ShortArray(480)
        val pulse = ShortArray(480).apply { this[3] = 30000 }
        Ft8AudioPipeline(dsp).use { pipeline ->
            repeat(310) { i ->
                val eofMillis = slot + 100 + i * 10
                val block = AudioBlock(
                    1, i.toLong(), eofMillis + 15, if (i == 0) pulse else silence,
                    firstSampleUtcNanos = eofMillis * 1_000_000 - RX_TO_EOF_NS,
                )
                val step = pipeline.push(block)
                if (i == 15) assertEquals(slot + 233, step.spectrumFrames.single().timestampMillis)
            }
            val captured = assertNotNull(pipeline.flushExpired(slot + 15_000))
            assertEquals(slot, captured.slotStartUtcMillis)
            val pcm = captured.samples12k
            // NOTE: 100 ms 对应 1200 点，整条链路回退 197.6 点。输入下标 3 的脉冲在抽取后下标 8 达峰。
            assertEquals(1200 - 198 + 8, pcm.indices.maxBy { abs(pcm[it]) })
        }
    }

    @Test
    fun incompleteWaveformsAreNotReturnedForTransmission() {
        val message = Ft8Message(i3 = 1, callsignTo = "W1AW", callsignFrom = "BG5GEB", extraInfo = "-08")
        assertNotNull(Ft8MessagePacker.packPayload(message, dsp))
        val failed = object : Ft8Dsp by dsp {
            override fun synthGfsk(tones: ByteArray, freqHz: Float, sampleRate: Int) = FloatArray(0)
            override fun synthGfskPcm16(tones: ByteArray, freqHz: Float, sampleRate: Int, amplitude: Float) = ShortArray(1)
        }
        assertNull(Ft8MessagePacker.encodeWaveform12k(message, 1000f, failed))
        assertNull(Ft8MessagePacker.encodeWaveform48kPcm16(message, 1000f, failed))
    }

    @Test
    fun hashesAndGridValidationMatchFt8Af() {
        val h22 = dsp.hash22("BG5GEB")
        assertEquals(h22, dsp.hash22("bg5geb"))
        assertEquals(h22 ushr 10, dsp.hash12("BG5GEB"))
        assertEquals(h22 ushr 12, dsp.hash10("BG5GEB"))

        assertTrue(dsp.looksLikeGrid("PM01"))
        assertTrue(dsp.looksLikeGrid("FN31"))
        assertFalse(dsp.looksLikeGrid("RR73"))
        assertFalse(dsp.looksLikeGrid("-15"))
    }

    @Test
    fun resolvesIdenticalHashValuesByTheirOnAirWidth() {
        val h12 = dsp.hash12("BG5GEB").toLong()
        val h10 = dsp.hash10("K1JT").toLong()
        assertEquals(h12, h10)
        val map = Ft8CallsignHashMap()
        map.seedCallsign("BG5GEB", dsp)
        assertEquals("<...>", map.resolve(hash10 = h10))
        map.seedCallsign("K1JT", dsp)
        assertEquals("<BG5GEB>", map.resolve(hash12 = h12))
        assertEquals("<K1JT>", map.resolve(hash10 = h10))
        val dx = Ft8Message(
            i3 = 0, n3 = 1, callsignTo = "W1AW", dxCallTo2 = "K1ABC",
            callFromHash10 = h10, report = -12,
        )
        assertEquals("W1AW RR73; K1ABC <K1JT> -12", dx.formattedText(map))
    }

    @Test
    fun previousSlotDoesNotChangeSignalToNoiseRatioOrDt() {
        val wave = assertNotNull(Ft8MessagePacker.encodeWaveform12k(
            Ft8Message(callsignTo = "CQ", callsignFrom = "W1AW", extraInfo = "FN31"), 1500f, dsp,
        ))
        val weak = FloatArray(180_000)
        for (i in wave.indices) weak[i + 6000] = wave[i] * 0.001f
        val loud = FloatArray(weak.size)
        for (i in 170_000 until loud.size) loud[i] = (0.9 * sin(2 * PI * 1500 * i / 12_000)).toFloat()

        Ft8SlotDecoder(dsp).use { decoder ->
            fun decodeWeak(utc: Long): Ft8Message {
                val result = decoder.decodeSlot(weak, utc, Ft8DecodeDepth.FAST)
                assertEquals(0f, result.meanTimeOffsetSec, 0.05f)
                return result.messages.single { it.callsignFrom == "W1AW" }
            }
            val fresh = decodeWeak(0L)
            decoder.decodeSlot(loud, 15_000L, Ft8DecodeDepth.FAST)
            val reused = decodeWeak(30_000L)
            assertEquals(fresh.snr, reused.snr)
            assertEquals(fresh.timeSec, reused.timeSec)
        }
    }

    @Test
    fun roundTripsStandardPortableCqModifierNonstandardFieldDayAndFreeText() {
        val cases = listOf(
            Ft8Message(i3 = 1, callsignTo = "CQ", callsignFrom = "BG5GEB", extraInfo = "PM01") to "CQ BG5GEB PM01",
            Ft8Message(i3 = 1, callsignTo = "CQ", callsignFrom = "3DA0XYZ", extraInfo = "PM01") to "CQ 3DA0XYZ PM01",
            Ft8Message(i3 = 1, callsignTo = "CQ", modifier = "POTA", callsignFrom = "BG5GEB", extraInfo = "PM01") to "CQ POTA BG5GEB PM01",
            Ft8Message(i3 = 2, callsignTo = "W1AW", callsignFrom = "BG5GEB/P", extraInfo = "R-08") to "W1AW BG5GEB/P R-08",
            Ft8Message(i3 = 4, callsignTo = "CQ", callsignFrom = "SV8/DM5HF") to "CQ SV8/DM5HF",
            Ft8Message(
                i3 = 0, n3 = 3, callsignTo = "W1AW", callsignFrom = "K1ABC",
                rFlag = 1, euSerial = 2, arrlClass = "A", arrlRac = "EMA",
            ) to "W1AW K1ABC R 2A EMA",
            Ft8Message(i3 = 0, n3 = 0, extraInfo = "TNX 73 DE GEB") to "TNX 73 DE GEB",
        )

        Ft8SlotDecoder(dsp).use { decoder ->
            cases.forEachIndexed { idx, (txMsg, expectedText) ->
                val wave12k = assertNotNull(Ft8MessagePacker.encodeWaveform12k(txMsg, 1200f + idx * 100f, dsp))
                val slot = FloatArray(15 * Ft8Constants.SAMPLE_RATE)
                wave12k.copyInto(slot, destinationOffset = 6000)

                val result = decoder.decodeSlot(slot, utcMillis = idx * 30_000L, depth = Ft8DecodeDepth.FAST)
                assertTrue(
                    result.messages.any { it.formattedText(decoder.hashMap) == expectedText },
                    "Expected '$expectedText' in ${result.messages.map { it.formattedText(decoder.hashMap) }}",
                )
            }
        }
    }

    @Test
    fun resolvesCompoundCallsignViaSeededHashMapAndNativeRecovery() {
        val txPayload = assertNotNull(dsp.pack77("SV8/DM5HF W1AW FN31"))
        val tones = dsp.encodeTones(txPayload)
        val wave = dsp.synthGfsk(tones, 1450f, Ft8Constants.SAMPLE_RATE)
        val slot = FloatArray(15 * Ft8Constants.SAMPLE_RATE)
        wave.copyInto(slot, destinationOffset = 6000)

        // Seed only the Kotlin Ft8CallsignHashMap (not native hashstore) to verify raw hash recovery works end-to-end
        val hashMap = Ft8CallsignHashMap()
        hashMap.seedCallsign("SV8/DM5HF", dsp)
        Ft8SlotDecoder(dsp, hashMap = hashMap).use { decoder ->
            val result = decoder.decodeSlot(slot, utcMillis = 0L, depth = Ft8DecodeDepth.FAST)
            val decoded = result.messages.firstOrNull { it.callsignFrom == "W1AW" }
            assertNotNull(decoded)
            assertEquals("<SV8/DM5HF>", decoded.callsignTo)
            assertEquals("FN31", decoded.maidenGrid)
        }
    }

    @Test
    fun streams48kPcmThroughAudioPipelineToSpectrumAndDecoder() {
        val txMsg = Ft8Message(i3 = 1, callsignTo = "CQ", callsignFrom = "BG5GEB", extraInfo = "PM01")
        val tx48k = assertNotNull(Ft8MessagePacker.encodeWaveform48kPcm16(txMsg, 1750f, dsp, amplitude = 0.6f))
        assertEquals(79 * 7680, tx48k.size)

        val slot48k = ShortArray(15 * Ft8Constants.USB_SAMPLE_RATE)
        tx48k.copyInto(slot48k, destinationOffset = 24_000) // 0.5 s offset

        val frames = mutableListOf<Ft8SpectrumFrame>()
        val captured = mutableListOf<Ft8CapturedSlot>()

        Ft8AudioPipeline(dsp, emitEarlyWindow = true).use { pipeline ->
            val blockSize = 480 // 10 ms at 48 kHz (USB WebSocket audio packet size)
            val totalBlocks = slot48k.size / blockSize
            for (i in 0 until totalBlocks) {
                val chunk = slot48k.copyOfRange(i * blockSize, (i + 1) * blockSize)
                val step = pipeline.pushPcm48k(
                    stream = 1L,
                    index = i.toLong(),
                    receivedAtMillis = i * 10L,
                    samples48k = chunk,
                )
                assertFalse(step.interrupted)
                frames += step.spectrumFrames
                captured += step.capturedSlots
            }
        }

        // 15 s / 0.16 s = 93 spectrum frames; 1750 Hz -> bin 280 (6.25 Hz/bin)
        assertTrue(frames.size >= 90, "Expected >=90 spectrum frames, got ${frames.size}")
        val midFrame = frames[40]
        assertEquals(960, midFrame.bins.size)
        val peakNearTx = (275..292).maxOf { midFrame.bins[it] }
        assertTrue(peakNearTx >= 220, "Expected strong FT8 peak near 1750 Hz, got $peakNearTx")

        // Both early (13.5 s) and full (15.0 s) slots emitted
        assertEquals(2, captured.size)
        assertFalse(captured[0].isFullSlot)
        assertTrue(captured[1].isFullSlot)

        Ft8SlotDecoder(dsp).use { decoder ->
            val decoded = decoder.decodeSlot(captured[1].samples12k, utcMillis = 0L, depth = Ft8DecodeDepth.DEEP)
            val match = decoded.messages.firstOrNull { it.callsignFrom == "BG5GEB" }
            assertNotNull(match)
            assertEquals("CQ BG5GEB PM01", match.formattedText())
            assertTrue(abs(match.freqHz - 1750f) < 3f, "freqHz=${match.freqHz}")
        }
    }

    @Test
    fun audioPipelineZeroFillsGapAndStillDecodesAfterDiscontinuity() {
        val txMsg = Ft8Message(i3 = 1, callsignTo = "CQ", callsignFrom = "BG5GEB", extraInfo = "PM01")
        val tx48k = assertNotNull(Ft8MessagePacker.encodeWaveform48kPcm16(txMsg, 1750f, dsp, amplitude = 0.6f))
        val slot48k = ShortArray(15 * Ft8Constants.USB_SAMPLE_RATE)
        tx48k.copyInto(slot48k, destinationOffset = 24_000) // 0.5 s offset

        val captured = mutableListOf<Ft8CapturedSlot>()
        Ft8AudioPipeline(dsp, emitEarlyWindow = false).use { pipeline ->
            val blockSize = 480 // 10 ms @ 48 kHz
            // Feed 0..5.0 s
            for (i in 0 until 500) {
                val chunk = slot48k.copyOfRange(i * blockSize, (i + 1) * blockSize)
                val out = pipeline.pushPcm48k(stream = 1L, index = i.toLong(), receivedAtMillis = i * 10L, samples48k = chunk)
                assertFalse(out.interrupted)
                captured += out.capturedSlots
            }
            // 1.0 s audio dropout (5.0..6.0 s) and stream restarts at 6.0 s -> zero-fill gap and still decode!
            for (i in 600 until 1500) {
                val chunk = slot48k.copyOfRange(i * blockSize, (i + 1) * blockSize)
                val out = pipeline.pushPcm48k(
                    stream = 2L,
                    index = (i - 600).toLong(),
                    receivedAtMillis = i * 10L,
                    samples48k = chunk,
                )
                if (i == 600) assertTrue(out.interrupted) else assertFalse(out.interrupted)
                captured += out.capturedSlots
            }
        }
        assertEquals(1, captured.size)
        assertEquals(0L, captured.single().slotStartUtcMillis)
        assertTrue(captured.single().isFullSlot)
        assertEquals(180_000, captured.single().samples12k.size)

        Ft8SlotDecoder(dsp).use { decoder ->
            val decoded = decoder.decodeSlot(captured.single().samples12k, utcMillis = 0L, depth = Ft8DecodeDepth.DEEP)
            val match = decoded.messages.firstOrNull { it.callsignFrom == "BG5GEB" }
            assertNotNull(match, "Expected FT8 message to still decode after 1s audio dropout")
            assertEquals("CQ BG5GEB PM01", match.formattedText())
        }
    }

    @Test
    fun lateStartZeroPadsLeadingAudioAndDecodesCurrentCycle() {
        val block = ShortArray(480)
        Ft8AudioPipeline(dsp).use { pipeline ->
            val slots = mutableListOf<Ft8CapturedSlot>()
            for (i in 0 until 2975) {
                val out = pipeline.pushPcm48k(1, i.toLong(), 250 + i * 10L, block)
                assertFalse(out.interrupted)
                assertFalse(out.waitingForBoundary)
                slots += out.capturedSlots
            }
            // Starting at 0.25 s captures 14.75 s of cycle 0 and full 15 s of cycle 15_000
            assertEquals(listOf(0L, 0L, 15_000L, 15_000L), slots.map { it.slotStartUtcMillis })
            assertEquals(listOf(false, true, false, true), slots.map { it.isFullSlot })
            assertEquals(listOf(162_000, 180_000, 162_000, 180_000), slots.map { it.samples12k.size })
        }
    }

    @Test
    fun restartWithOverlappingPacketsKeepsCapturedAudioAndSkipsOnlyDuplicates() {
        val silence = ShortArray(480)
        val pulse = ShortArray(480).apply { this[3] = 30000 }
        Ft8AudioPipeline(dsp).use { pipeline ->
            repeat(500) { i ->
                pipeline.pushPcm48k(1, i.toLong(), i * 10L, if (i == 100) pulse else silence)
            }
            // NOTE: 重连后从 4988 ms 恢复。首包全部重叠，第二包只重叠 2 ms。
            repeat(150) { i ->
                val step = pipeline.pushPcm48k(2, i.toLong(), 4988L + i * 10, if (i == 100) pulse else silence)
                if (i == 0) assertEquals(5000L, step.slotElapsedMillis)
                if (i == 1) assertEquals(5008L, step.slotElapsedMillis)
            }
            val pcm = assertNotNull(pipeline.flushExpired(15_000)).samples12k
            assertTrue(abs(pcm[1000 * 12 + 8]) > 0.1f)
            assertTrue(abs(pcm[5988 * 12 + 8]) > 0.1f)
        }
    }

    @Test
    fun boundaryInsidePacketUsesContinuousSamplesDespiteTimestampJitter() {
        val block = ShortArray(480)
        val captured = mutableListOf<Ft8CapturedSlot>()
        val reference = FloatArray(3002 * 120)
        Ft8AudioPipeline(dsp, emitEarlyWindow = false).use { pipeline ->
            requireNotNull(dsp.createDecimator(4, 8)).use { decimator ->
                for (i in 0 until 3002) {
                    block.fill((i * 73).toShort())
                    decimator.processInt16(block).copyInto(reference, i * 120)
                    val jitter = if (i % 2 == 0) 0 else 6
                    val out = pipeline.pushPcm48k(1, i.toLong(), 14_987L + 10L * i + jitter, block)
                    assertFalse(out.interrupted)
                    captured += out.capturedSlots
                }
            }
        }
        assertEquals(listOf(15_000L, 30_000L), captured.map { it.slotStartUtcMillis })
        captured.forEachIndexed { i, slot ->
            val start = 13 * 12 + i * 180_000
            assertContentEquals(reference.copyOfRange(start, start + 180_000), slot.samples12k)
        }
    }

    @Test
    fun oneShotPolyphaseResamplerPreservesFt8ToneAt48k() {
        val tone12k = FloatArray(12_000) { i -> sin(2.0 * PI * 1500.0 * i / 12_000.0).toFloat() }
        val up48k = dsp.resampleOneshotFloat(tone12k, Ft8Constants.SAMPLE_RATE, Ft8Constants.USB_SAMPLE_RATE)
        assertEquals(48_000, up48k.size)
        // Decimate back to 12 kHz and verify signal survives cleanly in passband
        val back12k = requireNotNull(dsp.createDecimator(4, 8)).use { it.processFloat(up48k) }
        assertEquals(12_000, back12k.size)
        val rms = kotlin.math.sqrt(back12k.drop(500).take(10_000).map { it * it }.average())
        assertTrue(rms > 0.65 && rms < 0.75, "Expected unity passband RMS ~0.707, got $rms")
    }

    @Test
    fun decodesRealOnAirWebSdrFixtureMatchingFt8AfTruth() {
        val testdataDir = File(requireNotNull(System.getProperty("ft8.testdata")))
        val wavFile = File(testdataDir, "websdr_test1.wav")
        val truthFile = File(testdataDir, "websdr_test1.txt")
        assertTrue(wavFile.exists(), "Missing ${wavFile.absolutePath}")

        val samples = readPcm16MonoWav(wavFile)
        val truthMessages = truthFile.readLines()
            .mapNotNull { line ->
                val tilde = line.indexOf('~')
                if (tilde >= 0) {
                    // WSJT-X jt9 appends DXCC country names after 2+ trailing spaces on CQ lines
                    val text = line.substring(tilde + 1).trimStart().substringBefore("  ").trim().replace(Regex("\\s+"), " ")
                    val dt = line.substring(0, tilde).trim().split(Regex("\\s+"))[2].toFloat()
                    text to dt
                } else {
                    null
                }
            }
            .toMap()

        Ft8SlotDecoder(dsp).use { decoder ->
            val result = decoder.decodeSlot(
                samples = samples,
                utcMillis = 0L,
                depth = Ft8DecodeDepth.DEEP,
                deepBudgetMillis = 10_000L,
            )
            val decodedTexts = result.messages.associate {
                it.formattedText(decoder.hashMap).replace(Regex("\\s+"), " ") to it.timeSec
            }
            val matched = truthMessages.keys.intersect(decodedTexts.keys)
            for (text in matched) {
                assertEquals(truthMessages.getValue(text), decodedTexts.getValue(text), 0.12f, text)
            }
            assertTrue(
                matched.size >= 15,
                "Expected >= 15 matched truth decodes (FT8AF websdr_test1 floor), got ${matched.size}: $decodedTexts",
            )
        }
    }

    private fun readPcm16MonoWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12 // skip RIFF header
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = buf.getInt(pos + 4)
            pos += 8
            if (id == "data") {
                val count = minOf(size, bytes.size - pos) / 2
                return FloatArray(count) { i -> buf.getShort(pos + i * 2) / 32768.0f }
            }
            pos += size + (size and 1)
        }
        error("No data chunk in ${file.name}")
    }
}
