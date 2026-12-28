import CoreGraphics
import Foundation
import Shared
import SwiftUI
import UIKit

private struct InspectedMessage: Identifiable {
  let id = UUID()
  let text: String
  let slotUtc: String
  let from: String
  let to: String
  let grid: String
  let snr: String
  let dt: String
  let freq: String
  let isWeak: Bool
}

struct DecodeView: View {
  let state: SessionState
  let receptionState: ReceptionState
  let reception: ReceptionSession
  let openDevice: () -> Void

  @AppStorage("callsign") private var callsign = ""
  @AppStorage("decodeFilter") private var decodeFilterRaw = "ALL"
  @AppStorage("decodeSortOrder") private var decodeSortOrderRaw = "NEWEST_FIRST"
  @AppStorage("showWeakPrefix") private var showWeakPrefix = false
  @State private var searchQuery = ""
  @State private var inspected: InspectedMessage?

  private var activeMode: ReceptionModeDescriptor { receptionState.activeMode }
  private var isTextMode: Bool { activeMode.resultKind == .textMessages }
  private var isFt8: Bool { receptionState.activeIsFt8 }
  private var activeFilter: DecodeMessageFilter {
    DecodeMath.shared.parseMessageFilter(name: decodeFilterRaw)
  }
  private var sortOrder: DecodeSortOrder {
    DecodeMath.shared.parseSortOrder(name: decodeSortOrderRaw)
  }

  private var modeSelection: Binding<String> {
    Binding(
      get: { receptionState.activeModeId.id },
      set: { newId in
        if newId != receptionState.activeModeId.id {
          reception.selectModeById(modeId: newId)
        }
      }
    )
  }

  private var filterSelection: Binding<String> {
    Binding(
      get: { decodeFilterRaw },
      set: { decodeFilterRaw = $0 }
    )
  }

  var body: some View {
    let counts: DecodeFilterCounts = {
      if !isTextMode { return DecodeFilterCounts(all: 0, cq: 0, toMe: 0) }
      if isFt8 {
        return DecodeMath.shared.countFt8Messages(
          slots: receptionState.activeFt8Slots,
          ownCallsign: callsign
        )
      }
      return DecodeMath.shared.countTextItems(
        items: receptionState.activeTextItems,
        ownCallsign: callsign
      )
    }()

    let filteredFt8Slots: [FilteredFt8Slot] = isFt8
      ? DecodeMath.shared.filterFt8Slots(
        slots: receptionState.activeFt8Slots,
        filter: activeFilter,
        query: searchQuery,
        ownCallsign: callsign,
        sortOrder: sortOrder,
        showWeakPrefix: showWeakPrefix,
        reception: reception
      )
      : []

    let filteredTextSlots: [FilteredTextSlot] = (isTextMode && !isFt8)
      ? DecodeMath.shared.filterTextItems(
        items: receptionState.activeTextItems,
        filter: activeFilter,
        query: searchQuery,
        ownCallsign: callsign,
        sortOrder: sortOrder
      )
      : []

    let hasAnyResults = receptionState.activeModeHasResults
    let hasFilteredResults: Bool = {
      if !isTextMode { return receptionState.activeImageOutput?.hasImage == true }
      return isFt8 ? !filteredFt8Slots.isEmpty : !filteredTextSlots.isEmpty
    }()

    List {
      Section {
        Picker("Mode", selection: modeSelection) {
          ForEach(receptionState.availableModes, id: \.id.id) { mode in
            VStack(alignment: .leading, spacing: 2) {
              Text(mode.name)
              HStack(spacing: 6) {
                Text(modeCycleText(mode))
                if !mode.supportsTransmit {
                  Text("Receive only")
                }
              }
              .font(.caption)
              .foregroundStyle(.secondary)
            }
            .tag(mode.id.id)
          }
        }
        .pickerStyle(.navigationLink)
      }

      if receptionState.active && state.connection == .connected {
        ModeProgressSection(
          state: state,
          receptionState: receptionState,
          activeMode: activeMode
        )
      }

      if let interruption = receptionState.lastInterruption, interruption.reason != .transmitted {
        InterruptionSection(interruption: interruption)
      }

      if isTextMode && (hasAnyResults || activeFilter != .all || !searchQuery.isEmpty) {
        Section {
          Picker("Filter", selection: filterSelection) {
            Text(filterLabel("All", count: Int(counts.all))).tag("ALL")
            Text(filterLabel("CQ", count: Int(counts.cq))).tag("CQ")
            Text(filterLabel("Mine", count: Int(counts.toMe))).tag("TO_ME")
          }
          .pickerStyle(.segmented)
          .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16))

          HStack(spacing: 8) {
            Image(systemName: "magnifyingglass")
              .foregroundStyle(.secondary)
              .accessibilityHidden(true)
            TextField("Filter call sign, grid, or text", text: $searchQuery)
              .textInputAutocapitalization(.characters)
              .autocorrectionDisabled()
            if !searchQuery.isEmpty {
              Button {
                searchQuery = ""
              } label: {
                Image(systemName: "xmark.circle.fill")
                  .foregroundStyle(.secondary)
              }
              .buttonStyle(.plain)
              .accessibilityLabel("Clear filter")
            }
          }
        }
      }

