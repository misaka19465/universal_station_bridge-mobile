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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import com.bg5geb.usbmobile.shared.bridge.DeviceSession

class DeviceViewModel : ViewModel() {
    val session = DeviceSession()
    var permissionDenied by mutableStateOf(false)

    override fun onCleared() = session.close()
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
        setContent { StationBridgeApp(device, ::connect) }
    }

    override fun onStart() {
        super.onStart()
        if (canConnect()) device.permissionDenied = false
        else device.session.disconnect()
        device.session.setForeground(true)
    }

    override fun onStop() {
        if (!isChangingConfigurations) device.session.setForeground(false)
        super.onStop()
    }
}

@Composable
private fun StationBridgeApp(device: DeviceViewModel, connect: () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
        Surface(modifier = Modifier.fillMaxSize()) {
            val state by device.session.state.collectAsState()
            ConnectionScreen(state, device.permissionDenied, connect, device.session::disconnect)
        }
    }
}
