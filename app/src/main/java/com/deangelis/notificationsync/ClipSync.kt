package com.deangelis.notificationsync

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.BufferedReader

/**
 * Shares the text clipboard between the paired devices, both ways, over the same encrypted channel
 * as everything else. Opt-in (Settings → General → Clipboard), text only.
 *
 * Two readers feed it, so the behaviour degrades gracefully:
 *  - a plain [ClipboardManager] listener in the app, which Android serves only while the app is in
 *    the foreground; and
 *  - with root or Shizuku, a privileged [ClipReader] helper that reads as the shell and so keeps
 *    working in the background (Android ties background clipboard reads to the shell's identity).
 * Writing the clipboard (receiving) isn't restricted, so it always works.
 *
 * Nothing an app marks sensitive (passwords, one-time codes, and this app's own pairing code) is
 * ever shared, and a device never echoes back a clip it just received.
 */
object ClipSync {
    private const val TAG = "ClipSync"

    /** Clips longer than this aren't relayed (the clipboard can hold whole documents). */
    private const val MAX_LEN = 256 * 1024

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var clipboard: ClipboardManager? = null
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null

    /** The privileged background reader, when root or Shizuku is on. */
    @Volatile private var helper: Process? = null
    @Volatile private var running = false
    @Volatile private var helperStartedAt = 0L
    /** Consecutive quick failures; after a few we stop retrying and fall back to the foreground reader. */
    @Volatile private var helperFailures = 0

    /** Hash of the clip we last sent or applied, so neither reader echoes what just came in. */
    @Volatile private var lastHash = 0

    /** Whether background reading is active (the helper is running). The app updates the UI from this. */
    private val _backgroundActive = MutableStateFlow(false)
    val backgroundActive: StateFlow<Boolean> = _backgroundActive

    private fun manager(): ClipboardManager =
        clipboard ?: app.getSystemService(ClipboardManager::class.java).also { clipboard = it }

    private fun on() = ::app.isInitialized && SyncPrefs.secret(app) != null && SyncPrefs.clipboardSync(app)

    /** Begins watching the clipboard if paired and the setting is on. Safe to call repeatedly. */
    fun start(context: Context) {
        app = context.applicationContext
        main.post { apply() }
    }

    fun stop() {
        main.post {
            listener?.let { l -> runCatching { manager().removePrimaryClipChangedListener(l) } }
            listener = null
            stopHelper()
            running = false
        }
    }

    /** The setting was toggled. */
    fun settingChanged(context: Context) {
        app = context.applicationContext
        main.post { apply() }
    }

    /** The privileged backend changed (root/Shizuku turned on or off): pick the reader up or drop it. */
    fun privilegedChanged(context: Context) {
        app = context.applicationContext
        main.post { apply() }
    }

    private fun apply() {
        if (!::app.isInitialized) return
        val want = on()
        // Foreground listener.
        if (want && listener == null) {
            val l = ClipboardManager.OnPrimaryClipChangedListener { onLocalClipChanged() }
            runCatching { manager().addPrimaryClipChangedListener(l) }
            listener = l
        } else if (!want && listener != null) {
            listener?.let { runCatching { manager().removePrimaryClipChangedListener(it) } }
            listener = null
        }
        // Background helper (needs privileges). A fresh apply (setting/privilege change) clears the
        // failure count, so turning the setting off and on is a deliberate retry.
        helperFailures = 0
        if (want && Privileged.enabled(app) && helper == null) startHelper()
        else if ((!want || !Privileged.enabled(app)) && helper != null) stopHelper()
        running = want
    }

    // ------------------------------------------------------------------ background helper

    private fun startHelper() {
        val apk = app.applicationInfo.sourceDir
        val cmd = "CLASSPATH=$apk app_process / ${ClipReader::class.java.name}"
        val p = Privileged.processAsShell(app, cmd) ?: return
        helper = p
        helperStartedAt = System.currentTimeMillis()
        _backgroundActive.value = true
        Log.i(TAG, "clipboard helper started")
        // Its stdout: one "C<base64>" line per clipboard change.
        Thread {
            runCatching {
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) if (line.startsWith("C")) {
                        val text = runCatching { String(Base64.decode(line.substring(1), Base64.NO_WRAP)) }.getOrNull()
                        if (text != null) shareLocal(text)
                    }
                }
            }
            onHelperExit(p)
        }.apply { isDaemon = true; name = "clip-helper-out" }.start()
        // Drain stderr (its log) so it never blocks on a full pipe.
        Thread { runCatching { p.errorStream.bufferedReader().forEachLine { Log.i(TAG, "helper| $it") } } }
            .apply { isDaemon = true }.start()
    }

    private fun onHelperExit(p: Process) {
        if (helper !== p) return
        helper = null
        _backgroundActive.value = false
        // A helper that quit within a few seconds of starting failed (e.g. the shell can't read the
        // clipboard on this device). Count those and stop after a few, so we don't respawn forever;
        // the foreground reader still covers things while the app is open.
        if (System.currentTimeMillis() - helperStartedAt < 4_000) helperFailures++ else helperFailures = 0
        Log.w(TAG, "clipboard helper exited (quick failures: $helperFailures)")
        if (helperFailures >= 3) { Log.w(TAG, "giving up on the background clipboard reader"); return }
        if (on() && Privileged.enabled(app)) {
            main.postDelayed({ if (helper == null && on() && Privileged.enabled(app)) startHelper() }, 5_000)
        }
    }

    private fun stopHelper() {
        helper?.let { runCatching { it.destroy() } }
        helper = null
        _backgroundActive.value = false
    }

    // ------------------------------------------------------------------ sending

    /** The clipboard changed here (foreground listener): share it. */
    private fun onLocalClipChanged() {
        if (!on()) return
        val clip = runCatching { manager().primaryClip }.getOrNull() ?: return
        val desc = clip.description
        if (desc?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true) return
        val textual = desc?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) == true ||
            desc?.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) == true
        if (!textual || clip.itemCount == 0) return
        val text = clip.getItemAt(0)?.coerceToText(app)?.toString().orEmpty()
        shareLocal(text)
    }

    /** Shared by both readers: send [text] to the other devices unless it's empty or an echo. */
    private fun shareLocal(text: String) {
        if (!on() || text.isEmpty() || text.length > MAX_LEN) return
        val h = text.hashCode()
        if (h == lastHash) return
        lastHash = h
        SyncEngine.send(JSONObject().put("t", "clip").put("text", text))
    }

    // ------------------------------------------------------------------ receiving

    /** A clip arrived from another device: put it on this clipboard (the echo it triggers is suppressed). */
    fun onRemoteClip(text: String) {
        if (!on() || text.isEmpty() || text.length > MAX_LEN) return
        lastHash = text.hashCode()
        main.post {
            runCatching { manager().setPrimaryClip(ClipData.newPlainText("Better Ecosystem Services", text)) }
                .onFailure { Log.w(TAG, "couldn't set clipboard", it) }
        }
    }
}
