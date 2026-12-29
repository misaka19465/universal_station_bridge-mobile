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

import Foundation
import Shared
import SwiftUI

extension ReceptionStatus {
  var label: LocalizedStringKey {
    switch self {
    case .connecting: return "Connecting…"
    case .occupied: return "USB in use"
    case .reconnecting: return "Reconnecting…"
    case .transmitting: return "Transmitting"
    case .waitingAudio: return "Receiving · Waiting for audio"
    case .muted: return "RX muted"
    case .silent: return "Receiving · Silent"
    case .modelSwitching: return "Applying preset…"
    case .clockJumped: return "Clock changed"
    case .waitingSlot, .receiving: return "Receiving"
    case .dspUnavailable: return "Decoder unavailable"
    default: return "Not connected"
    }
  }
}

extension DxccEntity {
  var localizedName: String {
    NSLocalizedString(localizationKey, tableName: "Dxcc", value: primaryPrefix, comment: "")
  }

  var detailLabel: String {
    String(
      format: NSLocalizedString("%@ (%@ · #%d)", comment: ""),
      localizedName,
      primaryPrefix,
      code
    )
  }
}
