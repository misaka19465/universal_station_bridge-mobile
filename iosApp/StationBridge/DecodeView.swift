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
@preconcurrency import Shared
import SwiftUI
import UIKit

private struct InspectedMessage: Identifiable {
  let id = UUID()
  let text: String
  let utc: String
  let from: String
  let to: String
  let dxcc: String
  let grid: String
  let snr: String
  let dt: String
  let freq: String
}

private enum DecodeListItem: Identifiable {
  case divider(id: String, utc: String, count: Int)
  case ft8(id: String, utc: String, slot: Int64, message: Ft8Message, formatted: String)
  case text(id: String, utc: String, item: TextDecodeItem)

  var id: String {
    switch self {
    case .divider(let id, _, _), .ft8(let id, _, _, _, _), .text(let id, _, _):
      return id
    }
  }
}

struct DecodeView: View {
  let state: SessionState
  let receptionState: ReceptionState
  let reception: ReceptionSession
  let rig: RigFrequencyState
  let selectFrequency: (Int64) -> Void
  let openDevice: () -> Void

  @Environment(\.colorScheme) private var scheme
  @AppStorage("decodeColors") private var decodeColors = ""
  @State private var workedIndex: QsoWorkedIndex?
  @State private var logObservation: Shared.Subscription?
  @AppStorage("callsign") private var callsign = ""
  @AppStorage("decodeFilter") private var decodeFilterRaw = "ALL"
  @AppStorage("decodeSortOrder") private var decodeSortOrderRaw = "NEWEST_FIRST"
  @AppStorage("showDxcc") private var showDxcc = true
  @AppStorage("showWeakPrefix") private var showWeakPrefix = false
  @State private var searchQuery = ""
  @State private var searchOpen = false
  @State private var inspected: InspectedMessage?
  @State private var showFrequencies = false

  private var activeMode: ReceptionModeDescriptor { receptionState.activeMode }
  private var isTextMode: Bool { activeMode.resultKind == .textMessages }
  private var isFt8: Bool { receptionState.activeIsFt8 }
  private var canChooseFrequency: Bool {
    isFt8 && state.connection == .connected && !state.transmitting && rig.canSelectFrequency
  }
  private var activeFilter: DecodeMessageFilter {
    DecodeMath.shared.parseMessageFilter(name: decodeFilterRaw)
  }
  private var sortOrder: DecodeSortOrder {
    DecodeMath.shared.parseSortOrder(name: decodeSortOrderRaw)
  }

