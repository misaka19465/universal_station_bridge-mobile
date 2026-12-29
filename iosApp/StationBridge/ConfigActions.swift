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

struct LocalNotice: Equatable {
  let id = UUID()
  let message: LocalizedStringKey

  static func == (lhs: LocalNotice, rhs: LocalNotice) -> Bool {
    lhs.id == rhs.id
  }
}

struct ConfigActions: View {
  let state: SessionState
  let session: DeviceSession
  var invalidHint: LocalizedStringKey? = nil
  var onInvalid: (LocalizedStringKey) -> Void = { _ in }

  var body: some View {
    if state.showSaveActions {
      HStack(spacing: 16) {
        if state.saving {
          ProgressView()
            .accessibilityLabel("Saving…")
            .frame(width: 52, height: 52)
            .background(.regularMaterial, in: Circle())
        } else {
          if let draft = state.draft {
            Button(role: .destructive) { session.discardConfig(draft: draft) } label: {
              Image(systemName: "trash.fill")
                .foregroundStyle(.red)
                .frame(width: 52, height: 52)
                .background(.regularMaterial, in: Circle())
            }
            .accessibilityLabel("Discard changes")
          }
          Button {
            if let invalidHint {
              onInvalid(invalidHint)
            } else if let settings = state.settings {
              session.submitConfig(draft: settings)
            }
          } label: {
            Image(systemName: "square.and.arrow.down.fill")
              .foregroundStyle(.white)
              .frame(width: 52, height: 52)
              .background(Color.accentColor, in: Circle())
          }
          .accessibilityLabel(state.canRetrySave ? LocalizedStringKey("Retry Save") : "Save")
          .disabled(!state.canEdit)
        }
      }
      .buttonStyle(.plain)
      .font(.title3)
      .shadow(color: .black.opacity(0.18), radius: 5, y: 2)
      .padding(.trailing)
      .padding(.vertical, 12)
    }
  }
}

struct SaveFeedback: View {
  let state: SessionState
  let session: DeviceSession
  @Binding var localNotice: LocalNotice?

  var body: some View {
    if let notice = state.saveNotice {
      banner(message(notice))
        .task(id: notice) {
          try? await Task.sleep(for: .seconds(3))
          if !Task.isCancelled { session.dismissNotice(notice: notice) }
        }
    } else if let notice = localNotice {
      banner(Text(notice.message))
        .task(id: notice) {
          try? await Task.sleep(for: .seconds(3))
          if !Task.isCancelled && localNotice == notice { localNotice = nil }
        }
    }
  }

  private func banner(_ content: Text) -> some View {
    content
      .font(.callout)
      .multilineTextAlignment(.center)
      .padding(.horizontal, 18)
      .padding(.vertical, 12)
      .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18))
      .shadow(color: .black.opacity(0.15), radius: 4)
      .padding()
      .allowsHitTesting(false)
  }

  private func message(_ notice: SaveNotice) -> Text {
    if notice.storageFailed { return Text("Applied, but couldn’t save. Try again.") }
    if let problem = notice.problem { return Text(problem.message) }
    switch notice.change {
    case .rejected: return Text("Couldn’t save. Check the settings.")
    default: return Text("Couldn’t confirm the save. Try again.")
    }
  }
}

private extension ConfigProblem {
  var message: LocalizedStringKey {
    switch self {
    case .target: return "Check VID and PID. Use the CP2105 target for 10C4:EA70."
    case .overlap: return "Ports A and B overlap. Check the socket and interface number."
    case .line: return "Unbound ports can’t be used for keying."
    case .duplicateLine: return "PTT and CW can’t share a line from the same source."
    case .duplicateKey: return "Assign different keyboard keys to PTT and CW."
    default: return "Check the values and the selected radio model."
    }
  }
}
