package com.deangelis.notificationsync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginUpdatePolicyTest {

    @Test
    fun independentPluginVersionBumpPromptsUpdate() {
        assertTrue(
            GitHubUpdater.shouldPromptPluginUpdate(
                localVersionCode = 40,
                remoteVersionCode = 41,
                remoteMinVersionCode = 40,
            ),
        )
        assertFalse(
            GitHubUpdater.shouldPromptPluginUpdate(
                localVersionCode = 41,
                remoteVersionCode = 41,
                remoteMinVersionCode = 40,
            ),
        )
    }

    @Test
    fun minVersionCodeForcesUpdateEvenWhenEqual() {
        assertTrue(
            GitHubUpdater.shouldPromptPluginUpdate(
                localVersionCode = 39,
                remoteVersionCode = 40,
                remoteMinVersionCode = 40,
            ),
        )
    }

    @Test
    fun requiresCoreUpdateFirstBlocksIncompatiblePlugin() {
        assertTrue(GitHubUpdater.requiresCoreUpdateFirst(localCoreVersionCode = 39, pluginMinCoreVersionCode = 40))
        assertFalse(GitHubUpdater.requiresCoreUpdateFirst(localCoreVersionCode = 40, pluginMinCoreVersionCode = 40))
        assertFalse(GitHubUpdater.requiresCoreUpdateFirst(localCoreVersionCode = 40, pluginMinCoreVersionCode = 0))
    }
}