  var body: some View {
    Group {
      if activeMode.resultKind == .none {
        VStack(spacing: 10) {
          Image(systemName: "info.circle")
            .font(.largeTitle)
            .foregroundStyle(.tertiary)
            .accessibilityHidden(true)
          Text("Please select a mode first")
            .font(.headline)
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
        }
        .padding(.horizontal, 32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .overlay(alignment: .topLeading) {
          modeSelector
            .padding(.leading, 16)
            .padding(.top, 10)
        }
      } else {
        decodeContent
      }
    }
    .background(Color(.systemGroupedBackground).ignoresSafeArea(edges: .top))
    .toolbar(.hidden, for: .navigationBar)
    .task {
      guard let session = try? await IosLogbook.shared.loadSession(), !Task.isCancelled else { return }
      logObservation = session.observe { workedIndex = $0.workedIndex }
    }
    .onDisappear {
      logObservation?.cancel()
      logObservation = nil
    }
  }

  private var decodeContent: some View {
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

    let highlighter = DecodeHighlighter(
      colors: DecodeColors(encoded: decodeColors), dark: scheme == .dark, ownCallsign: callsign,
      worked: workedIndex, rig: rig, mode: activeMode.id.id
    )
    let flatItems = buildFlatItems()
    let hasAnyResults = receptionState.activeModeHasResults
    let hasFilteredResults = isTextMode ? !flatItems.isEmpty : (receptionState.activeImageOutput?.hasImage == true)
    let showSearchAction = isTextMode && (hasAnyResults || !searchQuery.isEmpty)

    return VStack(spacing: 0) {
      topBar(showSearchAction: showSearchAction, canClear: hasAnyResults)

      if receptionState.active && state.connection == .connected {
        CycleTelemetryBar(
          state: state,
          receptionState: receptionState,
          activeMode: activeMode
        )
      }

      if isTextMode && (hasAnyResults || activeFilter != .all || !searchQuery.isEmpty) {
        DecodeFilterBar(
          selected: Binding(get: { activeFilter }, set: { decodeFilterRaw = filterName($0) }),
          counts: counts,
          query: $searchQuery,
          searchVisible: searchOpen || !searchQuery.isEmpty
        )
      }

      if isFt8 && state.connection == .connected {
        FrequencyNotice(notice: receptionState.dialNotice(rig: rig))
      }

      if !isTextMode {
        if let imageOutput = receptionState.activeImageOutput, imageOutput.hasImage {
          ScrollView {
            VStack(spacing: 12) {
              ImageModeResultCard(imageOutput: imageOutput)
              if state.connection != .connected {
                Button("Go to Device", action: openDevice)
                  .buttonStyle(.borderedProminent)
                  .frame(maxWidth: .infinity)
              }
            }
            .padding(16)
          }
        } else {
          ReceptionEmptyState(
            state: state,
            receptionState: receptionState,
            activeMode: activeMode,
            openDevice: openDevice
          )
        }
      } else if !flatItems.isEmpty {
        ScrollView {
          LazyVStack(spacing: 0) {
            ForEach(flatItems) { entry in
              switch entry {
              case .divider(_, let utc, let count):
                TimeGroupDivider(utc: utc, count: count)
              case .ft8(_, let utc, let slot, let message, let formatted):
                let highlight = highlighter.ft8(message: message, slotUtcMillis: slot, reception: reception)
                let dxccDisplay = showDxcc ? highlight.entity?.localizedName : nil
                Button {
                  inspected = InspectedMessage(
                    text: formatted,
                    utc: utc,
                    from: reception.resolveSenderCallsign(message: message),
                    to: message.isCq
                      ? message.callsignTo
                      : [message.plainCallsignTo, message.plainDxCallTo2]
                        .filter { !$0.isEmpty }
                        .joined(separator: " / "),
                    dxcc: highlight.entity?.detailLabel ?? "",
                    grid: message.maidenGrid,
                    snr: DecodeMath.shared.formatSnr(snr: message.snr),
                    dt: DecodeMath.shared.formatDt(timeSec: message.timeSec),
                    freq: DecodeMath.shared.formatFreqHz(freqHz: message.freqHz)
                  )
                } label: {
                  DecodeMessageRow(
                    text: formatted,
                    highlight: highlight,
                    snr: message.snr,
                    timeSec: message.timeSec,
                    freqHz: message.freqHz,
                    dxcc: dxccDisplay
                  )
                }
                .buttonStyle(.plain)
              case .text(_, let utc, let item):
                Button {
                  inspected = InspectedMessage(
                    text: item.text,
                    utc: utc,
                    from: item.callsignFrom,
                    to: item.callsignTo,
                    dxcc: "",
                    grid: "",
                    snr: DecodeMath.shared.formatSnr(snr: item.snr),
                    dt: DecodeMath.shared.formatDt(timeSec: item.timeSec),
                    freq: DecodeMath.shared.formatFreqHz(freqHz: item.freqHz)
                  )
                } label: {
                  DecodeMessageRow(
                    text: item.text,
                    highlight: highlighter.text(item: item),
                    snr: item.snr,
                    timeSec: item.timeSec,
                    freqHz: item.freqHz,
                    dxcc: nil
                  )
                }
                .buttonStyle(.plain)
              }
            }

            if state.connection != .connected {
              Button("Go to Device", action: openDevice)
                .buttonStyle(.borderedProminent)
                .padding(.horizontal, 16)
                .padding(.top, 12)
            }
          }
          .padding(.vertical, 4)
        }
        .scrollDismissesKeyboard(.interactively)
      } else if hasAnyResults && !hasFilteredResults {
        FilteredEmptyState(
          filter: activeFilter,
          ownCallsignBlank: callsign.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        ) {
          decodeFilterRaw = "ALL"
          searchQuery = ""
          searchOpen = false
        }
      } else {
        ReceptionEmptyState(
          state: state,
          receptionState: receptionState,
          activeMode: activeMode,
          openDevice: openDevice
        )
      }
    }
    .sheet(item: $inspected) { detail in
      MessageDetailSheet(detail: detail)
    }
    .sheet(isPresented: $showFrequencies) {
      FrequencyPicker(rig: rig) { hz in
        showFrequencies = false
        if canChooseFrequency && !rig.isCurrentFrequency(freqHz: hz) { selectFrequency(hz) }
      }
      .presentationDetents([.large])
      .presentationDragIndicator(.visible)
    }
    .onChange(of: canChooseFrequency) { if !$0 { showFrequencies = false } }
    .onChange(of: rig.modelId) { _ in showFrequencies = false }
  }

  private func buildFlatItems() -> [DecodeListItem] {
    var result: [DecodeListItem] = []
    if isFt8 {
      let slots = DecodeMath.shared.filterFt8Slots(
        slots: receptionState.activeFt8Slots,
        filter: activeFilter,
        query: searchQuery,
        ownCallsign: callsign,
        sortOrder: sortOrder,
        showWeakPrefix: showWeakPrefix,
        reception: reception,
        resolveDxccLabel: showDxcc ? { $0.localizedName } : nil
      )
      for group in slots {
        result.append(.divider(id: "div_ft8_\(group.sequenceId)", utc: group.formattedSlotUtc, count: group.messages.count))
        for (idx, msg) in group.messages.enumerated() {
          let formatted = reception.formatMessage(message: msg, showWeakPrefix: showWeakPrefix)
          result.append(.ft8(id: "ft8_\(group.sequenceId)_\(idx)", utc: group.formattedSlotUtc,
                             slot: group.slotUtcMillis, message: msg, formatted: formatted))
        }
      }
    } else if isTextMode {
      let groups = DecodeMath.shared.filterTextItems(
        items: receptionState.activeTextItems,
        filter: activeFilter,
        query: searchQuery,
        ownCallsign: callsign,
        sortOrder: sortOrder
      )
      for group in groups {
        result.append(.divider(id: "div_txt_\(group.slotUtcMillis)", utc: group.formattedSlotUtc, count: group.items.count))
        for (idx, item) in group.items.enumerated() {
          result.append(.text(id: "txt_\(group.slotUtcMillis)_\(idx)", utc: group.formattedSlotUtc, item: item))
        }
      }
    }
    return result
  }

  private func filterName(_ filter: DecodeMessageFilter) -> String {
    switch filter {
    case .cq: return "CQ"
    case .toMe: return "TO_ME"
    default: return "ALL"
    }
  }

  private var abnormalStatusLabel: LocalizedStringKey? {
    guard state.connection == .connected else { return nil }
    if receptionState.status == .transmitting { return "Transmitting" }
    if receptionState.status == .muted || state.reception == .muted { return "RX muted" }
    if receptionState.status == .silent || state.reception == .silent { return "Receiving · Silent" }
    if receptionState.status == .reconnecting { return "Reconnecting…" }
    if receptionState.status == .modelSwitching { return "Applying preset…" }
    if receptionState.status == .dspUnavailable { return "Decoder unavailable" }
    return nil
  }

  private func modeName(_ mode: ReceptionModeDescriptor) -> String {
    mode.resultKind == .none ? String(localized: "None") : mode.name
  }

  private var clock: some View {
    Text("\(receptionState.sync.formattedUtc) UTC")
      .font(.caption.monospacedDigit())
      .foregroundStyle(.secondary)
      .lineLimit(1)
  }

  private var modeSelector: some View {
    let activeName = modeName(activeMode)
    return Menu {
      ForEach(receptionState.availableModes, id: \.id.id) { mode in
        let selected = mode.id.id == activeMode.id.id
        let name = modeName(mode)
        Button {
          if !selected {
            reception.selectModeById(modeId: mode.id.id)
          }
        } label: {
          if selected {
            Label(name, systemImage: "checkmark")
          } else {
            Text(name)
          }
        }
      }
    } label: {
      VStack(alignment: .leading, spacing: 2) {
        HStack(spacing: 4) {
          Text(activeName)
            .font(.title3.weight(.semibold))
            .foregroundStyle(.primary)
          Image(systemName: "chevron.down")
            .font(.caption.weight(.semibold))
            .foregroundStyle(.secondary)
        }
        if isFt8 { clock }
      }
      .frame(minHeight: 44)
      .contentShape(Rectangle())
    }
    .accessibilityLabel("Mode")
    .accessibilityValue(activeName)
  }

  @ViewBuilder
  private var modeAccessory: some View {
    if isFt8 {
      FrequencyButton(rig: rig, enabled: canChooseFrequency) { showFrequencies = true }
    } else {
      clock
    }
  }

  private func topBar(showSearchAction: Bool, canClear: Bool) -> some View {
    HStack(spacing: 8) {
      VStack(alignment: .leading, spacing: 2) {
        ViewThatFits(in: .horizontal) {
          HStack(alignment: isFt8 ? .top : .center, spacing: 12) {
            modeSelector
            modeAccessory
          }
          VStack(alignment: .leading, spacing: 2) {
            modeSelector
            modeAccessory
          }
        }

        if let statusText = abnormalStatusLabel {
          let dotColor: Color = receptionState.status == .transmitting ? .red : .secondary
          HStack(spacing: 4) {
            Circle()
              .fill(dotColor)
              .frame(width: 6, height: 6)
            Text(statusText)
              .font(.caption2.weight(.medium))
              .foregroundStyle(dotColor)
          }
        }
      }

      Spacer(minLength: 4)

      HStack(spacing: 0) {
        if showSearchAction {
          Button {
            if searchOpen && !searchQuery.isEmpty {
              searchQuery = ""
              searchOpen = false
            } else {
              searchOpen.toggle()
            }
          } label: {
            Image(systemName: "magnifyingglass")
              .foregroundStyle(searchOpen || !searchQuery.isEmpty ? Color.accentColor : .secondary)
              .frame(minWidth: 44, minHeight: 44)
              .contentShape(Rectangle())
          }
          .accessibilityLabel("Search messages")
        }

        if canClear {
          Button {
            reception.clearHistory()
          } label: {
            Image(systemName: "trash")
              .foregroundStyle(.secondary)
              .frame(minWidth: 44, minHeight: 44)
              .contentShape(Rectangle())
          }
          .accessibilityLabel("Clear decoded list")
        }
      }
      .font(.body.weight(.medium))
    }
    .padding(.horizontal, 16)
    .padding(.top, 10)
    .padding(.bottom, 6)
  }
}

private struct CycleTelemetryBar: View {
  let state: SessionState
  let receptionState: ReceptionState
  let activeMode: ReceptionModeDescriptor

