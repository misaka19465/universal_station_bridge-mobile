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

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModel
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.qso.Ft8QsoSession
import com.bg5geb.usbmobile.shared.radio.RadioFrequencySession
import com.bg5geb.usbmobile.shared.reception.ReceptionSession

class DeviceViewModel : ViewModel() {
    val session = DeviceSession()
    val reception = ReceptionSession(session)
    val radio = RadioFrequencySession(session)
    val qso = Ft8QsoSession(session, reception, radio)
    var permissionDenied by mutableStateOf(false)

    override fun onCleared() {
        qso.close()
        radio.close()
        reception.close()
        session.close()
    }
}

class MainActivity : ComponentActivity() {
    private val device by viewModels<DeviceViewModel>()
    private val logbook by viewModels<LogbookViewModel>()
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        device.permissionDenied = !allowed
        if (allowed) device.session.connect()
    }

    private fun canConnect() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    private fun connect() {
        if (Build.VERSION.SDK_INT >= 37 && !canConnect()) {
            permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            device.permissionDenied = false
            device.session.connect()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val preferences = AppPreferences(getSharedPreferences("settings", MODE_PRIVATE))
        setContent {
            val dark = when (preferences.theme) {
                ThemeChoice.SYSTEM -> isSystemInDarkTheme()
                ThemeChoice.LIGHT -> false
                ThemeChoice.DARK -> true
            }
            LaunchedEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val colors = if (Build.VERSION.SDK_INT >= 31) {
                if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            } else {
                if (dark) darkColorScheme() else lightColorScheme()
            }
            MaterialTheme(colorScheme = colors) {
                val state by device.session.state.collectAsState()
                StationBridgeApp(
                    state, preferences, device.permissionDenied,
                    ::connect, device.session::disconnect, device.session, logbook, device.radio, device.reception, device.qso,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (canConnect()) device.permissionDenied = false
        else device.session.disconnect()
        device.session.setForeground(true)
        device.reception.setForeground(true)
        device.radio.setForeground(true)
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            device.qso.stop()
            device.radio.setForeground(false)
            device.reception.setForeground(false)
            device.session.setForeground(false)
        }
        super.onStop()
    }
}
