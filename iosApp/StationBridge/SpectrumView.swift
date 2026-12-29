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

import CoreGraphics
import Foundation
import Shared
import SwiftUI

private struct SpectrumPalette {
  let bgApp: Color
  let bgSurface: Color
  let bgSurface3: Color
  let textPrimary: Color
  let textMuted: Color
  let textFaint: Color
  let textDim: Color
  let accent: Color
  let accentSoft: Color
  let signal: Color

  static let dark = SpectrumPalette(
    bgApp: Color(red: 0x07 / 255.0, green: 0x09 / 255.0, blue: 0x0F / 255.0),
    bgSurface: Color(red: 0x0E / 255.0, green: 0x13 / 255.0, blue: 0x1E / 255.0),
    bgSurface3: Color(red: 0x1D / 255.0, green: 0x25 / 255.0, blue: 0x38 / 255.0),
    textPrimary: Color(red: 0xE7 / 255.0, green: 0xEC / 255.0, blue: 0xF3 / 255.0),
    textMuted: Color(red: 0x8A / 255.0, green: 0x96 / 255.0, blue: 0xB1 / 255.0),
    textFaint: Color(red: 0x5A / 255.0, green: 0x64 / 255.0, blue: 0x7E / 255.0),
    textDim: Color(red: 0x3E / 255.0, green: 0x48 / 255.0, blue: 0x62 / 255.0),
    accent: Color(red: 0xFF / 255.0, green: 0xAF / 255.0, blue: 0x5E / 255.0),
    accentSoft: Color(red: 0xFF / 255.0, green: 0xAF / 255.0, blue: 0x5E / 255.0).opacity(0.14),
    signal: Color(red: 0x5C / 255.0, green: 0xD6 / 255.0, blue: 0xE8 / 255.0)
  )

  static let light = SpectrumPalette(
    bgApp: Color(red: 0xF2 / 255.0, green: 0xF4 / 255.0, blue: 0xF8 / 255.0),
    bgSurface: Color.white,
    bgSurface3: Color(red: 0xE2 / 255.0, green: 0xE8 / 255.0, blue: 0xF0 / 255.0),
    textPrimary: Color(red: 0x0F / 255.0, green: 0x17 / 255.0, blue: 0x2A / 255.0),
    textMuted: Color(red: 0x47 / 255.0, green: 0x55 / 255.0, blue: 0x69 / 255.0),
    textFaint: Color(red: 0x94 / 255.0, green: 0xA3 / 255.0, blue: 0xB8 / 255.0),
    textDim: Color(red: 0x64 / 255.0, green: 0x74 / 255.0, blue: 0x8B / 255.0),
    accent: Color(red: 0xD9 / 255.0, green: 0x77 / 255.0, blue: 0x06 / 255.0),
    accentSoft: Color(red: 0xD9 / 255.0, green: 0x77 / 255.0, blue: 0x06 / 255.0).opacity(0.14),
    signal: Color(red: 0x0E / 255.0, green: 0x74 / 255.0, blue: 0x90 / 255.0)
  )
}

private let spectrumCanvasBg = Color(red: 0x07 / 255.0, green: 0x09 / 255.0, blue: 0x0F / 255.0)
private let txMarkerColor = Color(red: 0xEF / 255.0, green: 0x44 / 255.0, blue: 0x44 / 255.0)
private let touchCursorColor = Color(red: 0.0, green: 1.0, blue: 1.0)
private let statusGoodColor = Color(red: 0x4A / 255.0, green: 0xDE / 255.0, blue: 0x80 / 255.0)
private let statusLowColor = Color(red: 0x5C / 255.0, green: 0xD6 / 255.0, blue: 0xE8 / 255.0)
private let statusWarnColor = Color(red: 0xFA / 255.0, green: 0xCC / 255.0, blue: 0x15 / 255.0)
private let statusBadColor = Color(red: 0xEF / 255.0, green: 0x44 / 255.0, blue: 0x44 / 255.0)
private let msgColorToMe = Color(red: 1.0, green: 0xB2 / 255.0, blue: 0xB2 / 255.0)
private let msgColorCq = Color(red: 0xEE / 255.0, green: 0xEE / 255.0, blue: 0.0)
private let msgColorNormal = Color(red: 0.0, green: 1.0, blue: 1.0)

private struct WaterfallSnapshot {
  var cgImage: CGImage?
  var latestFrame: Ft8SpectrumFrame?
  var peakTopNorm: [Float] = []
  var frameTimestamps: [Int64] = []
}

@MainActor
private final class WaterfallStore: ObservableObject {
  let maxRows = Int(SpectrumMath.shared.waterfallVisibleRows)

  @Published private(set) var snapshot = WaterfallSnapshot()
  @Published var touchedFreqHz: Int = -1

