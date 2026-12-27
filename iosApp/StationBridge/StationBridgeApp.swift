import Shared
import SwiftUI

@main
struct StationBridgeApp: App {
  @Environment(\.scenePhase) private var scenePhase
  private let session = DeviceSession()

  var body: some Scene {
    WindowGroup {
      ConnectionView(session: session)
    }
    .onChange(of: scenePhase) { phase in
      if phase != .inactive {
        session.setForeground(foreground: phase == .active)
      }
    }
  }
}

private struct ConnectionView: View {
  let session: DeviceSession
  @State private var state: SessionState
  @State private var observation: Shared.Subscription?

  init(session: DeviceSession) {
    self.session = session
    _state = State(initialValue: session.currentState)
  }

  var body: some View {
    NavigationStack {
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
              session.disconnect()
            }
          }
        }
        Section("Connections") {
          LabeledContent("Control") { Text(state.control.label) }
          LabeledContent("Audio") { Text(audioLabel) }
          LabeledContent("Serial A") { Text(state.a.label) }
          LabeledContent("Serial B") { Text(state.b.label) }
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
      }
      .navigationTitle("USB Mobile")
    }
    .onAppear {
      observation = session.observe { state = $0 }
    }
    .onDisappear {
      observation?.cancel()
      observation = nil
    }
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

  private var audioLabel: LocalizedStringKey {
    if state.direction == .tx { return "Sending" }
    switch state.reception {
    case .muted: return "RX muted"
    case .silent: return "Silent audio"
    case .receiving: return "Receiving"
    default: return state.audio.label
    }
  }
}

private extension EndpointState {
  var label: LocalizedStringKey {
    failure == .occupied ? "In use" : connection.label
  }
}

private extension Connection {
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
