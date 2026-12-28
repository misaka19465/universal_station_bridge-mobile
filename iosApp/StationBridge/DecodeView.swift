import CoreGraphics
import Foundation
import Shared
import SwiftUI
import UIKit

private struct DecodePalette {
  let accentEven: Color
  let accentEvenSoft: Color
  let accentOdd: Color
  let accentOddSoft: Color
  let toMeBg: Color
  let toMeBorder: Color
  let toMeText: Color
  let cqBg: Color
  let cqBorder: Color
  let levelGood: Color
  let levelLow: Color
  let levelWarn: Color
  let levelClip: Color
  let barEmpty: Color

  static func forScheme(_ scheme: ColorScheme) -> DecodePalette {
    if scheme == .dark {
      return DecodePalette(
        accentEven: Color(red: 1.0, green: 0xAF / 255.0, blue: 0x5E / 255.0),
        accentEvenSoft: Color(red: 1.0, green: 0xAF / 255.0, blue: 0x5E / 255.0).opacity(0.14),
        accentOdd: Color(red: 0x5C / 255.0, green: 0xD6 / 255.0, blue: 0xE8 / 255.0),
        accentOddSoft: Color(red: 0x5C / 255.0, green: 0xD6 / 255.0, blue: 0xE8 / 255.0).opacity(0.14),
        toMeBg: Color(red: 0x5C / 255.0, green: 0xD6 / 255.0, blue: 0xE8 / 255.0).opacity(0.11),
        toMeBorder: Color(red: 0x5C / 255.0, green: 0xD6 / 255.0, blue: 0xE8 / 255.0).opacity(0.30),
        toMeText: Color(red: 0x5C / 255.0, green: 0xD6 / 255.0, blue: 0xE8 / 255.0),
        cqBg: Color(.secondarySystemGroupedBackground),
        cqBorder: Color(.separator).opacity(0.45),
        levelGood: Color(red: 0x4A / 255.0, green: 0xDE / 255.0, blue: 0x80 / 255.0),
        levelLow: Color(red: 0x5C / 255.0, green: 0xD6 / 255.0, blue: 0xE8 / 255.0),
        levelWarn: Color(red: 0xFA / 255.0, green: 0xCC / 255.0, blue: 0x15 / 255.0),
        levelClip: Color(red: 0xEF / 255.0, green: 0x44 / 255.0, blue: 0x44 / 255.0),
        barEmpty: Color(red: 0x94 / 255.0, green: 0xA3 / 255.0, blue: 0xB8 / 255.0).opacity(0.18)
      )
    }
    return DecodePalette(
      accentEven: Color(red: 0xD9 / 255.0, green: 0x77 / 255.0, blue: 0x06 / 255.0),
      accentEvenSoft: Color(red: 0xD9 / 255.0, green: 0x77 / 255.0, blue: 0x06 / 255.0).opacity(0.12),
      accentOdd: Color(red: 0x0E / 255.0, green: 0x74 / 255.0, blue: 0x90 / 255.0),
      accentOddSoft: Color(red: 0x0E / 255.0, green: 0x74 / 255.0, blue: 0x90 / 255.0).opacity(0.10),
      toMeBg: Color(red: 0x0E / 255.0, green: 0x74 / 255.0, blue: 0x90 / 255.0).opacity(0.09),
      toMeBorder: Color(red: 0x0E / 255.0, green: 0x74 / 255.0, blue: 0x90 / 255.0).opacity(0.30),
      toMeText: Color(red: 0x0E / 255.0, green: 0x74 / 255.0, blue: 0x90 / 255.0),
      cqBg: Color(.secondarySystemGroupedBackground),
      cqBorder: Color(.separator).opacity(0.45),
      levelGood: Color(red: 0x16 / 255.0, green: 0xA3 / 255.0, blue: 0x4A / 255.0),
      levelLow: Color(red: 0x02 / 255.0, green: 0x84 / 255.0, blue: 0xC7 / 255.0),
      levelWarn: Color(red: 0xCA / 255.0, green: 0x8A / 255.0, blue: 0x04 / 255.0),
      levelClip: Color(red: 0xDC / 255.0, green: 0x26 / 255.0, blue: 0x26 / 255.0),
      barEmpty: Color(red: 0x0F / 255.0, green: 0x17 / 255.0, blue: 0x2A / 255.0).opacity(0.14)
    )
  }
}