  var body: some View {
    let sync = receptionState.sync
    let isImage = activeMode.resultKind == .image
    let imageOutput = receptionState.activeImageOutput
    let progress = Double(min(max(isImage ? (imageOutput?.progress ?? 0) : sync.progress, 0), 1))
    let showCycle = !isImage && sync.hasFixedPeriod
    let effectiveLevel: AudioInputLevel? = receptionState.audioLevel ?? state.snapshot?.status.meters.rxPeakDb10.map {
      SpectrumMath.shared.levelFromPeakDbfs(peakDbfs: Float($0.doubleValue / 10.0))
    }

    let cycle = HStack(spacing: 8) {
      if showCycle {
        let parityLabel: LocalizedStringKey = if receptionState.activeIsFt8 {
          sync.isEvenSlot ? "00/30" : "15/45"
        } else {
          sync.isEvenSlot ? "Even" : "Odd"
        }
        Text(parityLabel)
          .font(.caption.monospaced().weight(.semibold))
          .padding(.horizontal, 8)
          .padding(.vertical, 2)
          .foregroundStyle(.primary)
          .background(Color(.secondarySystemFill), in: Capsule())
      }

      ProgressView(value: progress)
        .progressViewStyle(.linear)
        .tint(showCycle && !sync.isEvenSlot ? Color.secondary : .accentColor)
        .frame(minWidth: 44, idealWidth: 44)
      if showCycle {
        Text("\(Int(DecodeMath.shared.remainingSeconds(remainingMillis: sync.remainingMillis))) s")
      } else if let imageOutput, imageOutput.hasImage {
        Text("\(Int(imageOutput.completedLines))/\(Int(max(imageOutput.totalLines, imageOutput.completedLines)))")
      }
    }
    .font(.caption.monospacedDigit())

    let meter = RxLevelMeter(level: effectiveLevel)
    VStack(spacing: 0) {
      Group {
        if showCycle || isImage {
          ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
              cycle
              meter
            }
            VStack(alignment: .trailing, spacing: 4) {
              cycle
              meter
            }
          }
        } else {
          meter.frame(maxWidth: .infinity, alignment: .trailing)
        }
      }
      .lineLimit(1)
      .foregroundStyle(.secondary)
      .padding(.horizontal, 16)
      .padding(.vertical, 6)

