import Shared
import SwiftUI

struct ModelPresetSection: View {
  let snapshot: DeviceSnapshot
  let canChoose: Bool
  let change: ChangeState
  let confirm: (DeviceSnapshot, Int32) -> Void
  @State private var expanded = false

  var body: some View {
    Section {
      LabeledContent("Daughterboard") {
        Text(snapshot.status.boardName)
      }
      if canChoose {
        DisclosureGroup(isExpanded: $expanded) {
          Text("Switching presets resets serial routes and turns TX inhibit on.")
            .font(.footnote).foregroundStyle(.secondary)
          ForEach(snapshot.models, id: \.id) { model in
            let selected = model.id == snapshot.status.model
            Button {
              expanded = false
              if !selected { confirm(snapshot, model.id) }
            } label: {
              HStack {
                model.title
                Spacer()
                if selected { Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true) }
              }
              .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(selected ? .isSelected : [])
          }
        } label: {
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
    .onChange(of: canChoose) { if !$0 { expanded = false } }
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
