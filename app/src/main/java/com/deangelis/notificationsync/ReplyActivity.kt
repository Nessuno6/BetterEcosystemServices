package com.deangelis.notificationsync

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deangelis.notificationsync.ui.OneUiIconButton
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.OneUiTextField
import com.deangelis.notificationsync.ui.theme.NotificationSyncTheme
import com.deangelis.notificationsync.ui.RecoilKind
import com.deangelis.notificationsync.ui.recoilClickable
import com.deangelis.notificationsync.ui.theme.OneUi
import com.deangelis.notificationsync.ui.theme.OneUiShapes
import org.json.JSONObject

/**
 * Floating reply sheet opened from a mirror's "Suggest" action. Being a foreground activity is
 * what lets it call the on-device Prompt API (see [SmartReplies]).
 */
class ReplyActivity : ComponentActivity() {
    private var payload by mutableStateOf<JSONObject?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        payload = parse(intent) ?: run { finish(); return }
        setContent {
            NotificationSyncTheme {
                payload?.let { p -> key(p.optString("key")) { ReplySheet(p, onDone = ::finish) } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        parse(intent)?.let { payload = it }
    }

    private fun parse(i: Intent): JSONObject? =
        i.getStringExtra(EXTRA_PAYLOAD)?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.takeIf { it.optString("key").isNotEmpty() }

    companion object {
        private const val EXTRA_PAYLOAD = "payload"
        private val FIELDS = listOf("key", "pkg", "app", "title", "text", "big", "conv", "reply")

        /** Carries the conversation itself (minus icons), so it works even if our process was restarted. */
        fun intent(ctx: Context, m: JSONObject): Intent {
            val slim = JSONObject()
            FIELDS.forEach { f -> m.opt(f)?.let { slim.put(f, it) } }
            return Intent(ctx, ReplyActivity::class.java)
                .putExtra(EXTRA_PAYLOAD, slim.toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

@Composable
private fun ReplySheet(p: JSONObject, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val key = p.optString("key")
    val fallback = remember(p) {
        p.optJSONObject("reply")?.optJSONArray("choices")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    }
    var text by remember { mutableStateOf("") }
    var round by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<SmartReplies.State>(SmartReplies.State.Loading) }

    LaunchedEffect(round) {
        SmartReplies.suggest(ctx, p).collect { state = it }
    }

    fun send() {
        val t = text.trim()
        if (t.isEmpty()) return
        Replies.send(ctx, key, t)
        onDone()
    }

    // Scrim: tap outside to close.
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.32f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDone),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.navigationBars)
                .imePadding()
                .padding(12.dp)
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(c.surface)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column {
                Text(p.optString("app"), style = MaterialTheme.typography.labelMedium, color = c.textSecondary)
                Text(
                    p.optString("title"), style = MaterialTheme.typography.titleLarge, color = c.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                SmartReplies.transcript(p, limit = 4),
                style = MaterialTheme.typography.bodyMedium, color = c.textSecondary,
                maxLines = 6, overflow = TextOverflow.Ellipsis,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_sparkle), null, tint = c.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Suggested replies", style = MaterialTheme.typography.labelMedium, color = c.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                if (state is SmartReplies.State.Ready || state is SmartReplies.State.Failed) {
                    OneUiTextAction("Refresh") { round++ }
                }
            }

            val s = state
            val replies = (s as? SmartReplies.State.Ready)?.replies ?: fallback
            when (s) {
                SmartReplies.State.Loading -> Note("Thinking…")
                SmartReplies.State.Downloading -> Note("Downloading Gemini Nano. Suggestions will appear once it's ready.")
                is SmartReplies.State.Failed -> Note(s.message)
                is SmartReplies.State.Ready -> Unit
            }
            replies.forEach { r ->
                Text(
                    r,
                    style = MaterialTheme.typography.bodyLarge,
                    color = c.text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(OneUiShapes.TileSmall)
                        .background(c.surfaceVariant)
                        .recoilClickable(RecoilKind.Button, OneUiShapes.TileSmall) { text = r }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }

            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OneUiTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = "Reply…",
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(4.dp))
                OneUiIconButton(
                    R.drawable.ic_send, "Send", onClick = ::send,
                    tint = if (text.isBlank()) c.textSecondary else c.primary,
                )
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = OneUi.colors.textSecondary)
}
