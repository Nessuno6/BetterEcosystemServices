package com.deangelis.bes.wear

import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Wakes on demand when the phone sends mirrored live updates/media, version probes, or companion APK updates.
 */
class WearLiveUpdateListenerService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        when (messageEvent.path) {
            BesWearProtocol.PATH_WATCH_INFO_REQUEST -> SelfUpdate.publishInfo(this)
            BesWearProtocol.PATH_LIVE_UPDATE -> {
                BesWearProtocol.LiveUpdatePayload.fromBytes(messageEvent.data)?.let { payload ->
                    WearLiveUpdateNotifier.post(this, payload)
                }
            }
            BesWearProtocol.PATH_LIVE_CANCEL -> {
                BesWearProtocol.decodeCancel(messageEvent.data)?.let { (id, _) ->
                    WearLiveUpdateNotifier.cancel(this, id)
                }
            }
            BesWearProtocol.PATH_LIVE_CLEAR -> {
                WearLiveUpdateNotifier.clearAll(this)
            }
        }
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path == BesWearProtocol.PATH_APK) {
            SelfUpdate.receive(this, channel)
        }
    }

    override fun onInputClosed(channel: ChannelClient.Channel, closeReason: Int, appSpecificErrorCode: Int) {
        if (channel.path == BesWearProtocol.PATH_APK) {
            SelfUpdate.onReceived(this, channel, closeReason)
        }
    }
}