      if !isTextMode {
        if let imageOutput = receptionState.activeImageOutput, imageOutput.hasImage {
          ImageModeResultSection(imageOutput: imageOutput)
        } else {
          ReceptionEmptyPanel(
            state: state,
            receptionState: receptionState,
            activeMode: activeMode,
            openDevice: openDevice
          )
        }
      } else if isFt8 && !filteredFt8Slots.isEmpty {
        ForEach(filteredFt8Slots, id: \.sequenceId) { filteredSlot in
          Section {
            ForEach(Array(filteredSlot.messages.enumerated()), id: \.offset) { _, message in
              let formatted = reception.formatMessage(message: message, showWeakPrefix: showWeakPrefix)
              let kind = SpectrumMath.shared.classifyMessage(message: message, ownCallsign: callsign)
              Button {
                inspected = InspectedMessage(
                  text: formatted,
                  slotUtc: filteredSlot.formattedSlotUtc,
                  from: message.plainCallsignFrom,
                  to: message.isCq
                    ? message.callsignTo
                    : [message.plainCallsignTo, message.plainDxCallTo2]
                      .filter { !$0.isEmpty }
                      .joined(separator: " / "),
                  grid: message.maidenGrid,
                  snr: DecodeMath.shared.formatSnr(snr: message.snr),
                  dt: DecodeMath.shared.formatDt(timeSec: message.timeSec),
                  freq: DecodeMath.shared.formatFreqHz(freqHz: message.freqHz),
                  isWeak: message.isWeakSignal
                )
              } label: {
                DecodedMessageRow(
                  text: formatted,
                  kind: kind,
                  snr: message.snr,
                  timeSec: message.timeSec,
                  freqHz: message.freqHz,
                  isWeak: message.isWeakSignal
                )
              }
              .buttonStyle(.plain)
              .listRowBackground(rowBackground(for: kind))
            }
          } header: {
            SlotSectionHeader(
              utc: filteredSlot.formattedSlotUtc,
              count: filteredSlot.messages.count,
              meanDt: filteredSlot.slot.meanTimeOffsetSec
            )
          }
        }
      } else if !isFt8 && !filteredTextSlots.isEmpty {
        ForEach(filteredTextSlots, id: \.slotUtcMillis) { filteredSlot in
          Section {
            ForEach(Array(filteredSlot.items.enumerated()), id: \.offset) { _, item in
              let kind = DecodeMath.shared.classifyTextItem(item: item, ownCallsign: callsign)
              Button {
                inspected = InspectedMessage(
                  text: item.text,
                  slotUtc: filteredSlot.formattedSlotUtc,
                  from: item.callsignFrom,
                  to: item.callsignTo,
                  grid: "",
                  snr: DecodeMath.shared.formatSnr(snr: item.snr),
                  dt: DecodeMath.shared.formatDt(timeSec: item.timeSec),
                  freq: DecodeMath.shared.formatFreqHz(freqHz: item.freqHz),
                  isWeak: false
                )
              } label: {
                DecodedMessageRow(
                  text: item.text,
                  kind: kind,
                  snr: item.snr,
                  timeSec: item.timeSec,
                  freqHz: item.freqHz,
                  isWeak: false
                )
              }
              .buttonStyle(.plain)
              .listRowBackground(rowBackground(for: kind))
            }
          } header: {
            SlotSectionHeader(
              utc: filteredSlot.formattedSlotUtc,
              count: filteredSlot.items.count,
              meanDt: .nan
            )
          }
        }
      } else if hasAnyResults && !hasFilteredResults {
        FilteredEmptyPanel(
          filter: activeFilter,
          ownCallsignBlank: callsign.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        ) {
          decodeFilterRaw = "ALL"
          searchQuery = ""
        }
      } else {
        ReceptionEmptyPanel(
          state: state,
          receptionState: receptionState,
          activeMode: activeMode,
          openDevice: openDevice
        )
      }

