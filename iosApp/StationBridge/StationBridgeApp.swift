import Shared
import SwiftUI

@main
struct StationBridgeApp: App {
  @Environment(\.scenePhase) private var scenePhase
  private let session = DeviceSession()

  init() {
    PlatformFt8Dsp.shared.register(dsp: IosFt8Dsp.shared)
  }

  var body: some Scene {
    WindowGroup {
      StationTabs(session: session)
    }
    .onChange(of: scenePhase) { phase in
      if phase != .inactive {
        session.setForeground(foreground: phase == .active)
      }
    }
  }
}

private enum StationTab: String {
  case device, spectrum, decode, settings
}

private struct StationTabs: View {
  let session: DeviceSession
  @State private var state: SessionState
  @State private var observation: Shared.Subscription?
  @SceneStorage("selectedTab") private var tab = StationTab.device
  @State private var source: StationTab?
  @AppStorage("theme") private var theme = ThemeChoice.system
  @AppStorage("keepAwake") private var keepAwake = false
  @State private var localNotice: LocalNotice?
  @Environment(\.scenePhase) private var scenePhase

  init(session: DeviceSession) {
    self.session = session
    _state = State(initialValue: session.currentState)
  }

  private var preventSleep: Bool {
    scenePhase == .active && keepAwake && state.receivingAudio
  }

  var body: some View {
    TabView(selection: Binding(get: { tab }, set: select)) {
      NavigationStack {
        ConnectionView(state: state, session: session, onLocalNotice: { localNotice = LocalNotice(message: $0) }) {
          source = nil
        }
      }
      .tabItem { Label("Device", systemImage: "radio") }
      .tag(StationTab.device)

      NavigationStack {
        SpectrumView(state: state, openDevice: openDevice)
      }
      .tabItem { Label("Spectrum", systemImage: "waveform") }
      .tag(StationTab.spectrum)

      NavigationStack {
        DecodeView(state: state, openDevice: openDevice)
      }
      .tabItem { Label("Decode", systemImage: "text.bubble") }
      .tag(StationTab.decode)

      NavigationStack {
        SettingsView(theme: $theme, keepAwake: $keepAwake)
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
      UIApplication.shared.isIdleTimerDisabled = preventSleep
    }
    .onChange(of: preventSleep) { UIApplication.shared.isIdleTimerDisabled = $0 }
    .onChange(of: state.connection) { connection in
      if connection == .connected, let source {
        select(source)
      }
    }
    .onDisappear {
      observation?.cancel()
      observation = nil
      UIApplication.shared.isIdleTimerDisabled = false
    }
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
