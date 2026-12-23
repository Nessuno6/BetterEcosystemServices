package com.deangelis.bes.plugin.calendar

import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.ui.PluginLinkUiStatus
import com.deangelis.bes.ui.PluginLinkSubtitle
import com.deangelis.bes.ui.pluginServiceIntro
import com.deangelis.bes.ui.R as UiR
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiButton
import com.deangelis.notificationsync.ui.OneUiDialog
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSearchField
import com.deangelis.notificationsync.ui.OneUiSwitchRow
import com.deangelis.notificationsync.ui.OneUiTextField
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
private fun Chevron() {
    Icon(painterResource(UiR.drawable.ic_chevron), null, tint = OneUi.colors.textSecondary, modifier = Modifier.size(18.dp))
}

internal data class NotifPcStatus(val available: Boolean = false, val allToPcs: Boolean = true, val waiting: Int = 0)

internal suspend fun fetchNotifPcStatus(ctx: Context): NotifPcStatus = withContext(Dispatchers.IO) {
    val raw = BesCoreClient.callPluginAsync(ctx, "notifications", "get_pc_outbox_status") ?: return@withContext NotifPcStatus()
    runCatching {
        val j = JSONObject(raw)
        NotifPcStatus(available = true, allToPcs = j.optBoolean("allToPcs", true), waiting = j.optInt("waiting", 0))
    }.getOrDefault(NotifPcStatus())
}

internal suspend fun setNotifAllToPcs(ctx: Context, enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
    BesCoreClient.callPluginAsync(ctx, "notifications", "set_all_to_pcs", JSONObject().put("enabled", enabled).toString()) != null
}

