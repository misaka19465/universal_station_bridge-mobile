import Shared
import SwiftUI

struct SpectrumView: View {
  let state: SessionState
  let receptionState: ReceptionState
  let openDevice: () -> Void

  var body: some View {
    List {
      ReceptionPanel(
        state: state,
        receptionState: receptionState,
        icon: "waveform",
        detail: "Receiving audio from USB and updating spectrum frames.",
        openDevice: openDevice
      )
      if receptionState.active && state.connection == .connected {
        SlotSyncSection(state: state, receptionState: receptionState)
      }
      if let interruption = receptionState.lastInterruption, interruption.reason != .transmitted {
        InterruptionSection(interruption: interruption)
      }
    }
    .navigationTitle("Spectrum")
  }
}

struct DecodeView: View {
  let state: SessionState
  let receptionState: ReceptionState
  let reception: ReceptionSession
  let openDevice: () -> Void
  @State private var mode = DigitalMode.ft8

  var body: some View {
    List {
      Picker("Mode", selection: $mode) {
        let ft8 = DigitalMode.ft8
        Text("\(ft8.name) · \(Int(ft8.periodSeconds)) s").tag(ft8)
      }
      .pickerStyle(.navigationLink)
      .onChange(of: mode) { reception.selectMode(mode: $0) }

      if receptionState.active && state.connection == .connected {
        SlotSyncSection(state: state, receptionState: receptionState)
      }
      if let interruption = receptionState.lastInterruption, interruption.reason != .transmitted {
        InterruptionSection(interruption: interruption)
      }

      let visibleSlots = receptionState.visibleFt8Slots
      if !visibleSlots.isEmpty {
        ForEach(visibleSlots, id: \.sequenceId) { slot in
          Section(slot.formattedSlotUtc) {
            ForEach(Array(slot.messages.enumerated()), id: \.offset) { _, message in
              DecodedMessageRow(message: message, reception: reception)
            }
          }
        }
        if state.connection != .connected {
          Section {
            Button("Go to Device", action: openDevice)
          }
        }
      } else {
        ReceptionPanel(
          state: state,
          receptionState: receptionState,
          icon: "text.bubble",
          detail: "Aligned to UTC slots and listening for FT8 signals.",
          openDevice: openDevice
        )
      }
    }
    .navigationTitle("Decode")
  }
}

private struct ReceptionPanel: View {
  let state: SessionState
  let receptionState: ReceptionState
  let icon: String
  let detail: LocalizedStringKey
  let openDevice: () -> Void

  private var online: Bool { state.connection == .connected }

  private var headline: LocalizedStringKey {
    if !receptionState.active {
      return online ? state.audioLabel : state.connection.label
    }
    return receptionState.status.label
  }

  private var help: LocalizedStringKey {
    if !online {
      if state.occupied { return "Disconnect the other client from USB, then try again." }
      if state.connection == .retrying {
        return "Audio stream interrupted. Reconnecting and waiting for a fresh slot."
      }
      return "Connect to USB to receive audio from the radio."
    }
    if receptionState.status == .muted || state.reception == .muted {
      return "RX audio is muted on USB."
    }
    if receptionState.status == .silent || state.reception == .silent {
      return "Check the audio cable from the radio to USB. Check the radio output level, RX mute and gain."
    }
    switch receptionState.status {
    case .clockJumped:
      return "UTC clock jumped. Incomplete slot discarded; re-aligning to the next boundary."
    case .modelSwitching:
      return "Applying preset…"
    case .waitingSlot:
      return "Waiting for the next UTC boundary so a complete slot can be decoded."
    case .reconnecting:
      return "Audio stream interrupted. Reconnecting and waiting for a fresh slot."
    case .dspUnavailable:
      return "FT8 signal processor failed to initialize on this device."
    default:
      return detail
    }
  }