  private var frames: [Ft8SpectrumFrame] = []
  private var peakBuffer: [Float] = []
  private var lastSequence: Int64 = 0
  private var imageBins: Int = 0
  private var rgbaBytes: [UInt8] = []
  private var touchTimeoutFrames: Int = 0
  private var touchClearTask: Task<Void, Never>?
  private var subscription: Shared.Subscription?
  private var spectrumWidthHz: Int = Int(SpectrumWidth.shared.defaultHz)

  func start(reception: ReceptionSession, spectrumWidthHz: Int) {
    self.spectrumWidthHz = spectrumWidthHz
    stop()
    let history = reception.recentSpectrumFrames()
    var seeded = false
    for frame in history {
      if frame.sequence > 0 && frame.sequence <= lastSequence { continue }
      if frame.sequence > 0 { lastSequence = frame.sequence }
      if frames.count >= maxRows { frames.removeLast() }
      frames.insert(frame, at: 0)
      updatePeaks(for: frame)
      seeded = true
    }
    if seeded {
      rebuildBitmap()
      publishSnapshot()
    }
    subscription = reception.observeSpectrum { [weak self] frame in
      MainActor.assumeIsolated {
        guard let self else { return }
        if self.appendInternal(frame) {
          if self.touchTimeoutFrames > 0 {
            self.touchTimeoutFrames -= 1
            if self.touchTimeoutFrames == 0 {
              self.touchedFreqHz = -1
            }
          }
          self.publishSnapshot()
        }
      }
    }
  }

  func stop() {
    subscription?.cancel()
    subscription = nil
    touchClearTask?.cancel()
    touchClearTask = nil
  }

  func updateSpectrumWidth(_ widthHz: Int) {
    guard spectrumWidthHz != widthHz else { return }
    spectrumWidthHz = widthHz
    rebuildBitmap()
    if let latest = frames.first {
      updatePeaks(for: latest)
    }
    publishSnapshot()
  }

  func handleTouchMove(freqHz: Int) {
    guard freqHz > 0 else { return }
    touchedFreqHz = freqHz
    touchTimeoutFrames = Int(SpectrumMath.shared.touchLineTimeoutFrames)
    touchClearTask?.cancel()
    let timeoutNs = UInt64(SpectrumMath.shared.touchLineTimeoutFrames) * 160_000_000
    touchClearTask = Task { [weak self] in
      try? await Task.sleep(nanoseconds: timeoutNs)
      guard !Task.isCancelled else { return }
      self?.touchedFreqHz = -1
      self?.touchTimeoutFrames = 0
    }
  }

  private func appendInternal(_ frame: Ft8SpectrumFrame) -> Bool {
    if frame.sequence > 0 && frame.sequence <= lastSequence {
      return false
    }
    if frame.sequence > 0 {
      lastSequence = frame.sequence
    }
    if frames.count >= maxRows {
      frames.removeLast()
    }
    frames.insert(frame, at: 0)
    updatePeaks(for: frame)

    let visible = Int(
      SpectrumMath.shared.visibleBinCount(
        totalBins: frame.bins.size,
        sampleRateHz: frame.sampleRateHz,
        spectrumWidthHz: Int32(spectrumWidthHz)
      )
    )
    guard visible > 0 else { return true }

    if imageBins != visible || rgbaBytes.count != visible * maxRows * 4 {
      rebuildBitmap()
      return true
    }

    let rowBytes = imageBins * 4
    let shiftBytes = (maxRows - 1) * rowBytes
    if shiftBytes > 0 {
      rgbaBytes.withUnsafeMutableBytes { raw in
        guard let base = raw.baseAddress else { return }
        memmove(base.advanced(by: rowBytes), base, shiftBytes)
      }
    }
    writeRow(frame: frame, rowIndex: 0)
    return true
  }

  private func rebuildBitmap() {
    guard let sample = frames.first else {
      imageBins = 0
      rgbaBytes = []
      return
    }
    let visible = Int(
      SpectrumMath.shared.visibleBinCount(
        totalBins: sample.bins.size,
        sampleRateHz: sample.sampleRateHz,
        spectrumWidthHz: Int32(spectrumWidthHz)
      )
    )
    guard visible > 0 else { return }
    imageBins = visible
    rgbaBytes = [UInt8](repeating: 0, count: imageBins * maxRows * 4)
    for i in stride(from: 3, to: rgbaBytes.count, by: 4) {
      rgbaBytes[i] = 255
    }
    for row in 0..<frames.count {
      writeRow(frame: frames[row], rowIndex: row)
    }
  }

