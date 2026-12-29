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

package com.bg5geb.usbmobile

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.ft8.Ft8SpectrumFrame
import com.bg5geb.usbmobile.shared.reception.AudioInputLevel
import com.bg5geb.usbmobile.shared.reception.AudioLevelStatus
import com.bg5geb.usbmobile.shared.reception.Ft8SlotRecord
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus
import com.bg5geb.usbmobile.shared.reception.SpectrumMath
import com.bg5geb.usbmobile.shared.reception.WaterfallMessageKind
import com.bg5geb.usbmobile.shared.reception.formatUtcTime
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * FT8AF 风格调色板（遵循应用明暗主题切换，频谱与瀑布图画布始终保持深黑底色）。
 */
private data class SpectrumPalette(
    val bgApp: Color,
    val bgSurface: Color,
    val bgSurface3: Color,
    val border: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val textFaint: Color,
    val textDim: Color,
    val accent: Color,
    val accentSoft: Color,
    val signal: Color,
)

private val DarkSpectrumPalette = SpectrumPalette(
    bgApp = Color(0xFF07090F),
    bgSurface = Color(0xFF0E131E),
    bgSurface3 = Color(0xFF1D2538),
    border = Color(0x1494A3B8),
    textPrimary = Color(0xFFE7ECF3),
    textMuted = Color(0xFF8A96B1),
    textFaint = Color(0xFF5A647E),
    textDim = Color(0xFF3E4862),
    accent = Color(0xFFFFAF5E),
    accentSoft = Color(0x24FFAF5E),
    signal = Color(0xFF5CD6E8),
)

private val LightSpectrumPalette = SpectrumPalette(
    bgApp = Color(0xFFF2F4F8),
    bgSurface = Color(0xFFFFFFFF),
    bgSurface3 = Color(0xFFE2E8F0),
    border = Color(0x1A0F172A),
    textPrimary = Color(0xFF0F172A),
    textMuted = Color(0xFF475569),
    textFaint = Color(0xFF94A3B8),
    textDim = Color(0xFF64748B),
    accent = Color(0xFFD97706),
    accentSoft = Color(0x24D97706),
    signal = Color(0xFF0E7490),
)

private val SpectrumCanvasBg = Color(0xFF07090F)
private val WaterfallCanvasBg = Color(0xFF000000)
private val TxMarkerColor = Color(0xFFEF4444)
private val TouchCursorColor = Color(0xFF00FFFF)
private val StatusGoodColor = Color(0xFF4ADE80)
private val StatusLowColor = Color(0xFF5CD6E8)
private val StatusWarnColor = Color(0xFFFACC15)
private val StatusBadColor = Color(0xFFEF4444)

private const val MSG_COLOR_TO_ME = 0xFFFFB2B2.toInt()
private const val MSG_COLOR_CQ = 0xFFEEEE00.toInt()
private const val MSG_COLOR_NORMAL = 0xFF00FFFF.toInt()
private const val UTC_COLOR_FILL = 0xFF00FFFF.toInt()
private const val UTC_LINE_COLOR = 0x6000FFFF

/**
 * 瀑布图行环形缓冲与复用的 ARGB 位图渲染器。
 * 最新帧位于第 0 行，随新帧到达向下滚动，避免切栏或改宽时丢历史。
 */