      Divider()
    }
  }
}

private struct RxLevelMeter: View {
  let level: AudioInputLevel?

  var body: some View {
    let effective = level ?? SpectrumMath.shared.silentLevel
    let color = levelColor(effective.status)
    let barWidth: CGFloat = 48

    HStack(spacing: 4) {
      Text("RX")
        .fontWeight(.semibold)

      ZStack(alignment: .leading) {
        Capsule()
          .fill(Color(.tertiarySystemFill))
        if effective.rmsFraction > 0 {
          Capsule()
            .fill(color)
            .frame(width: barWidth * CGFloat(effective.rmsFraction))
        }
        if effective.peakFraction > 0 {
          Rectangle()
            .fill(color)
            .frame(width: 2)
            .offset(x: max(0, barWidth * CGFloat(effective.peakFraction) - 2))
        }
      }
      .frame(width: barWidth, height: 7)
      .clipShape(Capsule())

      if level == nil || effective.peakDbfs <= SpectrumMath.shared.silentLevel.peakDbfs + 1 {
        Text(verbatim: "--")
      } else {
        Text("\(Int(effective.peakDbfs.rounded())) dB")
          .foregroundStyle(effective.status == .clipping ? Color.red : .secondary)
      }
    }
    .font(.caption2.monospacedDigit())
    .accessibilityElement(children: .combine)
  }

