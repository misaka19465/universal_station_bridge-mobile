import Shared
import SwiftUI

struct ConnectionView: View {
  let state: SessionState
  let session: DeviceSession
  let cancelReturn: () -> Void
  @Environment(\.openURL) private var openURL

  var body: some View {
    List {
      Section {
        LabeledContent {
          Button(actionTitle) {
            if state.canConnect {
              session.connect()
            } else {
              cancelReturn()
              session.disconnect()
            }
          }
          .buttonStyle(.borderedProminent)
        } label: {
          Text(state.connection.label).font(.headline)
        }
        if let help {
          Text(help).foregroundStyle(.secondary)
        }
        if state.connection == .failed && !state.occupied,
          let url = URL(string: UIApplication.openSettingsURLString)
        {
          Button("App Settings") { openURL(url) }
        }
      }
      if state.canConnect {
        Section("Join the USB hotspot") {
          Label("Connect USB to a 5 V supply. In Wi-Fi settings, join USB-XXXXXX. The last six characters vary by device. No password is needed.", systemImage: "1.circle")
          Label("If your phone says there’s no internet, stay connected to the hotspot.", systemImage: "2.circle")
          Label("Return here, tap Connect and allow local network access when prompted.", systemImage: "3.circle")
        }
      } else if state.connection != .connecting, let snapshot = state.snapshot {
        ModelPresetSection(
          snapshot: snapshot, canChoose: state.canChooseModel, change: state.modelChange,
          confirm: { session.confirmModel(base: $0, model: $1) }
        )
        let status = snapshot.status
        Section("USB status") {
          LabeledContent("Computer USB link") {
            Text(status.usbConnected ? LocalizedStringKey("Connected") : "Not connected")
          }
          LabeledContent("Phone audio") { Text(state.audioLabel) }
          LabeledContent("TX inhibit") {
            Text(status.txDisabled ? LocalizedStringKey("On") : "Off")
          }
          LabeledContent("Configuration") { status.storageLabel }
        }
      }
    }
    .navigationTitle("Device")
  }

  private var help: LocalizedStringKey? {
    if state.control.connection == .retrying { return "Keying state unknown. Check the radio and USB." }
    if state.occupied { return "Disconnect the other client from USB, then try again." }
    if state.connection == .failed {
      return "USB didn’t respond. Check the hotspot and local network access, then retry."
    }
    return nil
  }

  private var actionTitle: LocalizedStringKey {
    switch state.connection {
    case .closed: return "Connect"
    case .failed: return "Retry"
    case .connecting: return "Cancel"
    default: return "Disconnect"
    }
  }
}

private extension DeviceStatus {
  @ViewBuilder var storageLabel: some View {
    switch storage {
    case .saved: Text(model == 0 ? LocalizedStringKey("No active preset") : "Saved")
    case .saving: Text("Applied · Saving…")
    default:
      if model == 0 {
        Text("Storage error (0x\(storageHex))")
      } else {
        Text("Applied · Save failed (0x\(storageHex))")
      }
    }
  }
}

extension SessionState {
  var audioLabel: LocalizedStringKey {
    switch direction {
    case .tx: return "Sending"
    case .rx:
      switch reception {
      case .muted: return "RX muted"
      case .silent: return "Receiving · Silent"
      case .waiting: return "Receiving · Waiting for audio"
      default: return "Receiving"
      }
    default: return "Off"
    }
  }
}

extension Connection {
  var label: LocalizedStringKey {
    switch self {
    case .closed: return "Not connected"
    case .connecting: return "Connecting…"
    case .connected: return "Connected"
    case .retrying: return "Reconnecting…"
    default: return "Connection failed"
    }
  }
}
