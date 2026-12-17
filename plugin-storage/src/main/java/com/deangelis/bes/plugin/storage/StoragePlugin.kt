package com.deangelis.bes.plugin.storage

import android.content.Intent
import android.os.Environment
import android.provider.Settings
import androidx.core.net.toUri
import com.deangelis.bes.plugin.api.BaseBesPluginActivity
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract

class StoragePluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.Storage
    override fun hasRequiredPermissions(): Boolean = Environment.isExternalStorageManager()
}

class StoragePluginActivity : BaseBesPluginActivity() {
    override val plugin = BesPluginContract.Plugin.Storage
    override fun hasPermission(): Boolean = Environment.isExternalStorageManager()
    override fun permissionActionLabel(): String = "Grant All files access"
    override fun onRequestPermission() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:$packageName".toUri())
            )
        }
    }
}
