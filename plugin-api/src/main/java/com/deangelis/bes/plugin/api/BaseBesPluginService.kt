package com.deangelis.bes.plugin.api

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Base Binder service implemented by every Better Ecosystem Services plugin APK.
 * Enforces matching signing certificate via the signature-level permission in the manifest.
 */
abstract class BaseBesPluginService : Service() {
    abstract val plugin: BesPluginContract.Plugin
    abstract fun hasRequiredPermissions(): Boolean
    open fun statusSummary(): String = if (hasRequiredPermissions()) "Ready" else "Permissions needed"
    open fun onCoreMessage(peerId: String, jsonPayload: String) = Unit

    private val binder = object : IBesPluginService.Stub() {
        override fun getPluginId(): String = plugin.id

        override fun getPluginVersionCode(): Int = runCatching {
            packageManager.getPackageInfo(packageName, 0).longVersionCode.toInt()
        }.getOrDefault(1)

        override fun getPluginVersionName(): String = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        }.getOrDefault("1.0")

        override fun hasRequiredPermissions(): Boolean = this@BaseBesPluginService.hasRequiredPermissions()

        override fun getStatusSummary(): String = statusSummary()

        override fun onCoreMessage(peerId: String, jsonPayload: String) {
            this@BaseBesPluginService.onCoreMessage(peerId, jsonPayload)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
}
