package com.deangelis.notificationsync

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.draw.clip
import com.deangelis.notificationsync.ui.groupShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiButton
import com.deangelis.notificationsync.ui.OneUiDialog
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.OneUiTextField
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Storage service page: pick a device to browse, or show the current browsing session. */
@Composable
internal fun FilesScreen(tick: Int, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val session by FileShare.session.collectAsState()
    val s = session
    if (s != null) BrowserScreen(s, onBack)
    else FilePickerScreen(tick, onBack, onOpenSettings)
}

@Composable
private fun FilePickerScreen(tick: Int, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val waiting by FileShare.waiting.collectAsState()
    val error by FileShare.error.collectAsState()
    val devices = peers.values.filter { it.active }.sortedWith(compareBy({ !FileShare.canReach(it.id) }, { it.name.lowercase() }))
    val wayfinderLaunch = remember(tick) {
        ctx.packageManager.getLaunchIntentForPackage("com.droid.wayfinder")
    }

    OneUiScreen(
        title = Service.Files.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Browse files between your devices", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        serviceIntro(Service.Files)

        waiting?.let { id ->
            item(key = "waiting") {
                OneUiGroup {
                    OneUiRow(
                        title = "Connecting to ${peers[id]?.name ?: "your device"}…",
                        summary = "It needs to have storage sharing on",
                        leading = { StatusDot(c.warning) },
                        trailing = { OneUiTextAction("Cancel") { FileShare.cancelWaiting() } },
                    )
                }
            }
        }
        error?.let { e ->
            item(key = "error") {
                OneUiGroup { OneUiRow(title = "Couldn't open", summary = e, summaryColor = c.error) }
            }
        }

        if (wayfinderLaunch != null) {
            item(key = "wayfinder") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiRow(
                        title = "Open in Wayfinder",
                        summary = "Browse paired devices in Wayfinder with dual-pane copy, tabs and Quick Look",
                        summaryColor = c.primary,
                        leading = { Icon(painterResource(R.drawable.ic_devices), null, tint = c.primary, modifier = Modifier.size(28.dp)) },
                        onClick = { runCatching { ctx.startActivity(wayfinderLaunch) } },
                    )
                }
            }
        }

        sectionHeader("Browse a device")
        item(key = "devices") {
            OneUiGroup {
                if (devices.isEmpty()) OneUiRow(title = "No devices yet", summary = "Pair a device in Settings → General")
                devices.forEachIndexed { i, p ->
                    if (i > 0) GroupDivider(start = 68.dp)
                    val reachable = FileShare.canReach(p.id)
                    OneUiRow(
                        title = p.name,
                        summary = if (reachable) "Tap to browse its files" else "Not on the same Wi-Fi",
                        summaryColor = if (reachable) c.primary else c.textSecondary,
                        enabled = reachable && waiting == null,
                        leading = { Icon(painterResource(p.icon), null, tint = if (reachable) c.primary else c.textSecondary, modifier = Modifier.size(28.dp)) },
                        onClick = { FileShare.browse(p.id, p.name) },
                    )
                }
            }
        }
        footnote(
            "Needs both devices on the same Wi-Fi. You see internal storage; app-private folders " +
                "(Android/data and Android/obb) stay private. Turn on sharing for this device in its settings.",
            key = "files-footer",
        )
        item(key = "settings") {
            OneUiGroup(Modifier.padding(top = 16.dp)) {
                OneUiRow("Storage sharing settings", summary = "Let your devices browse this one", onClick = onOpenSettings, trailing = { Chevron() })
            }
        }
    }
}

