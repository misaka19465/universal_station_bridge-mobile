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

struct QsoView: View {
  let state: SessionState
  let receptionState: ReceptionState
  let reception: ReceptionSession
  let rig: RigFrequencyState
  let selectFrequency: (Int64) -> Void
  let qso: Ft8QsoSession
  let contact: Ft8Contact

  @AppStorage("decodeSortOrder") private var decodeSortOrderRaw = "NEWEST_FIRST"
  @AppStorage("showWeakPrefix") private var showWeakPrefix = false
  @Environment(\.dynamicTypeSize) private var typeSize
  private var audio = AudioTuning()

  init(
    state: SessionState, receptionState: ReceptionState, reception: ReceptionSession,
    rig: RigFrequencyState, selectFrequency: @escaping (Int64) -> Void,
    qso: Ft8QsoSession, contact: Ft8Contact
  ) {
    self.state = state
    self.receptionState = receptionState
    self.reception = reception
    self.rig = rig
    self.selectFrequency = selectFrequency
    self.qso = qso
    self.contact = contact
  }

  var body: some View {
    VStack(spacing: 0) {
      ReceptionHeader(
        state: state, receptionState: receptionState, reception: reception,
        rig: rig, selectFrequency: selectFrequency
      ) {
        // TODO: 通联日志浏览页就绪后再启用入口。
        Button(action: {}) {
          Image(systemName: "book.closed").frame(width: 44, height: 44)
        }
        .disabled(true)
        .accessibilityLabel("Logbook")
      }
      if receptionState.activeIsFt8 {
        GeometryReader { geometry in
          if geometry.size.height < 355 || typeSize > .xLarge {
            ScrollView {
              monitor.frame(height: min(max(geometry.size.height - 295, 60), 165))
              controls
            }
            .scrollDismissesKeyboard(.interactively)
          } else {
            VStack(spacing: 0) {
              monitor.frame(maxHeight: .infinity)
              controls
            }
          }
        }
        ContactActions(state: state, qso: qso, contact: contact, onQsoPage: true)
      } else {
        Text("Please select a mode first")
          .foregroundStyle(.secondary)
          .frame(maxWidth: .infinity, maxHeight: .infinity)
      }
    }
    .background(Color(.systemGroupedBackground).ignoresSafeArea(edges: .top))
    .toolbar(.hidden, for: .navigationBar)
  }

  @ViewBuilder
  private var monitor: some View {
    let sortOrder = DecodeMath.shared.parseSortOrder(name: decodeSortOrderRaw)
    let entries = MessageFeed.shared.monitor(
      slots: receptionState.activeFt8Slots, contact: contact, rxHz: audio.value.rxHz,
      sortOrder: sortOrder, showWeakPrefix: showWeakPrefix, rig: rig, reception: reception
    )
    if entries.isEmpty {
      Text(state.connection == .connected ? "No messages yet" : state.connection.label)
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    } else {
      DecodedMessageList(
        entries: entries, reception: reception, rig: rig, mode: receptionState.activeMode.id.id,
        openDevice: nil, qso: qso, openQso: {}
      )
    }
  }

  private var controls: some View {
    VStack(spacing: 0) {
      Divider()
      VStack(spacing: 0) {
        HStack(spacing: 10) {
          TargetField(
            title: "DX call", placeholder: "Enter call",
            value: Binding(get: { contact.dxCall }, set: { qso.setTarget(call: $0, grid: "") })
          )
          TargetField(
            title: "DX grid", placeholder: "Optional",
            value: Binding(get: { contact.dxGrid }, set: { qso.setTarget(call: contact.dxCall, grid: $0) }),
            distanceKm: contact.distanceKm?.intValue
          )
        }
        .padding(.top, 9)
        ContactTuner()
        Divider()
        options
        TxSelector(contact: contact, qso: qso)
        OutputGain(state: state, qso: qso).padding(.top, 9)
      }
      .padding(.horizontal, 16)
      .disabled(contact.armed)
    }
  }

