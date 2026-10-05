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
}
