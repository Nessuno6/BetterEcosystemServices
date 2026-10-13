package com.deangelis.notificationsync

import android.content.Context
import android.content.ContextWrapper
import android.content.ClipboardManager
import android.os.Looper
import android.util.Base64

/**
 * Privileged half of clipboard sync, run through `app_process` as the ADB shell (Shizuku) or, under
 * root, as the shell uid — see [ClipSync] and [Privileged.processAsShell]. The shell holds
 * READ_CLIPBOARD_IN_BACKGROUND (a signature permission the app itself can't be granted), so from here
 * the clipboard can be read while the app is in the background.
 *
 * It only ever reads **text**, and only reports *changes*: each one is printed to stdout as a single
 * "C<base64 UTF-8>" line. Nothing is stored, and nothing is read back from other apps' windows. The
 * app writes the clipboard itself (writing isn't restricted), so this half never needs to.
 */
object ClipReader {
    private const val SHELL_PACKAGE = "com.android.shell"
    private const val SHELL_UID = 2000

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val cm = runCatching { shellContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager }
            .getOrNull() ?: run { log("no clipboard service"); return }

        val out = System.out
        var last: String? = null
        fun emit() {
            val text = runCatching {
                val clip = cm.primaryClip ?: return
                if (clip.itemCount == 0) return
                clip.getItemAt(0)?.text?.toString()
            }.onFailure { log("read failed: $it") }.getOrNull() ?: return
            if (text.isEmpty() || text == last) return
            last = text
            synchronized(out) {
                out.println("C" + Base64.encodeToString(text.toByteArray(), Base64.NO_WRAP))
                out.flush()
            }
        }

        runCatching { cm.addPrimaryClipChangedListener { emit() } }
            .onFailure { log("listener failed: $it"); return }
        emit() // the current clipboard, so a device that just connected catches up
        Looper.loop()
    }

    /**
     * A context that reports the shell package, so the clipboard service's background check sees the
     * shell (which is allowed) rather than this app. Mirrors scrcpy's FakeContext.
     */
    private fun shellContext(): Context {
        val atClass = Class.forName("android.app.ActivityThread")
        val activityThread = atClass.getMethod("systemMain").invoke(null)
        val systemContext = atClass.getMethod("getSystemContext").invoke(activityThread) as Context
        return object : ContextWrapper(systemContext) {
            override fun getPackageName() = SHELL_PACKAGE
            override fun getOpPackageName() = SHELL_PACKAGE
            override fun getAttributionSource(): android.content.AttributionSource =
                android.content.AttributionSource.Builder(SHELL_UID).setPackageName(SHELL_PACKAGE).build()

            override fun getSystemService(name: String): Any? {
                val service = super.getSystemService(name)
                // The clipboard manager caches the context it was built with; point it at this one so
                // its calls carry the shell package. "semclipboard" is Samsung's variant.
                if (service != null && (name == Context.CLIPBOARD_SERVICE || name == "semclipboard")) {
                    runCatching {
                        val field = service.javaClass.getDeclaredField("mContext")
                        field.isAccessible = true
                        field.set(service, this)
                    }
                }
                return service
            }
        }
    }

    private fun log(m: String) = System.err.println("ClipReader: $m")
}
