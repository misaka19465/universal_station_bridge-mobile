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
    let route = draft.route(port: port)
    let target = route.target
    return Section(port.title) {
      let current = status.port(port: port)
      if current.routing.target.kind != .none {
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
      if target.kind != .none {
        choice("Writer", route.writer, [.usb, .websocket], { $0.title }) {
          draft.withWriter(port: port, writer: $0)
        }
      }
    }
  }

  private func key(_ contact: Contact) -> some View {
    let key = draft.key(contact: contact)
    return Section(contact.title) {
      LabeledContent("Contact state") {
        if contact.timedOut(status: status) {
          Text("Timed out")
        } else if contact.closed(status: status) {
          Text("Closed")
        } else {
          Text(contact.ready(status: status) ? LocalizedStringKey("Open") : "Not ready")
        }
      }
      if draft.supports(contact: contact) {
        ForEach([Writer.usb, .websocket], id: \.self) { source in
          let line = source == .usb ? key.usb : key.webSocket
          choice(source.title, line, draft.mappings, { $0.title }) {
            draft.withMapping(contact: contact, source: source, line: $0)
          }
        }
        number("Keyboard HID usage", key.usage, .usage) { draft.withUsage(contact: contact, value: $0) }
        number("Closure limit (s)", key.limitSeconds, .seconds) { draft.withLimit(contact: contact, seconds: $0) }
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

extension Writer {
  var title: LocalizedStringKey { self == .usb ? "USB port" : "WebSocket" }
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
