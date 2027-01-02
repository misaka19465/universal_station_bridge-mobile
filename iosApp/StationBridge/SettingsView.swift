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

enum ThemeChoice: String {
  case system, light, dark

  var colorScheme: ColorScheme? {
    switch self {
    case .system: return nil
    case .light: return .light
    case .dark: return .dark
    }
  }
}

struct SettingsView: View {
  @Binding var theme: ThemeChoice
  @Binding var keepAwake: Bool
  let onNotice: (LocalizedStringKey) -> Void
  @AppStorage("callsign") private var callsign = ""
  @AppStorage("grid") private var grid = ""
  @AppStorage("decodeDepth") private var decodeDepthRaw = "DEEP"
  @AppStorage("decodeSortOrder") private var decodeSortOrderRaw = "NEWEST_FIRST"
  @AppStorage("showDxcc") private var showDxcc = true
  @AppStorage("showWeakPrefix") private var showWeakPrefix = false
  private var audio = AudioTuning()
  @StateObject private var logbook = LogbookController()

  init(
    theme: Binding<ThemeChoice>, keepAwake: Binding<Bool>,
    onNotice: @escaping (LocalizedStringKey) -> Void
  ) {
    _theme = theme
    _keepAwake = keepAwake
    self.onNotice = onNotice
  }

  var body: some View {
    Form {
      Section("My station") {
        stationField("Call sign", text: $callsign)
        stationField("Grid locator", text: $grid)
      }
      Section("Display") {
        Picker("Theme", selection: $theme) {
          Text("Follow system").tag(ThemeChoice.system)
          Text("Light").tag(ThemeChoice.light)
          Text("Dark").tag(ThemeChoice.dark)
        }
        .pickerStyle(.navigationLink)
        Toggle("Keep screen on while receiving", isOn: $keepAwake)
      }
      SpectrumSettings()
      Section {
        Picker("Decode depth", selection: $decodeDepthRaw) {
          Text("Fast").tag("FAST")
          Text("Balanced").tag("BALANCED")
          Text("Deep").tag("DEEP")
        }
        .pickerStyle(.navigationLink)
        Picker("Message order", selection: $decodeSortOrderRaw) {
          Text("Newest first").tag("NEWEST_FIRST")
          Text("Oldest first").tag("OLDEST_FIRST")
        }
        .pickerStyle(.navigationLink)
        NavigationLink("Message colors") {
          DecodeColorSettings()
        }
        Toggle("Show DXCC", isOn: $showDxcc)
        Toggle("Mark weak signals (*)", isOn: $showWeakPrefix)
        Picker("TX mode", selection: Binding(
          get: { audio.value.linked },
          set: { if $0 != audio.value.linked { audio.value = audio.value.toggleLink() } }
        )) {
          Text("TX=RX").tag(true)
          Text("Split").tag(false)
        }
      } header: {
        Text("Digital modes")
      } footer: {
        Text("Deep runs multi-pass subtraction for weak signals and uses more CPU.")
      }
      LogbookSection(controller: logbook, onNotice: onNotice)
      Section("About and help") {
        DisclosureGroup("Connection help") {
          Text("Join USB-XXXXXX in Wi-Fi settings and stay connected even without internet. Tap the link icon in Device and allow local network access. If USB is in use, disconnect the other client first.")
        }
        DisclosureGroup("No signal") {
          Text("Check the audio cable from the radio to USB. Check the radio output level, RX mute and gain.")
        }
        NavigationLink("Open source licenses") {
          OpenSourceLicensesView()
        }
        NavigationLink("About") {
          AboutView()
        }
      }
    }
    .scrollDismissesKeyboard(.interactively)
    .navigationTitle("Settings")
    .logbookTransfers(controller: logbook, callsign: callsign, onNotice: onNotice)
  }

