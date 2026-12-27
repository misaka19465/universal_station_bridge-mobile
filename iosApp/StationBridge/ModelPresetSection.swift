import Shared
import SwiftUI

struct ModelPresetSection: View {
  let snapshot: DeviceSnapshot
  let canChoose: Bool
  let change: ModelChange
  let confirm: (DeviceSnapshot, Int32) -> Void
  @State private var draft: ModelDraft?

  var body: some View {
    Section {
      LabeledContent("Daughterboard") {
        Text("\(snapshot.status.boardName) · ID \(Int(snapshot.status.slot))")
      }
      if canChoose {
        Button {
          draft = ModelDraft(base: snapshot)
        } label: {
          LabeledContent("Radio model") {
            HStack {
              snapshot.currentModel?.title ?? Text("Choose Model")
              Image(systemName: "chevron.up.chevron.down").imageScale(.small).accessibilityHidden(true)
            }
            .foregroundStyle(.tint)
          }
        }
        .buttonStyle(.plain)
      } else {
        LabeledContent("Radio model") { snapshot.currentModel?.title ?? Text("Not selected") }
      }
      switch change {
      case .applying: ProgressView("Applying preset…")
      case .stale: Text("USB settings changed. Check the current preset and wiring before choosing again.")
      case .rejected: Text("USB rejected the change. Check the board and wiring.")
      case .unconfirmed: Text("Couldn’t confirm the change. Check the preset read back from USB before trying again.")
      default: EmptyView()
      }
    } header: {
      Text("Radio preset")
    } footer: {
      switch snapshot.presetState {
      case .unstable: Text("Waiting for a stable reading. The list will update automatically.")
      case .invalid: Text("Invalid board ID. Power off USB and check the board and isolated power supply.")
      case .fault: Text("Board configuration failed. Power off USB and check the board and wiring.")
      case .unavailable: Text("USB reported no available presets.")
      case .optional: Text("Standard ADC reception works without a preset. You can still choose a mainboard preset.")
      case .required: Text("Choose a preset that matches your radio and wiring. The board ID identifies only the board.")
      default: EmptyView()
      }
    }
    .sheet(item: $draft) { item in
      ModelPicker(base: item.base, selected: item.base.status.model, confirm: confirm)
    }
    .onChange(of: canChoose) { if !$0 { draft = nil } }
  }
}

private struct ModelDraft: Identifiable {
  let id = UUID()
  let base: DeviceSnapshot
}

private struct ModelPicker: View {
  let base: DeviceSnapshot
  @State var selected: Int32
  let confirm: (DeviceSnapshot, Int32) -> Void
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      List {
        Section {
          Text("Match the preset to the radio and wiring. Changing presets may interrupt reception. It clears previous serial routes and turns TX inhibit back on, including for the computer.")
            .foregroundStyle(.secondary)
        }
        Section {
          ForEach(base.models, id: \.id) { model in
            Button {
              selected = model.id
            } label: {
              HStack {
                model.title.foregroundStyle(.primary)
                Spacer()
                if model.id == selected {
                  Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true)
                }
              }
              .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(model.id == selected ? .isSelected : [])
          }
        }
      }
      .navigationTitle("Choose Model")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Cancel") { dismiss() }
        }
        ToolbarItem(placement: .confirmationAction) {
          Button("Apply Preset") {
            confirm(base, selected)
            dismiss()
          }
          .disabled(selected == base.status.model)
        }
      }
    }
  }
}

private extension DeviceStatus {
  var boardName: String {
    switch board {
    case .yaesu: return String(localized: "Yaesu")
    case .icom: return String(localized: "Icom")
    case .kenwood: return String(localized: "Kenwood")
    case .xiegu: return String(localized: "Xiegu")
    case .empty: return String(localized: "Empty slot")
    case .unstable: return String(localized: "Detecting…")
    default: return String(localized: "Invalid")
    }
  }
}

private extension RadioModel {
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