  private func writeRow(frame: Ft8SpectrumFrame, rowIndex: Int) {
    let rowOffset = rowIndex * imageBins * 4
    let frameVisible = min(
      imageBins,
      Int(
        SpectrumMath.shared.visibleBinCount(
          totalBins: frame.bins.size,
          sampleRateHz: frame.sampleRateHz,
          spectrumWidthHz: Int32(spectrumWidthHz)
        )
      )
    )
    let math = SpectrumMath.shared
    for i in 0..<imageBins {
      let base = rowOffset + i * 4
      if i < frameVisible && i < Int(frame.bins.size) {
        let argb = UInt32(bitPattern: math.waterfallArgb(intensity: frame.bins.get(index: Int32(i))))
        rgbaBytes[base] = UInt8((argb >> 16) & 0xFF)
        rgbaBytes[base + 1] = UInt8((argb >> 8) & 0xFF)
        rgbaBytes[base + 2] = UInt8(argb & 0xFF)
        rgbaBytes[base + 3] = 255
      } else {
        rgbaBytes[base] = 0
        rgbaBytes[base + 1] = 0
        rgbaBytes[base + 2] = 0
        rgbaBytes[base + 3] = 255
      }
    }
  }

  private func updatePeaks(for frame: Ft8SpectrumFrame) {
    let visible = Int(
      SpectrumMath.shared.visibleBinCount(
        totalBins: frame.bins.size,
        sampleRateHz: frame.sampleRateHz,
        spectrumWidthHz: Int32(spectrumWidthHz)
      )
    )
    guard visible > 0 else {
      peakBuffer = []
      return
    }
    if peakBuffer.count != visible {
      peakBuffer = [Float](repeating: 1.0, count: visible)
    }
    let blockNorm: Float = 0.045
    let gapNorm: Float = 0.02
    let dropStep: Float = 0.035
    let math = SpectrumMath.shared
    for i in 0..<visible {
      let v = math.combineBinMax(bins: frame.bins, index: Int32(i))
      let barTop: Float = 1.0 - (Float(v) * 0.95 / 256.0)
      if v > 0 && barTop < peakBuffer[i] {
        peakBuffer[i] = max(0.0, barTop - blockNorm - gapNorm)
      } else {
        peakBuffer[i] = min(1.0, peakBuffer[i] + dropStep)
      }
    }
  }

  private func publishSnapshot() {
    var nextImage: CGImage?
    if imageBins > 0 && !rgbaBytes.isEmpty {
      let data = Data(rgbaBytes) as CFData
      if let provider = CGDataProvider(data: data) {
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue)
        nextImage = CGImage(
          width: imageBins,
          height: maxRows,
          bitsPerComponent: 8,
          bitsPerPixel: 32,
          bytesPerRow: imageBins * 4,
          space: colorSpace,
          bitmapInfo: bitmapInfo,
          provider: provider,
          decode: nil,
          shouldInterpolate: true,
          intent: .defaultIntent
        )
      }
    }
    snapshot = WaterfallSnapshot(
      cgImage: nextImage,
      latestFrame: frames.first,
      peakTopNorm: peakBuffer,
      frameTimestamps: frames.map(\.timestampMillis)
    )
  }
}

struct SpectrumView: View {
  let state: SessionState
  let receptionState: ReceptionState
  let reception: ReceptionSession
  let openDevice: () -> Void

  @Environment(\.colorScheme) private var colorScheme
  @Environment(\.verticalSizeClass) private var verticalSizeClass
  @AppStorage("spectrumWidth") private var spectrumWidth = Int(SpectrumWidth.shared.defaultHz)
  @AppStorage("noiseReduction") private var noiseReduction = false
  @AppStorage("markMessages") private var markMessages = true
  @AppStorage("sameFrequency") private var sameFrequency = false
  @AppStorage("holdTx") private var holdTx = false
  @AppStorage("callsign") private var callsign = ""
  @AppStorage("txFreqHz") private var storedTxFreqHz = 1500
  @StateObject private var store = WaterfallStore()

  private var palette: SpectrumPalette {
    colorScheme == .dark ? .dark : .light
  }

  private var txFreqHz: Int {
    receptionState.activeMode.supportsTransmit ? Int(receptionState.txFreqHz) : 0
  }

  private var canSelectTx: Bool {
    txFreqHz > 0 && SpectrumMath.shared.canSelectTxOnSpectrum(sameFrequency: sameFrequency, holdTx: holdTx)
  }

  private var stripHeight: CGFloat {
    verticalSizeClass == .compact ? 64 : 96
  }