  private var options: some View {
    HStack(spacing: 8) {
      Button { qso.switchPeriod() } label: {
        Text(contact.even ? "00/30" : "15/45")
          .font(.subheadline.monospacedDigit().bold())
          .frame(minWidth: 82, minHeight: 32)
          .background(Color.accentColor.opacity(0.12), in: RoundedRectangle(cornerRadius: 10))
          .frame(minHeight: 44)
          .contentShape(Rectangle())
      }
      Spacer(minLength: 0)
      if !contact.dxCall.isEmpty && (1...3).contains(contact.txNumber) {
        Menu {
          Picker("Report", selection: Binding(get: { contact.report }, set: { qso.setReport(db: $0) })) {
            ForEach(-50...50, id: \.self) { value in
              Text("\(DecodeMath.shared.formatCompactSnr(snr: Int32(value))) dB").tag(Int32(value))
            }
          }
        } label: {
          Text("\(contact.reportText) dB").monospacedDigit().frame(minHeight: 44)
        }
        Spacer(minLength: 0)
      }
      Toggle("Auto Seq", isOn: Binding(
        get: { contact.automatic && !contact.isCustom },
        set: { qso.setAutomatic(enabled: $0) }
      ))
      .disabled(contact.isCustom)
      .fixedSize(horizontal: !typeSize.isAccessibilitySize, vertical: true)
    }
    .font(.subheadline)
    .lineLimit(1)
    .minimumScaleFactor(0.72)
    .frame(minHeight: 46)
  }
}

private struct TargetField: View {
  let title: LocalizedStringKey
  let placeholder: LocalizedStringKey
  @Binding var value: String
  var distanceKm: Int?
  @FocusState private var editing: Bool

  var body: some View {
    VStack(alignment: .leading, spacing: 2) {
      HStack(spacing: 4) {
        Text(title).layoutPriority(1)
        Spacer(minLength: 0)
        if let distanceKm { Text("\(distanceKm) km").monospacedDigit() }
      }
      .font(.caption)
      .lineLimit(1)
      .minimumScaleFactor(0.72)
      .foregroundStyle(.secondary)
      TextField(placeholder, text: $value)
        .font(value.isEmpty ? .body : .title3.bold())
        .focused($editing)
        .accessibilityLabel(Text(title))
        .textInputAutocapitalization(.characters)
        .autocorrectionDisabled()
        .keyboardType(.asciiCapable)
        .submitLabel(.done)
    }
    .padding(.horizontal, 12)
    .padding(.vertical, 6)
    .frame(maxWidth: .infinity, minHeight: 56)
    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
    .overlay {
      RoundedRectangle(cornerRadius: 14)
        .stroke(editing ? Color.accentColor : Color(.separator).opacity(0.4), lineWidth: 1)
    }
    .contentShape(Rectangle())
    .onTapGesture { editing = true }
  }
}

private struct OutputGain: View {
  let state: SessionState
  let qso: Ft8QsoSession
  @State private var adjusting: Double?

  var body: some View {
    let peak = state.snapshot?.status.meters.txPeakDb10.map { $0.doubleValue / 10 }
    let gain = state.snapshot.map { Double($0.settings.gain(preset: $0.config.preset).txDb10) / 10 }
    VStack(spacing: 3) {
      HStack(spacing: 8) {
        Text("TX peak")
        PeakBar(value: peak).frame(height: 12)
        if let peak { Text("\(peak, specifier: "%.1f") dBFS") }
        else { Text("No reading") }
      }
      .foregroundStyle(.secondary)
      HStack(spacing: 12) {
        Text("TX gain").fontWeight(.medium)
        Slider(
          value: Binding(get: { adjusting ?? gain ?? -90 }, set: { adjusting = $0 }),
          in: -90...24, step: 0.1,
          onEditingChanged: { active in
            guard !active, let value = adjusting else { return }
            qso.setGain(db10: Int32((value * 10).rounded()))
            adjusting = nil
          }
        )
        .accessibilityLabel("TX gain")
        .disabled(gain == nil || !state.canEdit || state.draft != nil || state.transmitting)
        if let value = adjusting ?? gain {
          Text("\(value, specifier: "%.1f") dB").fontWeight(.semibold).foregroundStyle(Color.accentColor)
        } else {
          Text("—").foregroundStyle(.secondary)
        }
      }
      .frame(minHeight: 40)
    }
    .font(.footnote.monospacedDigit())
    .lineLimit(1)
    .minimumScaleFactor(0.75)
    .padding(.horizontal, 12)
    .padding(.top, 9)
    .padding(.bottom, 3)
    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
    .onChange(of: state.snapshot?.epoch) { _ in adjusting = nil }
  }
}

