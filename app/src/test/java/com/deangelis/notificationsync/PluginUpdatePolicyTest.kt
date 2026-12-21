package com.deangelis.notificationsync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginUpdatePolicyTest {

    @Test
    fun coreOnlyBumpDoesNotPromptUnchangedPlugins() {
        // Legacy manifest where plugin versionCode was bumped in lockstep with core (34)
        assertFalse(
            GitHubUpdater.shouldPromptPluginUpdate(
                localVersionCode = 32,
                remoteVersionCode = 34,
                remoteMinVersionCode = 0,
                coreVersionCode = 34,
            ),
        )
    }

    @Test
    fun explicitMinVersionCodePromptsOnlyOutdatedPlugins() {
        // Plugin requires minVersionCode 34; local is 32 -> must update
        assertTrue(
            GitHubUpdater.shouldPromptPluginUpdate(
                localVersionCode = 32,
                remoteVersionCode = 35,
                remoteMinVersionCode = 34,
                coreVersionCode = 35,
            ),
        )
        // Plugin requires minVersionCode 31; local is 34 -> no update needed
        assertFalse(
            GitHubUpdater.shouldPromptPluginUpdate(
                localVersionCode = 34,
                remoteVersionCode = 35,
                remoteMinVersionCode = 31,
                coreVersionCode = 35,
            ),
        )
    }
}