  private func stationField(_ label: LocalizedStringKey, text: Binding<String>) -> some View {
    VStack(alignment: .leading) {
      Text(label).font(.subheadline).foregroundStyle(.secondary).accessibilityHidden(true)
      TextField(label, text: text, prompt: Text("Optional"))
        .textInputAutocapitalization(.characters)
        .autocorrectionDisabled()
    }
  }
}

private struct SpectrumSettings: View {
  @AppStorage("spectrumWidth") private var width = Int(SpectrumWidth.shared.defaultHz)
  @AppStorage("noiseReduction") private var noiseReduction = false
  @AppStorage("markMessages") private var markMessages = true

  var body: some View {
    Section("Spectrum preferences") {
      NavigationLink {
        WidthEditor(width: $width)
      } label: {
        LabeledContent("Spectrum width") { Text("\(width) Hz") }
      }
      Toggle("Noise reduction", isOn: $noiseReduction)
      Toggle("Message labels", isOn: $markMessages)
    }
  }
}

private struct WidthEditor: View {
  @Environment(\.dismiss) private var dismiss
  @Binding var width: Int
  @State private var draft: String
  private let limits = SpectrumWidth.shared

  init(width: Binding<Int>) {
    _width = width
    _draft = State(initialValue: String(width.wrappedValue))
  }

  var body: some View {
    let parsed = limits.parseHz(input: draft)
    Form {
      Section {
        TextField("Spectrum width", text: $draft).keyboardType(.numberPad)
      } footer: {
        Text("\(Int(limits.minimumHz))–\(Int(limits.maximumHz)) Hz")
      }
    }
    .navigationTitle("Spectrum width")
    .navigationBarTitleDisplayMode(.inline)
    .toolbar {
      ToolbarItem(placement: .confirmationAction) {
        Button("Save") {
          if let parsed {
            width = parsed.intValue
            dismiss()
          }
        }
        .disabled(parsed == nil)
      }
    }
  }
}

private struct AboutView: View {
  private let info = OpenSourceLicenses.shared
  private let version = AppVersion.shared.iosName

  var body: some View {
    Form {
      Section {
        VStack(spacing: 8) {
          Image("AppLogo")
            .resizable()
            .scaledToFit()
            .frame(width: 80, height: 80)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .accessibilityHidden(true)
          Text(verbatim: info.appName)
            .font(.title2.weight(.semibold))
          Text("Version \(version)")
            .font(.subheadline)
            .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 8)
        .listRowBackground(Color.clear)
      }
      Section {
        VStack(alignment: .leading, spacing: 2) {
          Text("Copyright")
            .font(.subheadline)
            .foregroundStyle(.secondary)
          Text(verbatim: info.appCopyright)
            .font(.body)
            .textSelection(.enabled)
        }
        .padding(.vertical, 2)
        VStack(alignment: .leading, spacing: 2) {
          Text("License")
            .font(.subheadline)
            .foregroundStyle(.secondary)
          Text(verbatim: info.agpl3Name)
            .font(.body)
            .textSelection(.enabled)
        }
        .padding(.vertical, 2)
      }
      Section {
        Text(verbatim: info.agpl3Notice)
          .font(.footnote)
          .foregroundStyle(.secondary)
          .textSelection(.enabled)
      }
    }
    .navigationTitle("About")
    .navigationBarTitleDisplayMode(.inline)
  }
}

private struct OpenSourceLicensesView: View {
  private let licenses = OpenSourceLicenses.shared

  var body: some View {
    Form {
      Section("Components") {
        ForEach(licenses.iosComponents, id: \.name) { component in
          LabeledContent(component.name, value: component.license)
        }
      }
      ForEach(licenses.licenseDocuments, id: \.title) { document in
        Section(document.title) {
          Text(document.text)
            .font(.footnote)
            .foregroundStyle(.secondary)
            .textSelection(.enabled)
        }
      }
    }
    .navigationTitle("Open source licenses")
    .navigationBarTitleDisplayMode(.inline)
  }
}
