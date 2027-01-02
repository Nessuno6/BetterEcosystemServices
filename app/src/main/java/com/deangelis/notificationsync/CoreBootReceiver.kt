package com.deangelis.notificationsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restarts Core sync engine after reboot or app upgrade when paired and not paused.
 */
class CoreBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        if (SyncPrefs.secret(app) != null && !SyncPrefs.paused(app)) {
            SyncEngine.start(app)
        }
    }
}
