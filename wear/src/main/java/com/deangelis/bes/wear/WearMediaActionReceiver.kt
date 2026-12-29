package com.deangelis.bes.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class WearMediaActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_MEDIA) return
        val key = intent.getStringExtra(EXTRA_REMOTE_KEY).orEmpty()
        val cmd = intent.getStringExtra(EXTRA_CMD).orEmpty()
        if (key.isEmpty() || cmd.isEmpty()) return
        WearLiveUpdateNotifier.sendMediaCommand(context, key, cmd)
    }

    companion object {
        const val ACTION_MEDIA = "com.deangelis.bes.wear.ACTION_MEDIA"
        const val EXTRA_REMOTE_KEY = "remote_key"
        const val EXTRA_CMD = "cmd"
    }
}