private class WaterfallBuffer(
    private val maxRows: Int = SpectrumMath.waterfallVisibleRows,
) {
    private val frames = ArrayDeque<Ft8SpectrumFrame>(maxRows)
    private var lastSequence: Long = 0L
    private var bitmapBins: Int = 0
    private var pixels: IntArray = IntArray(0)
    private var bitmap: Bitmap? = null

    var imageBitmap: ImageBitmap? = null
        private set

    var latestFrame: Ft8SpectrumFrame? = null
        private set

    val rowCount: Int get() = frames.size

    fun frameAt(rowIndex: Int): Ft8SpectrumFrame = frames[rowIndex]

    fun seed(history: List<Ft8SpectrumFrame>, spectrumWidthHz: Int): Boolean {
        var added = false
        for (frame in history) {
            if (frame.sequence > lastSequence || (frame.sequence == 0L && frames.isEmpty())) {
                if (frame.sequence > 0L) lastSequence = frame.sequence
                latestFrame = frame
                if (frames.size >= maxRows) frames.removeLast()
                frames.addFirst(frame)
                added = true
            }
        }
        if (added) {
            rebuildForWidth(spectrumWidthHz)
        }
        return added
    }

    fun append(frame: Ft8SpectrumFrame, spectrumWidthHz: Int): Boolean {
        if (frame.sequence > 0L && frame.sequence <= lastSequence) return false
        appendInternal(frame, spectrumWidthHz)
        return true
    }

    fun rebuildForWidth(spectrumWidthHz: Int) {
        val sample = frames.firstOrNull() ?: return
        val visibleBins = SpectrumMath.visibleBinCount(sample.bins.size, sample.sampleRateHz, spectrumWidthHz)
        if (visibleBins <= 0) return
        ensureBitmap(visibleBins)
        pixels.fill(0xFF000000.toInt())
        for (row in 0 until frames.size) {
            val frame = frames[row]
            val frameBins = SpectrumMath.visibleBinCount(frame.bins.size, frame.sampleRateHz, spectrumWidthHz)
            SpectrumMath.fillWaterfallRowArgb(
                bins = frame.bins,
                visibleBins = min(frameBins, bitmapBins),
                dest = pixels,
                destOffset = row * bitmapBins,
            )
        }
        bitmap?.setPixels(pixels, 0, bitmapBins, 0, 0, bitmapBins, maxRows)
    }

    private fun appendInternal(frame: Ft8SpectrumFrame, spectrumWidthHz: Int) {
        if (frame.sequence > 0L) lastSequence = frame.sequence
        latestFrame = frame
        if (frames.size >= maxRows) frames.removeLast()
        frames.addFirst(frame)

        val visibleBins = SpectrumMath.visibleBinCount(frame.bins.size, frame.sampleRateHz, spectrumWidthHz)
        if (visibleBins <= 0) return

        val recreated = ensureBitmap(visibleBins)
        if (recreated) {
            rebuildForWidth(spectrumWidthHz)
            return
        }

        // 将已有行整体下移 1 行，再写入顶部最新行
        val shiftCount = (maxRows - 1) * bitmapBins
        if (shiftCount > 0) {
            System.arraycopy(pixels, 0, pixels, bitmapBins, shiftCount)
        }
        pixels.fill(0xFF000000.toInt(), fromIndex = 0, toIndex = bitmapBins)
        SpectrumMath.fillWaterfallRowArgb(
            bins = frame.bins,
            visibleBins = min(visibleBins, bitmapBins),
            dest = pixels,
            destOffset = 0,
        )
        bitmap?.setPixels(pixels, 0, bitmapBins, 0, 0, bitmapBins, maxRows)
    }

    private fun ensureBitmap(visibleBins: Int): Boolean {
        if (bitmap != null && bitmapBins == visibleBins) return false
        bitmap?.recycle()
        bitmapBins = visibleBins
        pixels = IntArray(visibleBins * maxRows) { 0xFF000000.toInt() }
        val bmp = createBitmap(visibleBins, maxRows, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, visibleBins, 0, 0, visibleBins, maxRows)
        bitmap = bmp
        imageBitmap = bmp.asImageBitmap()
        return true
    }

    fun release() {
        bitmap?.recycle()
        bitmap = null
        imageBitmap = null
    }
}

/**
 * 柱状频谱峰值保持下落状态（对应 FT8AF ColumnarView 的 peak-hold 方块）。
 */
private class ColumnarPeakState {
    var peakTopNorm = FloatArray(0)
        private set

    fun update(bins: IntArray, visibleBins: Int) {
        if (visibleBins <= 0) {
            peakTopNorm = FloatArray(0)
            return
        }
        if (peakTopNorm.size != visibleBins) {
            peakTopNorm = FloatArray(visibleBins) { 1f }
        }
        val blockNorm = 0.045f
        val gapNorm = 0.02f
        val dropStep = 0.035f
        for (i in 0 until visibleBins) {
            val value = SpectrumMath.combineBinMax(bins, i)
            val barTop = 1f - (value * 0.95f / 256f)
            if (value > 0 && barTop < peakTopNorm[i]) {
                peakTopNorm[i] = (barTop - blockNorm - gapNorm).coerceAtLeast(0f)
            } else {
                peakTopNorm[i] = min(1f, peakTopNorm[i] + dropStep)
            }
        }
    }

    fun clear() {
        peakTopNorm = FloatArray(0)
    }
}