  var body: some View {
    VStack(spacing: 0) {
      topBar

      ColumnarSpectrumCanvas(
        frame: store.snapshot.latestFrame,
        peakTopNorm: store.snapshot.peakTopNorm,
        spectrumWidthHz: spectrumWidth,
        txFreqHz: txFreqHz,
        touchedFreqHz: txFreqHz > 0 ? store.touchedFreqHz : -1,
        canSelectTx: canSelectTx,
        onTouchMove: handleTouchMove,
        onTouchRelease: handleTouchRelease
      )
      .frame(height: stripHeight)
      .allowsHitTesting(txFreqHz > 0)

      FrequencyRulerCanvas(palette: palette, spectrumWidthHz: spectrumWidth)
        .frame(height: 20)

      WaterfallCanvasView(
        cgImage: store.snapshot.cgImage,
        frameTimestamps: store.snapshot.frameTimestamps,
        maxRows: store.maxRows,
        spectrumWidthHz: spectrumWidth,
        txFreqHz: txFreqHz,
        touchedFreqHz: txFreqHz > 0 ? store.touchedFreqHz : -1,
        canSelectTx: canSelectTx,
        periodMillis: receptionState.activeMode.periodMillis,
        slots: receptionState.activeFt8Slots,
        markMessages: markMessages,
        ownCallsign: callsign,
        formatMessage: { reception.formatMessage(message: $0, showWeakPrefix: false) },
        onTouchMove: handleTouchMove,
        onTouchRelease: handleTouchRelease
      )
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      .allowsHitTesting(txFreqHz > 0)

      bottomBar
    }
    .background(palette.bgApp.ignoresSafeArea(edges: .top))
    .toolbar(.hidden, for: .navigationBar)
    .onAppear {
      store.start(reception: reception, spectrumWidthHz: spectrumWidth)
    }
    .onChange(of: spectrumWidth) { newWidth in
      store.updateSpectrumWidth(newWidth)
    }
    .onDisappear {
      store.stop()
    }
  }

  private var topBar: some View {
    HStack {
      Text("Spectrum")
        .font(.system(size: 18, weight: .semibold))
        .foregroundStyle(palette.textPrimary)
        .accessibilityAddTraits(.isHeader)

      Spacer()

      if txFreqHz > 0 {
        Group {
          if store.touchedFreqHz > 0 {
            Text("\(store.touchedFreqHz) Hz")
              .foregroundStyle(touchCursorColor)
          } else {
            Text("TX \(txFreqHz) Hz")
              .foregroundStyle(palette.signal)
          }
        }
        .font(.system(size: 13, weight: .medium, design: .monospaced))
        .accessibilityLabel(Text("TX \(txFreqHz) Hz"))
        .accessibilityAdjustableAction { direction in
          guard canSelectTx else { return }
          let step = SpectrumMath.shared.txStepHz
          let delta: Int32 = direction == .increment ? step : -step
          let next = Int(
            SpectrumMath.shared.stepTxFreqHz(
              currentFreqHz: Int32(txFreqHz),
              deltaHz: delta,
              spectrumWidthHz: Int32(spectrumWidth)
            )
          )
          commitTxFreq(next)
        }
      }
    }
    .padding(.horizontal, 16)
    .padding(.vertical, 8)
    .background(palette.bgApp)
  }

  private var bottomBar: some View {
    let online = state.connection == .connected
    let live = resolveLiveStatus()

    return HStack(spacing: 8) {
      Text(receptionState.sync.formattedUtc)
        .font(.system(size: 11, design: .monospaced))
        .foregroundStyle(palette.textMuted)
        .lineLimit(1)

      Button {
        noiseReduction.toggle()
      } label: {
        SpectrumChip(label: "NR", active: noiseReduction, palette: palette)
      }
      .buttonStyle(.plain)
      .accessibilityLabel(Text("Noise reduction"))
      .accessibilityValue(Text(noiseReduction ? "On" : "Off"))

      if receptionState.activeIsFt8 {
        Button {
          markMessages.toggle()
        } label: {
          SpectrumChip(label: "MSG", active: markMessages, palette: palette)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("Message labels"))
        .accessibilityValue(Text(markMessages ? "On" : "Off"))
      }

      InputLevelMeter(level: receptionState.audioLevel, palette: palette)

      Spacer(minLength: 4)

      if receptionState.spectrumFrameCount > 0 {
        Text("\(receptionState.spectrumFrameCount)")
          .font(.system(size: 9.5, design: .monospaced))
          .foregroundStyle(palette.textDim)
          .lineLimit(1)
      }

      if !online {
        Button(action: openDevice) {
          liveBadge(live)
        }
        .buttonStyle(.plain)
      } else {
        liveBadge(live)
      }
    }
    .padding(.horizontal, 10)
    .padding(.vertical, 7)
    .background(palette.bgSurface)
  }

  private func liveBadge(_ live: (label: LocalizedStringKey, color: Color)) -> some View {
    HStack(spacing: 4) {
      Circle()
        .fill(live.color)
        .frame(width: 6, height: 6)
      Text(live.label)
        .font(.system(size: 9.5, weight: .bold, design: .monospaced))
        .foregroundStyle(live.color)
        .lineLimit(1)
    }
  }

