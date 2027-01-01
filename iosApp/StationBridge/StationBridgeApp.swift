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

@main
struct StationBridgeApp: App {
  @Environment(\.scenePhase) private var scenePhase
  private let session: DeviceSession
  private let reception: ReceptionSession
  private let radio: RadioFrequencySession

  init() {
    PlatformFt8Dsp.shared.register(dsp: IosFt8Dsp.shared)
    let session = DeviceSession()
    self.session = session
    self.reception = ReceptionSession(deviceSession: session)
    self.radio = RadioFrequencySession(deviceSession: session)
  }

  var body: some Scene {
    WindowGroup {
      StationTabs(session: session, reception: reception, radio: radio)
    }
    .onChange(of: scenePhase) { phase in
      if phase != .inactive {
        let active = phase == .active
        if active {
          session.setForeground(foreground: true)
          reception.setForeground(foreground: true)
          radio.setForeground(foreground: true)
        } else {
          radio.setForeground(foreground: false)
          reception.setForeground(foreground: false)
          session.setForeground(foreground: false)
        }
      }
    }
  }
}

private enum StationTab: String {
  case device, spectrum, decode, qso, settings

  var showsReceptionHeader: Bool {
    self == .spectrum || self == .decode || self == .qso
  }
}

private struct StationTabs: View {
  let session: DeviceSession
  let reception: ReceptionSession
  let radio: RadioFrequencySession
  @State private var state: SessionState
  @State private var receptionState: ReceptionState
  @State private var rig: RigFrequencyState
  @State private var observation: Shared.Subscription?
  @State private var receptionObservation: Shared.Subscription?
  @State private var radioObservation: Shared.Subscription?
  @SceneStorage("selectedTab") private var tab = StationTab.device
  @State private var source: StationTab?
  @AppStorage("theme") private var theme = ThemeChoice.system
  @AppStorage("keepAwake") private var keepAwake = false
  @AppStorage("callsign") private var callsign = ""
  @AppStorage("noiseReduction") private var noiseReduction = false
  @AppStorage("decodeDepth") private var decodeDepthRaw = "DEEP"
  @AppStorage("txFreqHz") private var txFreqHz = 1500
  @State private var localNotice: LocalNotice?
  @Environment(\.scenePhase) private var scenePhase

  init(session: DeviceSession, reception: ReceptionSession, radio: RadioFrequencySession) {
    self.session = session
    self.reception = reception
    self.radio = radio
    _state = State(initialValue: session.currentState)
    _receptionState = State(initialValue: reception.currentState)
    _rig = State(initialValue: radio.currentState)
  }

  private var preventSleep: Bool {
    scenePhase == .active && keepAwake && state.receivingAudio
  }

  private var showFrequency: Bool {
    tab.showsReceptionHeader && receptionState.activeIsFt8
  }

  var body: some View {
    TabView(selection: Binding(get: { tab }, set: { select($0) })) {
      NavigationStack {
        ConnectionView(state: state, session: session, onLocalNotice: { localNotice = LocalNotice(message: $0) }) {
          source = nil
        }
      }
      .tabItem { Label("Device", systemImage: "radio") }
      .tag(StationTab.device)

      NavigationStack {
        SpectrumView(
          state: state,
          receptionState: receptionState,
          reception: reception,
          rig: rig,
          selectFrequency: { radio.selectFrequency(freqHz: $0) },
          openDevice: openDevice
        )
      }
      .tabItem { Label("Spectrum", systemImage: "waveform") }
      .tag(StationTab.spectrum)

      NavigationStack {
        DecodeView(
          state: state,
          receptionState: receptionState,
          reception: reception,
          rig: rig,
          selectFrequency: { radio.selectFrequency(freqHz: $0) },
          openDevice: openDevice
        )
      }
      .tabItem { Label("Decode", systemImage: "text.bubble") }
      .tag(StationTab.decode)

      NavigationStack {
        ReceptionHeader(
          state: state, receptionState: receptionState, reception: reception,
          rig: rig, selectFrequency: { radio.selectFrequency(freqHz: $0) }
        ) {}
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(Color(.systemGroupedBackground).ignoresSafeArea(edges: .top))
        .toolbar(.hidden, for: .navigationBar)
      }
      .tabItem { Label("QSO", systemImage: "arrow.left.arrow.right") }
      .tag(StationTab.qso)

      NavigationStack {
        SettingsView(theme: $theme, keepAwake: $keepAwake) {
          localNotice = LocalNotice(message: $0)
        }
      }
      .tabItem { Label("Settings", systemImage: "gearshape") }
      .tag(StationTab.settings)
    }
    .overlay(alignment: .top) {
      SaveFeedback(state: state, session: session, localNotice: $localNotice)
    }
    .preferredColorScheme(theme.colorScheme)
    .onAppear {
      observation = session.observe { state = $0 }
      receptionObservation = reception.observe { receptionState = $0 }
      radioObservation = radio.observe { rig = $0 }
      syncPreferences()
      reception.setTxFreqHz(freqHz: Int32(txFreqHz))
      if tab.showsReceptionHeader { reception.activate() }
      syncFrequencySession()
      UIApplication.shared.isIdleTimerDisabled = preventSleep
    }
    .onChange(of: tab.showsReceptionHeader) { if $0 { reception.activate() } }
    .onChange(of: showFrequency) { _ in syncFrequencySession() }
    .onChange(of: callsign) { _ in syncPreferences() }
    .onChange(of: noiseReduction) { _ in syncPreferences() }
    .onChange(of: decodeDepthRaw) { _ in syncPreferences() }
    .onChange(of: txFreqHz) { reception.setTxFreqHz(freqHz: Int32($0)) }
    .onChange(of: preventSleep) { UIApplication.shared.isIdleTimerDisabled = $0 }
    .onChange(of: state.connection) { connection in
      if connection == .connected, let source {
        select(source)
      }
    }
    .onDisappear {
      observation?.cancel()
      observation = nil
      receptionObservation?.cancel()
      receptionObservation = nil
      radioObservation?.cancel()
      radioObservation = nil
      radio.stop()
      UIApplication.shared.isIdleTimerDisabled = false
    }
  }

  private func syncFrequencySession() {
    if showFrequency { radio.start() }
    else { radio.stop() }
  }

  private func syncPreferences() {
    reception.updatePreferences(
      ownCallsign: callsign,
      noiseReduction: noiseReduction,
      decodeDepth: DecodeMath.shared.parseDecodeDepth(name: decodeDepthRaw)
    )
  }

  private func select(_ destination: StationTab) {
    source = nil
    tab = destination
  }

  private func openDevice() {
    source = tab
    tab = .device
  }
}