      if state.connection != .connected && hasAnyResults {
        Section {
          Button("Go to Device", action: openDevice)
        }
      }
    }
    .scrollDismissesKeyboard(.interactively)
    .navigationTitle("Decode")
    .toolbar {
      if hasAnyResults {
        ToolbarItem(placement: .navigationBarTrailing) {
          Button {
            reception.clearHistory()
          } label: {
            Image(systemName: "trash")
          }
          .accessibilityLabel("Clear decoded list")
        }
      }
    }
    .sheet(item: $inspected) { detail in
      MessageDetailSheet(detail: detail)
    }
  }

  private func modeCycleText(_ mode: ReceptionModeDescriptor) -> LocalizedStringKey {
    if mode.hasFixedPeriod {
      return "\(mode.formattedPeriodSeconds) s cycle"
    }
    if mode.resultKind == .image {
      return "Image mode"
    }
    return ""
  }

  private func filterLabel(_ baseKey: String, count: Int) -> String {
    let localizedBase = NSLocalizedString(baseKey, comment: "")
    return count > 0 ? "\(localizedBase) (\(count))" : localizedBase
  }

  private func rowBackground(for kind: WaterfallMessageKind) -> Color? {
    switch kind {
    case .toMe: return Color.pink.opacity(0.14)
    case .cq: return Color.accentColor.opacity(0.08)
    default: return nil
    }
  }
}

private struct SlotSectionHeader: View {
  let utc: String
  let count: Int
  let meanDt: Float

  var body: some View {
    HStack {
      Text(utc)
        .font(.subheadline.monospaced().weight(.semibold))
        .foregroundStyle(Color.accentColor)
      Text("\(count) msg")
        .font(.caption)
        .foregroundStyle(.secondary)
      Spacer()
      if meanDt.isFinite {
        Text("Avg DT \(DecodeMath.shared.formatDt(timeSec: meanDt))")
          .font(.caption.monospacedDigit())
          .foregroundStyle(.secondary)
      }
    }
    .textCase(nil)
  }
}

private struct ModeProgressSection: View {
  let state: SessionState
  let receptionState: ReceptionState
  let activeMode: ReceptionModeDescriptor

  private var statusSymbol: String {
    switch receptionState.status {
    case .receiving: return "waveform"
    case .transmitting: return "antenna.radiowaves.left.and.right"
    case .muted: return "speaker.slash"
    case .silent: return "speaker.wave.1"
    case .waitingSlot, .clockJumped, .reconnecting, .connecting, .modelSwitching:
      return "clock.arrow.circlepath"
    default: return "exclamationmark.circle"
    }
  }

  private var statusColor: Color {
    switch receptionState.status {
    case .receiving: return .accentColor
    case .transmitting: return .red
    case .muted, .waitingSlot, .clockJumped, .reconnecting, .connecting, .modelSwitching:
      return .orange
    default: return .secondary
    }
  }

