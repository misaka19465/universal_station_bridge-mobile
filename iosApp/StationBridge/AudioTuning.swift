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

@preconcurrency import Shared
import SwiftUI

struct AudioTuning: DynamicProperty {
  @AppStorage("spectrumWidth") private var width = Int(SpectrumWidth.shared.defaultHz)
  @AppStorage("sameFrequency") private var sameFrequency = false
  @AppStorage("holdTx") private var holdTx = false
  @AppStorage("txFreqHz") private var tx = 1500
  @AppStorage("rxFreqHz") private var rx = 1500

  var value: Ft8Tuning {
    get {
      Ft8Tuning(
        rxHz: Int32(clamping: rx), txHz: Int32(clamping: tx), sameFrequency: sameFrequency,
        holdTx: holdTx, widthHz: Int32(width)
      ).normalized()
    }
    nonmutating set {
      rx = Int(newValue.rxHz)
      tx = Int(newValue.txHz)
      sameFrequency = newValue.sameFrequency
      holdTx = newValue.holdTx
    }
  }
}

struct LinkButton: View {
  private var audio = AudioTuning()

  var body: some View {
    Button {
      audio.value = audio.value.toggleLink()
    } label: {
      (audio.value.linked ? Text("TX=RX") : Text("Split"))
        .font(.subheadline.weight(.semibold))
        .frame(minHeight: 44)
    }
  }
}

struct SpectrumTuner: View {
  @Binding var tuneTx: Bool
  let tuning: Ft8Tuning
  let commit: (Int) -> Void

  var body: some View {
    HStack(spacing: 4) {
      Button { step(-1) } label: {
        Image(systemName: "minus").frame(width: 44, height: 44).contentShape(Rectangle())
      }
      .accessibilityLabel("Decrease by 50 Hz")
      Picker("Frequency (Hz)", selection: $tuneTx) {
        Text("RX \(Int(tuning.rxHz)) Hz").tag(false)
        Text("TX \(Int(tuning.txHz)) Hz").tag(true)
      }
      .pickerStyle(.segmented)
      Button { step(1) } label: {
        Image(systemName: "plus").frame(width: 44, height: 44).contentShape(Rectangle())
      }
      .accessibilityLabel("Increase by 50 Hz")
    }
    .padding(.horizontal, 4)
  }

  private func step(_ direction: Int32) {
    let hz = tuneTx ? tuning.txHz : tuning.rxHz
    let next = SpectrumMath.shared.stepTxFreqHz(
      currentFreqHz: hz, deltaHz: direction * SpectrumMath.shared.txStepHz, spectrumWidthHz: tuning.widthHz
    )
    commit(Int(next))
  }
}

struct ContactTuner: View {
  @State private var editing = false
  @State private var editTx = false
  @State private var input = ""
  private var audio = AudioTuning()

  private var valid: Bool {
    guard let hz = Int32(input) else { return false }
    return hz == SpectrumMath.shared.clampTxFreqHz(freqHz: hz, spectrumWidthHz: audio.value.widthHz)
  }

  var body: some View {
    HStack(spacing: 8) {
      frequencyButton(tx: false)
      frequencyButton(tx: true)
      LinkButton().foregroundStyle(Color.accentColor)
    }
    .font(.subheadline.monospacedDigit())
    .lineLimit(1)
    .minimumScaleFactor(0.7)
    .buttonStyle(.plain)
    .alert(editTx ? Text("TX frequency") : Text("RX frequency"), isPresented: $editing) {
      TextField("Frequency (Hz)", text: $input).keyboardType(.numberPad)
      Button("Save") {
        if let hz = Int32(input), valid { audio.value = audio.value.tune(tx: editTx, hz: hz) }
      }.disabled(!valid)
      Button("Cancel", role: .cancel) {}
    } message: {
      Text("\(100)–\(Int(SpectrumMath.shared.clampTxFreqHz(freqHz: Int32.max, spectrumWidthHz: audio.value.widthHz))) Hz")
    }
  }

  private func frequencyButton(tx: Bool) -> some View {
    Button { edit(tx) } label: {
      HStack(spacing: 4) {
        (tx ? Text("TX frequency label") : Text("RX"))
          .font(.caption.bold())
          .foregroundStyle(tx ? Color.orange : Color.teal)
        Text("\(Int(tx ? audio.value.txHz : audio.value.rxHz)) Hz").fontWeight(.semibold)
      }
      .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
      .contentShape(Rectangle())
    }
  }

  private func edit(_ tx: Bool) {
    editTx = tx
    input = String(tx ? audio.value.txHz : audio.value.rxHz)
    editing = true
  }
}
