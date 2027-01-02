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
  private let qso: Ft8QsoSession

  init() {
    PlatformFt8Dsp.shared.register(dsp: IosFt8Dsp.shared)
    let session = DeviceSession()
    self.session = session
    let reception = ReceptionSession(deviceSession: session)
    let radio = RadioFrequencySession(deviceSession: session)
    self.reception = reception
    self.radio = radio
    self.qso = Ft8QsoSession(device: session, reception: reception, radio: radio)
  }

  var body: some Scene {
    WindowGroup {
      StationTabs(session: session, reception: reception, radio: radio, qso: qso)
    }
    .onChange(of: scenePhase) { phase in
      if phase != .inactive {
        let active = phase == .active
        if active {
          session.setForeground(foreground: true)
          reception.setForeground(foreground: true)
          radio.setForeground(foreground: true)
        } else {
          qso.stop()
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
  let qso: Ft8QsoSession
  @State private var contact: Ft8Contact
  @State private var qsoObservation: Shared.Subscription?
  @State private var dxObservation: Shared.Subscription?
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
  @AppStorage("grid") private var grid = ""
  private var audio = AudioTuning()
  @State private var localNotice: LocalNotice?
  @Environment(\.scenePhase) private var scenePhase

  init(session: DeviceSession, reception: ReceptionSession, radio: RadioFrequencySession, qso: Ft8QsoSession) {
    self.session = session
    self.reception = reception
    self.radio = radio
    self.qso = qso
    _contact = State(initialValue: qso.currentState)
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

  private var decodeReply: ((MessageEntry, Bool) -> Void)? {
    guard !contact.armed else { return nil }
    return reply
  }

  private var tabs: some View {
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
          openDevice: openDevice,
          locked: contact.armed
        )
        .safeAreaInset(edge: .bottom) {
          if contact.armed { ContactActions(state: state, qso: qso, contact: contact) }
        }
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
          openDevice: openDevice,
          reply: decodeReply
        )
        .safeAreaInset(edge: .bottom) {
          if receptionState.activeIsFt8 && (contact.armed || !contact.dxCall.isEmpty) {
            ContactActions(state: state, qso: qso, contact: contact)
          }
        }
      }
      .tabItem { Label("Decode", systemImage: "text.bubble") }
      .tag(StationTab.decode)

      NavigationStack {
        QsoView(
          state: state, receptionState: receptionState, reception: reception, rig: rig,
          selectFrequency: { radio.selectFrequency(freqHz: $0) }, qso: qso, contact: contact, reply: reply
        )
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
  }

  var body: some View {
    tabs
      .overlay(alignment: .top) {
        SaveFeedback(state: state, session: session, localNotice: $localNotice)
      }
      .preferredColorScheme(theme.colorScheme)
      .onAppear {
        observation = session.observe { state = $0 }
        receptionObservation = reception.observe { receptionState = $0 }
        radioObservation = radio.observe { rig = $0 }
        qsoObservation = qso.observe { contact = $0 }
        dxObservation = qso.observeDx(tuning: { audio.value }, apply: { audio.value = $0 })
        syncPreferences()
        qso.setStation(callsign: callsign, grid: grid)
        reception.setTxFreqHz(freqHz: audio.value.txHz)
        if tab.showsReceptionHeader { reception.activate() }
        syncFrequencySession()
        UIApplication.shared.isIdleTimerDisabled = preventSleep
      }
      .onChange(of: tab.showsReceptionHeader) { if $0 { reception.activate() } }
      .onChange(of: showFrequency) { _ in syncFrequencySession() }
      .onChange(of: callsign) { _ in
        syncPreferences()
        qso.setStation(callsign: callsign, grid: grid)
      }
      .onChange(of: grid) { _ in qso.setStation(callsign: callsign, grid: grid) }
      .onChange(of: noiseReduction) { _ in syncPreferences() }
      .onChange(of: decodeDepthRaw) { _ in syncPreferences() }
      .onChange(of: audio.value.txHz) { reception.setTxFreqHz(freqHz: $0) }
      .onChange(of: preventSleep) { UIApplication.shared.isIdleTimerDisabled = $0 }
      .onChange(of: state.connection) { connection in
        if connection == .connected, let source {
          select(source)
        }
      }
      .onDisappear {
        qso.stop()
        dxObservation?.cancel()
        dxObservation = nil
        qsoObservation?.cancel()
        qsoObservation = nil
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

  private func reply(_ row: MessageEntry, _ start: Bool) {
    guard !contact.armed, let message = row.message else { return }
    guard let next = qso.prepare(message: message, utc: row.utcMillis, tuning: audio.value) else {
      select(.qso)
      return
    }
    audio.value = next
    if start {
      select(.qso)
      qso.start(tuning: next)
    }
  }

  private func select(_ destination: StationTab) {
    if !destination.showsReceptionHeader { qso.stop() }
    source = nil
    tab = destination
  }

  private func openDevice() {
    qso.stop()
    source = tab
    tab = .device
  }
}
