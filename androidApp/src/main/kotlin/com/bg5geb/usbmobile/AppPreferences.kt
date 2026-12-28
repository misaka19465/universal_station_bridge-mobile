package com.bg5geb.usbmobile

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.bg5geb.usbmobile.shared.SpectrumWidth
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.reception.DEFAULT_TX_FREQ_HZ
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
    var showWeakPrefix by flag("showWeakPrefix")
    var compactDecodeRows by flag("compactDecodeRows")
    var sameFrequency by flag("sameFrequency")
    var holdTx by flag("holdTx")
    var txFreqHz by Preference(store.getInt("txFreqHz", DEFAULT_TX_FREQ_HZ)) {
        store.edit { putInt("txFreqHz", it) }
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