  var body: some View {
    let sync = receptionState.sync
    let isImage = activeMode.resultKind == .image
    let imageOutput = receptionState.activeImageOutput
    let progressValue = Double(isImage ? (imageOutput?.progress ?? 0) : sync.progress)
    let remainingSec = max(0, (Int(sync.remainingMillis) + 999) / 1000)

    Section("Reception") {
      VStack(alignment: .leading, spacing: 10) {
        ViewThatFits(in: .horizontal) {
          HStack {
            statusHeader(sync: sync, isImage: isImage)
            Spacer()
            utcLabel(sync: sync)
          }
          VStack(alignment: .leading, spacing: 4) {
            statusHeader(sync: sync, isImage: isImage)
            utcLabel(sync: sync)
          }
        }

        ProgressView(value: min(max(progressValue, 0.0), 1.0), total: 1.0)

        ViewThatFits(in: .horizontal) {
          HStack {
            timingText(sync: sync, isImage: isImage, imageOutput: imageOutput, remainingSec: remainingSec)
            Spacer()
            metricsSummary
          }
          VStack(alignment: .leading, spacing: 4) {
            timingText(sync: sync, isImage: isImage, imageOutput: imageOutput, remainingSec: remainingSec)
            metricsSummary
          }
        }

        if !isImage && receptionState.noDecodesAfterCompleteSlot {
          Text("Audio is receiving normally, but no valid \(activeMode.name) messages were decoded.")
            .font(.footnote)
            .foregroundStyle(.secondary)
        }
      }
      .padding(.vertical, 4)
    }
  }

  @ViewBuilder
  private func statusHeader(sync: SlotSyncState, isImage: Bool) -> some View {
    HStack(spacing: 6) {
      Image(systemName: statusSymbol)
        .foregroundStyle(statusColor)
        .accessibilityHidden(true)
      Text(receptionState.status.label)
        .font(.headline)
      if !isImage && sync.aligned && sync.hasFixedPeriod {
        let slotBadge: LocalizedStringKey = if receptionState.activeIsFt8 {
          sync.isEvenSlot ? "00/30s" : "15/45s"
        } else {
          sync.isEvenSlot ? "Even" : "Odd"
        }
        TagBadge(
          text: slotBadge,
          foreground: .secondary,
          background: Color(.secondarySystemFill)
        )
      }
    }
  }

  private func utcLabel(sync: SlotSyncState) -> some View {
    Text("UTC \(sync.formattedUtc)")
      .font(.subheadline.monospacedDigit())
      .foregroundStyle(.secondary)
  }

  @ViewBuilder
  private func timingText(
    sync: SlotSyncState,
    isImage: Bool,
    imageOutput: ModeOutputImageOutput?,
    remainingSec: Int
  ) -> some View {
    Group {
      if isImage {
        if let imageOutput, imageOutput.hasImage {
          if imageOutput.complete {
            Text("Image complete")
          } else {
            Text("Receiving \(Int(imageOutput.completedLines)) / \(Int(max(imageOutput.totalLines, imageOutput.completedLines))) lines")
          }
        } else {
          Text("Waiting for image sync")
        }
      } else if receptionState.isDecoding {
        Text("Decoding slot…")
      } else if sync.aligned && sync.hasFixedPeriod {
        let elapsed = DecodeMath.shared.formatElapsedSeconds(
          elapsedMillis: sync.elapsedMillis,
          periodMillis: sync.periodMillis
        )
        let period = DecodeMath.shared.formatPeriodSeconds(periodMillis: sync.periodMillis)
        Text("\(elapsed) / \(period) s")
      } else if sync.hasFixedPeriod {
        Text("Next slot in \(remainingSec) s")
      } else {
        Text("Listening for \(activeMode.name) signals.")
      }
    }
    .font(.subheadline)
    .foregroundStyle(.secondary)
  }

  private var metricsSummary: some View {
    HStack(spacing: 10) {
      if activeMode.supportsTransmit {
        Text("TX \(Int(receptionState.txFreqHz)) Hz")
          .font(.caption.monospacedDigit().weight(.medium))
          .foregroundStyle(Color.accentColor)
      }
      let clipping = receptionState.audioLevel?.status == .clipping
      if let phonePeak = receptionState.audioPeakDbfs {
        Text("RX peak \(phonePeak.doubleValue, specifier: "%.1f") dBFS")
          .font(.caption.monospacedDigit())
          .foregroundStyle(clipping ? .red : .secondary)
      } else if let adcPeak = state.snapshot?.status.meters.rxPeakDb10 {
        Text("RX peak \(adcPeak.doubleValue / 10, specifier: "%.1f") dBFS")
          .font(.caption.monospacedDigit())
          .foregroundStyle(.secondary)
      } else {
        Text("RX peak unavailable")
          .font(.caption)
          .foregroundStyle(.secondary)
      }
    }
  }
}

