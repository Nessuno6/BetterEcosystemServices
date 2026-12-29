package com.deangelis.bes.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class WearDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DISMISS) return
        val sourceId = intent.getIntExtra(EXTRA_SOURCE_ID, -1)
        if (sourceId < 0) return
        val key = intent.getStringExtra(EXTRA_REMOTE_KEY).orEmpty()
        WearLiveUpdateNotifier.dismissFromWatch(context, sourceId, key)
    }

    companion object {
        const val ACTION_DISMISS = "com.deangelis.bes.wear.ACTION_DISMISS"
        const val EXTRA_SOURCE_ID = "source_id"
        const val EXTRA_REMOTE_KEY = "remote_key"
    }
}
