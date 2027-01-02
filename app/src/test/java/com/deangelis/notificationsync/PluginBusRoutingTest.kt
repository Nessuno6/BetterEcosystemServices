package com.deangelis.notificationsync

import com.deangelis.bes.plugin.api.BesPluginContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginBusRoutingTest {

    @Test
    fun routesEveryProtocolMessageToItsOwningPlugin() {
        // Notifications
        for (t in listOf("post", "remove", "detach", "sync", "dismiss", "test", "reply", "replied", "media", "act", "apps", "allow", "shareReq", "shareGrant", "shareDeny", "shareStop", "shareCancel", "shared", "approvalReq", "approvalAns", "approvalCancel")) {
            assertEquals("type=$t", BesPluginContract.Plugin.Notifications, PluginBus.routeMessageType(t))
        }
        // Smart Calendar Sync
        for (t in listOf("calList", "calPut", "calDel", "calCheck", "calEvents", "calDigest", "calRunDone", "calReview", "calAnswer")) {
            assertEquals("type=$t", BesPluginContract.Plugin.Calendar, PluginBus.routeMessageType(t))
        }
        // Screen sharing
        for (t in listOf("screenReq", "screenOffer", "screenDeny", "screenEnd", "castReq", "castOffer", "castDeny", "castEnd")) {
            assertEquals("type=$t", BesPluginContract.Plugin.Sharing, PluginBus.routeMessageType(t))
        }
        // Storage
        for (t in listOf("fileReq", "fileOffer", "fileDeny", "fileEnd")) {
            assertEquals("type=$t", BesPluginContract.Plugin.Storage, PluginBus.routeMessageType(t))
        }
        // Connected devices
        for (t in listOf("devices", "devicesReq")) {
            assertEquals("type=$t", BesPluginContract.Plugin.ConnectedDevices, PluginBus.routeMessageType(t))
        }
        // Intelligence sync
        for (t in listOf("intelligence", "intelligenceReq", "intelProposalsSync", "intelProposalsReq", "intelCap", "intelCapReq", "intelIndexSync", "intelIndexReq", "intelOffloadBatch", "intelOffloadResult", "intelOffloadBusy", "intelLlmReq", "intelLlmRes")) {
            assertEquals("type=$t", BesPluginContract.Plugin.Intelligence, PluginBus.routeMessageType(t))
        }
    }

    @Test
    fun coreControlAndUnknownMessagesAreNotRoutedToPlugins() {
        for (t in listOf("hello", "direct", "p2pHold", "unknownType", "")) {
            assertNull("type=$t", PluginBus.routeMessageType(t))
        }
    }
}
