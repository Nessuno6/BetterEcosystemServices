package com.deangelis.notificationsync

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import com.deangelis.notificationsync.ui.RecoilKind
import com.deangelis.notificationsync.ui.recoilClickable
import com.deangelis.notificationsync.ui.theme.OneUiShapes
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiTextField
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi

private val examples = listOf(
    "What am I doing this weekend?",
    "When is the next dinner with friends?",
    "What did I agree on in the last few days?",
    "Is anything waiting for my review?",
)

/** Ask about your plans: a chat with the AI on the PC, which answers from your chats, events and summaries. */
@Composable
internal fun AskScreen(onBack: () -> Unit) {
    val c = OneUi.colors
    val chat by PcAssistant.chat.collectAsState()
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val pcOnline = peers.values.firstOrNull { it.pc && it.active && status.via(it.id) != SyncEngine.Via.Offline }
    var question by rememberSaveable { mutableStateOf("") }
    val busy = chat.any { it.waiting }
    fun send(q: String = question) {
        if (q.isBlank() || busy) return
        PcAssistant.ask(q)
        question = ""
    }

    OneUiScreen(
        title = "Ask about your plans",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                if (pcOnline != null) "Answered by the AI on ${pcOnline.name}" else "Your PC is off or out of reach",
                style = MaterialTheme.typography.bodyMedium,
                color = if (pcOnline != null) c.textSecondary else c.warning,
            )
        },
    ) {
        if (chat.isEmpty()) {
            item(key = "intro") {
                OneUiGroup {
                    OneUiRow(
                        title = "Ask in your own words",
                        summary = "In any language. Your PC's AI looks through the chats it kept, your events and the daily summaries, " +
                            "and shows what each answer is based on.",
                        leading = { Icon(painterResource(R.drawable.ic_sparkle), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    )
                }
            }
            sectionHeader("Try")
            item(key = "examples") {
                OneUiGroup {
                    Column {
                        examples.forEachIndexed { i, ex ->
                            if (i > 0) GroupDivider()
                            OneUiRow(title = ex, titleColor = c.primary, enabled = pcOnline != null, onClick = { send(ex) })
                        }
                    }
                }
            }
        }
        chat.forEach { e ->
            item(key = "q${e.req}") { Bubble(e.question) }
            item(key = "a${e.req}") { AnswerCard(e) }
        }
        item(key = "input") {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                OneUiTextField(
                    value = question,
                    onValueChange = { question = it },
                    placeholder = "Ask about your plans",
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                    trailing = {
                        Box(
                            Modifier.size(44.dp).clip(CircleShape)
                                .recoilClickable(RecoilKind.Button, CircleShape, enabled = !busy && question.isNotBlank()) { send() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_send), "Ask",
                                tint = if (!busy && question.isNotBlank()) c.primary else c.textSecondary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    },
                )
            }
        }
        if (chat.isNotEmpty() && !busy) {
            item(key = "clear") {
                OneUiGroup(Modifier.padding(top = 16.dp)) {
                    OneUiRow(title = "New chat", titleColor = c.primary, onClick = PcAssistant::clear)
                }
            }
        }
        footnote(
            "Answers come from the AI and can be wrong: check the sources. It only reads; it never changes your calendar. " +
                "Your PC needs to be on, with its AI.",
            key = "ask-footer",
        )
    }
}

@Composable
private fun Bubble(text: String) {
    val c = OneUi.colors
    Box(Modifier.fillMaxWidth().padding(start = 64.dp, top = 12.dp), contentAlignment = Alignment.CenterEnd) {
        SelectionContainer {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = c.onPrimary,
                modifier = Modifier.clip(OneUiShapes.TileSmall).background(c.primary).padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun AnswerCard(e: PcAssistant.Entry) {
    val c = OneUi.colors
    OneUiGroup(Modifier.padding(top = 8.dp, end = 24.dp)) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                e.waiting -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = c.primary, strokeWidth = 2.dp)
                    Text("Looking through your chats and events…", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
                }
                e.error != null -> Text(e.error, style = MaterialTheme.typography.bodyMedium, color = c.error)
                else -> {
                    SelectionContainer { Text(e.answer ?: "", style = MaterialTheme.typography.bodyLarge, color = c.text) }
                    if (e.sources.isNotEmpty()) {
                        Text("Based on", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                            color = c.textSecondary, modifier = Modifier.padding(top = 6.dp))
                        e.sources.forEach { SourceLine(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceLine(s: PcAssistant.Source) {
    val c = OneUi.colors
    val icon = when (s.kind) {
        PcAssistant.Kind.Event -> R.drawable.ic_calendar
        PcAssistant.Kind.Summary -> R.drawable.ic_history
        PcAssistant.Kind.Message -> R.drawable.ic_bell
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(painterResource(icon), null, tint = c.textSecondary, modifier = Modifier.size(16.dp).padding(top = 2.dp))
        Column {
            Text(s.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = c.text)
            Text(s.detail, style = MaterialTheme.typography.bodySmall, color = c.textSecondary, maxLines = 3)
        }
    }
}