@Composable
internal fun SpectrumScreen(
    state: SessionState,
    receptionState: ReceptionState,
    preferences: AppPreferences,
    reception: ReceptionSession?,
    openDevice: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val palette = if (isDark) DarkSpectrumPalette else LightSpectrumPalette
    val spectrumWidth = preferences.spectrumWidth
    // NOTE: 只隐藏不支持发射的模式下的标线，不改动已保存的发射频点。
    val txFreqHz = when {
        !receptionState.activeMode.supportsTransmit -> 0
        reception != null -> receptionState.txFreqHz
        else -> preferences.txFreqHz
    }
    val canSelectTx = txFreqHz > 0 && SpectrumMath.canSelectTxOnSpectrum(preferences.sameFrequency, preferences.holdTx)

    val waterfallBuffer = remember { WaterfallBuffer() }
    val peakState = remember { ColumnarPeakState() }
    var renderTick by remember { mutableLongStateOf(0L) }

    DisposableEffect(waterfallBuffer) {
        onDispose { waterfallBuffer.release() }
    }

    var touchedFreqHz by remember { mutableIntStateOf(-1) }
    var touchTimeoutFrames by remember { mutableIntStateOf(0) }
    var touchInteractionId by remember { mutableLongStateOf(0L) }

    val currentSpectrumWidth by rememberUpdatedState(spectrumWidth)
    val currentCanSelectTx by rememberUpdatedState(canSelectTx)

    // 切宽时立刻重算现有历史行对应的像素位图
    LaunchedEffect(spectrumWidth) {
        waterfallBuffer.rebuildForWidth(spectrumWidth)
        waterfallBuffer.latestFrame?.let { latest ->
            val visible = SpectrumMath.visibleBinCount(latest.bins.size, latest.sampleRateHz, spectrumWidth)
            peakState.update(latest.bins, visible)
        }
        renderTick++
    }

    // 接入共享接收会话的频谱流；首次挂入时先回填最近历史帧，不因切栏丢失瀑布图
    LaunchedEffect(reception) {
        if (reception == null) return@LaunchedEffect
        val history = reception.recentSpectrumFrames()
        if (waterfallBuffer.seed(history, currentSpectrumWidth)) {
            waterfallBuffer.latestFrame?.let { latest ->
                val visible = SpectrumMath.visibleBinCount(latest.bins.size, latest.sampleRateHz, currentSpectrumWidth)
                peakState.update(latest.bins, visible)
            }
            renderTick++
        }
        reception.spectrumFrames.collect { frame ->
            if (waterfallBuffer.append(frame, currentSpectrumWidth)) {
                val visible = SpectrumMath.visibleBinCount(frame.bins.size, frame.sampleRateHz, currentSpectrumWidth)
                peakState.update(frame.bins, visible)
                if (touchTimeoutFrames > 0) {
                    touchTimeoutFrames--
                    if (touchTimeoutFrames == 0) {
                        touchedFreqHz = -1
                    }
                }
                renderTick++
            }
        }
    }

    // 无音频帧到达时仍按 ~9.6 s 超时清除触摸参考线（与 FT8AF 60 帧 * 160 ms 一致）
    LaunchedEffect(touchInteractionId) {
        if (touchInteractionId == 0L) return@LaunchedEffect
        delay(SpectrumMath.touchLineTimeoutFrames * 160L)
        touchedFreqHz = -1
        touchTimeoutFrames = 0
    }

    val commitTxFreq: (Int) -> Unit = { rawFreq ->
        val clamped = SpectrumMath.clampTxFreqHz(rawFreq, currentSpectrumWidth)
        preferences.txFreqHz = clamped
        reception?.setTxFreqHz(clamped)
    }

    val onTouchMove: (Int) -> Unit = { freqHz ->
        if (txFreqHz > 0 && freqHz > 0) {
            touchedFreqHz = freqHz
            touchTimeoutFrames = SpectrumMath.touchLineTimeoutFrames
            touchInteractionId++
        }
    }

    val onTouchRelease: (Int) -> Unit = { freqHz ->
        if (freqHz > 0 && currentCanSelectTx) {
            commitTxFreq(freqHz)
        }
    }

    val isShortLandscape = LocalConfiguration.current.screenHeightDp < 480
    val spectrumStripHeight = if (isShortLandscape) 64.dp else 96.dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bgApp),
    ) {
        SpectrumTopBar(
            palette = palette,
            txFreqHz = txFreqHz,
            touchedFreqHz = touchedFreqHz,
            canSelectTx = canSelectTx,
            onAdjustTx = { delta ->
                if (canSelectTx) {
                    commitTxFreq(SpectrumMath.stepTxFreqHz(txFreqHz, delta, spectrumWidth))
                }
            },
        )

        ColumnarSpectrumStrip(
            frame = waterfallBuffer.latestFrame,
            peakState = peakState,
            renderTick = renderTick,
            spectrumWidthHz = spectrumWidth,
            txFreqHz = txFreqHz,
            touchedFreqHz = touchedFreqHz,
            canSelectTx = canSelectTx,
            onTouchMove = onTouchMove,
            onTouchRelease = onTouchRelease,
            modifier = Modifier
                .fillMaxWidth()
                .height(spectrumStripHeight),
        )

        FrequencyRulerBar(
            palette = palette,
            spectrumWidthHz = spectrumWidth,
            modifier = Modifier
                .fillMaxWidth()
                .height(20.dp),
        )

        WaterfallDisplayCanvas(
            buffer = waterfallBuffer,
            renderTick = renderTick,
            spectrumWidthHz = spectrumWidth,
            txFreqHz = txFreqHz,
            touchedFreqHz = touchedFreqHz,
            canSelectTx = canSelectTx,
            periodMillis = receptionState.activeMode.periodMillis,
            slots = receptionState.activeFt8Slots,
            markMessages = preferences.markMessages,
            ownCallsign = preferences.callsign,
            formatMessage = { msg -> reception?.formatMessage(msg) ?: msg.formattedText() },
            onTouchMove = onTouchMove,
            onTouchRelease = onTouchRelease,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        )

        SpectrumBottomBar(
            palette = palette,
            state = state,
            receptionState = receptionState,
            noiseReduction = preferences.noiseReduction,
            markMessages = preferences.markMessages,
            onToggleNoiseReduction = { preferences.noiseReduction = !preferences.noiseReduction },
            onToggleMarkMessages = { preferences.markMessages = !preferences.markMessages },
            openDevice = openDevice,
        )
    }
}

