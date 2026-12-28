package com.bg5geb.usbmobile

import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.reception.DecodeSortOrder
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus

internal fun ReceptionStatus.label(): Int = when (this) {
    ReceptionStatus.INACTIVE, ReceptionStatus.OFFLINE -> R.string.offline
    ReceptionStatus.CONNECTING -> R.string.connecting
    ReceptionStatus.OCCUPIED -> R.string.status_occupied
    ReceptionStatus.RECONNECTING -> R.string.retrying
    ReceptionStatus.TRANSMITTING -> R.string.tx
    ReceptionStatus.WAITING_AUDIO -> R.string.rx_waiting
    ReceptionStatus.MUTED -> R.string.muted
    ReceptionStatus.SILENT -> R.string.rx_silent
    ReceptionStatus.MODEL_SWITCHING -> R.string.model_applying
    ReceptionStatus.CLOCK_JUMPED -> R.string.status_clock_jumped
    ReceptionStatus.WAITING_SLOT -> R.string.status_waiting_slot
    ReceptionStatus.RECEIVING -> R.string.rx
    ReceptionStatus.DSP_UNAVAILABLE -> R.string.status_dsp_unavailable
}

internal fun Ft8DecodeDepth.label(): Int = when (this) {
    Ft8DecodeDepth.FAST -> R.string.decode_depth_fast
    Ft8DecodeDepth.BALANCED -> R.string.decode_depth_balanced
    Ft8DecodeDepth.DEEP -> R.string.decode_depth_deep
}

internal fun DecodeSortOrder.label(): Int = when (this) {
    DecodeSortOrder.NEWEST_FIRST -> R.string.order_newest_first
    DecodeSortOrder.OLDEST_FIRST -> R.string.order_oldest_first
}