private struct PeakBar: View {
  let value: Double?

  var body: some View {
    Canvas { context, size in
      let step = size.width / 32
      let lit = Int((((value ?? -60) + 60) * 32 / 60).rounded())
      for index in 0..<32 {
        let color: Color = index >= lit ? Color(.systemGray5) : index >= 30 ? .red : index >= 24 ? .orange : .green
        let rect = CGRect(x: CGFloat(index) * step, y: 0, width: step * 0.67, height: size.height)
        context.fill(Path(rect), with: .color(color))
      }
    }
    .accessibilityHidden(true)
  }
}

struct ContactActions: View {
  let state: SessionState
  let qso: Ft8QsoSession
  let contact: Ft8Contact
  var onQsoPage: Bool
  private var audio = AudioTuning()

  init(state: SessionState, qso: Ft8QsoSession, contact: Ft8Contact, onQsoPage: Bool = false) {
    self.state = state
    self.qso = qso
    self.contact = contact
    self.onQsoPage = onQsoPage
  }

  private var status: LocalizedStringKey? {
    let needsPrompt = !onQsoPage || !contact.preview.isEmpty
    switch contact.problem {
    case .station: return needsPrompt ? "Set your call sign and grid in Settings." : nil
    case .target: return needsPrompt ? "Check the DX call sign and grid." : nil
    case .frequency: return "Confirm the radio frequency first."
    case .device: return "Check the USB connection, preset and TX mute."
    case .encoding: return "Cannot encode this FT8 message."
    case .interrupted: return "Transmission stopped. Check USB and the radio."
    default: break
    }
    if !contact.validStation && needsPrompt { return "Set your call sign and grid in Settings." }
    if !contact.ready && needsPrompt { return "Check the DX call sign and grid." }
    if contact.listening { return "Waiting for reply" }
    if contact.armed && !state.transmitting { return "Waiting to transmit" }
    return nil
  }

  var body: some View {
    VStack(alignment: .leading, spacing: 4) {
      if let status {
        Text(status).font(.caption).foregroundStyle(contact.problem == nil ? Color.secondary : Color.red)
      }
      if onQsoPage {
        controls
      } else {
        HStack(spacing: 8) {
          Text(contact.preview)
            .font(.subheadline.monospaced().weight(.semibold))
            .minimumScaleFactor(0.75)
            .frame(maxWidth: .infinity, alignment: .leading)
          if contact.armed {
            Button("Halt TX", role: .destructive) { qso.stop() }.tint(.red)
          } else {
            Button("Enable TX") { qso.start(tuning: audio.value) }.disabled(!canStart)
          }
        }
        .buttonStyle(.borderedProminent)
      }
    }
    .padding(.horizontal, 16)
    .padding(.vertical, onQsoPage ? 10 : 5)
  }

  private var canStart: Bool {
    contact.ready && state.connection == .connected && !state.transmitting
  }

  private var controls: some View {
    HStack(spacing: 10) {
      Button { qso.clearDx() } label: {
        Label("Clear DX", systemImage: "eraser")
          .frame(maxWidth: 136, minHeight: 50)
          .background(Color.accentColor.opacity(0.12), in: Capsule())
      }
      .disabled(contact.armed || (contact.dxCall.isEmpty && contact.dxGrid.isEmpty && !contact.isCustom))
      Button {
        if contact.armed { qso.stop() }
        else { qso.start(tuning: audio.value) }
      } label: {
        Group {
          if contact.armed { Label("Halt TX", systemImage: "stop.fill") }
          else { Label("Enable TX", systemImage: "paperplane") }
        }
        .frame(maxWidth: .infinity, minHeight: 50)
        .foregroundStyle(contact.armed || canStart ? Color.white : Color.secondary)
        .background(contact.armed ? Color.red : canStart ? Color.accentColor : Color(.systemGray5), in: Capsule())
      }
      .disabled(!contact.armed && !canStart)
    }
    .font(.body.weight(.semibold))
    .lineLimit(1)
    .minimumScaleFactor(0.72)
  }
}
