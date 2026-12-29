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

struct ConfigFields: View {
  let group: ConfigGroup
  let draft: ConfigDraft
  let edit: (ConfigDraft) -> Void
  let status: DeviceStatus
  @Binding var invalidInputs: [UUID: LocalizedStringKey]

  var body: some View {
    switch group {
    case .audio:
      Section {
        choice("ADC gain", draft.config.adc, [Adc.normal, .high],
               { $0 == .normal ? "Standard" : "High" }, draft.withAdc)
        choice("Active preset", draft.config.preset, [Preset.voice, .digital], { $0.title }, draft.withPreset)
      }
      ForEach([Preset.voice, .digital], id: \.self) { preset in
        Section(preset.title) {
          gain(preset, tx: false)
          gain(preset, tx: true)
        }
      }
    case .serial:
      serial(.a)
      serial(.b)
      Text("The computer USB port and WebSocket share serial settings. Commands sent at the same time may interleave.")
        .font(.footnote).foregroundStyle(.secondary)
    case .keying:
      key(.ptt)
      key(.cw)
    default:
      Section {
        LabeledContent("Key input") {
          Text(status.keyPlugged ? LocalizedStringKey("Inserted") : "Not inserted")
        }
        choice("Mode", draft.config.keyMode, [.straight, .iambicA, .bug, .iambicB, .ultimatic],
               { $0.title }, draft.withMode)
        number("Speed (WPM)", draft.config.wpm, .wpm, draft.withSpeed)
        toggle("Swap paddles", draft.config.swap, draft.withSwap)
      }
    }
  }

  @ViewBuilder private func gain(_ preset: Preset, tx: Bool) -> some View {
    let gain = draft.gain(preset: preset)
    let db10 = tx ? gain.txDb10 : gain.rxDb10
    let label: LocalizedStringKey = tx ? "TX gain" : "RX gain"
    number(label, db10, .gain) { draft.withDb10(preset: preset, tx: tx, value: $0) }
    Slider(value: Binding(
      get: { Double(db10) / 10 },
      set: { edit(draft.withDb10(preset: preset, tx: tx, value: Int32(($0 * 10).rounded()))) }
    ), in: -90...24, step: 0.1) { Text(label) }
    .accessibilityValue(Text("\(Double(db10) / 10, specifier: "%.1f") dB"))
    toggle(tx ? "Mute TX" : "Mute RX", tx ? gain.txMuted : gain.rxMuted) {
      draft.withMute(preset: preset, tx: tx, muted: $0)
    }
  }

  private func serial(_ port: Shared.Port) -> some View {
    let target = draft.target(port: port)
    return Section(port.title) {
      let current = status.port(port: port)
      if current.target.kind != .none {
        LabeledContent("Port status") {
          if current.error != .ok { Text("Connection error") }
          else { Text(current.ready ? LocalizedStringKey("Ready") : "Not ready") }
        }
        if current.overflow > 0 { Text("Serial data was lost.").foregroundStyle(.red) }
      }
      choice("Target", target.kind, draft.targets, { $0.title }) { draft.withKind(port: port, kind: $0) }
      if target.kind == .usbAcm || target.kind == .usbCp2105 {
        Picker("Isolated USB port", selection: Binding(
          get: { target.hubPort }, set: { edit(draft.withHub(port: port, value: $0)) }
        )) {
          Text("Either (one match)").tag(Int32(0))
          ForEach([Int32(1), 2], id: \.self) { Text(verbatim: String($0)).tag($0) }
        }
        .pickerStyle(.navigationLink)
        if target.kind == .usbAcm {
          number("VID", target.vid, .vid) { draft.withVid(port: port, value: $0) }
          number("PID", target.pid, .pid) { draft.withPid(port: port, value: $0) }
          number("Interface number", target.interfaceNumber, .interface) {
            draft.withInterface(port: port, value: $0)
          }
        } else {
          choice("Interface number", target.interfaceNumber, [0, 1],
                 { $0 == 0 ? "0 · Enhanced" : "1 · Standard" }) {
            draft.withInterface(port: port, value: $0)
          }
        }
      }
    }
  }

