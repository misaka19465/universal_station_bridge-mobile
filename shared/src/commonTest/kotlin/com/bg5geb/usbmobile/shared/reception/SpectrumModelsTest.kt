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

import com.bg5geb.usbmobile.shared.ft8.Ft8AudioPipeline
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8Dsp
import com.bg5geb.usbmobile.shared.ft8.Ft8FftAveraging
import com.bg5geb.usbmobile.shared.ft8.Ft8FftWindow
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8NativeDecimator
import com.bg5geb.usbmobile.shared.ft8.Ft8NativeDecoder
import com.bg5geb.usbmobile.shared.ft8.Ft8NativeSpectrum
import com.bg5geb.usbmobile.shared.ft8.Ft8RawDecode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpectrumModelsTest {

    @Test
    fun audioInputLevelClassifiesThresholdsMatchingFt8af() {
        assertEquals(AudioLevelStatus.SILENT, AudioInputLevel.fromPeakRms(0f, 0f).status)
        assertEquals(AudioLevelStatus.SILENT, AudioInputLevel.fromPeakRms(Float.NaN, Float.POSITIVE_INFINITY).status)
        assertEquals(AudioLevelStatus.SILENT, AudioInputLevel.fromPeakRms(0.001f, 0.0001f).status) // -80 dBFS RMS
        assertEquals(AudioLevelStatus.LOW, AudioInputLevel.fromPeakRms(0.01f, 0.001f).status) // -60 dBFS RMS
        assertEquals(AudioLevelStatus.GOOD, AudioInputLevel.fromPeakRms(0.3f, 0.05f).status) // -26 dBFS RMS, -10.5 dBFS peak
        assertEquals(AudioLevelStatus.HIGH, AudioInputLevel.fromPeakRms(0.8f, 0.2f).status) // -1.9 dBFS peak
        assertEquals(AudioLevelStatus.CLIPPING, AudioInputLevel.fromPeakRms(0.99f, 0.3f).status)
        assertEquals(99, AudioInputLevel.fromPeakRms(0.99f, 0.3f).peakPercent)
    }

    @Test
    fun audioLevelWindowAccumulatorEmitsInitialThenEveryWindow() {
        val acc = AudioLevelWindowAccumulator(windowSamples = 1000)
        val quiet = ShortArray(480) { 0 }
        val loud = ShortArray(480) { 16384 }

        val first = acc.pushPcm16(quiet)
        assertNotNull(first)
        assertEquals(AudioLevelStatus.SILENT, first.status)

        // 960 < 1000 samples -> wait for window completion
        assertNull(acc.pushPcm16(loud))

        // 1440 >= 1000 samples -> emits window snapshot and resets
        val windowed = acc.pushPcm16(loud)
        assertNotNull(windowed)
        assertEquals(AudioLevelStatus.GOOD, windowed.status)
    }

    @Test
    fun txFrequencyPolicyFollowsFt8afPrecedence() {
        // Split mode: always allow touch selection, never follow target
        assertFalse(SpectrumMath.shouldFollowTargetFreq(sameFrequency = false, holdTx = false))
        assertTrue(SpectrumMath.canSelectTxOnSpectrum(sameFrequency = false, holdTx = false))

        assertFalse(SpectrumMath.shouldFollowTargetFreq(sameFrequency = false, holdTx = true))
        assertTrue(SpectrumMath.canSelectTxOnSpectrum(sameFrequency = false, holdTx = true))

        // Same-frequency mode without Hold TX: follows target, spectrum touch is preview-only
        assertTrue(SpectrumMath.shouldFollowTargetFreq(sameFrequency = true, holdTx = false))
        assertFalse(SpectrumMath.canSelectTxOnSpectrum(sameFrequency = true, holdTx = false))

        // Hold TX overrides same-frequency mode
        assertFalse(SpectrumMath.shouldFollowTargetFreq(sameFrequency = true, holdTx = true))
        assertTrue(SpectrumMath.canSelectTxOnSpectrum(sameFrequency = true, holdTx = true))
    }

    @Test
    fun waterfallColorMapIsPureBlackAtZeroAndMonotonicWithoutOverflow() {
        assertEquals(0xFF000000.toInt(), SpectrumMath.waterfallArgb(0))
        assertEquals(0xFF000000.toInt(), SpectrumMath.waterfallArgb(-5))

        // 1..127: pure blue channel grows
        assertEquals(0xFF000080.toInt(), SpectrumMath.waterfallArgb(64))
        assertEquals(0xFF0000FE.toInt(), SpectrumMath.waterfallArgb(127))

        // 128..191: full blue, green grows to cyan
        assertEquals(0xFF0004FF.toInt(), SpectrumMath.waterfallArgb(128))
        assertEquals(0xFF00FFFF.toInt(), SpectrumMath.waterfallArgb(191))

        // 192..255: full cyan, red grows to pure white without overflowing back to 0
        assertEquals(0xFF04FFFF.toInt(), SpectrumMath.waterfallArgb(192))
        assertEquals(0xFFFFFFFF.toInt(), SpectrumMath.waterfallArgb(255))
        assertEquals(0xFFFFFFFF.toInt(), SpectrumMath.waterfallArgb(300))

        val bins = intArrayOf(0, 64, 191, 255)
        val row = IntArray(4)
        SpectrumMath.fillWaterfallRowArgb(bins, 4, row)
        assertEquals(0xFF000000.toInt(), row[0])
        assertEquals(0xFF000080.toInt(), row[1])
        assertEquals(0xFF00FFFF.toInt(), row[2])
        assertEquals(0xFFFFFFFF.toInt(), row[3])
    }

    @Test
    fun touchMappingAndClampingRespectSpectrumWidthAndFt8Bounds() {
        assertEquals(-1, SpectrumMath.touchXToPreviewFreqHz(-1f, 1000f, 3500))
        assertEquals(-1, SpectrumMath.touchXToPreviewFreqHz(100f, 0f, 3500))
        assertEquals(100, SpectrumMath.touchXToPreviewFreqHz(0f, 1000f, 3500))
        assertEquals(1750, SpectrumMath.touchXToPreviewFreqHz(500f, 1000f, 3500))
        assertEquals(3400, SpectrumMath.touchXToPreviewFreqHz(1000f, 1000f, 3500))

        // 宽频谱（5000 Hz）允许选频时，触摸预览与松手提交统一钳位到 FT8 上限 3500 Hz
        assertEquals(Ft8Constants.MAX_FREQ_HZ, SpectrumMath.touchXToFreqHz(840f, 1000f, 5000, canSelectTx = true))
        assertEquals(Ft8Constants.MAX_FREQ_HZ, SpectrumMath.touchXToFreqHz(1000f, 1000f, 5000, canSelectTx = true))
        assertEquals(
            SpectrumMath.touchXToFreqHz(840f, 1000f, 5000, canSelectTx = true),
            SpectrumMath.clampTxFreqHz(4200, 5000),
        )
        // 宽频谱纯预览模式（同频应答且未保持发射频率）仍可查看至 spectrumWidth - 100
        assertEquals(4200, SpectrumMath.touchXToFreqHz(840f, 1000f, 5000, canSelectTx = false))
        assertEquals(4900, SpectrumMath.touchXToFreqHz(1000f, 1000f, 5000, canSelectTx = false))
        // 窄频谱（2500 Hz）下预览与提交均限制在 2400 Hz
        assertEquals(2400, SpectrumMath.touchXToFreqHz(1000f, 1000f, 2500, canSelectTx = true))
        assertEquals(2400, SpectrumMath.touchXToFreqHz(1000f, 1000f, 2500, canSelectTx = false))

        assertEquals(2400, SpectrumMath.clampTxFreqHz(2600, 2500))
        assertEquals(Ft8Constants.MAX_FREQ_HZ, SpectrumMath.clampTxFreqHz(4200, 5000))
        assertEquals(Ft8Constants.MIN_FREQ_HZ, SpectrumMath.clampTxFreqHz(20, 3500))
        assertEquals(1550, SpectrumMath.stepTxFreqHz(1500, 50, 3500))
    }

    @Test
    fun visibleBinsCombineMaxAndRulerTicks() {
        assertEquals(560, SpectrumMath.visibleBinCount(960, 12_000, 3500))
        assertEquals(480, SpectrumMath.visibleBinCount(960, 12_000, 3000))
        assertEquals(90, SpectrumMath.combineBinMax(intArrayOf(40, 90, 20), 0))
        assertEquals(20, SpectrumMath.combineBinMax(intArrayOf(40, 90, 20), 2))
        assertEquals(listOf(0, 500, 1000, 1500, 2000, 2500, 3000, 3500), SpectrumMath.rulerTicksHz(3500))
        assertEquals(listOf(0, 500, 1000, 1500, 2000, 2500, 3000), SpectrumMath.rulerTicksHz(3160))
    }

    @Test
    fun messageClassificationHighlightsOwnCallCqAndNormal() {
        val cq = Ft8Message(callsignTo = "CQ", callsignFrom = "K1ABC", extraInfo = "FN42")
        val cqFromMe = Ft8Message(callsignTo = "CQ", callsignFrom = "<BG5GEB>", extraInfo = "OM89")
        val toMe = Ft8Message(callsignTo = "BG5GEB", callsignFrom = "JA1XYZ", extraInfo = "-08")
        val dxToMe = Ft8Message(i3 = 0, n3 = 1, callsignTo = "K1ABC", dxCallTo2 = "BG5GEB", report = -5)
        val normal = Ft8Message(callsignTo = "K6ABC", callsignFrom = "K7XYZ", extraInfo = "RR73")

        assertEquals(WaterfallMessageKind.CQ, SpectrumMath.classifyMessage(cq, "bg5geb"))
        assertEquals(WaterfallMessageKind.TO_ME, SpectrumMath.classifyMessage(cqFromMe, "bg5geb"))
        assertEquals(WaterfallMessageKind.TO_ME, SpectrumMath.classifyMessage(toMe, "BG5GEB"))
        assertEquals(WaterfallMessageKind.TO_ME, SpectrumMath.classifyMessage(dxToMe, "bg5geb"))
        assertEquals(WaterfallMessageKind.NORMAL, SpectrumMath.classifyMessage(normal, "BG5GEB"))
        assertEquals(WaterfallMessageKind.NORMAL, SpectrumMath.classifyMessage(toMe, ""))
    }

    @Test
    fun waterfallLabelGateStampsOncePerModeAndSlot() {
        val gate = WaterfallLabelGate()
        val slot1 = listOf(Ft8Message(utcMillis = 15_000L, callsignTo = "CQ", callsignFrom = "K1ABC"))
        val slot2 = listOf(Ft8Message(utcMillis = 30_000L, callsignTo = "CQ", callsignFrom = "K1ABC"))

        assertFalse(gate.shouldStamp(15_000L, emptyList()))
        assertTrue(gate.shouldStamp(15_000L, slot1))
        assertFalse(gate.shouldStamp(15_000L, slot1))
        assertTrue(gate.shouldStamp(15_000L, slot2))
        // Mode period change allows same numeric index to stamp
        assertTrue(gate.shouldStamp(7_500L, slot2))
        gate.reset()
        assertTrue(gate.shouldStamp(15_000L, slot1))
    }

    @Test
    fun digitalSilenceProducesAllZeroSpectrumBinsEvenWithoutDenoise() {
        var computeCalled = false
        val fakeDsp = object : Ft8Dsp {
            override fun hash22(callsign: String) = 0
            override fun hash12(callsign: String) = 0
            override fun hash10(callsign: String) = 0
            override fun looksLikeGrid(text: String) = false
            override fun pack77(message: String): ByteArray? = null
            override fun packFreeText(text: String): ByteArray? = null
            override fun addCrc(payload: ByteArray) = ByteArray(12)
            override fun encodeTones(payload: ByteArray) = ByteArray(79)
            override fun waveformSampleCount(sampleRate: Int) = 0
            override fun synthGfsk(tones: ByteArray, freqHz: Float, sampleRate: Int) = FloatArray(0)
            override fun synthGfskPcm16(tones: ByteArray, freqHz: Float, sampleRate: Int, amplitude: Float) = ShortArray(0)
            override fun createDecoder(sampleRate: Int, maxSamples: Int, minFreqHz: Int, maxFreqHz: Int): Ft8NativeDecoder =
                error("unused")
            override fun createSpectrum(window: Ft8FftWindow, averaging: Ft8FftAveraging) = object : Ft8NativeSpectrum {
                override fun setParams(window: Ft8FftWindow, averaging: Ft8FftAveraging) {}
                override fun reset() {}
                override fun computeFloat(samples: FloatArray, count: Int, denoise: Boolean): IntArray {
                    computeCalled = true
                    return IntArray(count / 2) { 40 }
                }
                override fun computeInt16(samples: ShortArray, count: Int, denoise: Boolean) = IntArray(count / 2) { 40 }
                override fun close() {}
            }
            override fun createDecimator(ratio: Int, tapsPerRatio: Int) = object : Ft8NativeDecimator {
                override fun reset() {}
                override fun processInt16(samples: ShortArray, count: Int) = FloatArray(count / ratio) { 0f }
                override fun processFloat(samples: FloatArray, count: Int) = FloatArray(count / ratio) { 0f }
                override fun close() {}
            }
            override fun resampleOneshotLen(inputLength: Int, fromRate: Int, toRate: Int) = 0
            override fun resampleOneshotFloat(input: FloatArray, fromRate: Int, toRate: Int) = FloatArray(0)
        }

        val pipeline = Ft8AudioPipeline(fakeDsp, denoiseSpectrum = false)
        val zeroBlock = ShortArray(480) { 0 }
        val emitted = mutableListOf<IntArray>()
        for (i in 0L until 20L) {
            val step = pipeline.pushPcm48k(stream = 1L, index = i, receivedAtMillis = 15_000L + i * 10L, samples48k = zeroBlock)
            emitted += step.spectrumFrames.map { it.bins }
        }
        pipeline.close()

        assertTrue(emitted.isNotEmpty())
        assertFalse(computeCalled, "Digital silence should bypass noise-floor lift and output pure black bins")
        assertTrue(emitted.all { bins -> bins.size == 960 && bins.all { it == 0 } })
    }
}
