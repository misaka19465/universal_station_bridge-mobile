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

struct DecodeView: View {
  let state: SessionState
  let receptionState: ReceptionState
  let reception: ReceptionSession
  let rig: RigFrequencyState
  let selectFrequency: (Int64) -> Void
  let openDevice: () -> Void
  let qso: Ft8QsoSession
  let openQso: () -> Void

  @AppStorage("callsign") private var callsign = ""
  @AppStorage("decodeFilter") private var decodeFilterRaw = "ALL"
  @AppStorage("decodeSortOrder") private var decodeSortOrderRaw = "NEWEST_FIRST"
  @AppStorage("showDxcc") private var showDxcc = true
  @AppStorage("showWeakPrefix") private var showWeakPrefix = false
  @State private var searchQuery = ""
  @State private var searchOpen = false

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
    VStack(spacing: 0) {
      ReceptionHeader(
        state: state, receptionState: receptionState, reception: reception,
        rig: rig, selectFrequency: selectFrequency
      ) {
        decodeActions
      }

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
      } else {
        decodeContent
      }
    }
    .background(Color(.systemGroupedBackground).ignoresSafeArea(edges: .top))
    .toolbar(.hidden, for: .navigationBar)
  }

  @ViewBuilder
  private var decodeActions: some View {
    if isTextMode && (receptionState.activeModeHasResults || !searchQuery.isEmpty) {
      Button {
        if searchOpen { searchQuery = "" }
        searchOpen.toggle()
      } label: {
        Image(systemName: "magnifyingglass")
          .foregroundStyle(searchOpen || !searchQuery.isEmpty ? Color.accentColor : .secondary)
          .frame(minWidth: 44, minHeight: 44)
          .contentShape(Rectangle())
      }
      .accessibilityLabel("Search messages")
    }

    if receptionState.activeModeHasResults {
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

    let flatItems = MessageFeed.shared.decoded(
      state: receptionState, filter: activeFilter, query: searchQuery, ownCallsign: callsign,
      sortOrder: sortOrder, showWeakPrefix: showWeakPrefix, reception: reception,
      resolveDxccLabel: showDxcc ? { $0.localizedName } : nil
    )
    let hasAnyResults = receptionState.activeModeHasResults
    let hasFilteredResults = isTextMode ? !flatItems.isEmpty : (receptionState.activeImageOutput?.hasImage == true)

    return VStack(spacing: 0) {
      if isTextMode && (hasAnyResults || activeFilter != .all || !searchQuery.isEmpty) {
        DecodeFilterBar(
          selected: Binding(get: { activeFilter }, set: { decodeFilterRaw = filterName($0) }),
          counts: counts,
          query: $searchQuery,
          searchVisible: searchOpen || !searchQuery.isEmpty
        )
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
        DecodedMessageList(
          entries: flatItems, reception: reception, rig: rig, mode: activeMode.id.id,
          compact: false, openDevice: state.connection == .connected ? nil : openDevice,
          qso: qso, openQso: openQso
        )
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
  }

  private func filterName(_ filter: DecodeMessageFilter) -> String {
    switch filter {
    case .cq: return "CQ"
    case .toMe: return "TO_ME"
    default: return "ALL"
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