private struct InspectedMessage: Identifiable {
  let id = UUID()
  let text: String
  let utc: String
  let from: String
  let to: String
  let grid: String
  let snr: String
  let dt: String
  let freq: String
}

private enum DecodeListItem: Identifiable {
  case divider(id: String, utc: String, count: Int)
  case ft8(id: String, utc: String, message: Ft8Message, formatted: String, kind: WaterfallMessageKind)
  case text(id: String, utc: String, item: TextDecodeItem, kind: WaterfallMessageKind)

  var id: String {
    switch self {
    case .divider(let id, _, _), .ft8(let id, _, _, _, _), .text(let id, _, _, _):
      return id
    }
  }
}

struct DecodeView: View {
  let state: SessionState
  let receptionState: ReceptionState
  let reception: ReceptionSession
  let openDevice: () -> Void

  @Environment(\.colorScheme) private var colorScheme
  @AppStorage("callsign") private var callsign = ""
  @AppStorage("decodeFilter") private var decodeFilterRaw = "ALL"
  @AppStorage("decodeSortOrder") private var decodeSortOrderRaw = "NEWEST_FIRST"
  @AppStorage("showWeakPrefix") private var showWeakPrefix = false
  @AppStorage("compactDecodeRows") private var compactMode = false
  @State private var searchQuery = ""
  @State private var searchOpen = false
  @State private var inspected: InspectedMessage?