  private func handleTouchMove(_ freqHz: Int) {
    store.handleTouchMove(freqHz: freqHz)
  }

  private func handleTouchRelease(_ freqHz: Int) {
    guard freqHz > 0, canSelectTx else { return }
    commitTxFreq(freqHz)
  }

  private func commitTxFreq(_ rawFreq: Int) {
    let clamped = Int(
      SpectrumMath.shared.clampTxFreqHz(
        freqHz: Int32(rawFreq),
        spectrumWidthHz: Int32(spectrumWidth)
      )
    )
    storedTxFreqHz = clamped
    reception.setTxFreqHz(freqHz: Int32(clamped))
  }

  private func resolveLiveStatus() -> (LocalizedStringKey, Color) {
    if state.connection != .connected {
      switch state.connection {
      case .connecting, .retrying:
        return ("SYNC", statusWarnColor)
      default:
        return ("OFF", statusBadColor)
      }
    }
    switch receptionState.status {
    case .receiving, .waitingSlot:
      return ("LIVE", statusGoodColor)
    case .transmitting:
      return ("TX", statusBadColor)
    case .muted:
      return ("MUTE", statusWarnColor)
    case .silent:
      return ("SILENT", palette.textMuted)
    case .connecting, .reconnecting, .waitingAudio, .modelSwitching, .clockJumped:
      return ("SYNC", statusWarnColor)
    default:
      return ("OFF", statusBadColor)
    }
  }
}

private struct SpectrumChip: View {
  let label: LocalizedStringKey
  let active: Bool
  let palette: SpectrumPalette

  var body: some View {
    Text(label)
      .font(.system(size: 10, weight: .bold, design: .monospaced))
      .foregroundStyle(active ? palette.accent : palette.textFaint)
      .padding(.horizontal, 7)
      .padding(.vertical, 3)
      .background(
        RoundedRectangle(cornerRadius: 4)
          .fill(active ? palette.accentSoft : palette.bgSurface3)
      )
      .lineLimit(1)
  }
}

private struct InputLevelMeter: View {
  let level: AudioInputLevel?
  let palette: SpectrumPalette

  var body: some View {
    let effective = level ?? SpectrumMath.shared.silentLevel
    let color = levelColor(effective.status)

    HStack(spacing: 4) {
      Text("RX")
        .font(.system(size: 9.5, weight: .bold, design: .monospaced))
        .foregroundStyle(palette.textMuted)

      ZStack(alignment: .leading) {
        RoundedRectangle(cornerRadius: 3)
          .fill(palette.bgSurface3)
        if effective.rmsFraction > 0 {
          RoundedRectangle(cornerRadius: 3)
            .fill(color)
            .frame(width: 40 * CGFloat(effective.rmsFraction))
        }
        if effective.peakFraction > 0 {
          Rectangle()
            .fill(color)
            .frame(width: 1.5)
            .offset(x: max(0, 40 * CGFloat(effective.peakFraction) - 1))
        }
      }
      .frame(width: 40, height: 6)
      .clipShape(RoundedRectangle(cornerRadius: 3))

      Text("\(effective.peakPercent)%")
        .font(.system(size: 9.5, design: .monospaced))
        .foregroundStyle(palette.textMuted)
        .lineLimit(1)

      if level != nil {
        Text(statusText(effective.status))
          .font(.system(size: 9.5, weight: .bold))
          .foregroundStyle(color)
          .lineLimit(1)
      }
    }
    .accessibilityElement(children: .combine)
  }

  private func levelColor(_ status: AudioLevelStatus) -> Color {
    switch status {
    case .low: return statusLowColor
    case .good: return statusGoodColor
    case .high: return statusWarnColor
    case .clipping: return statusBadColor
    default: return palette.textMuted
    }
  }

  private func statusText(_ status: AudioLevelStatus) -> LocalizedStringKey {
    switch status {
    case .good: return "Good"
    case .high: return "High"
    case .clipping: return "Clip"
    default: return "Low"
    }
  }
}

private struct ColumnarSpectrumCanvas: View {
  let frame: Ft8SpectrumFrame?
  let peakTopNorm: [Float]
  let spectrumWidthHz: Int
  let txFreqHz: Int
  let touchedFreqHz: Int
  let canSelectTx: Bool
  let onTouchMove: (Int) -> Void
  let onTouchRelease: (Int) -> Void

