package com.deangelis.notificationsync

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import java.text.DateFormat
import java.util.Date

// Smart Calendar Sync runs on the PC (Better Ecosystem Services for Windows): it reads the chats with a
// local AI, proposes the plans it finds for the calendar and sums up the day. From here: review its
// proposals, read its summaries, ask it for either now, and choose what it gets from this phone.

/** The Smart Calendar Sync page: what's waiting, the summaries, and asking the PC for them now. */
@Composable
internal fun SmartCalendarScreen(
    tick: Int,
    onBack: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenSummaries: () -> Unit,
    onOpenAsk: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGeneral: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val summaries by Summaries.entries.collectAsState()
    val waitingForPc by PcOutbox.waiting.collectAsState()
    LaunchedEffect(Unit) { Summaries.load(ctx) }
    val paired = remember(tick) { SyncPrefs.secret(ctx) != null }
    var allToPcs by remember(tick) { mutableStateOf(SyncPrefs.allToPcs(ctx)) }
    val pcs = peers.values.filter { it.pc && it.active }
    val pcOnline = pcs.firstOrNull { status.via(it.id) != SyncEngine.Via.Offline }
    fun asked(what: String): (Boolean) -> Unit = { sent ->
        ContextCompat.getMainExecutor(ctx).execute {
            Toast.makeText(ctx, if (sent) "Asked your PC: $what" else "No PC connected", Toast.LENGTH_SHORT).show()
        }
    }

    OneUiScreen(
        title = Service.Calendar.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            LinkSubtitle(
                when {
                    !paired -> LinkStatus(c.textSecondary, "Not paired")
                    pcs.isEmpty() -> LinkStatus(c.textSecondary, "No PC paired")
                    pcOnline != null -> LinkStatus(c.success, "Connected to ${pcOnline.name}")
                    else -> LinkStatus(c.warning, "Your PC is off or out of reach")
                }
            )
        },
    ) {
        serviceIntro(Service.Calendar)

        // Setup: only shows what is still missing.
        val setup = buildList {
            if (!paired) add("pair")
            else if (pcs.isEmpty()) add("pc")
            if (!allToPcs) add("all")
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
                                summary = "Set up pairing in Settings → General",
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
                                    allToPcs = true
                                    SyncPrefs.setAllToPcs(ctx, true)
                                    SyncEngine.resync()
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
                if (waitingForPc > 0) {
                    OneUiRow(
                        title = if (waitingForPc == 1) "1 notification waiting for your PC" else "$waitingForPc notifications waiting for your PC",
                        summary = "Your PC was off or out of reach. They go to it as soon as it's back, for its calendar and summary.",
                        leading = { Icon(painterResource(R.drawable.ic_pc), null, tint = c.warning, modifier = Modifier.size(24.dp)) },
                    )
                    GroupDivider()
                }
                OneUiRow(
                    title = "Ask about your plans",
                    summary = "Ask your PC's AI about your events, chats and summaries",
                    leading = { Icon(painterResource(R.drawable.ic_sparkle), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenAsk,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "To review",
                    summary = "Confirm or dismiss the events your PC found in your chats",
                    leading = { Icon(painterResource(R.drawable.ic_check), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenReview,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "Update calendar now",
                    summary = "Your PC reads the new chats for plans now, instead of waiting for its next run",
                    leading = { Icon(painterResource(R.drawable.ic_stat_sync), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    enabled = pcOnline != null,
                    onClick = { PhoneCalendar.requestRun(asked("you'll get a notification when it's done")) },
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
                    leading = { Icon(painterResource(R.drawable.ic_history), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenSummaries,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "Daily summary now",
                    summary = "Your PC sums up the day and sends it here",
                    leading = { Icon(painterResource(R.drawable.ic_calendar), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    enabled = pcOnline != null,
                    onClick = { PhoneCalendar.requestDigest(asked("the summary comes here in a moment")) },
                )
            }
        }

        footnote(
            "The AI, how often it runs, the summary's time and the calendar events go to are set on your PC, " +
                "in Smart Calendar Sync. What this phone sends it is in Settings → Smart Calendar Sync.",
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
            }
        }
    }
}

/** Settings → Smart Calendar Sync: what this phone sends the PC, and the calendar access it gives it. */
@Composable
internal fun CalendarSettingsScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var allToPcs by remember(tick) { mutableStateOf(SyncPrefs.allToPcs(ctx)) }
    // Re-read when the app comes back from the permission prompt or the app's system settings.
    val calendarAccess = remember(tick) { PhoneCalendar.granted(ctx) }

    OneUiScreen(
        title = Service.Calendar.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("What your PC gets")
        item(key = "all") {
            OneUiGroup {
                OneUiSwitchRow(
                    title = "All notifications to your PCs",
                    summary = "Every app, new ones too, goes to your PCs to read for plans and the summary. " +
                        "Only the apps you sync in Notification sync show up there as notifications.",
                    checked = allToPcs,
                    onCheckedChange = {
                        allToPcs = it
                        SyncPrefs.setAllToPcs(ctx, it)
                        SyncEngine.resync()
                    },
                )
            }
        }
        footnote(
            "While your PC is off they wait on this phone, for up to 7 days, and go to it as soon as it's back.",
            key = "all-footer",
        )

        sectionHeader("Calendar on this phone")
        item(key = "access") {
            OneUiGroup {
                OneUiRow(
                    title = "Calendar access",
                    summary = if (calendarAccess) "Allowed · your PC can add events to this phone's calendars"
                    else "Not allowed · tap to allow",
                    summaryColor = if (calendarAccess) c.success else c.primary,
                    leading = { Icon(painterResource(R.drawable.ic_calendar), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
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

/** Developer options of Smart Calendar Sync. */
@Composable
internal fun DevCalendarScreen(onBack: () -> Unit) {
    val c = OneUi.colors
    OneUiScreen(
        title = Service.Calendar.title,
        navigationIcon = R.drawable.ic_back,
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

/**
 * The events Smart Calendar Sync on the PC proposes, to confirm or dismiss from here. The PC does the
 * work (it holds the calendar connection); this asks for the list and sends the decisions.
 */
@Composable
internal fun ReviewScreen(onBack: () -> Unit) {
    val c = OneUi.colors
    val review by PhoneCalendar.review.collectAsState()
    LaunchedEffect(Unit) { PhoneCalendar.requestReview() }

    OneUiScreen(
        title = "To review",
        navigationIcon = R.drawable.ic_back,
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
                        Icon(painterResource(R.drawable.ic_calendar), null, tint = c.textSecondary, modifier = Modifier.size(36.dp))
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
                                onClick = { PhoneCalendar.decide(p.id, ok = true) },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            )
                            OneUiButton(
                                if (cancel) "Keep it" else "Dismiss",
                                onClick = { PhoneCalendar.decide(p.id, ok = false) },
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

/** The daily summaries received from Smart Calendar Sync on the PCs, newest first, searchable. */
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
        navigationIcon = R.drawable.ic_back,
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
                        PhoneCalendar.requestDigest { sent ->
                            ContextCompat.getMainExecutor(ctx).execute {
                                Toast.makeText(ctx, if (sent) "Asked your PC: it shows up here in a moment" else "No PC connected", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    trailing = { Icon(painterResource(R.drawable.ic_send), null, tint = c.primary, modifier = Modifier.size(22.dp)) },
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
                        Icon(painterResource(R.drawable.ic_calendar), null, tint = c.textSecondary, modifier = Modifier.size(36.dp))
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

/** Developer option: a test conversation for Smart Calendar Sync on the PCs. */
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
                    PhoneCalendar.sendTest(chat.trim().ifEmpty { "Test" }, group, text, readNow) { sent ->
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
