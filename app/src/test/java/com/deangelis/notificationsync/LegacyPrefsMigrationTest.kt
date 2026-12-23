package com.deangelis.notificationsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyPrefsMigrationTest {

    private val legacyMap: Map<String, Any?> = mapOf(
        // Core-only secrets that must NEVER be exported to plugins
        "pairing_secret" to "SUPERSECRETKEY123456",
        "device_id" to "dev-123",
        "app_lock" to true,
        // Notifications
        "sync_enabled" to true,
        "ai_replies" to false,
        "allowed_packages" to setOf("com.whatsapp", "org.telegram.messenger"),
        "all_to_pcs" to true,
        // Sharing & Second Screen
        "mirror_quality" to "1080p",
        "use_root" to true,
        "use_shizuku" to false,
        "receiver_mode" to "1440p",
        "receiver_scale" to 150,
        "receiver_fill" to true,
        // Storage
        "storage_share" to true,
        // Connected devices
        "connected_devices_share" to true,
        // Intelligence
        "intelligence_sync" to true,
        "intelligence_night_index" to true,
        "intelligence_peer_compute" to false,
    )

    @Test
    fun exportsExactKeysPerPluginAndNeverLeaksSecrets() {
        val notif = SyncPrefs.exportLegacyFromMap("notifications", legacyMap)
        assertTrue(notif.getBoolean("sync_enabled"))
        assertFalse(notif.getBoolean("ai_replies"))
        assertTrue(notif.getBoolean("all_to_pcs"))
        assertEquals(2, notif.getJSONArray("allowed_packages").length())
        assertFalse(notif.has("pairing_secret"))
        assertFalse(notif.has("storage_share"))

        val sharing = SyncPrefs.exportLegacyFromMap("sharing", legacyMap)
        assertEquals("1080p", sharing.getString("mirror_quality"))
        assertTrue(sharing.getBoolean("use_root"))
        assertFalse(sharing.has("pairing_secret"))

        val second = SyncPrefs.exportLegacyFromMap("second_screen", legacyMap)
        assertEquals("1440p", second.getString("receiver_mode"))
        assertEquals(150, second.getInt("receiver_scale"))
        assertTrue(second.getBoolean("receiver_fill"))
        assertTrue(second.getBoolean("use_root"))
        assertFalse(second.has("pairing_secret"))

        val files = SyncPrefs.exportLegacyFromMap("files", legacyMap)
        assertTrue(files.getBoolean("storage_share"))
        assertEquals(1, files.length())

        val cd = SyncPrefs.exportLegacyFromMap("connected_devices", legacyMap)
        assertTrue(cd.getBoolean("connected_devices_share"))
        assertEquals(1, cd.length())

        val intel = SyncPrefs.exportLegacyFromMap("intelligence", legacyMap)
        assertTrue(intel.getBoolean("intelligence_sync"))
        assertTrue(intel.getBoolean("intelligence_night_index"))
        assertFalse(intel.getBoolean("intelligence_peer_compute"))
        assertFalse(intel.has("pairing_secret"))
    }
}