  private func levelColor(_ status: AudioLevelStatus) -> Color {
    switch status {
    case .low: return .secondary
    case .good: return .accentColor
    case .high: return .primary
    case .clipping: return .red
    default: return Color(.tertiaryLabel)
    }
  }
}

private struct DecodeFilterBar: View {
  @Binding var selected: DecodeMessageFilter
  let counts: DecodeFilterCounts
  @Binding var query: String
  let searchVisible: Bool

  var body: some View {
    VStack(spacing: 8) {
      Picker("Filter", selection: $selected) {
        filterLabel(String(localized: "All"), count: counts.all).tag(DecodeMessageFilter.all)
        filterLabel(String(localized: "CQ"), count: counts.cq).tag(DecodeMessageFilter.cq)
        filterLabel(String(localized: "Mine"), count: counts.toMe).tag(DecodeMessageFilter.toMe)
      }
      .pickerStyle(.segmented)
      .padding(.horizontal, 16)

      if searchVisible {
        HStack(spacing: 8) {
          Image(systemName: "magnifyingglass")
            .foregroundStyle(.secondary)
            .accessibilityHidden(true)
          TextField("Filter call sign, grid, or text", text: $query)
            .textInputAutocapitalization(.characters)
            .autocorrectionDisabled()
          if !query.isEmpty {
            Button {
              query = ""
            } label: {
              Image(systemName: "xmark.circle.fill")
                .foregroundStyle(.secondary)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Clear filter")
          }
        }
        .padding(.leading, 12)
        .frame(minHeight: 44)
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .padding(.horizontal, 16)
      }
    }
    .padding(.top, 8)
    .padding(.bottom, 4)
  }

  private func filterLabel(_ label: String, count: Int32) -> Text {
    count > 0 ? Text("\(label) \(Int(count))") : Text(label)
  }
}

private struct TimeGroupDivider: View {
  @Environment(\.displayScale) private var displayScale
  let utc: String
  let count: Int