@Composable
internal fun SmartCalendarScreen(
    tick: Int,
    onBack: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenSummaries: () -> Unit,
    onOpenAsk: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDev: () -> Unit,
    onOpenGeneral: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    val core by BesCoreClient.state.collectAsState()
    val summaries by Summaries.entries.collectAsState()
    var notifStatus by remember { mutableStateOf(NotifPcStatus()) }
    LaunchedEffect(tick) {
        Summaries.load(ctx)
        notifStatus = fetchNotifPcStatus(ctx)
    }
    val paired = core.paired
    val pcs = core.peers.values.filter { it.pc && it.active }
    val pcOnline = pcs.firstOrNull { core.via(it.id) != PeerVia.Offline }
    fun asked(what: String): (Boolean) -> Unit = { sent ->
        ContextCompat.getMainExecutor(ctx).execute {
            Toast.makeText(ctx, if (sent) "Asked your PC: $what" else "No PC connected", Toast.LENGTH_SHORT).show()
        }
    }

    OneUiScreen(
        title = "Smart Calendar Sync",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            PluginLinkSubtitle(
                when {
                    !paired -> PluginLinkUiStatus(c.textSecondary, "Not paired")
                    pcs.isEmpty() -> PluginLinkUiStatus(c.textSecondary, "No PC paired")
                    pcOnline != null -> PluginLinkUiStatus(c.success, "Connected to ${pcOnline.name}")
                    else -> PluginLinkUiStatus(c.warning, "Your PC is off or out of reach")
                }
            )
        },
    ) {
        pluginServiceIntro(
            key = "calendar",
            icon = UiR.drawable.ic_calendar,
            about = "Smart Calendar Sync on your PC reads your chats with local AI, proposes calendar events for your review, and sends a daily summary here.",
        )

        val setup = buildList {
            if (!paired) add("pair")
            else if (pcs.isEmpty()) add("pc")
            if (notifStatus.available && !notifStatus.allToPcs) add("all")
        }
        if (setup.isNotEmpty()) {
            sectionHeader("Finish setup")
            item(key = "setup") {
                OneUiGroup {
                    setup.forEachIndexed { i, step ->
                        if (i > 0) GroupDivider()
                        when (step) {
                            "pair" -> OneUiRow(
                                title = "Pair your devices",
                                summary = "Set up pairing in BES Core → Settings → General",
                                summaryColor = c.primary,
                                leading = { StatusDot(c.warning) },
                                onClick = onOpenGeneral,
                                trailing = { Chevron() },
                            )
                            "pc" -> OneUiRow(
                                title = "Pair your PC",
                                summary = "Install Better Ecosystem Services for Windows and enter the same pairing code there",
                                summaryColor = c.primary,
                                leading = { StatusDot(c.warning) },
                                onClick = onOpenGeneral,
                                trailing = { Chevron() },
                            )
                            "all" -> OneUiRow(
                                title = "Send all your notifications to your PC",
                                summary = "Your PC only gets the apps you sync in Notification sync. Tap to send it every app",
                                summaryColor = c.primary,
                                leading = { StatusDot(c.warning) },
                                onClick = {
                                    notifStatus = notifStatus.copy(allToPcs = true)
                                    scope.launch { setNotifAllToPcs(ctx, true) }
                                },
                            )
                        }
                    }
                }
            }
        }

        sectionHeader("Calendar")
        item(key = "calendar") {
            OneUiGroup {
                if (notifStatus.waiting > 0) {
                    OneUiRow(
                        title = if (notifStatus.waiting == 1) "1 notification waiting for your PC" else "${notifStatus.waiting} notifications waiting for your PC",
                        summary = "Your PC was off or out of reach. They go to it as soon as it's back, for its calendar and summary.",
                        leading = { Icon(painterResource(UiR.drawable.ic_pc), null, tint = c.warning, modifier = Modifier.size(24.dp)) },
                    )
                    GroupDivider()
                }
                OneUiRow(
                    title = "Ask about your plans",
                    summary = "Ask your PC's AI about your events, chats and summaries",
                    leading = { Icon(painterResource(UiR.drawable.ic_sparkle), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenAsk,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "To review",
                    summary = "Confirm or dismiss the events your PC found in your chats",
                    leading = { Icon(painterResource(UiR.drawable.ic_check), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenReview,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "Update calendar now",
                    summary = "Your PC reads the new chats for plans now, instead of waiting for its next run",
                    leading = { Icon(painterResource(UiR.drawable.ic_stat_sync), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    enabled = pcOnline != null,
                    onClick = { PhoneCalendar.requestRun(ctx, asked("you'll get a notification when it's done")) },
                )
            }
        }

        sectionHeader("Daily summary")
        item(key = "summary") {
            OneUiGroup {
                OneUiRow(
                    title = "Past summaries",
                    summary = when (summaries.size) {
                        0 -> "The daily summaries from your PC, kept on this device"
                        1 -> "1 summary"
                        else -> "${summaries.size} summaries · latest ${DateUtils.getRelativeTimeSpanString(summaries[0].time)}"
                    },
                    leading = { Icon(painterResource(UiR.drawable.ic_history), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenSummaries,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "Daily summary now",
                    summary = "Your PC sums up the day and sends it here",
                    leading = { Icon(painterResource(UiR.drawable.ic_calendar), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    enabled = pcOnline != null,
                    onClick = { PhoneCalendar.requestDigest(ctx, asked("the summary comes here in a moment")) },
                )
            }
        }

        footnote(
            "The AI, how often it runs, the summary's time and the calendar events go to are set on your PC, " +
                "in Smart Calendar Sync. What this phone sends it is in Settings below.",
            key = "calendar-footer",
        )
        item(key = "settings") {
            OneUiGroup(Modifier.padding(top = 16.dp)) {
                OneUiRow(
                    title = "Settings",
                    titleColor = c.primary,
                    onClick = onOpenSettings,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "Developer options",
                    summary = "Send a test conversation to Smart Calendar Sync on your PC",
                    onClick = onOpenDev,
                    trailing = { Chevron() },
                )
            }
        }
    }
}

@Composable
internal fun CalendarSettingsScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    var notifStatus by remember { mutableStateOf(NotifPcStatus()) }
    LaunchedEffect(tick) { notifStatus = fetchNotifPcStatus(ctx) }
    val calendarAccess = remember(tick) { PhoneCalendar.granted(ctx) }

    OneUiScreen(
        title = "Smart Calendar Sync",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        if (notifStatus.available) {
            sectionHeader("What your PC gets")
            item(key = "all") {
                OneUiGroup {
                    OneUiSwitchRow(
                        title = "All notifications to your PCs",
                        summary = "Every app, new ones too, goes to your PCs to read for plans and the summary. " +
                            "Only the apps you sync in Notification sync show up there as notifications.",
                        checked = notifStatus.allToPcs,
                        onCheckedChange = { enabled ->
                            notifStatus = notifStatus.copy(allToPcs = enabled)
                            scope.launch { setNotifAllToPcs(ctx, enabled) }
                        },
                    )
                }
            }
            footnote(
                "While your PC is off they wait on this phone, for up to 7 days, and go to it as soon as it's back.",
                key = "all-footer",
            )
        }

        sectionHeader("Calendar on this phone")
        item(key = "access") {
            OneUiGroup {
                OneUiRow(
                    title = "Calendar access",
                    summary = if (calendarAccess) "Allowed · your PC can add events to this phone's calendars"
                    else "Not allowed · tap to allow",
                    summaryColor = if (calendarAccess) c.success else c.primary,
                    leading = { Icon(painterResource(UiR.drawable.ic_calendar), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = if (calendarAccess) null else {
                        { ctx.startActivity(Intent(ctx, CalendarPermissionActivity::class.java)) }
                    },
                )
            }
        }
        footnote(
            "Only needed when your PC adds events to a calendar on this phone, such as Samsung Calendar, " +
                "rather than to Google Calendar.",
            key = "access-footer",
        )
    }
}

@Composable
internal fun DevCalendarScreen(onBack: () -> Unit) {
    val c = OneUi.colors
    OneUiScreen(
        title = "Smart Calendar Sync",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Developer options", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Testing")
        item(key = "caltest") { CalendarTestCard() }
        footnote(
            "Try Smart Calendar Sync on your PC with a test conversation, as if it had come from this phone: one message " +
                "per line, \"Name: text\", \"Me:\" is you. It shows as \"Test\" in the PC's audit log.",
            key = "caltest-footer",
        )
    }
}

@Composable
internal fun ReviewScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val review by PhoneCalendar.review.collectAsState()
    LaunchedEffect(Unit) { PhoneCalendar.requestReview(ctx) }

    OneUiScreen(
        title = "To review",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                when {
                    review.loading -> "Asking your PC…"
                    review.items.isEmpty() -> "Nothing waiting"
                    review.target != null -> "${review.items.size} waiting · confirmed ones go to ${review.target}"
                    else -> "${review.items.size} waiting"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        review.error?.let { error ->
            item(key = "error") {
                OneUiGroup(Modifier.padding(top = 8.dp)) { OneUiRow(title = error, titleColor = c.error) }
            }
        }
        if (!review.loading && review.items.isEmpty()) {
            item(key = "empty") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    Column(
                        Modifier.fillMaxWidth().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(painterResource(UiR.drawable.ic_calendar), null, tint = c.textSecondary, modifier = Modifier.size(36.dp))
                        Text(
                            "Events your PC finds in your chats wait here for your OK",
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        review.items.forEach { p ->
            item(key = "p${p.id}") {
                val busy = p.id in review.busy
                val cancel = p.action == "CANCEL"
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(p.source, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
                        when (p.action) {
                            "UPDATE" -> Text("Changes an event already in your calendar", style = MaterialTheme.typography.labelMedium, color = c.primary)
                            "CANCEL" -> Text("Called off in the chat: remove it from your calendar?", style = MaterialTheme.typography.labelMedium, color = c.error)
                        }
                        Text(
                            p.title,
                            style = MaterialTheme.typography.titleMedium.copy(
                                textDecoration = if (cancel) TextDecoration.LineThrough else TextDecoration.None,
                            ),
                            color = c.text,
                        )
                        Text(p.whenText, style = MaterialTheme.typography.bodyMedium, color = c.text)
                        p.was?.let { Text("Was $it", style = MaterialTheme.typography.bodySmall, color = c.textSecondary) }
                        p.location?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = c.text) }
                        if (p.description.isNotBlank()) Text(p.description, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
                        if (p.snippet.isNotBlank()) {
                            Text(p.snippet, style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic), color = c.textSecondary, maxLines = 4)
                        }
                        p.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.error) }
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OneUiButton(
                                if (busy) "Working…" else if (cancel) "Remove" else "Confirm",
                                onClick = { PhoneCalendar.decide(ctx, p.id, ok = true) },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            )
                            OneUiButton(
                                if (cancel) "Keep it" else "Dismiss",
                                onClick = { PhoneCalendar.decide(ctx, p.id, ok = false) },
                                filled = false,
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
        footnote("Confirmed events are added by your PC, to the calendar chosen there. Edit a proposal on the PC.", key = "review-footer")
    }
}

@Composable
internal fun SummariesScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val entries by Summaries.entries.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { Summaries.load(ctx) }
    val shown = entries.filter { e ->
        query.isBlank() || (listOf(e.headline) + e.lines).any { it.contains(query, ignoreCase = true) }
    }

    if (confirmClear) {
        OneUiDialog(
            title = "Clear summaries?",
            confirmText = "Clear",
            onDismiss = { confirmClear = false },
            onConfirm = {
                Summaries.clear(ctx)
                confirmClear = false
            },
        ) {
            Text(
                "All ${entries.size} saved summaries will be deleted from this device. The PC keeps its own.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        }
    }

    OneUiScreen(
        title = "Summaries",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                if (entries.isEmpty()) "Your PC's daily summaries appear here" else "${entries.size} saved on this device",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        item(key = "search") { OneUiSearchField(query, { query = it }, "Search summaries") }
        item(key = "now") {
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                OneUiRow(
                    title = "Daily summary now",
                    titleColor = c.primary,
                    onClick = {
                        PhoneCalendar.requestDigest(ctx) { sent ->
                            ContextCompat.getMainExecutor(ctx).execute {
                                Toast.makeText(ctx, if (sent) "Asked your PC: it shows up here in a moment" else "No PC connected", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    trailing = { Icon(painterResource(UiR.drawable.ic_send), null, tint = c.primary, modifier = Modifier.size(22.dp)) },
                )
            }
        }
        if (shown.isEmpty()) {
            item(key = "empty") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    Column(
                        Modifier.fillMaxWidth().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(painterResource(UiR.drawable.ic_calendar), null, tint = c.textSecondary, modifier = Modifier.size(36.dp))
                        Text(
                            if (query.isNotBlank()) "Nothing matches “$query”"
                            else "Every summary your PC sends (at 18:00, or when you ask) is kept here",
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        shown.forEach { e ->
            item(key = "s${e.time}") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            DateFormat.getDateTimeInstance(DateFormat.FULL, DateFormat.SHORT).format(Date(e.time)) + " · " + e.device,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.textSecondary,
                        )
                        Text(e.headline, style = MaterialTheme.typography.titleMedium, color = c.text)
                        e.lines.forEach { line -> Text("• $line", style = MaterialTheme.typography.bodyMedium, color = c.text) }
                        if (e.note != null || !e.byAi) {
                            Text(e.note ?: "Made without the AI", style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
                        }
                    }
                }
            }
        }
        if (entries.isNotEmpty()) {
            item(key = "clear") {
                OneUiGroup(Modifier.padding(top = 16.dp)) {
                    OneUiRow(title = "Clear summaries", titleColor = c.error, onClick = { confirmClear = true })
                }
            }
        }
        footnote("Kept only on this device: the newest 90.", key = "summaries-footer")
    }
}

@Composable
private fun CalendarTestCard() {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var chat by remember { mutableStateOf("Marco") }
    var text by remember { mutableStateOf("") }
    var group by remember { mutableStateOf(false) }
    var readNow by remember { mutableStateOf(true) }
    OneUiGroup {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Test conversation", style = MaterialTheme.typography.bodyLarge, color = c.text)
            OneUiTextField(value = chat, onValueChange = { chat = it }, placeholder = "Chat name")
            OneUiTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = "Marco: Cena domani alle 20?\nMe: Perfetto, ci sono",
                singleLine = false,
            )
        }
        GroupDivider()
        OneUiSwitchRow(title = "Group chat", checked = group, onCheckedChange = { group = it })
        GroupDivider()
        OneUiSwitchRow(
            title = "Read it right away",
            summary = "Process now on the PC, instead of waiting for the next run",
            checked = readNow,
            onCheckedChange = { readNow = it },
        )
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp, top = 8.dp)) {
            OneUiButton(
                "Send to the PC",
                onClick = {
                    PhoneCalendar.sendTest(ctx, chat.trim().ifEmpty { "Test" }, group, text, readNow) { sent ->
                        ContextCompat.getMainExecutor(ctx).execute {
                            Toast.makeText(ctx, if (sent) "Sent: see Smart Calendar Sync on the PC" else "No PC connected", Toast.LENGTH_SHORT).show()
                        }
                    }
                    if (text.isNotBlank()) text = ""
                },
                enabled = text.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