private struct InterruptionSection: View {
  let interruption: SlotInterruption

  private var description: LocalizedStringKey {
    switch interruption.reason {
    case .disconnected:
      return "Audio disconnected. Incomplete slot discarded; earlier results kept."
    case .audioDropout:
      return "Audio stream gap detected. Incomplete slot discarded."
    case .clockJump:
      return "UTC clock jump detected. Re-aligning slot timing."
    case .modelChanged:
      return "Radio preset changed. Separated old and new audio samples."
    case .backgrounded:
      return "Reception paused while in background. Earlier results kept."
    default:
      return "Audio stream gap detected. Incomplete slot discarded."
    }
  }

  var body: some View {
    Section {
      VStack(alignment: .leading, spacing: 4) {
        Label {
          Text(description).font(.subheadline)
        } icon: {
          Image(systemName: "exclamationmark.triangle.fill")
            .foregroundStyle(.orange)
        }
        Text("UTC \(interruption.formattedTimeRange)")
          .font(.caption.monospacedDigit())
          .foregroundStyle(.secondary)
      }
      .padding(.vertical, 2)
    }
  }
}

private struct DecodedMessageRow: View {
  let text: String
  let kind: WaterfallMessageKind
  let snr: Int32
  let timeSec: Float
  let freqHz: Float
  let isWeak: Bool

  private var snrColor: Color {
    switch DecodeMath.shared.classifySnr(snr: snr) {
    case .strong, .good: return .accentColor
    case .weak: return .orange
    default: return .secondary
    }
  }

  var body: some View {
    let driftWarn = DecodeMath.shared.isClockDriftWarning(timeSec: timeSec)
    VStack(alignment: .leading, spacing: 6) {
      ViewThatFits(in: .horizontal) {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
          messageText
          Spacer(minLength: 4)
          badges
        }
        VStack(alignment: .leading, spacing: 4) {
          messageText
          badges
        }
      }

      ViewThatFits(in: .horizontal) {
        HStack(spacing: 12) {
          metricItems(driftWarn: driftWarn)
        }
        VStack(alignment: .leading, spacing: 2) {
          metricItems(driftWarn: driftWarn)
        }
      }
      .font(.caption.monospacedDigit())
    }
    .padding(.vertical, 2)
    .contentShape(Rectangle())
    .accessibilityElement(children: .combine)
  }

  private var messageText: some View {
    Text(text)
      .font(.body.monospaced().weight(kind == .normal ? .regular : .semibold))
      .foregroundStyle(.primary)
  }

  @ViewBuilder
  private var badges: some View {
    HStack(spacing: 6) {
      if kind == .toMe {
        TagBadge(text: "Mine", foreground: .white, background: .pink)
      } else if kind == .cq {
        TagBadge(text: "CQ", foreground: .accentColor, background: Color.accentColor.opacity(0.15))
      }
      if isWeak {
        TagBadge(text: "Weak", foreground: .secondary, background: Color(.secondarySystemFill))
      }
    }
  }

  @ViewBuilder
  private func metricItems(driftWarn: Bool) -> some View {
    Text(DecodeMath.shared.formatSnr(snr: snr))
      .fontWeight(.medium)
      .foregroundStyle(snrColor)
    if timeSec.isFinite {
      Text(DecodeMath.shared.formatDt(timeSec: timeSec))
        .foregroundStyle(driftWarn ? .red : .secondary)
    }
    if freqHz.isFinite && freqHz > 0 {
      Text(DecodeMath.shared.formatFreqHz(freqHz: freqHz))
        .foregroundStyle(.secondary)
    }
    if driftWarn {
      Text("Clock offset")
        .foregroundStyle(.red)
    }
  }
}

private struct TagBadge: View {
  let text: LocalizedStringKey
  let foreground: Color
  let background: Color

