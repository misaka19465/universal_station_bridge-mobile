import Shared
import SwiftUI

struct SpectrumView: View {
  let state: SessionState
  let openDevice: () -> Void
  let retry: () -> Void

  var body: some View {
    List {
      ReceptionPanel(
        state: state, icon: "waveform",
        detail: "This version shows audio status and input level only.", openDevice: openDevice, retry: retry
      )
    }
    .navigationTitle("Spectrum")
  }
}

struct DecodeView: View {
  let state: SessionState
  let openDevice: () -> Void
  let retry: () -> Void
  @State private var mode = DigitalMode.ft8

  var body: some View {
    List {
      Picker("Mode", selection: $mode) {
        let ft8 = DigitalMode.ft8
        Text("\(ft8.name) · \(Int(ft8.periodSeconds)) s").tag(ft8)
      }
      .pickerStyle(.navigationLink)
      ReceptionPanel(
        state: state, icon: "text.bubble",
        detail: "FT8 decoding is unavailable in this version.", openDevice: openDevice, retry: retry
      )
    }
    .navigationTitle("Decode")
  }
}

private struct ReceptionPanel: View {
  let state: SessionState
  let icon: String
  let detail: LocalizedStringKey
  let openDevice: () -> Void
  let retry: () -> Void

  private var online: Bool { state.connection == .connected }

  private var help: LocalizedStringKey {
    if !online { return "Connect to USB to receive audio from the radio." }
    if state.audio.connection == .failed {
      return state.audio.failure == .occupied
        ? "The audio connection is in use. You can still configure USB."
        : "Audio connection failed. You can still configure USB."
    }
    switch state.reception {
    case .muted: return "RX audio is muted on USB."
    case .silent: return "Check the audio cable from the radio to USB. Check the radio output level, RX mute and gain."
    default: return detail
    }
  }

  var body: some View {
    VStack(spacing: 12) {
      Image(systemName: icon).font(.largeTitle).foregroundStyle(.tint).accessibilityHidden(true)
      Text(online ? state.audioLabel : state.connection.label).font(.title2.bold())
      Text(help).foregroundStyle(.secondary)
      if online && state.receivingAudio {
        if let peak = state.snapshot?.status.meters.rxPeakDb10 {
          Text("RX peak \(peak.doubleValue / 10, specifier: "%.1f") dBFS")
            .monospacedDigit()
        } else {
          Text("RX peak unavailable")
        }
      }
      if online && state.audio.connection == .failed {
        Button("Retry", action: retry).buttonStyle(.borderedProminent)
      }
      if !online {
        Button("Go to Device", action: openDevice)
          .buttonStyle(.borderedProminent)
          .controlSize(.large)
      }
    }
    .multilineTextAlignment(.center)
    .padding(.vertical, 24)
    .frame(maxWidth: .infinity)
    .listRowBackground(Color.clear)
  }
}
