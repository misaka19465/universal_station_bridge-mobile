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
import com.bg5geb.usbmobile.shared.reception.ReceptionSession

class DeviceViewModel : ViewModel() {
    val session = DeviceSession()
    val reception = ReceptionSession(session)
    var permissionDenied by mutableStateOf(false)

    override fun onCleared() {
        reception.close()
        session.close()
    }
}

class MainActivity : ComponentActivity() {
    private val device by viewModels<DeviceViewModel>()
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
                    ::connect, device.session::disconnect, device.session, device.reception,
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
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            device.reception.setForeground(false)
            device.session.setForeground(false)
        }
        super.onStop()
    }
}