/** Browsing a paired device's storage: navigate folders, download, upload, rename, delete. */
@Composable
private fun BrowserScreen(session: FileShare.Session, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    val client = session.client

    // Current location: empty = the list of roots; otherwise "rootId/sub/path".
    var path by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<FileClient.Entry>>(emptyList()) }
    var roots by remember { mutableStateOf<List<FileClient.Root>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<FileClient.Entry?>(null) }
    var renaming by remember { mutableStateOf<FileClient.Entry?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }

    fun reload() { refresh++ }

    androidx.compose.runtime.LaunchedEffect(path, refresh) {
        loading = true; error = null
        val result = withContext(Dispatchers.IO) {
            runCatching { if (path.isEmpty()) client.roots() else client.list(path) }
        }
        result.onSuccess { data ->
            if (path.isEmpty()) { roots = data as List<FileClient.Root>; entries = emptyList() }
            else entries = data as List<FileClient.Entry>
        }.onFailure { error = it.message ?: "Couldn't open the folder" }
        loading = false
    }

    // Upload: pick a file on this device and send it into the current folder.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && path.isNotEmpty()) scope.launch {
            busy = "Uploading…"
            val ok = withContext(Dispatchers.IO) { runCatching { uploadTo(ctx, client, path, uri) } }
            busy = null
            ok.onFailure { error = it.message ?: "Upload failed" }
            reload()
        }
    }

    fun enter(name: String) { path = if (path.isEmpty()) name else "$path/$name" }
    fun up() {
        if (path.isEmpty()) { FileShare.closeSession(); return }
        path = path.substringBeforeLast('/', "")
    }

    androidx.activity.compose.BackHandler(enabled = true) { up() }

    selected?.let { entry ->
        EntryActions(
            entry = entry,
            onDismiss = { selected = null },
            onDownload = {
                selected = null
                scope.launch {
                    busy = "Downloading ${entry.name}…"
                    val r = withContext(Dispatchers.IO) { runCatching { downloadTo(ctx, client, "$path/${entry.name}", entry.name) } }
                    busy = null
                    r.onSuccess { Toast.makeText(ctx, "Saved to Downloads", Toast.LENGTH_SHORT).show() }
                        .onFailure { error = it.message ?: "Download failed" }
                }
            },
            onRename = { selected = null; renaming = entry },
            onDelete = {
                selected = null
                scope.launch {
                    busy = "Deleting…"
                    withContext(Dispatchers.IO) { runCatching { client.delete("$path/${entry.name}") } }
                        .onFailure { error = it.message ?: "Couldn't delete" }
                    busy = null; reload()
                }
            },
        )
    }

    if (renaming != null) {
        val entry = renaming!!
        NameDialog(title = "Rename", initial = entry.name, onDismiss = { renaming = null }) { newName ->
            renaming = null
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { client.rename("$path/${entry.name}", "$path/$newName") } }
                    .onFailure { error = it.message ?: "Couldn't rename" }
                reload()
            }
        }
    }
    if (newFolder) {
        NameDialog(title = "New folder", initial = "", onDismiss = { newFolder = false }) { name ->
            newFolder = false
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { client.mkdir("$path/$name") } }
                    .onFailure { error = it.message ?: "Couldn't create" }
                reload()
            }
        }
    }

    OneUiScreen(
        title = session.peerName,
        navigationIcon = R.drawable.ic_back,
        onNavigate = { up() },
        subtitle = { Text(if (path.isEmpty()) "Storage" else path, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        busy?.let { b -> item(key = "busy") { OneUiGroup { OneUiRow(title = b, leading = { StatusDot(c.warning) }) } } }
        error?.let { e -> item(key = "err") { OneUiGroup { OneUiRow(title = "Error", summary = e, summaryColor = c.error) } } }

        if (path.isNotEmpty()) {
            item(key = "actions") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiRow(title = "Upload a file here", summaryColor = c.primary, onClick = { picker.launch(arrayOf("*/*")) }, trailing = { Chevron() })
                    GroupDivider()
                    OneUiRow(title = "New folder", summaryColor = c.primary, onClick = { newFolder = true }, trailing = { Chevron() })
                }
            }
        }

        sectionHeader(if (path.isEmpty()) "Storage" else "Contents")
        when {
            loading -> item(key = "loading-$path-$refresh") {
                OneUiGroup { OneUiRow(title = "Loading…", leading = { StatusDot(c.textSecondary) }) }
            }
            path.isEmpty() -> item(key = "roots-$refresh") {
                OneUiGroup {
                    if (roots.isEmpty()) OneUiRow(title = "Nothing to show")
                    roots.forEachIndexed { i, r ->
                        if (i > 0) GroupDivider(start = 24.dp)
                        OneUiRow(title = r.name, summary = "Volume", onClick = { enter(r.id) }, trailing = { Chevron() })
                    }
                }
            }
            entries.isEmpty() -> item(key = "empty-$path-$refresh") {
                OneUiGroup { OneUiRow(title = "Empty folder") }
            }
            else -> {
                val sorted = entries.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
                itemsIndexed(sorted, key = { _, e -> "$path/${e.name}" }) { i, e ->
                    Column(
                        Modifier
                            .clip(groupShape(i, sorted.size))
                            .background(c.surface)
                    ) {
                        if (i > 0) GroupDivider(start = 16.dp)
                        OneUiRow(
                            title = e.name,
                            summary = if (e.dir) "Folder" else formatSize(e.size),
                            onClick = { if (e.dir) enter(e.name) else selected = e },
                            trailing = {
                                if (!e.dir) OneUiTextAction("⋯") { selected = e }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryActions(
    entry: FileClient.Entry,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    OneUiDialog(title = entry.name, confirmText = "Close", onConfirm = onDismiss, onDismiss = onDismiss) {
        OneUiGroup {
            if (!entry.dir) {
                OneUiRow(title = "Download to this device", onClick = onDownload, trailing = { Chevron() })
                GroupDivider()
            }
            OneUiRow(title = "Rename", onClick = onRename, trailing = { Chevron() })
            GroupDivider()
            OneUiRow(title = "Delete", titleColor = OneUi.colors.error, onClick = onDelete)
        }
    }
}

@Composable
private fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    OneUiDialog(
        title = title,
        onDismiss = onDismiss,
        confirmText = "OK",
        onConfirm = { if (text.isNotBlank()) onConfirm(text.trim()) },
    ) {
        OneUiTextField(value = text, onValueChange = { text = it }, placeholder = "Name")
    }
}

/** Storage sharing settings: the on/off switch and the All files access grant. */
@Composable
internal fun FilesSettingsScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var share by remember { mutableStateOf(SyncPrefs.storageShare(ctx)) }
    val access = remember(tick, share) { FileServer.available() }

    OneUiScreen(
        title = Service.Files.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Share this device")
        item(key = "share") {
            OneUiGroup {
                OneUiRow(
                    title = "Let your devices browse this one",
                    summary = when {
                        !share -> "Off · your other devices can't see this device's files"
                        !access -> "On · needs All files access below"
                        else -> "On · your devices can browse this device's internal storage"
                    },
                    summaryColor = if (share && !access) c.warning else c.textSecondary,
                    trailing = { OneUiSwitch(share) },
                    onClick = { share = !share; SyncPrefs.setStorageShare(ctx, share) },
                )
                if (share) {
                    GroupDivider()
                    val openAllFilesAccess: () -> Unit = {
                        runCatching {
                            ctx.startActivity(
                                android.content.Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    "package:${ctx.packageName}".toUri(),
                                ),
                            )
                        }
                    }
                    OneUiRow(
                        title = "All files access",
                        summary = if (access) "Granted · Android still hides app-private folders"
                        else "Needed to share files. Android still blocks Android/data and Android/obb.",
                        summaryColor = if (access) c.textSecondary else c.primary,
                        onClick = openAllFilesAccess,
                        trailing = { if (!access) OneUiTextAction("Grant", onClick = openAllFilesAccess) },
                    )
                }
            }
        }
        footnote(
            "Browsing happens over your local Wi-Fi, encrypted with your pairing code. App-private storage " +
                "(Android/data, Android/obb) is never shared, even on a rooted device — file access never uses root.",
            key = "files-settings-footer",
        )
    }
}

// ------------------------------------------------------------------ transfers

private fun guessMime(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

/** Saves a remote file into this device's Downloads/Better Ecosystem Services via MediaStore. */
private fun downloadTo(ctx: Context, client: FileClient, remotePath: String, name: String) {
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, guessMime(name))
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Better Ecosystem Services")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw java.io.IOException("Couldn't create the file")
    try {
        resolver.openOutputStream(uri)?.use { out -> client.download(remotePath, out) { _, _ -> } }
            ?: throw java.io.IOException("Couldn't open the file")
        values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
}

/** Sends a file picked on this device into the remote folder [remoteDir]. */
private fun uploadTo(ctx: Context, client: FileClient, remoteDir: String, uri: Uri) {
    val resolver = ctx.contentResolver
    var name = "file"
    var size = 0L
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cur ->
        if (cur.moveToFirst()) {
            cur.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cur.getString(it) ?: name }
            cur.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size = cur.getLong(it) }
        }
    }
    resolver.openInputStream(uri)?.use { input -> client.upload("$remoteDir/$name", size, input) { _, _ -> } }
        ?: throw java.io.IOException("Couldn't read the file")
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.0f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
}
