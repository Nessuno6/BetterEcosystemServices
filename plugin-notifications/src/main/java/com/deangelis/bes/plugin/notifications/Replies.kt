package com.deangelis.bes.plugin.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import org.json.JSONObject

object Replies {
    const val KEY_TEXT = "com.deangelis.bes.plugin.notifications.REPLY_TEXT"
    const val EXTRA_KEY = "com.deangelis.bes.plugin.notifications.REPLY_KEY"

    fun send(ctx: Context, key: String, text: String) {
        val app = ctx.applicationContext
        Mirror.showReply(app, key, text)
        NotifHub.sendBackWhenConnected(app, key, JSONObject().put("t", "reply").put("text", text)) { ok ->
            if (!ok) Mirror.showReply(app, key, text, failed = true)
        }
    }
}

class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val key = intent.getStringExtra(Replies.EXTRA_KEY) ?: return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Replies.KEY_TEXT)?.toString()?.trim()
        if (text.isNullOrEmpty()) return
        Replies.send(ctx, key, text)
    }
}