  var body: some View {
    GeometryReader { geo in
      Canvas { context, size in
        let w = size.width
        let h = size.height
        guard w > 0, h > 0 else { return }

        if let frame, frame.bins.size > 0 {
          let math = SpectrumMath.shared
          let visible = Int(
            math.visibleBinCount(
              totalBins: frame.bins.size,
              sampleRateHz: frame.sampleRateHz,
              spectrumWidthHz: Int32(spectrumWidthHz)
            )
          )
          if visible > 0 {
            let barPitch = w / CGFloat(visible)
            let barWidth = max(1, barPitch - 1)
            let rateHeight = 0.95 * h / 256.0
            let peakBlockH: CGFloat = 2.0
            let gradient = Gradient(stops: [
              .init(color: Color(red: 0, green: 1, blue: 1), location: 0.0),
              .init(color: Color(red: 0, green: 1, blue: 1), location: 0.6),
              .init(color: Color(red: 0, green: 0, blue: 1), location: 1.0),
            ])
            let shading = GraphicsContext.Shading.linearGradient(
              gradient,
              startPoint: CGPoint(x: 0, y: 0),
              endPoint: CGPoint(x: 0, y: h)
            )

            var barsPath = Path()
            for i in 0..<visible {
              let v = math.combineBinMax(bins: frame.bins, index: Int32(i))
              let left = CGFloat(i) * barPitch
              if v > 0 {
                let barH = CGFloat(v) * rateHeight
                barsPath.addRect(CGRect(x: left, y: h - barH, width: barWidth, height: barH))
              }
              if i < peakTopNorm.count && peakTopNorm[i] < 0.995 {
                let top = min(max(0, CGFloat(peakTopNorm[i]) * h), h - peakBlockH)
                barsPath.addRect(CGRect(x: left, y: top, width: barWidth, height: peakBlockH))
              }
            }
            context.fill(barsPath, with: shading)
          }
        }

        // TX frequency red dual lines (±25 Hz, hide lines outside visible width)
        if txFreqHz > 0 && spectrumWidthHz > 0 {
          let freqWidth = w / CGFloat(spectrumWidthHz)
          let halfBw = CGFloat(SpectrumMath.shared.ft8SignalBandwidthHz) / 2.0
          let x1 = (CGFloat(txFreqHz) - halfBw) * freqWidth
          let x2 = (CGFloat(txFreqHz) + halfBw) * freqWidth
          var txPath = Path()
          if x1 >= 0 && x1 <= w {
            txPath.move(to: CGPoint(x: x1, y: 0))
            txPath.addLine(to: CGPoint(x: x1, y: h))
          }
          if x2 >= 0 && x2 <= w {
            txPath.move(to: CGPoint(x: x2, y: 0))
            txPath.addLine(to: CGPoint(x: x2, y: h))
          }
          if !txPath.isEmpty {
            context.stroke(txPath, with: .color(txMarkerColor), lineWidth: 1.5)
          }
        }

        // Touch indicator line
        if touchedFreqHz > 0 && spectrumWidthHz > 0 {
          let tx = CGFloat(touchedFreqHz) / CGFloat(spectrumWidthHz) * w
          var touchPath = Path()
          touchPath.move(to: CGPoint(x: tx, y: 0))
          touchPath.addLine(to: CGPoint(x: tx, y: h))
          context.stroke(touchPath, with: .color(touchCursorColor), lineWidth: 1.0)
        }
      }
      .background(spectrumCanvasBg)
      .contentShape(Rectangle())
      .gesture(
        DragGesture(minimumDistance: 0)
          .onChanged { value in
            let freq = Int(
              SpectrumMath.shared.touchXToFreqHz(
                touchX: Float(value.location.x),
                viewWidth: Float(geo.size.width),
                spectrumWidthHz: Int32(spectrumWidthHz),
                canSelectTx: canSelectTx
              )
            )
            if freq > 0 { onTouchMove(freq) }
          }
          .onEnded { value in
            let freq = Int(
              SpectrumMath.shared.touchXToFreqHz(
                touchX: Float(value.location.x),
                viewWidth: Float(geo.size.width),
                spectrumWidthHz: Int32(spectrumWidthHz),
                canSelectTx: canSelectTx
              )
            )
            if freq > 0 { onTouchRelease(freq) }
          }
      )
    }
    .accessibilityHidden(true)
  }
}

private struct FrequencyRulerCanvas: View {
  let palette: SpectrumPalette
  let spectrumWidthHz: Int

