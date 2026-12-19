package com.deangelis.bes.plugin.connecteddevices

import android.Manifest
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.deangelis.bes.plugin.api.BaseBesPluginActivity
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract

class ConnectedDevicesPluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.ConnectedDevices
    override fun hasRequiredPermissions(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
}

class ConnectedDevicesPluginActivity : BaseBesPluginActivity() {
    override val plugin = BesPluginContract.Plugin.ConnectedDevices
    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    override fun permissionActionLabel(): String = "Grant Nearby devices"

    override fun onRequestPermission() {
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 101)
    }
}
