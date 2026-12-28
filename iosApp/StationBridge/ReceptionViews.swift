import Shared
import SwiftUI

extension ReceptionStatus {
  var label: LocalizedStringKey {
    switch self {
    case .connecting: return "Connecting…"
    case .occupied: return "USB in use"
    case .reconnecting: return "Reconnecting…"
    case .transmitting: return "Sending"
    case .waitingAudio: return "Receiving · Waiting for audio"
    case .muted: return "RX muted"
    case .silent: return "Receiving · Silent"
    case .modelSwitching: return "Applying preset…"
    case .clockJumped: return "Clock changed"
    case .waitingSlot: return "Waiting for full slot"
    case .receiving: return "Receiving"
    case .dspUnavailable: return "Decoder unavailable"
    default: return "Not connected"
    }
  }
}