  var body: some View {
    Canvas { context, size in
      let w = size.width
      let h = size.height
      guard w > 0, h > 0, spectrumWidthHz > 0 else { return }

      var minorHz = 0
      while minorHz <= spectrumWidthHz {
        let x = CGFloat(minorHz) / CGFloat(spectrumWidthHz) * w
        let isMajor = minorHz % 500 == 0
        var tick = Path()
        tick.move(to: CGPoint(x: x, y: 0))
        tick.addLine(to: CGPoint(x: x, y: isMajor ? 6 : 3))
        context.stroke(tick, with: .color(palette.textFaint), lineWidth: isMajor ? 1.0 : 0.75)
        minorHz += 100
      }

      let ticks = SpectrumMath.shared.rulerTicksHz(spectrumWidthHz: Int32(spectrumWidthHz), stepHz: 500)
      for tickValue in ticks {
        let hz = tickValue.intValue
        let x = CGFloat(hz) / CGFloat(spectrumWidthHz) * w
        let resolved = context.resolve(
          Text("\(hz)")
            .font(.system(size: 8.5, weight: .medium, design: .monospaced))
            .foregroundColor(palette.textMuted)
        )
        let halfW = resolved.measure(in: size).width / 2.0
        let anchor: UnitPoint
        let drawX: CGFloat
        if x - halfW < 2 {
          anchor = .leading
          drawX = 2
        } else if x + halfW > w - 2 {
          anchor = .trailing
          drawX = w - 2
        } else {
          anchor = .center
          drawX = x
        }
        context.draw(resolved, at: CGPoint(x: drawX, y: h - 6), anchor: anchor)
      }
    }
    .background(palette.bgSurface)
    .accessibilityHidden(true)
  }
}

private struct WaterfallCanvasView: View {
  let cgImage: CGImage?
  let frameTimestamps: [Int64]
  let maxRows: Int
  let spectrumWidthHz: Int
  let txFreqHz: Int
  let touchedFreqHz: Int
  let canSelectTx: Bool
  let periodMillis: Int64
  let slots: [Ft8SlotRecord]
  let markMessages: Bool
  let ownCallsign: String
  let formatMessage: (Ft8Message) -> String
  let onTouchMove: (Int) -> Void
  let onTouchRelease: (Int) -> Void

