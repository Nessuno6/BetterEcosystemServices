package com.deangelis.bes.plugin.api

import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest

/**
 * Shared contract between Better Ecosystem Services core and its 5 installable plugin APKs.
 */
object BesPluginContract {
    const val API_VERSION = 1
    const val GITHUB_OWNER = "Nessuno6"
    const val GITHUB_REPO = "BetterEcosystemServices"
    const val GITHUB_RELEASES_API = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    const val GITHUB_REPO_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO"

    const val CORE_PACKAGE = "com.deangelis.betterecosystemservices"
    const val CORE_ASSET_NAME = "bes-core.apk"
    const val MANIFEST_ASSET_NAME = "manifest.json"

    const val PERMISSION_PLUGIN_IPC = "com.deangelis.betterecosystemservices.permission.PLUGIN_IPC"
    const val ACTION_CORE_BRIDGE = "com.deangelis.betterecosystemservices.ACTION_CORE_BRIDGE"
    const val ACTION_PLUGIN_SERVICE = "com.deangelis.betterecosystemservices.ACTION_PLUGIN_SERVICE"
    const val ACTION_OPEN_PLUGIN = "com.deangelis.betterecosystemservices.ACTION_OPEN_PLUGIN"
    const val EXTRA_PLUGIN_ID = "plugin_id"

    enum class Plugin(
        val id: String,
        val displayName: String,
        val packageName: String,
        val assetName: String,
        val description: String,
    ) {
        Notifications(
            id = "notifications",
            displayName = "Notification sync",
            packageName = "com.deangelis.betterecosystemservices.plugin.notifications",
            assetName = "bes-plugin-notifications.apk",
            description = "Sync notifications, live activities, media controls and replies across your devices.",
        ),
        Calendar(
            id = "calendar",
            displayName = "Smart Calendar Sync",
            packageName = "com.deangelis.betterecosystemservices.plugin.calendar",
            assetName = "bes-plugin-calendar.apk",
            description = "Sync calendar events, daily summaries and AI assistant queries with your PC.",
        ),
        Sharing(
            id = "sharing",
            displayName = "Screen sharing",
            packageName = "com.deangelis.betterecosystemservices.plugin.sharing",
            assetName = "bes-plugin-sharing.apk",
            description = "Mirror your full screen or cast a single app to another device with touch control.",
        ),
        SecondScreen(
            id = "second_screen",
            displayName = "Second screen",
            packageName = "com.deangelis.betterecosystemservices.plugin.secondscreen",
            assetName = "bes-plugin-second-screen.apk",
            description = "Use this device as a wireless Miracast display for your PC or DeX.",
        ),
        Storage(
            id = "files",
            displayName = "Storage",
            packageName = "com.deangelis.betterecosystemservices.plugin.storage",
            assetName = "bes-plugin-storage.apk",
            description = "Browse and transfer files across your devices over encrypted local Wi-Fi.",
        ),
        ConnectedDevices(
            id = "connected_devices",
            displayName = "Connected devices",
            packageName = "com.deangelis.betterecosystemservices.plugin.connecteddevices",
            assetName = "bes-plugin-connected-devices.apk",
            description = "Share battery levels of your devices and connected accessories across your paired devices.",
        ),
        Intelligence(
            id = "intelligence",
            displayName = "Intelligence sync",
            packageName = "com.deangelis.betterecosystemservices.plugin.intelligence",
            assetName = "bes-plugin-intelligence.apk",
            description = "Sync System Intelligence people, relationships, hidden faces, and face embeddings across your paired devices.",
        );

        companion object {
            fun byId(id: String): Plugin? = entries.firstOrNull { it.id == id }
        }
    }

    /** Returns true only if [otherPackage] is installed and signed with the exact same signing key. */
    fun hasMatchingSignature(ctx: Context, otherPackage: String): Boolean {
        val pm = ctx.packageManager
        val mine = signingDigests(pm, ctx.packageName)
        if (mine.isEmpty()) return false
        val theirs = signingDigests(pm, otherPackage)
        return theirs.isNotEmpty() && mine.intersect(theirs).isNotEmpty()
    }

    private fun signingDigests(pm: PackageManager, pkg: String): Set<String> {
        val info = runCatching {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        }.getOrNull() ?: return emptySet()
        val sigs = info.signingInfo?.apkContentsSigners ?: return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { sig ->
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
