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

struct DecodedMessageList: View {
  let entries: [MessageEntry]
  let reception: ReceptionSession
  let rig: RigFrequencyState
  let mode: String
  let openDevice: (() -> Void)?
  let qso: Ft8QsoSession
  let openQso: () -> Void
  @StateObject private var input = MessageTouchInput()
  private var audio = AudioTuning()

  @Environment(\.colorScheme) private var scheme
  @AppStorage("decodeColors") private var decodeColors = ""
  @State private var workedIndex: QsoWorkedIndex?
  @State private var logObservation: Shared.Subscription?
  @AppStorage("callsign") private var callsign = ""
  @AppStorage("showDxcc") private var showDxcc = true
  @State private var inspected: InspectedMessage?

  init(
    entries: [MessageEntry], reception: ReceptionSession, rig: RigFrequencyState,
    mode: String, openDevice: (() -> Void)?, qso: Ft8QsoSession,
    openQso: @escaping () -> Void
  ) {
    self.entries = entries
    self.reception = reception
    self.rig = rig
    self.mode = mode
    self.openDevice = openDevice
    self.qso = qso
    self.openQso = openQso
  }

  var body: some View {
    let highlighter = DecodeHighlighter(
      colors: DecodeColors(encoded: decodeColors), dark: scheme == .dark, ownCallsign: callsign,
      worked: workedIndex, rig: rig, mode: mode
    )
    ScrollView {
      LazyVStack(spacing: 0) {
        ForEach(entries, id: \.key) { entry in
          if entry.isDivider {
            TimeGroupDivider(time: entry.text, band: entry.band)
          } else {
            row(entry, highlighter: highlighter)
          }
        }
        if let openDevice {
          Button("Go to Device", action: openDevice)
            .buttonStyle(.borderedProminent)
            .padding(.horizontal, 16)
            .padding(.top, 12)
        }
      }
      .padding(.vertical, 4)
    }
    .scrollDismissesKeyboard(.interactively)
    .sheet(item: $inspected) { detail in
      MessageDetailSheet(detail: detail)
    }
    .task {
      guard let session = try? await IosLogbook.shared.loadSession(), !Task.isCancelled else { return }
      logObservation = session.observe { workedIndex = $0.workedIndex }
    }
    .onDisappear {
      input.cancel()
      logObservation?.cancel()
      logObservation = nil
    }
  }

  private func reply(_ first: MessagePress, _ second: MessagePress?) {
    guard let result = qso.reply(first: first, second: second, tuning: audio.value) else { return }
    if let tuning = result.tuning { audio.value = tuning }
    if result.openQso { openQso() }
  }

  @ViewBuilder
  private func row(_ entry: MessageEntry, highlighter: DecodeHighlighter) -> some View {
    let highlight = entry.highlight(highlighter: highlighter, reception: reception)
    let message = entry.message
    let item = entry.item
    let snr = message?.snr ?? item?.snr ?? Int32.min
    let time = entry.sent ? Float.nan : (message?.timeSec ?? item?.timeSec ?? .nan)
    let freq = message?.freqHz ?? item?.freqHz ?? 0
    let inspect = {
      var receiver = item?.callsignTo ?? ""
      if let message {
        receiver = message.isCq ? message.callsignTo : [message.plainCallsignTo, message.plainDxCallTo2]
          .filter { !$0.isEmpty }.joined(separator: " / ")
      }
      inspected = InspectedMessage(
        text: entry.text, utc: entry.utc,
        from: message.map { reception.resolveSenderCallsign(message: $0) } ?? item?.callsignFrom ?? "",
        to: receiver, dxcc: highlight.entity?.detailLabel ?? "", grid: message?.maidenGrid ?? "",
        snr: DecodeMath.shared.formatSnr(snr: snr), dt: DecodeMath.shared.formatDt(timeSec: time),
        freq: DecodeMath.shared.formatFreqHz(freqHz: freq)
      )
    }
    let label = DecodeMessageRow(
      text: entry.text, highlight: highlight, snr: snr, timeSec: time, freqHz: freq,
      dxcc: showDxcc ? highlight.entity?.localizedName : nil,
      sent: entry.sent
    )
    if entry.canReply(ownCall: callsign) {
      let activate = { (start: Bool) in
        if let hit = qso.press(row: entry, above: nil, below: nil, fraction: 0.5, highlighter: highlighter) {
          reply(hit, start ? hit : nil)
        } else {
          inspect()
        }
      }
      label
        .overlay {
          if input.highlighted == entry.key {
            let ink = highlight.textRgb.map { Color(decodeRgb: $0.int32Value) } ?? .primary
            Rectangle()
              .strokeBorder(highlight.backgroundRgb == nil ? Color.accentColor : ink, lineWidth: 2)
              .allowsHitTesting(false)
          }
          MessageTouchSurface(
            input: input, key: entry.key,
            press: { fraction, hasAbove, hasBelow in
              guard let index = entries.firstIndex(where: { $0.key == entry.key }) else { return nil }
              return qso.press(
                row: entry,
                above: hasAbove && index > 0 ? entries[index - 1] : nil,
                below: hasBelow && index + 1 < entries.count ? entries[index + 1] : nil,
                fraction: fraction, highlighter: highlighter
              )
            },
            reply: reply, inspect: inspect
          )
          .accessibilityHidden(true)
        }
        .accessibilityAddTraits(.isButton)
        .accessibilityHint("Prepare reply")
        .accessibilityAction { activate(false) }
        .accessibilityActions {
          if !qso.currentState.armed {
            Button("Enable TX") { activate(true) }
          }
          Button("Message details", action: inspect)
        }
    } else {
      Button(action: inspect) { label }.buttonStyle(.plain)
    }
  }
}

private struct TimeGroupDivider: View {
  @Environment(\.displayScale) private var displayScale
  let time: String
  let band: String

  var body: some View {
    HStack(spacing: 8) {
      Rectangle().fill(Color(.separator)).frame(width: 16, height: 1 / displayScale)
      Text(time)
        .font(.caption.monospacedDigit().weight(.semibold))
        .foregroundStyle(.secondary)
        .lineLimit(1)
        .minimumScaleFactor(0.8)
        .fixedSize(horizontal: true, vertical: false)
      Rectangle().fill(Color(.separator)).frame(height: 1 / displayScale)
      if !band.isEmpty {
        Text(band)
          .font(.caption.monospacedDigit().weight(.semibold))
          .foregroundStyle(.secondary)
          .lineLimit(1)
          .fixedSize()
        Rectangle().fill(Color(.separator)).frame(width: 16, height: 1 / displayScale)
      }
    }
    .padding(.horizontal, 16)
    .padding(.vertical, 4)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(.isHeader)
  }
}

private struct DecodeMessageRow: View {
  let text: String
  let highlight: DecodeHighlight
  let snr: Int32
  let timeSec: Float
  let freqHz: Float
  let dxcc: String?
  let sent: Bool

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
          .lineLimit(1)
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

      Text(sent ? String(localized: "TX") : DecodeMath.shared.formatCompactSnr(snr: snr))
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
    .background(sent ? Color.orange.opacity(0.17) : fill)
    .contentShape(Rectangle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(spokenMessage)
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