  private var palette: DecodePalette { DecodePalette.forScheme(colorScheme) }
  private var activeMode: ReceptionModeDescriptor { receptionState.activeMode }
  private var isTextMode: Bool { activeMode.resultKind == .textMessages }
  private var isFt8: Bool { receptionState.activeIsFt8 }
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
            .foregroundStyle(.secondary.opacity(0.6))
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
          activeMode: activeMode,
          palette: palette
        )
      }

      if isTextMode && (hasAnyResults || activeFilter != .all || !searchQuery.isEmpty) {
        DecodeFilterBar(
          selected: activeFilter,
          counts: counts,
          query: $searchQuery,
          searchVisible: searchOpen || !searchQuery.isEmpty,
          palette: palette
        ) { chosen in
          decodeFilterRaw = filterName(chosen)
        }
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
                TimeGroupDivider(utc: utc, count: count, compact: compactMode)
              case .ft8(_, let utc, let message, let formatted, let kind):
                Button {
                  inspected = InspectedMessage(
                    text: formatted,
                    utc: utc,
                    from: message.plainCallsignFrom,
                    to: message.isCq
                      ? message.callsignTo
                      : [message.plainCallsignTo, message.plainDxCallTo2]
                        .filter { !$0.isEmpty }
                        .joined(separator: " / "),
                    grid: message.maidenGrid,
                    snr: DecodeMath.shared.formatSnr(snr: message.snr),
                    dt: DecodeMath.shared.formatDt(timeSec: message.timeSec),
                    freq: DecodeMath.shared.formatFreqHz(freqHz: message.freqHz)
                  )
                } label: {
                  DecodeMessageRow(
                    text: formatted,
                    kind: kind,
                    snr: message.snr,
                    timeSec: message.timeSec,
                    freqHz: message.freqHz,
                    compact: compactMode,
                    palette: palette
                  )
                }
                .buttonStyle(.plain)
              case .text(_, let utc, let item, let kind):
                Button {
                  inspected = InspectedMessage(
                    text: item.text,
                    utc: utc,
                    from: item.callsignFrom,
                    to: item.callsignTo,
                    grid: "",
                    snr: DecodeMath.shared.formatSnr(snr: item.snr),
                    dt: DecodeMath.shared.formatDt(timeSec: item.timeSec),
                    freq: DecodeMath.shared.formatFreqHz(freqHz: item.freqHz)
                  )
                } label: {
                  DecodeMessageRow(
                    text: item.text,
                    kind: kind,
                    snr: item.snr,
                    timeSec: item.timeSec,
                    freqHz: item.freqHz,
                    compact: compactMode,
                    palette: palette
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
        reception: reception
      )
      for group in slots {
        result.append(.divider(id: "div_ft8_\(group.sequenceId)", utc: group.formattedSlotUtc, count: group.messages.count))
        for (idx, msg) in group.messages.enumerated() {
          let formatted = reception.formatMessage(message: msg, showWeakPrefix: showWeakPrefix)
          let kind = SpectrumMath.shared.classifyMessage(message: msg, ownCallsign: callsign)
          result.append(.ft8(id: "ft8_\(group.sequenceId)_\(idx)", utc: group.formattedSlotUtc, message: msg, formatted: formatted, kind: kind))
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
          let kind = DecodeMath.shared.classifyTextItem(item: item, ownCallsign: callsign)
          result.append(.text(id: "txt_\(group.slotUtcMillis)_\(idx)", utc: group.formattedSlotUtc, item: item, kind: kind))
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
    if receptionState.status == .transmitting { return "Sending" }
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
      HStack(spacing: 4) {
        Text(activeName)
          .font(.title3.weight(.semibold))
          .foregroundStyle(.primary)
        Image(systemName: "chevron.down")
          .font(.caption.weight(.semibold))
          .foregroundStyle(.secondary)
      }
    }
    .accessibilityLabel("Mode")
    .accessibilityValue(activeName)
  }

  private func topBar(showSearchAction: Bool, canClear: Bool) -> some View {
    HStack(alignment: .center, spacing: 8) {
      VStack(alignment: .leading, spacing: 2) {
        modeSelector

        HStack(spacing: 8) {
          Text("\(receptionState.sync.formattedUtc) UTC")
            .font(.caption.monospacedDigit())
            .foregroundStyle(.secondary)
            .lineLimit(1)

          if let statusText = abnormalStatusLabel {
            let dotColor: Color = receptionState.status == .transmitting ? .red : .orange
            HStack(spacing: 4) {
              Circle()
                .fill(dotColor)
                .frame(width: 6, height: 6)
              Text(statusText)
                .font(.caption2.weight(.medium))
                .foregroundStyle(dotColor)
                .lineLimit(1)
            }
          }
        }
      }

      Spacer(minLength: 4)

      HStack(spacing: 14) {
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
          }
          .accessibilityLabel("Search messages")
        }

        if isTextMode {
          Button {
            compactMode.toggle()
          } label: {
            Image(systemName: compactMode ? "rectangle.grid.1x2" : "list.dash")
              .foregroundStyle(.secondary)
          }
          .accessibilityLabel(compactMode ? "Expanded view" : "Compact view")
        }

        if canClear {
          Button {
            reception.clearHistory()
          } label: {
            Image(systemName: "trash")
              .foregroundStyle(.secondary)
          }
          .accessibilityLabel("Clear decoded list")
        }
      }
      .font(.system(size: 16, weight: .medium))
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
  let palette: DecodePalette

  var body: some View {
    let sync = receptionState.sync
    let isImage = activeMode.resultKind == .image
    let imageOutput = receptionState.activeImageOutput
    let progress = Double(min(max(isImage ? (imageOutput?.progress ?? 0) : sync.progress, 0), 1))
    let parityColor = sync.isEvenSlot ? palette.accentEven : palette.accentOdd
    let paritySoft = sync.isEvenSlot ? palette.accentEvenSoft : palette.accentOddSoft
    let effectiveLevel: AudioInputLevel? = receptionState.audioLevel ?? state.snapshot?.status.meters.rxPeakDb10.map {
      SpectrumMath.shared.levelFromPeakDbfs(peakDbfs: Float($0.doubleValue / 10.0))
    }

    VStack(spacing: 0) {
      HStack(spacing: 8) {
        if !isImage && sync.hasFixedPeriod {
          let parityLabel: LocalizedStringKey = if receptionState.activeIsFt8 {
            sync.isEvenSlot ? "00/30" : "15/45"
          } else {
            sync.isEvenSlot ? "Even" : "Odd"
          }
          Text(parityLabel)
            .font(.system(size: 11, weight: .semibold, design: .monospaced))
            .foregroundStyle(parityColor)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(paritySoft, in: RoundedRectangle(cornerRadius: 4, style: .continuous))
            .lineLimit(1)

          GeometryReader { geo in
            ZStack(alignment: .leading) {
              RoundedRectangle(cornerRadius: 2)
                .fill(Color(.tertiarySystemFill))
              if progress > 0 {
                RoundedRectangle(cornerRadius: 2)
                  .fill(parityColor)
                  .frame(width: geo.size.width * CGFloat(progress))
              }
            }
          }
          .frame(height: 4)

          Text("\(DecodeMath.shared.remainingSeconds(remainingMillis: sync.remainingMillis))s")
            .font(.system(size: 11, weight: .semibold, design: .monospaced))
            .foregroundStyle(.secondary)
            .frame(width: 24, alignment: .trailing)
            .lineLimit(1)
        } else if isImage {
          GeometryReader { geo in
            ZStack(alignment: .leading) {
              RoundedRectangle(cornerRadius: 2)
                .fill(Color(.tertiarySystemFill))
              if progress > 0 {
                RoundedRectangle(cornerRadius: 2)
                  .fill(Color.accentColor)
                  .frame(width: geo.size.width * CGFloat(progress))
              }
            }
          }
          .frame(height: 4)

          if let imageOutput, imageOutput.hasImage {
            Text("\(Int(imageOutput.completedLines))/\(Int(max(imageOutput.totalLines, imageOutput.completedLines)))")
              .font(.system(size: 11, design: .monospaced))
              .foregroundStyle(.secondary)
              .lineLimit(1)
          }
        } else {
          Spacer()
        }

        RxLevelMeter(level: effectiveLevel, palette: palette)
      }
      .padding(.horizontal, 16)
      .padding(.vertical, 6)

      Divider()
    }
  }
}

private struct RxLevelMeter: View {
  let level: AudioInputLevel?
  let palette: DecodePalette

  var body: some View {
    let effective = level ?? SpectrumMath.shared.silentLevel
    let color = levelColor(effective.status)
    let barWidth: CGFloat = 48
    let dbfsText: String = if level == nil || effective.peakDbfs <= -119 {
      "--"
    } else {
      "\(Int(effective.peakDbfs.rounded())) dB"
    }

    HStack(spacing: 5) {
      Text("RX")
        .font(.system(size: 10, weight: .bold, design: .monospaced))
        .foregroundStyle(.secondary)

      ZStack(alignment: .leading) {
        RoundedRectangle(cornerRadius: 3.5)
          .fill(Color(.tertiarySystemFill))
        if effective.rmsFraction > 0 {
          RoundedRectangle(cornerRadius: 3.5)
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
      .clipShape(RoundedRectangle(cornerRadius: 3.5))

      Text(dbfsText)
        .font(.system(size: 10, design: .monospaced))
        .foregroundStyle(effective.status == .clipping ? palette.levelClip : .secondary)
        .frame(width: 38, alignment: .trailing)
        .lineLimit(1)
    }
    .accessibilityElement(children: .combine)
  }

  private func levelColor(_ status: AudioLevelStatus) -> Color {
    switch status {
    case .low: return palette.levelLow
    case .good: return palette.levelGood
    case .high: return palette.levelWarn
    case .clipping: return palette.levelClip
    default: return Color.secondary.opacity(0.45)
    }
  }
}

private struct DecodeFilterBar: View {
  let selected: DecodeMessageFilter
  let counts: DecodeFilterCounts
  @Binding var query: String
  let searchVisible: Bool
  let palette: DecodePalette
  let onSelect: (DecodeMessageFilter) -> Void

  var body: some View {
    VStack(spacing: 8) {
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 8) {
          chip(.all, baseKey: "All", count: Int(counts.all))
          chip(.cq, baseKey: "CQ", count: Int(counts.cq))
          chip(.toMe, baseKey: "Mine", count: Int(counts.toMe))
        }
        .padding(.horizontal, 16)
      }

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
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Clear filter")
          }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .padding(.horizontal, 16)
      }
    }
    .padding(.top, 8)
    .padding(.bottom, 4)
  }

  private func chip(_ filter: DecodeMessageFilter, baseKey: String, count: Int) -> some View {
    let isSelected = selected == filter
    let localizedBase = NSLocalizedString(baseKey, comment: "")
    let title = count > 0 ? "\(localizedBase) \(count)" : localizedBase

    return Button {
      onSelect(filter)
    } label: {
      Text(title)
        .font(.system(size: 12, weight: isSelected ? .semibold : .medium))
        .foregroundStyle(isSelected ? palette.accentEven : .secondary)
        .padding(.horizontal, 14)
        .frame(height: 30)
        .background(
          Capsule().fill(isSelected ? palette.accentEvenSoft : Color(.secondarySystemGroupedBackground))
        )
        .overlay(
          Capsule().strokeBorder(isSelected ? palette.accentEven.opacity(0.55) : Color(.separator).opacity(0.45), lineWidth: 1)
        )
    }
    .buttonStyle(.plain)
  }
}

