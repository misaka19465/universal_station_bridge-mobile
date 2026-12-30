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

import Shared
import SwiftUI

extension ConfigGroup {
  var title: LocalizedStringKey {
    switch self {
    case .audio: return "Audio"
    case .serial: return "Serial ports"
    case .keying: return "Keying"
    default: return "CW keyer"
    }
  }
}

struct ConfigView: View {
  let group: ConfigGroup
  let state: SessionState
  let session: DeviceSession
  let onLocalNotice: (LocalizedStringKey) -> Void
  @State private var invalidInputs: [UUID: LocalizedStringKey] = [:]

  var body: some View {
    Form {
      if let snapshot = state.snapshot, snapshot.presetState == .selected, let settings = state.settings {
        if group == .audio { AudioMeters(meters: snapshot.status.meters) }
        ConfigFields(
          group: group, draft: settings, edit: session.editConfig, status: snapshot.status,
          invalidInputs: $invalidInputs
        )
        .disabled(!state.canEdit)
        if (group == .serial || group == .keying) && snapshot.status.usbConnected && settings.affectsComputer {
          Text("This change may interrupt control over the computer USB port.")
            .font(.footnote).foregroundStyle(.secondary)
        }
      } else if state.snapshot == nil {
        LabeledContent {
          if state.canConnect {
            ConnectionButton(connection: state.connection) { session.connect() }
          }
        } label: { Text(state.connection.label) }
        if let help = state.identityHelp { Text(help).foregroundStyle(.secondary) }
      } else {
        Text("Choose a preset that matches your radio and wiring.")
      }
    }
    .scrollDismissesKeyboard(.interactively)
    .safeAreaInset(edge: .bottom, alignment: .trailing) {
      ConfigActions(
        state: state, session: session,
        invalidHint: invalidInputs.values.first, onInvalid: onLocalNotice
      )
    }
    .navigationTitle(group.title)
    .navigationBarTitleDisplayMode(.inline)
  }
}

struct AudioMeters: View {
  let meters: Meters

  var body: some View {
    if meters.rxPeakDb10 != nil || meters.txPeakDb10 != nil || meters.rxClips > 0 || meters.txClips > 0 {
      Section("Audio levels") {
        LabeledContent("RX peak") { peak(meters.rxPeakDb10) }
        if meters.rxClips > 0 { Text("RX clipping detected. Lower the input level.").foregroundStyle(.red) }
        LabeledContent("TX peak") { peak(meters.txPeakDb10) }
        if meters.txClips > 0 { Text("TX clipping detected. Lower the TX gain.").foregroundStyle(.red) }
      }
    }
  }

  @ViewBuilder private func peak(_ reading: KotlinInt?) -> some View {
    if let reading {
      Text("\(reading.doubleValue / 10, specifier: "%.1f") dBFS").monospacedDigit()
    } else {
      Text("No reading")
    }
  }
}

struct ConfigNumberRow: View {
  let label: LocalizedStringKey
  let value: Int32
  let type: ConfigNumber
  @Binding var invalidInputs: [UUID: LocalizedStringKey]
  let update: (Int32) -> Void
  @State private var id = UUID()
  @State private var input = ""
  @State private var editing = false
  @State private var original: Int32 = 0
  @Environment(\.isEnabled) private var enabled
  @FocusState private var focused: Bool

  private var valid: Bool { !editing || type.parse(input: input) != nil }

  var body: some View {
    Group {
      if editing {
        LabeledContent(label) {
          HStack {
            TextField(label, text: $input)
              .keyboardType(type.radix == 16 || type == .gain ? .asciiCapable : .numberPad)
              .textInputAutocapitalization(.characters)
              .autocorrectionDisabled()
              .multilineTextAlignment(.trailing)
              .focused($focused)
              .onAppear { focused = true }
              .onChange(of: input) { text in
                update(type.parse(input: text)?.int32Value ?? original)
              }
              .onSubmit { if valid { editing = false } }
            Button("Done") { editing = false }
              .buttonStyle(.borderless)
              .disabled(!valid)
          }
        }
        .onChange(of: value) { current in
          if let parsed = type.parse(input: input), parsed.int32Value != current { editing = false }
        }
        .onChange(of: enabled) { if !$0 { editing = false } }
        .onChange(of: focused) { if !$0 { editing = false } }
        if !valid { Text(type.hint).font(.footnote).foregroundStyle(.red) }
      } else {
        Button {
          original = value
          input = type.format(value: value)
          editing = true
        } label: {
          LabeledContent(label) { display.foregroundStyle(.tint) }
        }
        .buttonStyle(.plain)
      }
    }
    .onChange(of: valid) { syncValidation($0) }
    .onAppear { syncValidation(valid) }
    .onDisappear { invalidInputs.removeValue(forKey: id) }
  }

  private func syncValidation(_ isValid: Bool) {
    if isValid {
      invalidInputs.removeValue(forKey: id)
    } else {
      invalidInputs[id] = type.hint
    }
  }

  @ViewBuilder private var display: some View {
    if type == .gain {
      Text("\(Double(value) / 10, specifier: "%.1f") dB").monospacedDigit()
    } else {
      Text(verbatim: type.format(value: value)).monospacedDigit()
    }
  }
}

private extension ConfigNumber {
  var hint: LocalizedStringKey {
    switch self {
    case .interface: return "0–255"
    case .vid: return "Hexadecimal · 0001–FFFE"
    case .pid: return "Hexadecimal · 0000–FFFF"
    case .seconds: return "1–3600 seconds"
    case .wpm: return "5–60 WPM"
    default: return "−90.0 to +24.0 dB in 0.1 dB steps"
    }
  }
}
