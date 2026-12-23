package com.deangelis.bes.plugin.api

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Base Binder service implemented by every standalone Better Ecosystem Services plugin APK.
 * Enforces matching signing certificate via the signature-level permission in the manifest.
 */
abstract class BaseBesPluginService : Service() {
    abstract val plugin: BesPluginContract.Plugin
    abstract fun hasRequiredPermissions(): Boolean

    open fun statusSummary(): String = if (hasRequiredPermissions()) "Ready" else "Permissions needed"
    open fun homeSubtitle(): String = statusSummary()
    open fun handledMessageTypes(): List<String> = plugin.defaultMessageTypes.toList()
    open fun searchEntries(): List<PluginSearchEntry> = emptyList()

    open fun onCoreMessage(senderId: String, senderName: String, via: PeerVia, jsonPayload: String) = Unit
    open fun onPeerHello(peerId: String, peerName: String, isPc: Boolean) = Unit
    open fun onPeerRemoved(peerId: String) = Unit
    open fun onPeerEnabledChanged(peerId: String, enabled: Boolean) = Unit
    open fun onCoreStarted() = Unit
    open fun onCoreStopped() = Unit
    open fun onUnpaired() = Unit
    open fun handlePluginCall(callerPackage: String, method: String, argsJson: String): String = "{}"

    override fun onCreate() {
        super.onCreate()
        BesCoreClient.ensureBound(applicationContext, plugin.id)
    }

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

        override fun getHomeSubtitle(): String = homeSubtitle()

        override fun getHandledMessageTypes(): List<String> = handledMessageTypes()

        override fun getSearchEntriesJson(): String = PluginSearchEntry.listToJson(searchEntries())

        override fun onCoreMessage(senderId: String, senderName: String, via: String, jsonPayload: String) {
            this@BaseBesPluginService.onCoreMessage(senderId, senderName, PeerVia.fromWire(via), jsonPayload)
        }

        override fun onPeerHello(peerId: String, peerName: String, isPc: Boolean) {
            this@BaseBesPluginService.onPeerHello(peerId, peerName, isPc)
        }

        override fun onPeerRemoved(peerId: String) {
            this@BaseBesPluginService.onPeerRemoved(peerId)
        }

        override fun onPeerEnabledChanged(peerId: String, enabled: Boolean) {
            this@BaseBesPluginService.onPeerEnabledChanged(peerId, enabled)
        }

        override fun onCoreStarted() {
            this@BaseBesPluginService.onCoreStarted()
        }

        override fun onCoreStopped() {
            this@BaseBesPluginService.onCoreStopped()
        }

        override fun onUnpaired() {
            this@BaseBesPluginService.onUnpaired()
        }

        override fun handlePluginCall(callerPackage: String, method: String, argsJson: String): String =
            this@BaseBesPluginService.handlePluginCall(callerPackage, method, argsJson)
    }

    override fun onBind(intent: Intent?): IBinder = binder
}