private struct TimeGroupDivider: View {
  let utc: String
  let count: Int
  let compact: Bool

  var body: some View {
    HStack(spacing: 8) {
      Rectangle()
        .fill(Color(.separator).opacity(0.5))
        .frame(height: 0.5)
      Text("\(utc) · \(count)")
        .font(.system(size: 10, weight: .semibold, design: .monospaced))
        .foregroundStyle(.secondary)
        .fixedSize()
      Rectangle()
        .fill(Color(.separator).opacity(0.5))
        .frame(height: 0.5)
    }
    .padding(.horizontal, 14)
    .padding(.vertical, compact ? 4 : 6)
  }
}

private struct DecodeMessageRow: View {
  let text: String
  let kind: WaterfallMessageKind
  let snr: Int32
  let timeSec: Float
  let freqHz: Float
  let compact: Bool
  let palette: DecodePalette

  private var isToMe: Bool { kind == .toMe }
  private var isCq: Bool { kind == .cq }
  private var isOtherQso: Bool { !isToMe && !isCq }

  private var snrColor: Color {
    if snr <= -999 { return .secondary }
    if snr >= -5 { return palette.levelGood }
    if snr >= -12 { return palette.levelLow }
    if snr >= -18 { return palette.levelWarn }
    return palette.levelClip
  }