  var body: some View {
    VStack(spacing: 12) {
      Image(systemName: icon).font(.largeTitle).foregroundStyle(.tint).accessibilityHidden(true)
      Text(headline).font(.title2.bold())
      Text(help).foregroundStyle(.secondary)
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

private struct SlotSyncSection: View {
  let state: SessionState
  let receptionState: ReceptionState

  var body: some View {
    let sync = receptionState.sync
    let remainingSec = max(0, (Int(sync.remainingMillis) + 999) / 1000)
    Section("Reception") {
      VStack(alignment: .leading, spacing: 8) {
        HStack {
          Text(receptionState.status.label).font(.headline)
          Spacer()
          Text("UTC \(sync.formattedUtc)")
            .font(.subheadline.monospacedDigit())
            .foregroundStyle(.secondary)
        }
        ProgressView(value: Double(sync.progress), total: 1.0)
        HStack {
          Group {
            if receptionState.isDecoding {
              Text("Decoding slot…")
            } else if sync.aligned {
              Text("\(Int(sync.elapsedMillis / 1000)) / \(Int(sync.periodSeconds)) s")
            } else {
              Text("Next slot in \(remainingSec) s")
            }
          }
          .font(.subheadline)
          .foregroundStyle(.secondary)
          Spacer()
          if let phonePeak = receptionState.audioPeakDbfs {
            Text("RX peak \(phonePeak.doubleValue, specifier: "%.1f") dBFS")
              .font(.subheadline.monospacedDigit())
              .foregroundStyle(.secondary)
          } else if let adcPeak = state.snapshot?.status.meters.rxPeakDb10 {
            Text("RX peak \(adcPeak.doubleValue / 10, specifier: "%.1f") dBFS")
              .font(.subheadline.monospacedDigit())
              .foregroundStyle(.secondary)
          } else {
            Text("RX peak unavailable")
              .font(.subheadline)
              .foregroundStyle(.secondary)
          }
        }
        if receptionState.noDecodesAfterCompleteSlot {
          Text("Audio is receiving normally, but no valid FT8 messages were decoded.")
            .font(.footnote)
            .foregroundStyle(.secondary)
        }
      }
      .padding(.vertical, 4)
    }
  }
}

private struct InterruptionSection: View {
  let interruption: SlotInterruption

  private var description: LocalizedStringKey {
    switch interruption.reason {
    case .disconnected:
      return "Audio disconnected. Incomplete slot discarded; earlier results kept."
    case .audioDropout:
      return "Audio stream gap detected. Incomplete slot discarded."
    case .clockJump:
      return "UTC clock jump detected. Re-aligning slot timing."
    case .modelChanged:
      return "Radio preset changed. Separated old and new audio samples."
    case .backgrounded:
      return "Reception paused while in background. Earlier results kept."
    default:
      return "Audio stream gap detected. Incomplete slot discarded."
    }
  }

  var body: some View {
    Section {
      VStack(alignment: .leading, spacing: 4) {
        Text(description).font(.subheadline)
        Text("UTC \(interruption.formattedTimeRange)")
          .font(.caption.monospacedDigit())
          .foregroundStyle(.secondary)
      }
      .padding(.vertical, 2)
    }
  }
}

private struct DecodedMessageRow: View {
  let message: Ft8Message
  let reception: ReceptionSession

  var body: some View {
    let text = reception.formatMessage(message: message, showWeakPrefix: false)
    let snr = message.hasSnr ? "\(message.snr >= 0 ? "+" : "")\(message.snr) dB" : "--"
    let dt = String(format: "%.1f s", Double(message.timeSec))
    let freq = "\(Int(message.freqHz.rounded())) Hz"
    VStack(alignment: .leading, spacing: 4) {
      Text(text).font(.body.monospaced())
      HStack(spacing: 12) {
        Text(snr)
        Text(dt)
        Text(freq)
      }
      .font(.caption.monospacedDigit())
      .foregroundStyle(.secondary)
    }
    .accessibilityElement(children: .combine)
  }
}

extension ReceptionStatus {
  var label: LocalizedStringKey {
    switch self {
    case .connecting: return "Connecting…"
    case .occupied: return "USB in use"
    case .reconnecting: return "Reconnecting…"
    case .transmitting: return "Sending"
    case .waitingAudio: return "Receiving · Waiting for audio"
    case .muted: return "RX muted"
    case .silent: return "Receiving · Silent"
    case .modelSwitching: return "Applying preset…"
    case .clockJumped: return "Clock changed"
    case .waitingSlot: return "Waiting for full slot"
    case .receiving: return "Receiving"
    case .dspUnavailable: return "Decoder unavailable"
    default: return "Not connected"
    }
  }
}
