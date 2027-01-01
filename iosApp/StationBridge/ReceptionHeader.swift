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

@preconcurrency import Shared
import SwiftUI

struct ReceptionHeader<Actions: View>: View {
  let state: SessionState
  let receptionState: ReceptionState
  let reception: ReceptionSession
  let rig: RigFrequencyState
  let selectFrequency: (Int64) -> Void
  @ViewBuilder let actions: () -> Actions
  @State private var showFrequencies = false

  private var activeMode: ReceptionModeDescriptor { receptionState.activeMode }
  private var isFt8: Bool { receptionState.activeIsFt8 }
  private var canChooseFrequency: Bool {
    isFt8 && state.connection == .connected && !state.transmitting && rig.canSelectFrequency
  }

  var body: some View {
    VStack(spacing: 0) {
      topBar
      if state.connection == .connected {
        if receptionState.active && activeMode.resultKind != .none {
          CycleTelemetryBar(state: state, receptionState: receptionState)
        }
        if isFt8 {
          FrequencyNotice(notice: receptionState.dialNotice(rig: rig))
        }
      }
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

  private var topBar: some View {
    HStack(alignment: .top, spacing: 8) {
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

      HStack(spacing: 0, content: actions)
        .font(.body.weight(.medium))
        .frame(minHeight: 44)
        .layoutPriority(1)
    }
    .padding(.horizontal, 16)
    .padding(.top, 10)
    .padding(.bottom, 6)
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
}

private struct CycleTelemetryBar: View {
  let state: SessionState
  let receptionState: ReceptionState

  var body: some View {
    let sync = receptionState.sync
    let isImage = receptionState.activeMode.resultKind == .image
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