@Composable
private fun SpectrumTopBar(
    palette: SpectrumPalette,
    txFreqHz: Int,
    touchedFreqHz: Int,
    canSelectTx: Boolean,
    onAdjustTx: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.spectrum),
            modifier = Modifier.semantics { heading() },
            color = palette.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (txFreqHz <= 0) return@Row
        val increaseLabel = stringResource(R.string.increase_tx_freq)
        val decreaseLabel = stringResource(R.string.decrease_tx_freq)
        val txContentDesc = stringResource(R.string.tx_freq_hz, txFreqHz)
        Text(
            text = if (touchedFreqHz > 0) stringResource(R.string.width_hz, touchedFreqHz) else txContentDesc,
            modifier = Modifier.semantics {
                contentDescription = txContentDesc
                if (canSelectTx) {
                    customActions = listOf(
                        CustomAccessibilityAction(increaseLabel) {
                            onAdjustTx(SpectrumMath.txStepHz)
                            true
                        },
                        CustomAccessibilityAction(decreaseLabel) {
                            onAdjustTx(-SpectrumMath.txStepHz)
                            true
                        },
                    )
                }
            },
            color = if (touchedFreqHz > 0) TouchCursorColor else palette.signal,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun ColumnarSpectrumStrip(
    frame: Ft8SpectrumFrame?,
    peakState: ColumnarPeakState,
    renderTick: Long,
    spectrumWidthHz: Int,
    txFreqHz: Int,
    touchedFreqHz: Int,
    canSelectTx: Boolean,
    onTouchMove: (Int) -> Unit,
    onTouchRelease: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestWidth by rememberUpdatedState(spectrumWidthHz)
    val latestCanSelectTx by rememberUpdatedState(canSelectTx)
    val latestOnMove by rememberUpdatedState(onTouchMove)
    val latestOnRelease by rememberUpdatedState(onTouchRelease)

    Canvas(
        modifier = modifier
            .background(SpectrumCanvasBg)
            .spectrumTouchGesture(
                getSpectrumWidthHz = { latestWidth },
                getCanSelectTx = { latestCanSelectTx },
                onMove = { latestOnMove(it) },
                onRelease = { latestOnRelease(it) },
            ),
    ) {
        // 读取 renderTick 触发新帧重绘，避免整个对象重建
        @Suppress("UNUSED_VARIABLE")
        val tick = renderTick
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        if (frame != null && frame.bins.isNotEmpty()) {
            val visibleBins = SpectrumMath.visibleBinCount(frame.bins.size, frame.sampleRateHz, spectrumWidthHz)
            if (visibleBins > 0) {
                val barBrush = Brush.verticalGradient(
                    0f to Color(0xFF00FFFF),
                    0.6f to Color(0xFF00FFFF),
                    1f to Color(0xFF0000FF),
                    startY = 0f,
                    endY = h,
                )
                val barPitch = w / visibleBins.toFloat()
                val barWidth = max(1f, barPitch - 1f)
                val rateHeight = 0.95f * h / 256f
                val peakBlockHeight = max(2f, 2.dp.toPx())
                val peaks = peakState.peakTopNorm

                for (i in 0 until visibleBins) {
                    val v = SpectrumMath.combineBinMax(frame.bins, i)
                    val left = i * barPitch
                    if (v > 0) {
                        val barH = v * rateHeight
                        drawRect(
                            brush = barBrush,
                            topLeft = Offset(left, h - barH),
                            size = Size(barWidth, barH),
                        )
                    }
                    if (i < peaks.size && peaks[i] < 0.995f) {
                        val top = (peaks[i] * h).coerceIn(0f, h - peakBlockHeight)
                        drawRect(
                            brush = barBrush,
                            topLeft = Offset(left, top),
                            size = Size(barWidth, peakBlockHeight),
                        )
                    }
                }
            }
        }

        // 红色双线标示本台发射 50 Hz 信号带宽位置（超出当前显示宽度时隐藏对应标线）
        if (txFreqHz > 0 && spectrumWidthHz > 0) {
            val freqWidth = w / spectrumWidthHz.toFloat()
            val halfBw = SpectrumMath.ft8SignalBandwidthHz / 2f
            val x1 = (txFreqHz - halfBw) * freqWidth
            val x2 = (txFreqHz + halfBw) * freqWidth
            val stroke = 1.5.dp.toPx()
            if (x1 in 0f..w) drawLine(TxMarkerColor, Offset(x1, 0f), Offset(x1, h), strokeWidth = stroke)
            if (x2 in 0f..w) drawLine(TxMarkerColor, Offset(x2, 0f), Offset(x2, h), strokeWidth = stroke)
        }

        // 触摸参考线
        if (txFreqHz > 0 && touchedFreqHz > 0 && spectrumWidthHz > 0) {
            val tx = touchedFreqHz.toFloat() / spectrumWidthHz.toFloat() * w
            drawLine(TouchCursorColor, Offset(tx, 0f), Offset(tx, h), strokeWidth = 1.dp.toPx())
        }
    }
}

@Composable
private fun FrequencyRulerBar(
    palette: SpectrumPalette,
    spectrumWidthHz: Int,
    modifier: Modifier = Modifier,
) {
    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
        }
    }

    Canvas(
        modifier = modifier.background(palette.bgSurface),
    ) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f || spectrumWidthHz <= 0) return@Canvas

        val tickColor = palette.textFaint
        val minorStroke = 0.75.dp.toPx()
        val majorStroke = 1.dp.toPx()
        val minorHeight = 3.dp.toPx()
        val majorHeight = 6.dp.toPx()

        var minorHz = 0
        while (minorHz <= spectrumWidthHz) {
            val x = (minorHz.toFloat() / spectrumWidthHz.toFloat()) * w
            val isMajor = minorHz % 500 == 0
            drawLine(
                color = tickColor,
                start = Offset(x, 0f),
                end = Offset(x, if (isMajor) majorHeight else minorHeight),
                strokeWidth = if (isMajor) majorStroke else minorStroke,
            )
            minorHz += 100
        }

        val ticks = SpectrumMath.rulerTicksHz(spectrumWidthHz, 500)
        labelPaint.color = android.graphics.Color.argb(
            (palette.textMuted.alpha * 255).roundToInt(),
            (palette.textMuted.red * 255).roundToInt(),
            (palette.textMuted.green * 255).roundToInt(),
            (palette.textMuted.blue * 255).roundToInt(),
        )
        labelPaint.textSize = 9.sp.toPx()
        val baseline = h - 3.dp.toPx()

        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            for (hz in ticks) {
                val x = (hz.toFloat() / spectrumWidthHz.toFloat()) * w
                val label = hz.toString()
                val textHalf = labelPaint.measureText(label) / 2f
                val drawX = when {
                    x - textHalf < 2.dp.toPx() -> {
                        labelPaint.textAlign = Paint.Align.LEFT
                        2.dp.toPx()
                    }
                    x + textHalf > w - 2.dp.toPx() -> {
                        labelPaint.textAlign = Paint.Align.RIGHT
                        w - 2.dp.toPx()
                    }
                    else -> {
                        labelPaint.textAlign = Paint.Align.CENTER
                        x
                    }
                }
                native.drawText(label, drawX, baseline, labelPaint)
            }
        }
    }
}