  var body: some View {
    GeometryReader { geo in
      Canvas { context, size in
        let w = size.width
        let h = size.height
        guard w > 0, h > 0 else { return }

        // 1. Waterfall bitmap (faithfully black when empty/silent)
        if let cgImage, !frameTimestamps.isEmpty {
          let image = Image(decorative: cgImage, scale: 1.0)
          context.draw(image, in: CGRect(origin: .zero, size: size))
        }

        let rowHeight = h / CGFloat(max(1, maxRows))
        let rows = frameTimestamps.count

        // 2. UTC slot dividers & timestamps
        if rows > 1 && periodMillis > 0 {
          for r in 0..<(rows - 1) {
            let newerPeriod = floorDiv(frameTimestamps[r], periodMillis)
            let olderPeriod = floorDiv(frameTimestamps[r + 1], periodMillis)
            if newerPeriod != olderPeriod {
              let y = CGFloat(r + 1) * rowHeight
              var line = Path()
              line.move(to: CGPoint(x: 0, y: y))
              line.addLine(to: CGPoint(x: w, y: y))
              context.stroke(line, with: .color(touchCursorColor.opacity(0.38)), lineWidth: 1.0)

              let label = SpectrumMath.shared.formatUtc(utcMillis: newerPeriod * periodMillis)
              if y + 14 < h {
                drawOutlinedText(
                  context: context,
                  text: label,
                  fontSize: 10,
                  weight: .regular,
                  color: touchCursorColor,
                  at: CGPoint(x: 4, y: y + 2),
                  anchor: .topLeading
                )
              }
            }
          }
        }

        // 3. Vertical rotated FT8 message annotations
        if markMessages && rows > 0 && !slots.isEmpty && spectrumWidthHz > 0 && periodMillis > 0 {
          let freqWidth = w / CGFloat(spectrumWidthHz)
          let minSpan: CGFloat = 130.0

          context.drawLayer { layer in
            layer.clip(to: Path(CGRect(origin: .zero, size: size)))
            for slot in slots where !slot.messages.isEmpty {
              let slotStart = slot.slotUtcMillis
              let slotEnd = slotStart + periodMillis
              var minRow = Int.max
              var maxRow = -1
              for r in 0..<rows {
                let ts = frameTimestamps[r]
                if ts >= slotStart && ts < slotEnd {
                  if r < minRow { minRow = r }
                  if r > maxRow { maxRow = r }
                }
              }
              if maxRow < 0 { continue }

              let slotTopY = CGFloat(minRow) * rowHeight
              let slotBottomY = CGFloat(maxRow + 1) * rowHeight
              let pathStart = slotTopY + rowHeight * 2.0
              let pathEnd = max(slotBottomY - rowHeight * 2.0, pathStart + minSpan)
              let centerY = (pathStart + pathEnd) / 2.0

              for msg in slot.messages {
                let x = CGFloat(msg.freqHz) * freqWidth
                guard x >= 0, x <= w else { continue }
                let label = formatMessage(msg)
                guard !label.isEmpty else { continue }
                let kind = SpectrumMath.shared.classifyMessage(message: msg, ownCallsign: ownCallsign)
                let color: Color
                switch kind {
                case .toMe: color = msgColorToMe
                case .cq: color = msgColorCq
                default: color = msgColorNormal
                }
                var rotated = layer
                rotated.translateBy(x: x, y: centerY)
                rotated.rotate(by: .degrees(90))
                drawOutlinedText(
                  context: rotated,
                  text: label,
                  fontSize: 11,
                  weight: .bold,
                  color: color,
                  at: .zero,
                  anchor: .center
                )
              }
            }
          }
        }

        // 4. TX frequency red dual lines (±25 Hz, hide lines outside visible width)
        if txFreqHz > 0 && spectrumWidthHz > 0 {
          let freqWidth = w / CGFloat(spectrumWidthHz)
          let halfBw = CGFloat(SpectrumMath.shared.ft8SignalBandwidthHz) / 2.0
          let x1 = (CGFloat(txFreqHz) - halfBw) * freqWidth
          let x2 = (CGFloat(txFreqHz) + halfBw) * freqWidth
          var txPath = Path()
          if x1 >= 0 && x1 <= w {
            txPath.move(to: CGPoint(x: x1, y: 0))
            txPath.addLine(to: CGPoint(x: x1, y: h))
          }
          if x2 >= 0 && x2 <= w {
            txPath.move(to: CGPoint(x: x2, y: 0))
            txPath.addLine(to: CGPoint(x: x2, y: h))
          }
          if !txPath.isEmpty {
            context.stroke(txPath, with: .color(txMarkerColor), lineWidth: 1.5)
          }
        }

        // 5. Touch cursor line & frequency readout
        if touchedFreqHz > 0 && spectrumWidthHz > 0 {
          let tx = CGFloat(touchedFreqHz) / CGFloat(spectrumWidthHz) * w
          var touchPath = Path()
          touchPath.move(to: CGPoint(x: tx, y: 0))
          touchPath.addLine(to: CGPoint(x: tx, y: h))
          context.stroke(touchPath, with: .color(touchCursorColor), lineWidth: 1.0)

          let isRightHalf = tx > w / 2.0
          let labelX = isRightHalf ? tx - 6 : tx + 6
          let labelY = min(h - 14, 72)
          drawOutlinedText(
            context: context,
            text: "\(touchedFreqHz)Hz",
            fontSize: 11,
            weight: .semibold,
            color: touchCursorColor,
            at: CGPoint(x: labelX, y: labelY),
            anchor: isRightHalf ? .trailing : .leading
          )
        }
      }
      .background(Color.black)
      .contentShape(Rectangle())
      .gesture(
        DragGesture(minimumDistance: 0)
          .onChanged { value in
            let freq = Int(
              SpectrumMath.shared.touchXToFreqHz(
                touchX: Float(value.location.x),
                viewWidth: Float(geo.size.width),
                spectrumWidthHz: Int32(spectrumWidthHz),
                canSelectTx: canSelectTx
              )
            )
            if freq > 0 { onTouchMove(freq) }
          }
          .onEnded { value in
            let freq = Int(
              SpectrumMath.shared.touchXToFreqHz(
                touchX: Float(value.location.x),
                viewWidth: Float(geo.size.width),
                spectrumWidthHz: Int32(spectrumWidthHz),
                canSelectTx: canSelectTx
              )
            )
            if freq > 0 { onTouchRelease(freq) }
          }
      )
    }
    .accessibilityHidden(true)
  }

  private func floorDiv(_ a: Int64, _ b: Int64) -> Int64 {
    let q = a / b
    let r = a % b
    return (r != 0 && ((a < 0) != (b < 0))) ? q - 1 : q
  }

  private func drawOutlinedText(
    context: GraphicsContext,
    text: String,
    fontSize: CGFloat,
    weight: Font.Weight,
    color: Color,
    at point: CGPoint,
    anchor: UnitPoint
  ) {
    let outline = context.resolve(
      Text(text)
        .font(.system(size: fontSize, weight: weight, design: .monospaced))
        .foregroundColor(.black)
    )
    let fill = context.resolve(
      Text(text)
        .font(.system(size: fontSize, weight: weight, design: .monospaced))
        .foregroundColor(color)
    )
    for (dx, dy) in [(-1.0, 0.0), (1.0, 0.0), (0.0, -1.0), (0.0, 1.0)] {
      context.draw(outline, at: CGPoint(x: point.x + dx, y: point.y + dy), anchor: anchor)
    }
    context.draw(fill, at: point, anchor: anchor)
  }
}