  private func key(_ contact: Contact) -> some View {
    let key = draft.key(contact: contact)
    return Section(contact.title) {
      LabeledContent("Status") {
        if contact.timedOut(status: status) {
          Text("Timed out")
        } else if contact.closed(status: status) {
          Text("Closed")
        } else {
          Text(contact.ready(status: status) ? LocalizedStringKey("Open") : "Not ready")
        }
      }
      if draft.supports(contact: contact) {
        ForEach([LineSource.usb, .websocket], id: \.self) { source in
          let line = source == .usb ? key.usb : key.webSocket
          choice(source.title, line, draft.mappings, { $0.title }) {
            draft.withMapping(contact: contact, source: source, line: $0)
          }
        }
        Picker("Keyboard", selection: Binding(
          get: { key.keyboardKey },
          set: { edit(draft.withUsage(contact: contact, value: $0.usage)) }
        )) {
          ForEach(draft.keyboardKeys, id: \.self) { item in
            Text(item.title).tag(item)
          }
        }
        .pickerStyle(.menu)
        if contact == .cw {
          Text("Typing on a keyboard connected to an isolated USB port sends CW even when no key is mapped. Press Esc to stop sending and clear the queue.")
            .font(.footnote).foregroundStyle(.secondary)
        }
        number("Continuous TX limit (s)", key.limitSeconds, .seconds) { draft.withLimit(contact: contact, seconds: $0) }
      } else {
        Text("This preset doesn’t support this contact.")
      }
    }
  }

  @ViewBuilder
  private func choice<T: Hashable>(
    _ label: LocalizedStringKey, _ value: T, _ choices: [T],
    _ title: @escaping (T) -> LocalizedStringKey, _ change: @escaping (T) -> ConfigDraft
  ) -> some View {
    Picker(label, selection: Binding(get: { value }, set: { edit(change($0)) })) {
      ForEach(choices, id: \.self) { Text(title($0)).tag($0) }
      if !choices.contains(value) {
        Text(title(value)).tag(value).disabled(true)
      }
    }
    .pickerStyle(.navigationLink)
  }

  private func toggle(_ label: LocalizedStringKey, _ value: Bool, _ change: @escaping (Bool) -> ConfigDraft) -> some View {
    Toggle(label, isOn: Binding(get: { value }, set: { edit(change($0)) }))
  }

  private func number(
    _ label: LocalizedStringKey, _ value: Int32, _ type: ConfigNumber, _ change: @escaping (Int32) -> ConfigDraft
  ) -> some View {
    ConfigNumberRow(label: label, value: value, type: type, invalidInputs: $invalidInputs) { edit(change($0)) }
  }
}

extension Shared.Port {
  var title: LocalizedStringKey { self == .a ? "Port A" : "Port B" }
}

extension Contact {
  var title: LocalizedStringKey { self == .ptt ? "PTT" : "CW" }
}

extension LineSource {
  var title: LocalizedStringKey { self == .usb ? "Computer USB port" : "WebSocket" }
}

private extension Preset {
  var title: LocalizedStringKey { self == .voice ? "Voice" : "Digital" }
}

private extension TargetKind {
  var title: LocalizedStringKey {
    switch self {
    case .rs232: return "RS-232"
    case .slotUart: return "Daughterboard UART"
    case .usbAcm: return "USB port (CDC ACM)"
    case .usbCp2105: return "USB port (CP2105)"
    default: return "Unbound"
    }
  }
}

private extension KeyMode {
  var title: LocalizedStringKey {
    switch self {
    case .iambicA: return "Iambic A"
    case .bug: return "Bug"
    case .iambicB: return "Iambic B"
    case .ultimatic: return "Ultimatic"
    default: return "Straight key"
    }
  }
}

private extension Mapping {
  var title: LocalizedStringKey {
    switch self {
    case .aDtr: return "A DTR"
    case .aRts: return "A RTS"
    case .bDtr: return "B DTR"
    case .bRts: return "B RTS"
    default: return "Unmapped"
    }
  }
}

private extension KeyboardKey {
  var title: LocalizedStringKey {
    switch self {
    case .leftCtrl: return "Left Ctrl"
    case .rightCtrl: return "Right Ctrl"
    case .leftAlt: return "Left Alt"
    case .rightAlt: return "Right Alt"
    case .leftGui: return "Left Win / Cmd"
    case .rightGui: return "Right Win / Cmd"
    case .f1: return "F1"
    case .f2: return "F2"
    case .f3: return "F3"
    case .f4: return "F4"
    case .f5: return "F5"
    case .f6: return "F6"
    case .f7: return "F7"
    case .f8: return "F8"
    case .f9: return "F9"
    case .f10: return "F10"
    case .f11: return "F11"
    case .f12: return "F12"
    case .capsLock: return "Caps Lock"
    case .insert: return "Insert"
    case .delete_: return "Delete"
    case .home: return "Home"
    case .end: return "End"
    case .printScreen: return "Print Screen"
    case .scrollLock: return "Scroll Lock"
    case .pause: return "Pause"
    case .numLock: return "Num Lock"
    case .menu: return "Menu"
    default: return "Unmapped"
    }
  }
}