@Composable
private fun WaterfallDisplayCanvas(
    buffer: WaterfallBuffer,
    renderTick: Long,
    spectrumWidthHz: Int,
    txFreqHz: Int,
    touchedFreqHz: Int,
    canSelectTx: Boolean,
    periodMillis: Long,
    slots: List<Ft8SlotRecord>,
    markMessages: Boolean,
    ownCallsign: String,
    formatMessage: (com.bg5geb.usbmobile.shared.ft8.Ft8Message) -> String,
    onTouchMove: (Int) -> Unit,
    onTouchRelease: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestWidth by rememberUpdatedState(spectrumWidthHz)
    val latestCanSelectTx by rememberUpdatedState(canSelectTx)
    val latestOnMove by rememberUpdatedState(onTouchMove)
    val latestOnRelease by rememberUpdatedState(onTouchRelease)

    val utcStrokePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.LEFT
        }
    }
    val utcFillPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = UTC_COLOR_FILL
            style = Paint.Style.FILL
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.LEFT
        }
    }
    val msgStrokePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    }
    val msgFillPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    }
    val touchLabelStrokePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            typeface = Typeface.MONOSPACE
        }
    }
    val touchLabelFillPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = UTC_COLOR_FILL
            style = Paint.Style.FILL
            typeface = Typeface.MONOSPACE
        }
    }

    Canvas(
        modifier = modifier
            .background(WaterfallCanvasBg)
            .spectrumTouchGesture(
                getSpectrumWidthHz = { latestWidth },
                getCanSelectTx = { latestCanSelectTx },
                onMove = { latestOnMove(it) },
                onRelease = { latestOnRelease(it) },
            ),
    ) {
        @Suppress("UNUSED_VARIABLE")
        val tick = renderTick
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        // 1. 绘制瀑布图热力图（无声音或未收帧时忠实保持纯黑）
        val img = buffer.imageBitmap
        if (img != null && buffer.rowCount > 0) {
            drawImage(
                image = img,
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(w.roundToInt(), h.roundToInt()),
                filterQuality = FilterQuality.Low,
            )
        }

        val totalRows = SpectrumMath.waterfallVisibleRows
        val rowHeight = h / totalRows.toFloat()
        val rows = buffer.rowCount

        // 2. 绘制 15 s UTC 时隙分隔线与时间戳
        if (rows > 1 && periodMillis > 0L) {
            val utcTextPx = 10.dp.toPx()
            utcStrokePaint.textSize = utcTextPx
            utcStrokePaint.strokeWidth = 3.5.dp.toPx()
            utcFillPaint.textSize = utcTextPx
            val textX = 4.dp.toPx()

            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                for (r in 0 until rows - 1) {
                    val newerPeriod = buffer.frameAt(r).timestampMillis.floorDiv(periodMillis)
                    val olderPeriod = buffer.frameAt(r + 1).timestampMillis.floorDiv(periodMillis)
                    if (newerPeriod != olderPeriod) {
                        val y = (r + 1) * rowHeight
                        drawLine(
                            color = Color(UTC_LINE_COLOR),
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 1f,
                        )
                        val label = formatUtcTime(newerPeriod * periodMillis)
                        val textY = y + utcTextPx + 2.dp.toPx()
                        if (textY < h) {
                            native.drawText(label, textX, textY, utcStrokePaint)
                            native.drawText(label, textX, textY, utcFillPaint)
                        }
                    }
                }
            }
        }

        // 3. 报文标注：沿信号所在频率纵向排列并随对应时隙向下滚动
        if (markMessages && rows > 0 && slots.isNotEmpty() && spectrumWidthHz > 0 && periodMillis > 0L) {
            val msgTextPx = 11.dp.toPx()
            msgStrokePaint.textSize = msgTextPx
            msgStrokePaint.strokeWidth = 3.dp.toPx()
            msgFillPaint.textSize = msgTextPx
            val minSpanPx = 130.dp.toPx()
            val baselineOffset = -(msgFillPaint.descent() + msgFillPaint.ascent()) / 2f
            val freqWidth = w / spectrumWidthHz.toFloat()

            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.save()
                native.clipRect(0f, 0f, w, h)
                for (slot in slots) {
                    if (slot.messages.isEmpty()) continue
                    val slotStart = slot.slotUtcMillis
                    val slotEnd = slotStart + periodMillis

                    var minRow = Int.MAX_VALUE
                    var maxRow = -1
                    for (r in 0 until rows) {
                        val ts = buffer.frameAt(r).timestampMillis
                        if (ts in slotStart until slotEnd) {
                            if (r < minRow) minRow = r
                            if (r > maxRow) maxRow = r
                        }
                    }
                    if (maxRow < 0) continue

                    val slotTopY = minRow * rowHeight
                    val slotBottomY = (maxRow + 1) * rowHeight
                    val pathStart = slotTopY + rowHeight * 2f
                    val pathEnd = max(slotBottomY - rowHeight * 2f, pathStart + minSpanPx)
                    val centerY = (pathStart + pathEnd) / 2f

                    for (msg in slot.messages) {
                        val x = msg.freqHz * freqWidth
                        if (x < 0f || x > w) continue
                        val label = formatMessage(msg)
                        if (label.isEmpty()) continue
                        msgFillPaint.color = when (SpectrumMath.classifyMessage(msg, ownCallsign)) {
                            WaterfallMessageKind.TO_ME -> MSG_COLOR_TO_ME
                            WaterfallMessageKind.CQ -> MSG_COLOR_CQ
                            WaterfallMessageKind.NORMAL -> MSG_COLOR_NORMAL
                        }
                        native.save()
                        native.translate(x, centerY)
                        native.rotate(90f)
                        native.drawText(label, 0f, baselineOffset, msgStrokePaint)
                        native.drawText(label, 0f, baselineOffset, msgFillPaint)
                        native.restore()
                    }
                }
                native.restore()
            }
        }

        // 4. 红色双线标示发射音频频点（±25 Hz，超出当前显示宽度时隐藏对应标线）
        if (txFreqHz > 0 && spectrumWidthHz > 0) {
            val freqWidth = w / spectrumWidthHz.toFloat()
            val halfBw = SpectrumMath.ft8SignalBandwidthHz / 2f
            val x1 = (txFreqHz - halfBw) * freqWidth
            val x2 = (txFreqHz + halfBw) * freqWidth
            val stroke = 1.5.dp.toPx()
            if (x1 in 0f..w) drawLine(TxMarkerColor, Offset(x1, 0f), Offset(x1, h), strokeWidth = stroke)
            if (x2 in 0f..w) drawLine(TxMarkerColor, Offset(x2, 0f), Offset(x2, h), strokeWidth = stroke)
        }

        // 5. 触摸青色参考线与频率读数
        if (txFreqHz > 0 && touchedFreqHz > 0 && spectrumWidthHz > 0) {
            val tx = touchedFreqHz.toFloat() / spectrumWidthHz.toFloat() * w
            drawLine(TouchCursorColor, Offset(tx, 0f), Offset(tx, h), strokeWidth = 1.dp.toPx())
            val label = "${touchedFreqHz}Hz"
            val textPx = 11.dp.toPx()
            touchLabelStrokePaint.textSize = textPx
            touchLabelStrokePaint.strokeWidth = 3.dp.toPx()
            touchLabelFillPaint.textSize = textPx
            val align = if (tx > w / 2f) Paint.Align.RIGHT else Paint.Align.LEFT
            touchLabelStrokePaint.textAlign = align
            touchLabelFillPaint.textAlign = align
            val labelX = if (tx > w / 2f) tx - 6.dp.toPx() else tx + 6.dp.toPx()
            val labelY = min(h - 12.dp.toPx(), 72.dp.toPx())
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.drawText(label, labelX, labelY, touchLabelStrokePaint)
                native.drawText(label, labelX, labelY, touchLabelFillPaint)
            }
        }
    }
}

