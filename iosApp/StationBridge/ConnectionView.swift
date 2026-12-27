import Shared
import SwiftUI

struct ConnectionView: View {
  let state: SessionState
  let session: DeviceSession
  let cancelReturn: () -> Void

  var body: some View {
    List {
      Section {
        VStack(alignment: .leading, spacing: 8) {
          Text(state.connection.label).font(.headline)
          if let help {
            Text(help).foregroundStyle(.secondary)
          }
        }
        Button(actionTitle) {
          if state.canConnect {
            session.connect()
          } else {
            cancelReturn()
            session.disconnect()
          }
        }
      }
      if let status = state.snapshot?.status {
        Section("USB status") {
          LabeledContent("Computer USB link") {
            Text(status.usbConnected ? LocalizedStringKey("Connected") : "Not connected")
          }
          LabeledContent("TX inhibit") {
            Text(status.txDisabled ? LocalizedStringKey("On") : "Off")
          }
          LabeledContent("Configuration") {
            switch status.storage {
            case .saved: Text("Saved")
            case .saving: Text("Saving…")
            default: Text("Save failed")
            }
          }
        }
      }
      Section("Connections") {
        LabeledContent("Control") { Text(state.control.label) }
        LabeledContent("Audio") { Text(state.audioLabel) }
        LabeledContent("Serial A") { Text(state.a.label) }
        LabeledContent("Serial B") { Text(state.b.label) }
      }
    }
    .navigationTitle("Device")
  }

  private var help: LocalizedStringKey? {
    switch state.connection {
    case .closed: return "Join the Wi-Fi network whose name starts with “USB-”."
    case .failed:
      return state.occupied
        ? "Disconnect the other client from USB, then try again."
        : "Check that you joined the correct USB hotspot and allowed local network access."
    default:
      return state.control.connection == .retrying ? "Keying state unknown. Check the radio and USB." : nil
    }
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

extension SessionState {
  var audioLabel: LocalizedStringKey {
    if direction == .tx { return "Sending" }
    switch reception {
    case .waiting: return "Waiting for audio"
    case .muted: return "RX muted"
    case .silent: return "Silent audio"
    case .receiving: return "Receiving"
    default: return audio.label
    }
  }
}

private extension EndpointState {
  var label: LocalizedStringKey {
    failure == .occupied ? "In use" : connection.label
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