  var body: some View {
    Text(text)
      .font(.caption2.weight(.semibold))
      .foregroundStyle(foreground)
      .padding(.horizontal, 6)
      .padding(.vertical, 2)
      .background(background, in: RoundedRectangle(cornerRadius: 5, style: .continuous))
  }
}

private struct ImageModeResultSection: View {
  let imageOutput: ModeOutputImageOutput

  var body: some View {
    let w = Int(imageOutput.width)
    let h = Int(imageOutput.height)
    let aspect = (w > 0 && h > 0) ? min(max(CGFloat(w) / CGFloat(h), 0.5), 2.5) : 4.0 / 3.0

    Section {
      VStack(alignment: .leading, spacing: 12) {
        HStack {
          if imageOutput.complete {
            Text("Image complete").font(.headline)
          } else {
            Text("Receiving \(Int(imageOutput.completedLines)) / \(Int(max(imageOutput.totalLines, imageOutput.completedLines))) lines")
              .font(.headline)
          }
          Spacer()
          Text("\(w) × \(h)")
            .font(.caption.monospacedDigit())
            .foregroundStyle(.secondary)
        }

        if let cgImage = makeCgImage(imageOutput) {
          Image(decorative: cgImage, scale: 1.0)
            .resizable()
            .scaledToFit()
            .frame(maxWidth: .infinity)
            .aspectRatio(aspect, contentMode: .fit)
            .background(Color.black)
            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        } else {
          Canvas { context, size in
            context.fill(
              Path(CGRect(origin: .zero, size: size)),
              with: .color(Color(.secondarySystemFill))
            )
            let filledHeight = size.height * CGFloat(min(max(imageOutput.progress, 0), 1))
            if filledHeight > 0 {
              context.fill(
                Path(CGRect(x: 0, y: 0, width: size.width, height: filledHeight)),
                with: .color(Color.accentColor.opacity(0.22))
              )
              if !imageOutput.complete && filledHeight < size.height {
                var line = Path()
                line.move(to: CGPoint(x: 0, y: filledHeight))
                line.addLine(to: CGPoint(x: size.width, y: filledHeight))
                context.stroke(line, with: .color(.accentColor), lineWidth: 2)
              }
            }
          }
          .aspectRatio(aspect, contentMode: .fit)
          .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
      }
      .padding(.vertical, 4)
    }
  }

  private func makeCgImage(_ output: ModeOutputImageOutput) -> CGImage? {
    guard let pixels = output.pixelsArgb else { return nil }
    let width = Int(output.width)
    let height = Int(output.height)
    guard width > 0, height > 0, Int(pixels.size) >= width * height else { return nil }
    var rgba = [UInt8](repeating: 255, count: width * height * 4)
    for idx in 0..<(width * height) {
      let argb = UInt32(bitPattern: pixels.get(index: Int32(idx)))
      let base = idx * 4
      rgba[base] = UInt8((argb >> 16) & 0xFF)
      rgba[base + 1] = UInt8((argb >> 8) & 0xFF)
      rgba[base + 2] = UInt8(argb & 0xFF)
      rgba[base + 3] = UInt8((argb >> 24) & 0xFF)
    }
    let data = Data(rgba)
    guard let provider = CGDataProvider(data: data as CFData) else { return nil }
    return CGImage(
      width: width,
      height: height,
      bitsPerComponent: 8,
      bitsPerPixel: 32,
      bytesPerRow: width * 4,
      space: CGColorSpaceCreateDeviceRGB(),
      bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
      provider: provider,
      decode: nil,
      shouldInterpolate: true,
      intent: .defaultIntent
    )
  }
}

private struct FilteredEmptyPanel: View {
  let filter: DecodeMessageFilter
  let ownCallsignBlank: Bool
  let onShowAll: () -> Void

