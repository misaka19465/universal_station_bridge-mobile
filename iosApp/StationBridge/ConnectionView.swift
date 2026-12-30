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

struct ConnectionView: View {
  let state: SessionState
  let session: DeviceSession
  let onLocalNotice: (LocalizedStringKey) -> Void
  let cancelReturn: () -> Void
  @Environment(\.openURL) private var openURL
  @Environment(\.scenePhase) private var scenePhase
  @State private var localNetworkDenied = false

  private var shouldCheckLocalNetwork: Bool {
    state.connection == .failed && !state.occupied && state.identityHelp == nil && scenePhase == .active
  }

  var body: some View {
    List {
      Section {
        LabeledContent {
          ConnectionButton(connection: state.connection) {
            if state.canConnect {
              localNetworkDenied = false
              session.connect()
            } else {
              cancelReturn()
              session.disconnect()
            }
          }
        } label: {
          Text(state.connection.label).font(.headline)
        }
        if let help {
          Text(help).foregroundStyle(.secondary)
        } else if state.connection == .connected && state.deviceInfo == nil {
          Text("This firmware doesn’t report device information. Reconnect manually after a disconnection or when returning to the app.").foregroundStyle(.secondary)
        }
        if localNetworkDenied,
          let url = URL(string: UIApplication.openSettingsURLString)
        {
          Button("App Settings") { openURL(url) }
        }
      }
      if state.canConnect {
        Section("Join the USB hotspot") {
          Label("Connect USB to a 5 V supply. In Wi-Fi settings, join USB-XXXXXX. The last six characters vary by device. No password is needed.", systemImage: "1.circle")
          Label("If your phone says there’s no internet, stay connected to the hotspot.", systemImage: "2.circle")
          Label("Tap the link icon above. Allow local network access if prompted.", systemImage: "3.circle")
        }
      } else if state.connection != .connecting, let snapshot = state.snapshot {
        ModelPresetSection(
          snapshot: snapshot, canChoose: state.canChooseModel, change: state.modelChange
        )
        let status = snapshot.status
        Section("USB status") {
          LabeledContent("Computer USB port") {
            Text(status.usbConnected ? LocalizedStringKey("Connected") : "Not connected")
          }
          LabeledContent("Remote audio") { Text(state.audioLabel) }
        }
        if snapshot.presetState == .selected {
          Section("Device settings") {
            ForEach([ConfigGroup.audio, .serial, .keying, .keyer], id: \.self) { group in
              NavigationLink(group.title, value: group)
            }
          }
        } else if snapshot.presetState == .optional {
          AudioMeters(meters: status.meters)
        }
      }
      if state.connection == .connected || state.connection == .retrying, let info = state.deviceInfo {
        Section("Device information") {
          LabeledContent("Hotspot", value: info.ssid)
          LabeledContent("Hotspot MAC", value: info.apMac)
          LabeledContent("Wi-Fi chip", value: info.chip)
          LabeledContent("Firmware", value: info.firmwareLabel)
          LabeledContent("Configuration version", value: String(info.configVersion))
        }
      }
    }
    .safeAreaInset(edge: .bottom, alignment: .trailing) {
      ConfigActions(state: state, session: session)
    }
    .navigationTitle("Device")
    .navigationDestination(for: ModelSelectionRoute.self) { _ in
      RadioModelView(state: state, session: session)
    }
    .navigationDestination(for: ConfigGroup.self) { group in
      ConfigView(group: group, state: state, session: session, onLocalNotice: onLocalNotice)
    }
    .onChange(of: state.connection) { connection in
      if connection != .failed { localNetworkDenied = false }
    }
    .task(id: shouldCheckLocalNetwork) {
      guard shouldCheckLocalNetwork else { return }
      localNetworkDenied = await LocalNetworkAccess.isDenied()
    }
  }

  private var help: LocalizedStringKey? {
    if let message = state.identityHelp { return message }
    if localNetworkDenied {
      return "In App Settings, allow Local Network so the app can reach USB."
    }
    if state.control.connection == .retrying { return "Keying state unknown. Check the radio and USB." }
    if state.occupied { return "Disconnect the other client from USB, then try again." }
    if state.connection == .failed {
      return "USB didn’t respond. Check that you’re still on the correct USB hotspot, then retry."
    }
    return nil
  }
}

struct ConnectionButton: View {
  let connection: Connection
  let action: () -> Void

  var body: some View {
    Button(action: action) {
      Group {
        switch connection {
        case .failed: Image(systemName: "arrow.clockwise")
        case .connecting: Image(systemName: "xmark")
        case .closed: Image(systemName: "link")
        default:
          Image(systemName: "link")
            .overlay {
              Capsule().frame(width: 25, height: 2)
                .background { Capsule().fill(Color.accentColor).frame(width: 28, height: 5) }
                .rotationEffect(.degrees(45))
            }
        }
      }
      .frame(width: 44, height: 44)
      .foregroundStyle(.white)
      .background(Color.accentColor, in: Circle())
    }
    .buttonStyle(.plain)
    .accessibilityLabel(actionTitle)
  }

  private var actionTitle: LocalizedStringKey {
    switch connection {
    case .closed: return "Connect"
    case .failed: return "Retry"
    case .connecting: return "Cancel"
    default: return "Disconnect"
    }
  }
}

extension SessionState {
  var identityHelp: LocalizedStringKey? {
    if failure == .deviceChanged { return "This hotspot belongs to a different USB. Automatic reconnection stopped. Check the hotspot before retrying." }
    if failure == .deviceInfoUnavailable { return "Couldn’t verify which USB is connected. Check the hotspot and reconnect manually." }
    return nil
  }

  var audioLabel: LocalizedStringKey {
    if audio.connection != .connected && audio.connection != .closed { return audio.connection.label }
    switch direction {
    case .tx: return "Transmitting"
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
