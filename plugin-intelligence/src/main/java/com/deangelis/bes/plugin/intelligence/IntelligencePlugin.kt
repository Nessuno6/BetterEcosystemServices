package com.deangelis.bes.plugin.intelligence

import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.deangelis.bes.plugin.api.BaseBesPluginActivity
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract

private const val PERM_ACCESS_INDEXED_FILES =
    "com.nessuno6.systemintelligence.permission.ACCESS_INDEXED_FILES"

class IntelligencePluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.Intelligence
    override fun hasRequiredPermissions(): Boolean =
        ContextCompat.checkSelfPermission(this, PERM_ACCESS_INDEXED_FILES) ==
            PackageManager.PERMISSION_GRANTED
}

class IntelligencePluginActivity : BaseBesPluginActivity() {
    override val plugin = BesPluginContract.Plugin.Intelligence
    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, PERM_ACCESS_INDEXED_FILES) ==
            PackageManager.PERMISSION_GRANTED

    override fun permissionActionLabel(): String = "Allow System Intelligence access"

    override fun onRequestPermission() {
        ActivityCompat.requestPermissions(this, arrayOf(PERM_ACCESS_INDEXED_FILES), 102)
    }
}