  var body: some View {
    VStack(spacing: 12) {
      Image(systemName: "line.3.horizontal.decrease.circle")
        .font(.largeTitle)
        .foregroundStyle(.secondary)
        .accessibilityHidden(true)
      Text("No matching messages")
        .font(.title3.bold())
      if filter == .toMe && ownCallsignBlank {
        Text("Set your call sign in Settings to filter messages for your station.")
          .foregroundStyle(.secondary)
      } else {
        Text("Decoded messages are hidden by the current filter.")
          .foregroundStyle(.secondary)
      }
      Button("Show all", action: onShowAll)
        .buttonStyle(.bordered)
    }
    .multilineTextAlignment(.center)
    .padding(.vertical, 24)
    .frame(maxWidth: .infinity)
    .listRowBackground(Color.clear)
  }
}

private struct ReceptionEmptyPanel: View {
  let state: SessionState
  let receptionState: ReceptionState
  let activeMode: ReceptionModeDescriptor
  let openDevice: () -> Void

  private var online: Bool { state.connection == .connected }

  private var headline: LocalizedStringKey {
    if !receptionState.active {
      return online ? state.audioLabel : state.connection.label
    }
    return receptionState.status.label
  }

  private var help: LocalizedStringKey {
    if !online {
      if state.occupied { return "Disconnect the other client from USB, then try again." }
      if state.connection == .retrying {
        return "Audio stream interrupted. Reconnecting and waiting for a fresh slot."
      }
      return "Connect to USB to receive audio from the radio."
    }
    if receptionState.status == .muted || state.reception == .muted {
      return "RX audio is muted on USB."
    }
    if receptionState.status == .silent || state.reception == .silent {
      return "Check the audio cable from the radio to USB. Check the radio output level, RX mute and gain."
    }
    switch receptionState.status {
    case .clockJumped:
      return "UTC clock jumped. Incomplete slot discarded; re-aligning to the next boundary."
    case .modelSwitching:
      return "Applying preset…"
    case .waitingSlot:
      return "Waiting for the next UTC boundary so a complete slot can be decoded."
    case .reconnecting:
      return "Audio stream interrupted. Reconnecting and waiting for a fresh slot."
    case .dspUnavailable:
      return "FT8 signal processor failed to initialize on this device."
    default:
      if activeMode.resultKind == .image {
        return "Listening for sync header. Incoming lines will appear progressively."
      }
      if receptionState.activeIsFt8 {
        return "Aligned to UTC slots and listening for FT8 signals."
      }
      return "Listening for \(activeMode.name) signals."
    }
  }

  var body: some View {
    VStack(spacing: 12) {
      Image(systemName: activeMode.resultKind == .image ? "photo" : "text.bubble")
        .font(.largeTitle)
        .foregroundStyle(.tint)
        .accessibilityHidden(true)
      Text(headline).font(.title2.bold())
      Text(help).foregroundStyle(.secondary)
      if !online {
        Button("Go to Device", action: openDevice)
          .buttonStyle(.borderedProminent)
          .controlSize(.large)
      }
    }
    .multilineTextAlignment(.center)
    .padding(.vertical, 24)
    .frame(maxWidth: .infinity)
    .listRowBackground(Color.clear)
  }
}

private struct MessageDetailSheet: View {
  let detail: InspectedMessage
  @Environment(\.dismiss) private var dismiss
  @State private var copied = false

  var body: some View {
    NavigationStack {
      Form {
        Section {
          Text(detail.text)
            .font(.headline.monospaced())
            .textSelection(.enabled)
        }
        Section {
          LabeledContent("Slot UTC", value: detail.slotUtc)
          if !detail.from.isEmpty { LabeledContent("From", value: detail.from) }
          if !detail.to.isEmpty { LabeledContent("To", value: detail.to) }
          if !detail.grid.isEmpty { LabeledContent("Grid", value: detail.grid) }
          LabeledContent("SNR", value: detail.snr)
          if detail.dt != "--" { LabeledContent("Time offset", value: detail.dt) }
          if detail.freq != "--" { LabeledContent("Audio frequency", value: detail.freq) }
        }
        Section {
          Button {
            UIPasteboard.general.string = detail.text
            copied = true
          } label: {
            Label(copied ? "Copied to clipboard" : "Copy message", systemImage: copied ? "checkmark" : "doc.on.doc")
          }
        }
      }
      .navigationTitle("Message details")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .confirmationAction) {
          Button("Done") { dismiss() }
        }
      }
    }
  }
}
