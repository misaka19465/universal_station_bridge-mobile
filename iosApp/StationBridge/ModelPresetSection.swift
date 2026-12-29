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

enum ModelSelectionRoute: Hashable {
  case radioModel
}

struct ModelPresetSection: View {
  let snapshot: DeviceSnapshot
  let canChoose: Bool
  let change: ChangeState

  var body: some View {
    Section {
      LabeledContent("Daughterboard") {
        Text(snapshot.status.boardName)
      }
      if canChoose {
        NavigationLink(value: ModelSelectionRoute.radioModel) {
          LabeledContent("Radio model") { snapshot.currentModel?.title ?? Text("Choose Model") }
        }
      } else {
        LabeledContent("Radio model") { snapshot.currentModel?.title ?? Text("Not selected") }
      }
      switch change {
      case .applying: ProgressView("Applying preset…")
      case .stale: Text("Couldn’t switch presets. Select the model again.")
      case .rejected: Text("USB rejected the change. Check the board and wiring.")
      case .unconfirmed: Text("Couldn’t confirm the selected model.")
      default: EmptyView()
      }
    } header: {
      Text("Radio preset")
    } footer: {
      switch snapshot.presetState {
      case .unstable: Text("Waiting for a stable reading. The list will update automatically.")
      case .invalid: Text("Couldn’t identify the board. Power off USB and check the board and isolated power supply.")
      case .fault: Text("Board configuration failed. Power off USB and check the board and wiring.")
      case .unavailable: Text("USB reported no available presets.")
      case .optional: Text("Standard ADC reception works without a preset. You can still choose a mainboard preset.")
      case .required: Text("Choose a preset that matches your radio and wiring.")
      default: EmptyView()
      }
    }
  }
}

struct RadioModelView: View {
  let state: SessionState
  let session: DeviceSession
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    Form {
      if let snapshot = state.snapshot, state.canChooseModel {
        Section {
          ForEach(snapshot.models, id: \.id) { model in
            let selected = model.id == snapshot.status.model
            Button {
              dismiss()
              if !selected { session.confirmModel(base: snapshot, model: model.id) }
            } label: {
              HStack {
                model.title
                  .foregroundStyle(.primary)
                Spacer()
                if selected {
                  Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true)
                }
              }
              .contentShape(Rectangle())
            }
            .accessibilityAddTraits(selected ? .isSelected : [])
          }
        } footer: {
          Text("Switching presets resets serial routes.")
        }
      }
    }
    .navigationTitle("Radio model")
    .navigationBarTitleDisplayMode(.inline)
    .onChange(of: state.canChooseModel) { if !$0 { dismiss() } }
  }
}

private extension DeviceStatus {
  var boardName: LocalizedStringKey {
    switch board {
    case .yaesu: return "Yaesu"
    case .icom: return "ICOM"
    case .kenwood: return "Kenwood"
    case .xiegu: return "Xiegu"
    case .empty: return "None"
    case .unstable: return "Detecting…"
    default: return "Invalid"
    }
  }
}

extension RadioModel {
  var title: Text {
    switch radioName {
    case .aux: return Text("AUX audio")
    case .direct: return Text("TS-50S (direct)")
    case .adapter: return Text("TS-50S via IF-10D")
    default:
      if let designation = radioName.designation { return Text(verbatim: designation) }
      return Text("Preset \(Int(id))")
    }
  }
}