private fun Modifier.spectrumTouchGesture(
    getSpectrumWidthHz: () -> Int,
    getCanSelectTx: () -> Boolean,
    onMove: (Int) -> Unit,
    onRelease: (Int) -> Unit,
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var lastFreq = SpectrumMath.touchXToFreqHz(
            touchX = down.position.x,
            viewWidth = size.width.toFloat(),
            spectrumWidthHz = getSpectrumWidthHz(),
            canSelectTx = getCanSelectTx(),
        )
        if (lastFreq > 0) onMove(lastFreq)

        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
                val upFreq = SpectrumMath.touchXToFreqHz(
                    touchX = change.position.x,
                    viewWidth = size.width.toFloat(),
                    spectrumWidthHz = getSpectrumWidthHz(),
                    canSelectTx = getCanSelectTx(),
                )
                val finalFreq = if (upFreq > 0) upFreq else lastFreq
                if (finalFreq > 0) onRelease(finalFreq)
                break
            }
            val moveFreq = SpectrumMath.touchXToFreqHz(
                touchX = change.position.x,
                viewWidth = size.width.toFloat(),
                spectrumWidthHz = getSpectrumWidthHz(),
                canSelectTx = getCanSelectTx(),
            )
            if (moveFreq > 0) {
                lastFreq = moveFreq
                onMove(moveFreq)
            }
            change.consume()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpectrumBottomBar(
    palette: SpectrumPalette,
    state: SessionState,
    receptionState: ReceptionState,
    noiseReduction: Boolean,
    markMessages: Boolean,
    onToggleNoiseReduction: () -> Unit,
    onToggleMarkMessages: () -> Unit,
    openDevice: () -> Unit,
) {
    val online = state.connection == Connection.CONNECTED
    val liveStatus = resolveSpectrumLiveStatus(state, receptionState)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.bgSurface)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = receptionState.sync.formattedUtc,
                color = palette.textMuted,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
            )

            SpectrumToggleChip(
                label = stringResource(R.string.waterfall_toggle_nr),
                accessibilityLabel = stringResource(R.string.reduce_noise),
                active = noiseReduction,
                palette = palette,
                onClick = onToggleNoiseReduction,
            )

            if (receptionState.activeIsFt8) {
                SpectrumToggleChip(
                    label = stringResource(R.string.waterfall_toggle_msg),
                    accessibilityLabel = stringResource(R.string.mark_messages),
                    active = markMessages,
                    palette = palette,
                    onClick = onToggleMarkMessages,
                )
            }

            SpectrumInputLevelIndicator(
                level = receptionState.audioLevel,
                palette = palette,
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (receptionState.spectrumFrameCount > 0L) {
                Text(
                    text = receptionState.spectrumFrameCount.toString(),
                    color = palette.textDim,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp,
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .then(
                        if (!online) Modifier.clickable(role = Role.Button, onClick = openDevice)
                        else Modifier
                    )
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(liveStatus.color),
                )
                Text(
                    text = stringResource(liveStatus.labelRes),
                    color = liveStatus.color,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.06.sp,
                )
            }
        }
    }
}

