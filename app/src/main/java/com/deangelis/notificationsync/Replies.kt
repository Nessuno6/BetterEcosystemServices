package com.deangelis.notificationsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import org.json.JSONObject

/**
 * Replying to a mirrored chat: the text travels to the device the chat came from, which types it into the original
 * notification's reply field there (see [MirrorListenerService.reply]).
 */
object Replies {
    const val KEY_TEXT = "com.deangelis.notificationsync.REPLY_TEXT"
    const val EXTRA_KEY = "com.deangelis.notificationsync.REPLY_KEY"

    fun send(ctx: Context, key: String, text: String) {
        val app = ctx.applicationContext
        // Optimistic: show it right away (this also clears the system's "sending" spinner).
        Mirror.showReply(app, key, text)
        // We may have been started cold by the tap, so give discovery a moment to find the device.
        SyncEngine.start(app)
        SyncEngine.sendBackWhenConnected(key, JSONObject().put("t", "reply").put("text", text)) { ok ->
            if (!ok) Mirror.showReply(app, key, text, failed = true)
        }
    }
}

/** Receives inline replies typed into a mirror notification. */
class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val key = intent.getStringExtra(Replies.EXTRA_KEY) ?: return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Replies.KEY_TEXT)?.toString()?.trim()
        if (text.isNullOrEmpty()) return
        Replies.send(ctx, key, text)
    }
}