  var body: some View {
    HStack(spacing: 8) {
      Rectangle().fill(Color(.separator)).frame(height: 1 / displayScale)
      Text("\(utc) · \(count)")
        .font(.caption.monospacedDigit().weight(.semibold))
        .foregroundStyle(.secondary)
        .fixedSize()
        .accessibilityAddTraits(.isHeader)
      Rectangle().fill(Color(.separator)).frame(height: 1 / displayScale)
    }
    .padding(.horizontal, 16)
    .padding(.vertical, 4)
  }
}

private struct DecodeMessageRow: View {
  let text: String
  let highlight: DecodeHighlight
  let snr: Int32
  let timeSec: Float
  let freqHz: Float
  let dxcc: String?

  @ScaledMetric(relativeTo: .caption) private var metricWidth: CGFloat = 32

  private var spokenMessage: Text {
    let signal = DecodeMath.shared.formatSnr(snr: snr)
    let frequency = DecodeMath.shared.formatFreqHz(freqHz: freqHz)
    let offset = DecodeMath.shared.formatDt(timeSec: timeSec)
    if let dxcc, !dxcc.isEmpty {
      return Text("\(text), \(dxcc), SNR \(signal), audio frequency \(frequency), time offset \(offset)")
    }
    return Text("\(text), SNR \(signal), audio frequency \(frequency), time offset \(offset)")
  }

  var body: some View {
    let ink = highlight.textRgb.map { Color(decodeRgb: $0.int32Value) }
    let contentColor = ink ?? .primary
    let metricColor = ink ?? .secondary
    let fill = highlight.backgroundRgb.map { Color(decodeRgb: $0.int32Value) } ?? .clear
    let quality = DecodeMath.shared.classifySnr(snr: snr)
    let drift = DecodeMath.shared.isClockDriftWarning(timeSec: timeSec)
    let hasDxcc = dxcc?.isEmpty == false

    HStack(spacing: 8) {
      // NOTE: 主报文优先级高于次要 DXCC 实体名，确保窄屏或大动态字体下先压缩/省略 DXCC 而不截断呼号与信号报告。
      HStack(spacing: 0) {
        Text(text)
          .font(.footnote.monospaced())
          .fontWeight(highlight.bold ? .bold : .regular)
          .strikethrough(highlight.strike, color: contentColor)
          .foregroundStyle(contentColor)
          .truncationMode(.tail)
          .layoutPriority(2)

        if let marker = highlight.markerRgb {
          Circle()
            .fill(Color(decodeRgb: marker.int32Value))
            .frame(width: 8, height: 8)
            .padding(.leading, 4)
        }

        Spacer(minLength: hasDxcc ? 8 : 0)

        if let dxcc, !dxcc.isEmpty {
          Text(dxcc)
            .font(.caption)
            .foregroundStyle(metricColor)
            .truncationMode(.tail)
            .layoutPriority(1)
        }
      }
      .frame(maxWidth: .infinity, alignment: .leading)

      Text(DecodeMath.shared.formatCompactSnr(snr: snr))
        .foregroundStyle(quality == .strong || quality == .good ? contentColor : metricColor)
        .fontWeight(quality == .strong ? .bold : .medium)
        .fixedSize()
        .layoutPriority(2)

      Text(DecodeMath.shared.formatCompactFreq(freqHz: freqHz))
        .foregroundStyle(metricColor)
        .fixedSize()
        .frame(minWidth: metricWidth, alignment: .trailing)
        .layoutPriority(2)

      Text(DecodeMath.shared.formatCompactDt(timeSec: timeSec))
        .foregroundStyle(drift && highlight.backgroundRgb == nil ? Color.red : metricColor)
        .fontWeight(drift ? .bold : .regular)
        .fixedSize()
        .frame(minWidth: metricWidth, alignment: .trailing)
        .layoutPriority(2)
    }
    .font(.caption.monospaced())
    .lineLimit(1)
    .padding(.horizontal, 16)
    .padding(.vertical, 8)
    .frame(maxWidth: .infinity, minHeight: 44)
    .background(fill)
    .contentShape(Rectangle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(spokenMessage)
  }
}

private struct ImageModeResultCard: View {
  let imageOutput: ModeOutputImageOutput

