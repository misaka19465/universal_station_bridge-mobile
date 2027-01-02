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

package com.bg5geb.usbmobile

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.bg5geb.usbmobile.shared.SpectrumWidth
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.qso.Ft8Tuning
import com.bg5geb.usbmobile.shared.reception.DEFAULT_TX_FREQ_HZ
import com.bg5geb.usbmobile.shared.reception.DecodeColors
import com.bg5geb.usbmobile.shared.reception.DecodeMath
import com.bg5geb.usbmobile.shared.reception.DecodeMessageFilter
import com.bg5geb.usbmobile.shared.reception.DecodeSortOrder
import kotlin.reflect.KProperty

internal enum class ThemeChoice(val label: Int) {
    SYSTEM(R.string.system_theme),
    LIGHT(R.string.light_theme),
    DARK(R.string.dark_theme),
}

/** 只保存手机偏好。连接授权、设备回读和发射状态都不随偏好恢复。 */
internal class AppPreferences(private val store: SharedPreferences) {
    var callsign by text("callsign")
    var grid by text("grid")
    var theme by Preference(
        ThemeChoice.entries.firstOrNull { it.name == store.getString("theme", null) } ?: ThemeChoice.SYSTEM,
    ) { store.edit { putString("theme", it.name) } }
    var keepAwake by flag("keepAwake")
    var spectrumWidth by Preference(store.getInt("spectrumWidth", SpectrumWidth.defaultHz)) {
        store.edit { putInt("spectrumWidth", it) }
    }
    var noiseReduction by flag("noiseReduction")
    var markMessages by flag("markMessages", true)
    var decodeDepth by Preference(DecodeMath.parseDecodeDepth(store.getString("decodeDepth", null))) {
        store.edit { putString("decodeDepth", it.name) }
    }
    var decodeFilter by Preference(DecodeMath.parseMessageFilter(store.getString("decodeFilter", null))) {
        store.edit { putString("decodeFilter", it.name) }
    }
    var decodeSortOrder by Preference(DecodeMath.parseSortOrder(store.getString("decodeSortOrder", null))) {
        store.edit { putString("decodeSortOrder", it.name) }
    }
    var decodeColors by Preference(DecodeColors(store.getString("decodeColors", null).orEmpty())) {
        store.edit { putString("decodeColors", it.encoded) }
    }
    var showDxcc by flag("showDxcc", true)
    var showWeakPrefix by flag("showWeakPrefix")
    var sameFrequency by flag("sameFrequency")
    var holdTx by flag("holdTx")
    var txFreqHz by Preference(store.getInt("txFreqHz", DEFAULT_TX_FREQ_HZ)) {
        store.edit { putInt("txFreqHz", it) }
    }

    private var rxFreqHz by Preference(store.getInt("rxFreqHz", DEFAULT_TX_FREQ_HZ)) {
        store.edit { putInt("rxFreqHz", it) }
    }
    var tuning: Ft8Tuning
        get() = Ft8Tuning(rxFreqHz, txFreqHz, sameFrequency, holdTx, spectrumWidth).normalized()
        set(value) {
            rxFreqHz = value.rxHz
            txFreqHz = value.txHz
            sameFrequency = value.sameFrequency
            holdTx = value.holdTx
        }

    private fun text(key: String) = Preference(store.getString(key, null).orEmpty()) {
        store.edit { putString(key, it) }
    }

    private fun flag(key: String, default: Boolean = false) = Preference(store.getBoolean(key, default)) {
        store.edit { putBoolean(key, it) }
    }

    private class Preference<T>(initial: T, private val save: (T) -> Unit) {
        private var value by mutableStateOf(initial)

        operator fun getValue(owner: AppPreferences, property: KProperty<*>) = value

        operator fun setValue(owner: AppPreferences, property: KProperty<*>, next: T) {
            if (value == next) return
            value = next
            save(next)
        }
    }
}
