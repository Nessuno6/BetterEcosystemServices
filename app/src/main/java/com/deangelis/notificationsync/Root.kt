package com.deangelis.notificationsync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Root access through the device's root manager (KernelSU, Magisk…). Optional and off by default:
 * a developer option that lets screen mirroring and app casting skip Android's capture dialog and
 * run cast apps on their own virtual display.
 */
object Root {
    /**
     * Asks `su` for a root shell and checks it really is root. Magisk shows its own prompt here;
     * KernelSU just refuses until the app is allowed in its manager. Never call on the main thread.
     */
    suspend fun check(): Boolean = withContext(Dispatchers.IO) {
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

    /** Runs one command as root and waits for it (up to 10 s). Never on the main thread. */
    fun run(command: String): Boolean = runCatching {
        val p = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        if (!p.waitFor(10, TimeUnit.SECONDS)) {
            p.destroy()
            false
        } else {
            p.exitValue() == 0
        }
    }.getOrDefault(false)

    /**
     * A root shell kept open for a stream of quick commands (touch input while mirroring): starting
     * `su` for each one would be far too slow. Writes never block the caller for long.
     */
    class Shell {
        private val process: Process? = runCatching {
            ProcessBuilder("su").redirectErrorStream(true).start().also { p ->
                // Drain output so the shell never blocks on a full pipe.
                Thread { runCatching { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } }.start()
            }
        }.getOrNull()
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
}