@Composable
private fun SpectrumToggleChip(
    label: String,
    accessibilityLabel: String,
    active: Boolean,
    palette: SpectrumPalette,
    onClick: () -> Unit,
) {
    val bg = if (active) palette.accentSoft else palette.bgSurface3
    val textColor = if (active) palette.accent else palette.textFaint
    val stateText = stringResource(if (active) R.string.enabled else R.string.disabled)

    Text(
        text = label,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .clickable(role = Role.Switch, onClick = onClick)
            .semantics {
                contentDescription = accessibilityLabel
                stateDescription = stateText
                toggleableState = if (active) ToggleableState.On else ToggleableState.Off
            }
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        color = textColor,
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.06.sp,
    )
}

@Composable
private fun SpectrumInputLevelIndicator(
    level: AudioInputLevel?,
    palette: SpectrumPalette,
) {
    val effective = level ?: AudioInputLevel.SILENCE
    val color = when (effective.status) {
        AudioLevelStatus.SILENT -> palette.textMuted
        AudioLevelStatus.LOW -> StatusLowColor
        AudioLevelStatus.GOOD -> StatusGoodColor
        AudioLevelStatus.HIGH -> StatusWarnColor
        AudioLevelStatus.CLIPPING -> StatusBadColor
    }
    val statusText = when (effective.status) {
        AudioLevelStatus.SILENT, AudioLevelStatus.LOW -> stringResource(R.string.input_level_low)
        AudioLevelStatus.GOOD -> stringResource(R.string.input_level_good)
        AudioLevelStatus.HIGH -> stringResource(R.string.input_level_high)
        AudioLevelStatus.CLIPPING -> stringResource(R.string.input_level_clip)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Text(
            text = "RX",
            color = palette.textMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
        )
        Box(
            modifier = Modifier
                .width(42.dp)
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(palette.bgSurface3),
        ) {
            if (effective.rmsFraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(effective.rmsFraction)
                        .fillMaxHeight()
                        .background(color),
                )
            }
            if (effective.peakFraction > 0f) {
                Box(
                    modifier = Modifier
                        .offset(x = (42.dp * effective.peakFraction - 1.dp).coerceAtLeast(0.dp))
                        .width(1.5.dp)
                        .fillMaxHeight()
                        .background(color),
                )
            }
        }
        Text(
            text = "${effective.peakPercent}%",
            color = palette.textMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.5.sp,
        )
        if (level != null) {
            Text(
                text = statusText,
                color = color,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private data class SpectrumLiveStatus(
    val labelRes: Int,
    val color: Color,
)

private fun resolveSpectrumLiveStatus(
    state: SessionState,
    receptionState: ReceptionState,
): SpectrumLiveStatus {
    if (state.connection != Connection.CONNECTED) {
        return when (state.connection) {
            Connection.CONNECTING, Connection.RETRYING -> SpectrumLiveStatus(R.string.waterfall_status_sync, StatusWarnColor)
            else -> SpectrumLiveStatus(R.string.waterfall_status_off, StatusBadColor)
        }
    }
    return when (receptionState.status) {
        ReceptionStatus.RECEIVING, ReceptionStatus.WAITING_SLOT ->
            SpectrumLiveStatus(R.string.waterfall_status_live, StatusGoodColor)
        ReceptionStatus.TRANSMITTING ->
            SpectrumLiveStatus(R.string.waterfall_status_tx, StatusBadColor)
        ReceptionStatus.MUTED ->
            SpectrumLiveStatus(R.string.waterfall_status_muted, StatusWarnColor)
        ReceptionStatus.SILENT ->
            SpectrumLiveStatus(R.string.waterfall_status_silent, Color(0xFF8A96B1))
        ReceptionStatus.CONNECTING, ReceptionStatus.RECONNECTING, ReceptionStatus.WAITING_AUDIO,
        ReceptionStatus.MODEL_SWITCHING, ReceptionStatus.CLOCK_JUMPED ->
            SpectrumLiveStatus(R.string.waterfall_status_sync, StatusWarnColor)
        ReceptionStatus.OCCUPIED, ReceptionStatus.OFFLINE, ReceptionStatus.INACTIVE, ReceptionStatus.DSP_UNAVAILABLE ->
            SpectrumLiveStatus(R.string.waterfall_status_off, StatusBadColor)
    }
}
