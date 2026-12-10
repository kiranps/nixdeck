package com.kiran.nixdeck

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.kiran.nixdeck.data.AndroidDeviceRepository
import com.kiran.nixdeck.data.bindWakeSocketToLan
import com.kiran.nixdeck.ui.DevicesViewModel
import com.kiran.nixdeck.ui.NixdeckApp
import com.kiran.nixdeck.ui.theme.NixdeckTheme

class MainActivity : ComponentActivity() {
    private val devicesViewModel by lazy {
        ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(DevicesViewModel::class.java))
                return DevicesViewModel(AndroidDeviceRepository(
                    applicationContext.getSharedPreferences("paired_devices", MODE_PRIVATE),
                    bindWakeSocket = { socket -> bindWakeSocketToLan(applicationContext, socket) },
                )) as T
            }
        })[DevicesViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.rgb(16, 17, 19)),
        )
        setContent {
            NixdeckTheme { NixdeckApp(devicesViewModel) }
        }
    }

    override fun onResume() {
        super.onResume()
        devicesViewModel.setPermission(
            Build.VERSION.SDK_INT < 37 || ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_LOCAL_NETWORK,
            ) == PackageManager.PERMISSION_GRANTED,
        )
    }
}
