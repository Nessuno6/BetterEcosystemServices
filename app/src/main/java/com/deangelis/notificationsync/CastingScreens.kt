package com.deangelis.notificationsync

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiSwitch
import androidx.compose.foundation.lazy.LazyListScope
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSearchField
import com.deangelis.notificationsync.ui.OneUiSegmented
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class CastApp(val pkg: String, val label: String)

private fun myApps(ctx: Context): List<CastApp> {
    val pm = ctx.packageManager
    val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(main, 0)
        .mapNotNull { it.activityInfo?.packageName }
        .filter { it != ctx.packageName }
        .distinct()
        .map { CastApp(it, Mirror.appLabel(ctx, it)) }
        .sortedBy { it.label.lowercase() }
}

/** The App casting service page: pick a device, then one of your apps to run there (or one of its). */
@Composable
internal fun CastingScreen(tick: Int, onBack: () -> Unit, onOpenSettings: () -> Unit, onOpenSecondScreen: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val casting by AppCast.casting.collectAsState()
    val viewing by AppCast.viewing.collectAsState()
    val waiting by AppCast.waiting.collectAsState()
    val error by AppCast.error.collectAsState()
    val secondScreen by SecondScreen.local.collectAsState()
    val rooted = remember(tick) { Privileged.enabled(ctx) }

    val devices = peers.values.filter { it.active }.sortedWith(
        compareBy({ !AppCast.canReach(it.id) }, { it.name.lowercase() })
    )
    // Your pick stays put as peers/status refresh; it only changes if the chosen device disappears.
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(devices) {
        if (target == null || devices.none { it.id == target }) {
            target = devices.firstOrNull { AppCast.canReach(it.id) }?.id ?: devices.firstOrNull()?.id
        }
    }
    var tab by remember { mutableIntStateOf(0) } // 0 = my apps (cast there), 1 = their apps (bring here)
    var query by remember { mutableStateOf("") }

    val targetPeer = devices.firstOrNull { it.id == target }
    val reachable = targetPeer != null && AppCast.canReach(targetPeer.id)
    val mine = remember(tick) { myApps(ctx) }
    val theirs = remember(targetPeer) {
        targetPeer?.installed.orEmpty().map { CastApp(it, Mirror.appLabel(ctx, it)) }.sortedBy { it.label.lowercase() }
    }
    val apps = (if (tab == 0) mine else theirs).filter { query.isBlank() || it.label.contains(query, true) }

    OneUiScreen(
        title = "App casting",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                when {
                    casting != null -> "Casting ${casting!!.appLabel} to ${casting!!.peerName}"
                    viewing != null -> "Using ${viewing!!.appLabel} from ${viewing!!.peerName}"
                    waiting != null -> "Waiting for ${waiting!!.peerName}…"
                    else -> "Ready"
                },
                style = MaterialTheme.typography.bodyMedium, color = c.textSecondary,
            )
        },
    ) {
        serviceIntro(Service.Casting)

        item(key = "second-screen") {
            val on = casting?.takeIf { SecondScreen.isDesktop(it) }?.peerName ?: secondScreen?.output?.name
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                OneUiRow(
                    "Second screen",
                    summary = if (on != null) "On $on" else "A whole desktop on a TV, monitor or your tablet, with Miracast or Chromecast",
                    summaryColor = if (on != null) c.primary else c.textSecondary,
                    leading = { Icon(painterResource(R.drawable.ic_second_screen), null, tint = c.primary, modifier = Modifier.size(28.dp)) },
                    onClick = onOpenSecondScreen,
                    trailing = { Chevron() },
                )
            }
        }

        if (casting != null || viewing != null || waiting != null || error != null) {
            sectionHeader("Now")
            item(key = "now") {
                OneUiGroup {
                    casting?.let { s ->
                        OneUiRow(if (SecondScreen.isDesktop(s)) "Second screen" else "Casting ${s.appLabel}", summary = "Running on ${s.peerName}",
                            leading = { StatusDot(c.success) },
                            trailing = { com.deangelis.notificationsync.ui.OneUiTextAction("Stop") { AppCast.stopCasting(ctx) } })
                    }
                    viewing?.let { s ->
                        OneUiRow("Using ${s.appLabel}", summary = "From ${s.peerName} · open in its own window", leading = { StatusDot(c.success) })
                    }
                    waiting?.let { s ->
                        OneUiRow("Waiting for ${s.peerName}", summary = "It needs root or Shizuku to cast the app",
                            leading = { StatusDot(c.warning) },
                            trailing = { com.deangelis.notificationsync.ui.OneUiTextAction("Cancel") { AppCast.cancelWaiting() } })
                    }
                    if (error != null && casting == null && viewing == null && waiting == null) {
                        OneUiRow("Didn't start", summary = error, summaryColor = c.error)
                    }
                }
            }
        }

        if (devices.isEmpty()) {
            item(key = "none") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiRow("No devices yet", summary = "Pair a device in Settings → General")
                }
            }
            return@OneUiScreen
        }

        sectionHeader("Device")
        item(key = "device") {
            OneUiGroup {
                devices.forEachIndexed { i, p ->
                    if (i > 0) GroupDivider(start = 68.dp)
                    val canReach = AppCast.canReach(p.id)
                    OneUiRow(
                        title = p.name,
                        summary = if (canReach) (if (p.id == target) "Selected" else "Tap to choose")
                        else "Needs the same Wi-Fi or Wi-Fi Direct",
                        summaryColor = if (p.id == target) c.primary else c.textSecondary,
                        enabled = canReach,
                        leading = {
                            Icon(painterResource(if (p.tablet) R.drawable.ic_tablet else R.drawable.ic_phone), null,
                                tint = if (p.id == target) c.primary else c.textSecondary, modifier = Modifier.size(28.dp))
                        },
                        onClick = { target = p.id },
                        trailing = { if (p.id == target) Icon(painterResource(R.drawable.ic_check), null, tint = c.primary, modifier = Modifier.size(22.dp)) },
                    )
                }
            }
        }

        item(key = "tabs") {
            OneUiSegmented(
                listOf("Cast my app there", "Use its app here"), tab, { tab = it; query = "" },
                Modifier.padding(top = 8.dp),
            )
        }
        if (tab == 0 && !rooted) {
            footnote("Casting your app needs Shizuku (Settings → App casting) or root (Developer options) on this device.", key = "need-root")
        }
        if (tab == 1) {
            footnote("Runs one of ${targetPeer?.name ?: "the device"}'s apps here. It needs root or Shizuku over there.", key = "their-note")
        }
        item(key = "search") { OneUiSearchField(query, { query = it }, "Search apps") }

        if (apps.isEmpty()) {
            item(key = "empty") {
                OneUiGroup(Modifier.padding(top = 4.dp)) {
                    OneUiRow(if (tab == 0) "No apps" else "No apps listed for this device",
                        summary = if (tab == 1) "Open the app on that device once so it's listed" else null)
                }
            }
        } else {
            itemsIndexed(apps, key = { _, a -> "app:$tab:${a.pkg}" }) { i, a ->
                Column(
                    Modifier.padding(top = if (i == 0) 4.dp else 0.dp).clip(com.deangelis.notificationsync.ui.groupShape(i, apps.size)).background(c.surface)
                ) {
                    if (i > 0) GroupDivider(start = 68.dp)
                    CastAppRow(a, enabled = reachable && (tab == 1 || rooted)) {
                        val p = targetPeer ?: return@CastAppRow
                        if (tab == 0) AppCast.cast(ctx, p.id, p.name, a.pkg, a.label)
                        else AppCast.requestCast(p.id, p.name, a.pkg, a.label)
                        Toast.makeText(ctx, if (tab == 0) "Casting ${a.label} to ${p.name}…" else "Asking ${p.name} for ${a.label}…", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        item(key = "settings") {
            OneUiGroup(Modifier.padding(top = 16.dp)) {
                OneUiRow("App casting settings", summary = "Picture quality", onClick = onOpenSettings, trailing = { Chevron() })
            }
        }
        footnote(
            "The app runs on its own screen on the device that has it, so that device stays free to use. " +
                "Works over the same Wi-Fi or Wi-Fi Direct, never the internet.",
            key = "cast-footer",
        )
    }
}

@Composable
private fun CastAppRow(app: CastApp, enabled: Boolean, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val icon by produceState<ImageBitmap?>(null, app.pkg) {
        value = withContext(Dispatchers.IO) { Mirror.appIcon(ctx, app.pkg)?.toBitmap(96, 96)?.asImageBitmap() }
    }
    OneUiRow(
        title = app.label,
        enabled = enabled,
        leading = {
            val bmp = icon
            if (bmp != null) Image(bmp, null, Modifier.size(36.dp))
            else Box(Modifier.size(36.dp).clip(CircleShape).background(c.surfaceVariant))
        },
        onClick = onClick,
        trailing = { Icon(painterResource(R.drawable.ic_app_casting), null, tint = if (enabled) c.primary else c.textSecondary, modifier = Modifier.size(22.dp)) },
    )
}

/** Settings → App casting: picture quality and Shizuku, both shared with mirroring. */
@Composable
internal fun CastingSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var quality by remember { mutableIntStateOf(SyncPrefs.mirrorQuality(ctx)) }
    OneUiScreen(
        title = "App casting",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Picture quality")
        item(key = "quality") {
            OneUiSegmented(listOf("720p", "1080p", "Full"), quality, {
                quality = it; SyncPrefs.setMirrorQuality(ctx, it)
            }, Modifier.padding(top = 4.dp))
        }
        footnote(
            "Shared with screen mirroring. A cast app is sized to fit the window it's shown in, then scaled to this.",
            key = "q-footer",
        )
        shizukuSection()
        viewerWindowSection()
    }
}

/** "Open in a pop-up window", shared by screen mirroring and app casting. */
internal fun LazyListScope.viewerWindowSection() {
    sectionHeader("On this device")
    item(key = "windowed") {
        val ctx = LocalContext.current
        var on by remember { mutableStateOf(SyncPrefs.viewerWindowed(ctx)) }
        OneUiGroup {
            OneUiRow(
                title = "Open in a pop-up window",
                summary = if (on) "A shared screen or app opens in a window you can move and resize"
                else "A shared screen or app opens full screen",
                onClick = { on = !on; SyncPrefs.setViewerWindowed(ctx, on) },
                trailing = { OneUiSwitch(on) },
            )
        }
    }
    footnote(
        "Shared by screen mirroring and app casting. A cast app is laid out again for the window as you " +
            "resize it; a mirrored screen is scaled to fit. With root or Shizuku the window opens as a pop-up " +
            "even from the background.",
        key = "windowed-footer",
    )
}
