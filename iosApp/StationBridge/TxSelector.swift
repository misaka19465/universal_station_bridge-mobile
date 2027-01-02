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

struct TxSelector: View {
  let contact: Ft8Contact
  let qso: Ft8QsoSession
  @State private var selecting = false

  var body: some View {
    Button { selecting = true } label: {
      HStack(spacing: 12) {
        Group {
          if contact.isCustom { Text("Custom") }
          else { Text("Tx\(Int(contact.txNumber))") }
        }
        .font(.subheadline.bold())
        .foregroundStyle(Color.accentColor)
        .fixedSize()
        if !contact.preview.isEmpty {
          Text(contact.preview)
            .font(.subheadline.monospaced().weight(.semibold))
            .lineLimit(2)
            .minimumScaleFactor(0.78)
        } else {
          Group {
            if contact.validStation { Text("Check the DX call sign and grid.") }
            else { Text("Set your call sign and grid in Settings.") }
          }
          .font(.caption)
          .foregroundStyle(.secondary)
        }
        Spacer(minLength: 0)
        Image(systemName: "chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
      }
      .padding(.horizontal, 14)
      .padding(.vertical, 5)
      .frame(minHeight: 48)
      .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .sheet(isPresented: $selecting) {
      TxMessageSheet(contact: contact, qso: qso)
        .presentationDetents([.height(555), .large])
        .presentationDragIndicator(.visible)
    }
  }
}

private struct TxMessageSheet: View {
  let contact: Ft8Contact
  let qso: Ft8QsoSession
  @Environment(\.dismiss) private var dismiss
  @State private var draft: String

  init(contact: Ft8Contact, qso: Ft8QsoSession) {
    self.contact = contact
    self.qso = qso
    _draft = State(initialValue: contact.customText)
  }

  var body: some View {
    NavigationStack {
      Form {
        Section {
          ForEach(1...6, id: \.self) { number in
            choice(number)
          }
        }
        Section {
          TextField("Custom message", text: $draft)
            .font(.body.monospaced())
            .textInputAutocapitalization(.characters)
            .autocorrectionDisabled()
            .keyboardType(.asciiCapable)
            .submitLabel(.done)
            .onSubmit {
              guard let value = Ft8FreeText.shared.normalize(input: draft) else { return }
              qso.selectCustom(text: value)
              dismiss()
            }
        } footer: {
          VStack(alignment: .leading, spacing: 4) {
            if !draft.isEmpty && Ft8FreeText.shared.normalize(input: draft) == nil {
              Text("Check the length and characters.").foregroundStyle(.red)
            }
            Text("Up to 13 characters (A–Z, 0–9, space, + - . / ?). Press Done to select.")
          }
        }
      }
      .navigationTitle("TX messages")
      .navigationBarTitleDisplayMode(.inline)
    }
  }

  private func choice(_ number: Int) -> some View {
    let preview = contact.previewFor(number: Int32(number))
    let selected = contact.txNumber == Int32(number)
    return Button {
      qso.selectTx(number: Int32(number))
      dismiss()
    } label: {
      HStack(spacing: 14) {
        Text("Tx\(number)").font(.subheadline.bold())
        if preview.isEmpty {
          Text(description(number)).font(.subheadline).foregroundStyle(.secondary)
        } else {
          Text(preview)
            .font(.subheadline.monospaced().weight(.medium))
            .foregroundStyle(.primary)
            .lineLimit(2)
            .minimumScaleFactor(0.75)
        }
        Spacer(minLength: 0)
        if selected { Image(systemName: "checkmark").font(.subheadline.bold()) }
      }
      .frame(minHeight: 32)
      .contentShape(Rectangle())
    }
    .disabled(number != 6 && contact.dxCall.isEmpty)
    .accessibilityAddTraits(selected ? .isSelected : [])
  }

  private func description(_ number: Int) -> LocalizedStringKey {
    switch number {
    case 1: return "Grid"
    case 2: return "Report"
    case 3: return "R + report"
    case 4: return "RR73"
    case 5: return "73"
    default: return "CQ"
    }
  }
}