  var body: some View {
    let w = Int(imageOutput.width)
    let h = Int(imageOutput.height)
    let aspect = (w > 0 && h > 0) ? min(max(CGFloat(w) / CGFloat(h), 0.5), 2.5) : 4.0 / 3.0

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
    .padding(16)
    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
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

private struct FilteredEmptyState: View {
  let filter: DecodeMessageFilter
  let ownCallsignBlank: Bool
  let onShowAll: () -> Void

  var body: some View {
    VStack(spacing: 10) {
      Text("No matching messages")
        .font(.headline)
        .foregroundStyle(.secondary)
      if filter == .toMe && ownCallsignBlank {
        Text("Set your call sign in Settings to filter messages for your station.")
          .font(.subheadline)
          .foregroundStyle(.secondary)
      } else {
        Text("Decoded messages are hidden by the current filter.")
          .font(.subheadline)
          .foregroundStyle(.secondary)
      }
      Button("Show all", action: onShowAll)
        .buttonStyle(.bordered)
        .padding(.top, 4)
    }
    .multilineTextAlignment(.center)
    .padding(32)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
  }
}

private struct ReceptionEmptyState: View {
  let state: SessionState
  let receptionState: ReceptionState
  let activeMode: ReceptionModeDescriptor
  let openDevice: () -> Void

  private var online: Bool { state.connection == .connected }

  private var title: LocalizedStringKey {
    if !online { return state.connection.label }
    if receptionState.status == .muted || state.reception == .muted { return "RX muted" }
    if receptionState.status == .silent || state.reception == .silent { return "Receiving · Silent" }
    if receptionState.status == .dspUnavailable { return "Decoder unavailable" }
    if receptionState.status == .modelSwitching { return "Applying preset…" }
    if receptionState.status == .transmitting { return "Transmitting" }
    if activeMode.resultKind == .image { return "Waiting for image sync" }
    if receptionState.activeIsFt8 { return "Listening for FT8" }
    return "Listening for \(activeMode.name)"
  }

  private var subtitle: LocalizedStringKey? {
    if !online {
      if let message = state.identityHelp { return message }
      return state.occupied
        ? "Disconnect the other client from USB, then try again."
        : "Connect to USB to receive audio from the radio."
    }
    if receptionState.status == .muted || state.reception == .muted {
      return "RX audio is muted on USB."
    }
    if receptionState.status == .silent || state.reception == .silent {
      return "Check the audio cable from the radio to USB. Check the radio output level, RX mute and gain."
    }
    if receptionState.status == .dspUnavailable {
      return "FT8 signal processor failed to initialize on this device."
    }
    if activeMode.resultKind == .image {
      return "Listening for sync header. Incoming lines will appear progressively."
    }
    return nil
  }

  var body: some View {
    VStack(spacing: 10) {
      Image(systemName: activeMode.resultKind == .image ? "photo" : "text.bubble")
        .font(.largeTitle)
        .foregroundStyle(.tertiary)
        .accessibilityHidden(true)
      Text(title)
        .font(.headline)
        .foregroundStyle(.secondary)
      if let subtitle {
        Text(subtitle)
          .font(.subheadline)
          .foregroundStyle(.secondary)
      }
      if !online {
        Button("Go to Device", action: openDevice)
          .buttonStyle(.borderedProminent)
          .padding(.top, 6)
      }
    }
    .multilineTextAlignment(.center)
    .padding(32)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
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
          LabeledContent("UTC", value: detail.utc)
          if !detail.from.isEmpty { LabeledContent("From", value: detail.from) }
          if !detail.to.isEmpty { LabeledContent("To", value: detail.to) }
          if !detail.dxcc.isEmpty { LabeledContent("DXCC", value: detail.dxcc) }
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
