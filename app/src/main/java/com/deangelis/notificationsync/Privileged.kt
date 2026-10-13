package com.deangelis.notificationsync

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Privileged access for screen mirroring and app casting: skipping Android's capture dialog,
 * replaying touches, and running a cast app on its own display. Two interchangeable ways to get it,
 * both optional developer options and off by default:
 * - **Root** through the device's root manager (KernelSU, Magisk…): commands run as uid 0.
 * - **Shizuku**: commands run as the ADB shell (uid 2000), which holds every permission these
 *   features need. Without root, Shizuku has to be started again (Wireless debugging) after a reboot.
 *
 * Root wins when both are on.
 */
object Privileged {
    private const val TAG = "Privileged"

    enum class Backend { Root, Shizuku }

    /** The backend to use right now, or null when neither is turned on and working. */
    fun backend(c: Context): Backend? = when {
        SyncPrefs.useRoot(c) -> Backend.Root
        SyncPrefs.useShizuku(c) && shizukuReady() -> Backend.Shizuku
        else -> null
    }

    /** Some privileged access is on and usable. */
    fun enabled(c: Context) = backend(c) != null

    /** Starts `sh -c [command]` with privileges; the process's streams work like any other. */
    fun process(c: Context, command: String): Process? = when (backend(c)) {
        Backend.Root -> runCatching { ProcessBuilder("su", "-c", command).start() }.getOrNull()
        Backend.Shizuku -> shizukuProcess(arrayOf("sh", "-c", command))
        null -> null
    }

    /**
     * Like [process], but runs as the ADB shell (uid 2000) even under root. Reading the clipboard in
     * the background is tied to the shell's identity (see [ClipReader]); root (uid 0) would fail the
     * owner check. Shizuku already runs as the shell; under root we ask `su` for the shell uid, with a
     * plain root shell as the fallback when the root manager doesn't support that.
     */
    fun processAsShell(c: Context, command: String): Process? = when (backend(c)) {
        Backend.Root -> runCatching { ProcessBuilder("su", "2000", "-c", command).start() }.getOrNull()
            ?: runCatching { ProcessBuilder("su", "-c", command).start() }.getOrNull()
        Backend.Shizuku -> shizukuProcess(arrayOf("sh", "-c", command))
        null -> null
    }

    /** Runs one command with privileges and waits for it (up to 10 s). Never on the main thread. */
    fun run(c: Context, command: String): Boolean {
        val p = process(c, command) ?: return false
        return runCatching {
            // Drain output so the command never blocks on a full pipe.
            Thread { runCatching { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } }.start()
            Thread { runCatching { p.errorStream.copyTo(java.io.OutputStream.nullOutputStream()) } }.start()
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroy()
                false
            } else {
                p.exitValue() == 0
            }
        }.getOrDefault(false)
    }

    /**
     * A privileged shell kept open for a stream of quick commands: starting one per command would be
     * far too slow. Writes never block the caller for long.
     */
    class Shell(c: Context) {
        private val process: Process? = when (backend(c)) {
            Backend.Root -> runCatching { ProcessBuilder("su").redirectErrorStream(true).start() }.getOrNull()
            Backend.Shizuku -> shizukuProcess(arrayOf("sh"))
            null -> null
        }?.also { p ->
            // Drain output so the shell never blocks on a full pipe.
            Thread { runCatching { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } }.start()
            Thread { runCatching { p.errorStream.copyTo(java.io.OutputStream.nullOutputStream()) } }.start()
        }
        private val stdin = process?.outputStream?.bufferedWriter()

        val alive get() = process?.isAlive == true

        fun exec(command: String) {
            val w = stdin ?: return
            runCatching {
                w.write(command)
                w.newLine()
                w.flush()
            }
        }

        fun close() {
            runCatching { stdin?.close() }
            process?.destroy()
        }
    }

    // ------------------------------------------------------------------ Wi-Fi latency

    private var latencyHolds = 0

    /**
     * While a screen or app is streamed: switch off Wi-Fi power saving, which delays packets at
     * random. Takes a hold; [releaseLowLatencyWifi] gives it back, and the last one restores normal
     * Wi-Fi. Forcing it is root-only (the shell isn't allowed), so under the ADB shell this does
     * nothing and the stream's own Wi-Fi lock is all there is. Off the main thread.
     */
    fun holdLowLatencyWifi(c: Context) {
        val first = synchronized(this) { ++latencyHolds == 1 }
        if (first && enabled(c)) Thread { run(c, "cmd wifi force-low-latency-mode enabled") }.start()
    }

    fun releaseLowLatencyWifi(c: Context) {
        val last = synchronized(this) {
            if (latencyHolds == 0) return
            --latencyHolds == 0
        }
        if (last && enabled(c)) Thread { run(c, "cmd wifi force-low-latency-mode disabled") }.start()
    }

    /**
     * A Wi-Fi lock in low-latency mode. Android only honours it while the app is in the foreground
     * with the screen on, which is exactly when a viewer is showing.
     */
    fun lowLatencyLock(c: Context): android.net.wifi.WifiManager.WifiLock? = runCatching {
        c.getSystemService(android.net.wifi.WifiManager::class.java)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "BES:stream")
            .apply { setReferenceCounted(false); acquire() }
    }.getOrNull()

    // ------------------------------------------------------------------ root

    /**
     * Asks `su` for a root shell and checks it really is root. Magisk shows its own prompt here;
     * KernelSU just refuses until the app is allowed in its manager. Never call on the main thread.
     */
    suspend fun checkRoot(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val p = ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start()
            // Leave time for a root manager prompt to be answered.
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroy()
                return@runCatching false
            }
            p.exitValue() == 0 && p.inputStream.bufferedReader().readText().trim() == "0"
        }.getOrDefault(false)
    }

    // ------------------------------------------------------------------ Shizuku

    /** Shizuku is running and has granted this app access. */
    fun shizukuReady(): Boolean = runCatching {
        Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Shizuku is running (granted or not). */
    fun shizukuRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** Whether Shizuku runs as root (started with root) rather than the ADB shell. */
    fun shizukuIsRoot(): Boolean = runCatching { Shizuku.getUid() == 0 }.getOrDefault(false)

    /**
     * Asks Shizuku for access, showing its prompt if needed. Null when Shizuku isn't running.
     * Must be called on the main thread.
     */
    suspend fun requestShizuku(): Boolean? {
        if (!shizukuRunning()) return null
        if (shizukuReady()) return true
        return withTimeoutOrNull(60_000) {
            suspendCancellableCoroutine { cont ->
                val code = 0x5c1
                val listener = object : Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        if (requestCode != code) return
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (cont.isActive) cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                    }
                }
                Shizuku.addRequestPermissionResultListener(listener)
                cont.invokeOnCancellation { Shizuku.removeRequestPermissionResultListener(listener) }
                runCatching { Shizuku.requestPermission(code) }.onFailure {
                    Shizuku.removeRequestPermissionResultListener(listener)
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false
    }

    /**
     * Shizuku's remote process: a real [Process] running in Shizuku's (shell or root) context. The
     * method is kept private in Shizuku's API in favour of bound "user services", but it's stable
     * and is exactly what a command runner needs.
     */
    private fun shizukuProcess(cmd: Array<String>): Process? = runCatching {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        m.invoke(null, cmd, null, null) as Process
    }.onFailure { Log.w(TAG, "Shizuku process", it) }.getOrNull()
}
