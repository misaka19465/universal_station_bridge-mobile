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

struct FrequencyButton: View {
  let rig: RigFrequencyState
  let enabled: Bool
  let open: () -> Void

  private var reading: Text {
    if let mhz = rig.effectiveFreqMhzString { return Text("\(mhz) MHz") }
    return Text("Select frequency")
  }

  var body: some View {
    Button(action: open) {
      HStack(spacing: 4) {
        reading
          .font(.title3.weight(.semibold).monospacedDigit())
          .lineLimit(1)
          .minimumScaleFactor(0.75)
        if rig.changingFrequency {
          ProgressView().controlSize(.small)
        } else if enabled {
          Image(systemName: "chevron.down").font(.caption.weight(.semibold))
        }
      }
      .padding(.top, 2)
      .frame(minHeight: 44, alignment: .top)
      .contentShape(Rectangle())
    }
    .disabled(!enabled)
    .accessibilityLabel("Select frequency")
    .accessibilityValue(reading)
  }
}

struct FrequencyNotice: View {
  let notice: DialNotice

  private var message: LocalizedStringKey? {
    switch notice {
    case .rejected: return "The radio did not switch to the requested frequency."
    case .unconfirmed: return "Frequency unconfirmed. Check the radio."
    default: return nil
    }
  }

  var body: some View {
    if let message {
      Text(message)
        .font(.footnote)
        .foregroundStyle(Color.red)
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 8))
        .padding(.horizontal, 16)
        .padding(.vertical, 4)
    }
  }
}

struct FrequencyPicker: View {
  let rig: RigFrequencyState
  let select: (Int64) -> Void
  @Environment(\.dismiss) private var dismiss
  @State private var entering = false
  @State private var input = ""

  private var entry: Ft8Frequency? { rig.parseFrequencyKhz(input: input) }

  var body: some View {
    let options = rig.ft8DialOptions
    NavigationStack {
      VStack(spacing: 0) {
        if !rig.supportsFrequencyControl {
          Text("This selection only labels the frequency. Tune the radio manually.")
            .font(.footnote).foregroundStyle(.secondary).padding(.horizontal).padding(.bottom, 8)
        } else if rig.source == .manualFallback {
          Text("Frequency unconfirmed. Check the radio.")
            .font(.footnote).foregroundStyle(.secondary).padding(.horizontal).padding(.bottom, 8)
        }
        ScrollViewReader { proxy in
          List(options, id: \.freqHz) { option in
            frequencyRow(option)
              .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
          }
          .listStyle(.plain)
          .onAppear {
            if let current = options.first(where: { rig.isCurrentFrequency(freqHz: $0.freqHz) }) {
              proxy.scrollTo(current.freqHz, anchor: .center)
            }
          }
        }
      }
      .navigationTitle("FT8 frequencies")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button { dismiss() } label: { Label("Cancel", systemImage: "xmark") }
        }
        ToolbarItem(placement: .primaryAction) {
          Button("Enter") {
            input = ""
            entering = true
          }
        }
      }
      .alert("Enter frequency", isPresented: $entering) {
        TextField("Frequency (kHz)", text: $input).keyboardType(.decimalPad)
        Button("Cancel", role: .cancel) {}
        Button(rig.supportsFrequencyControl ? LocalizedStringKey("Switch") : LocalizedStringKey("Mark")) {
          if let entry { select(entry.freqHz) }
        }
        .disabled(entry.map { rig.isCurrentFrequency(freqHz: $0.freqHz) } ?? true)
      } message: {
        if !input.isEmpty && entry == nil {
          Text("Enter a frequency in a supported band with up to three decimal places.")
        }
      }
    }
  }

  private func frequencyRow(_ option: Ft8Frequency) -> some View {
    let current = rig.isCurrentFrequency(freqHz: option.freqHz)
    let spoken = String(localized: "\(option.displayMhz) MHz (\(option.bandName))")
    return Button {
      select(option.freqHz)
    } label: {
      HStack(spacing: 12) {
        Text("\(option.pickerMhz) MHz (\(option.bandName))")
          .font(.body.monospaced().weight(current ? .semibold : .regular))
          .foregroundStyle(current ? Color.accentColor : Color.primary)
          .lineLimit(1)
          .minimumScaleFactor(0.65)
          .frame(maxWidth: 260, alignment: .leading)
        Image(systemName: "checkmark")
          .font(.body.weight(.semibold))
          .foregroundStyle(Color.accentColor)
          .opacity(current ? 1 : 0)
          .accessibilityHidden(true)
      }
      .padding(.vertical, 6)
      .frame(maxWidth: .infinity, minHeight: 44)
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityLabel(option.primary ? Text("Primary frequency, \(spoken)") : Text(verbatim: spoken))
    .accessibilityAddTraits(current ? .isSelected : [])
    .listRowBackground(current ? Color.accentColor.opacity(0.11) : Color.clear)
  }
}
