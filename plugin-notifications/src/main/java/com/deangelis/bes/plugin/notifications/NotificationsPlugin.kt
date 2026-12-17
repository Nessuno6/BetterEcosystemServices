package com.deangelis.bes.plugin.notifications

import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import com.deangelis.bes.plugin.api.BaseBesPluginActivity
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract

class NotificationsPluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.Notifications
    override fun hasRequiredPermissions(): Boolean =
        getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
}

class NotificationsPluginActivity : BaseBesPluginActivity() {
    override val plugin = BesPluginContract.Plugin.Notifications
    override fun hasPermission(): Boolean =
        getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
    override fun permissionActionLabel(): String = "Allow notifications"
    override fun onRequestPermission() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }
}
