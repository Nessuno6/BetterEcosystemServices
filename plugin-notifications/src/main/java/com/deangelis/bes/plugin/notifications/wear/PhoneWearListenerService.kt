package com.deangelis.bes.plugin.notifications.wear

import com.deangelis.bes.plugin.notifications.Mirror
import com.deangelis.bes.plugin.notifications.NotifHub
import com.deangelis.bes.wear.BesWearProtocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

/**
 * Receives watch-side dismissals and media playback commands (play/pause/next/prev) from
 * the BES Wear OS companion app and routes them to the phone & paired tablet/PC.
 */
class PhoneWearListenerService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        when (messageEvent.path) {
            BesWearProtocol.PATH_LIVE_DISMISS_FROM_WATCH -> {
                val (id, rawKey) = BesWearProtocol.decodeCancel(messageEvent.data) ?: return
                val key = rawKey.ifEmpty { WearBridge.keyForId(id).orEmpty() }
                if (key.isNotEmpty()) {
                    Mirror.dismissFromWatch(applicationContext, key)
                }
            }
            BesWearProtocol.PATH_MEDIA_CMD_FROM_WATCH -> {
                val (key, cmd) = BesWearProtocol.decodeMediaCommand(messageEvent.data) ?: return
                NotifHub.sendBack(
                    applicationContext,
                    key,
                    JSONObject().put("t", "media").put("cmd", cmd).put("pos", 0L),
                )
            }
        }
    }
}