  var body: some View {
    let dtColor: Color = DecodeMath.shared.isClockDriftWarning(timeSec: timeSec) ? palette.levelWarn : .secondary
    let bgColor: Color = isToMe ? palette.toMeBg : (isCq ? palette.cqBg : .clear)
    let borderColor: Color = isToMe ? palette.toMeBorder : (isCq ? palette.cqBorder : .clear)
    let accentBar: Color? = isToMe ? palette.toMeText : (isCq ? palette.accentEven : nil)
    let msgColor: Color = isToMe ? palette.toMeText : .primary

    HStack(spacing: 0) {
      if let accentBar {
        Capsule()
          .fill(accentBar)
          .frame(width: 3, height: compact ? 16 : 36)
          .padding(.trailing, 9)
      } else {
        Spacer().frame(width: 12)
      }

      if compact {
        HStack(spacing: 8) {
          Text(text)
            .font(.system(size: 13, weight: (isToMe || isCq) ? .semibold : .regular, design: .monospaced))
            .foregroundStyle(msgColor)
            .lineLimit(1)
            .truncationMode(.tail)
            .frame(maxWidth: .infinity, alignment: .leading)

          Text(DecodeMath.shared.formatCompactSnr(snr: snr))
            .font(.system(size: 11, weight: .medium, design: .monospaced))
            .foregroundStyle(snrColor)
            .frame(width: 28, alignment: .trailing)

          Text(DecodeMath.shared.formatCompactFreq(freqHz: freqHz))
            .font(.system(size: 11, design: .monospaced))
            .foregroundStyle(.secondary)
            .frame(width: 34, alignment: .trailing)

          Text(DecodeMath.shared.formatCompactDt(timeSec: timeSec))
            .font(.system(size: 11, design: .monospaced))
            .foregroundStyle(dtColor)
            .frame(width: 30, alignment: .trailing)
        }
      } else {
        VStack(alignment: .leading, spacing: 4) {
          Text(text)
            .font(.system(size: 14, weight: (isToMe || isCq) ? .semibold : .medium, design: .monospaced))
            .foregroundStyle(msgColor)
            .lineLimit(2)
            .frame(maxWidth: .infinity, alignment: .leading)

          HStack(spacing: 10) {
            SignalBars(snr: snr, activeColor: snrColor, emptyColor: palette.barEmpty)

            Text(DecodeMath.shared.formatSnr(snr: snr))
              .font(.system(size: 11, weight: .medium, design: .monospaced))
              .foregroundStyle(snrColor)

            if freqHz.isFinite && freqHz > 0 {
              Text(DecodeMath.shared.formatFreqHz(freqHz: freqHz))
                .font(.system(size: 11, design: .monospaced))
                .foregroundStyle(.secondary)
            }

            if timeSec.isFinite {
              Text(DecodeMath.shared.formatDt(timeSec: timeSec))
                .font(.system(size: 11, design: .monospaced))
                .foregroundStyle(dtColor)
            }

            Spacer(minLength: 0)
          }
        }
      }
    }
    .padding(.trailing, 12)
    .padding(.vertical, compact ? 5 : 8)
    .background(bgColor, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    .overlay(
      RoundedRectangle(cornerRadius: 10, style: .continuous)
        .strokeBorder(borderColor, lineWidth: 1)
    )
    .opacity(isOtherQso ? 0.82 : 1.0)
    .padding(.horizontal, 12)
    .padding(.vertical, compact ? 1.5 : 3)
    .contentShape(Rectangle())
    .accessibilityElement(children: .combine)
  }
}

private struct SignalBars: View {
  let snr: Int32
  let activeColor: Color
  let emptyColor: Color

  var body: some View {
    let filled = Int(DecodeMath.shared.signalBarCount(snr: snr))
    HStack(alignment: .bottom, spacing: 2) {
      ForEach(0..<5, id: \.self) { idx in
        RoundedRectangle(cornerRadius: 1)
          .fill(idx < filled ? activeColor : emptyColor)
          .frame(width: 3.5, height: 3 + 8 * CGFloat(idx) / 4.0)
      }
    }
    .frame(height: 11, alignment: .bottom)
    .accessibilityHidden(true)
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
    if receptionState.status == .transmitting { return "Sending" }
    if activeMode.resultKind == .image { return "Waiting for image sync" }
    if receptionState.activeIsFt8 { return "Listening for FT8" }
    return "Listening for \(activeMode.name)"
  }

  private var subtitle: LocalizedStringKey? {
    if !online {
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
        .foregroundStyle(.secondary.opacity(0.6))
        .accessibilityHidden(true)
      Text(title)
        .font(.headline)
        .foregroundStyle(.secondary)
      if let subtitle {
        Text(subtitle)
          .font(.subheadline)
          .foregroundStyle(.secondary.opacity(0.85))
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
