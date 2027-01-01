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

extension Color {
  init(decodeRgb rgb: Int32) {
    self.init(
      .sRGB,
      red: Double((rgb >> 16) & 255) / 255,
      green: Double((rgb >> 8) & 255) / 255,
      blue: Double(rgb & 255) / 255
    )
  }

  fileprivate var decodeRgb: Int32? {
    var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0
    guard UIColor(self).getRed(&r, green: &g, blue: &b, alpha: nil) else { return nil }
    func byte(_ c: CGFloat) -> Int32 { Int32((min(max(c, 0), 1) * 255).rounded()) }
    return byte(r) << 16 | byte(g) << 8 | byte(b)
  }
}

struct DecodeColorSettings: View {
  @AppStorage("decodeColors") private var encoded = ""
  @Environment(\.colorScheme) private var scheme
  @State private var editingDark: Bool?
  @State private var resetting = false

  private var dark: Bool { editingDark ?? (scheme == .dark) }
  private var palette: DecodeColors { DecodeColors(encoded: encoded) }

  var body: some View {
    let groups = DecodeColorGroups.shared
    let colors = palette

    Form {
      Section {
        Picker("Color palette", selection: Binding(get: { dark }, set: { editingDark = $0 })) {
          Text("Light").tag(false)
          Text("Dark").tag(true)
        }
        .pickerStyle(.segmented)
      } footer: {
        Text("Tap a color to change it. Switches apply to both themes.")
      }

      Section("Message text") {
        colorRow(.myCall, colors)
        colorRow(.cq, colors)
        Toggle("Use CQ colors for 73 and RR73", isOn: Binding(
          get: { colors.signOffAsCq },
          set: { encoded = palette.withSignOffAsCq(enabled: $0).encoded }
        ))
        colorRow(.standard, colors)
        Toggle("Show a dot on other messages", isOn: Binding(
          get: { colors.markStandard },
          set: { encoded = palette.withMarkStandard(enabled: $0).encoded }
        ))
        Toggle("Swap text and background colors", isOn: Binding(
          get: { colors.invertColors },
          set: { encoded = palette.withInvertColors(enabled: $0).encoded }
        ))
      }

      Section("Worked before (B4)") {
        Toggle("Strikethrough", isOn: Binding(
          get: { colors.strikeWorked },
          set: { encoded = palette.withStrikeWorked(enabled: $0).encoded }
        ))
        colorRow(.worked, colors)
      }
      Section("New across all bands and modes") {
        ForEach(groups.global, id: \.self) { colorRow($0, colors) }
      }
      Section("New on this band and mode") {
        ForEach(groups.band, id: \.self) { colorRow($0, colors) }
      }
      Section {
        Button("Restore defaults") { resetting = true }
          .confirmationDialog(
            "Reset message colors and switches for both themes?",
            isPresented: $resetting, titleVisibility: .visible
          ) {
            Button("Restore defaults", role: .destructive) { encoded = "" }
            Button("Cancel", role: .cancel) {}
          }
      }
    }
    .navigationTitle("Message colors")
    .navigationBarTitleDisplayMode(.inline)
  }

  private func colorRow(_ rule: DecodeColorRule, _ colors: DecodeColors) -> some View {
    let title = rule.title
    let color = Binding<Color>(
      get: { Color(decodeRgb: colors.rgb(rule: rule, dark: dark)) },
      set: { selection in
        if let rgb = selection.decodeRgb {
          encoded = palette.withRgb(rule: rule, dark: dark, rgb: rgb).encoded
        }
      }
    )
    return HStack {
      ColorPicker(title, selection: color, supportsOpacity: false)
        .labelsHidden()
        .frame(minWidth: 44, minHeight: 44)
        .accessibilityLabel(title)
      Toggle(title, isOn: Binding(
        get: { colors.enabled(rule: rule) },
        set: { encoded = palette.withEnabled(rule: rule, enabled: $0).encoded }
      ))
    }
  }
}

private extension DecodeColorRule {
  var title: LocalizedStringKey {
    switch self {
    case .myCall: return "My call sign"
    case .cq: return "CQ calls"
    case .standard: return "Highlight other standard messages"
    case .worked: return "B4 background"
    case .theNewCqZone: return "New CQ zone"
    case .theNewItuZone: return "New ITU zone"
    case .theNewDxcc: return "New DXCC entity"
    case .theNewGrid: return "New grid"
    case .theNewPrefix: return "New prefix"
    case .theNewCall: return "New call sign"
    case .bandCqZone: return "CQ zone on band"
    case .bandItuZone: return "ITU zone on band"
    case .bandDxcc: return "DXCC entity on band"
    case .bandGrid: return "Grid on band"
    case .bandPrefix: return "Prefix on band"
    case .bandCall: return "Call sign on band"
    default: return "Message colors"
    }
  }
}
