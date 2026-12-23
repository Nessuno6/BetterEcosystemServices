package com.deangelis.bes.plugin.secondscreen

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

object Privileged {
    private const val TAG = "SecondScreenPriv"

    enum class Backend { Root, Shizuku }

    fun backend(c: Context): Backend? = when {
        SecondScreenPrefs.useRoot(c) -> Backend.Root
        SecondScreenPrefs.useShizuku(c) && shizukuReady() -> Backend.Shizuku
        else -> null
    }

    fun enabled(c: Context) = backend(c) != null

    fun process(c: Context, command: String): Process? = when (backend(c)) {
        Backend.Root -> runCatching { ProcessBuilder("su", "-c", command).start() }.getOrNull()
        Backend.Shizuku -> shizukuProcess(arrayOf("sh", "-c", command))
        null -> null
    }

    fun run(c: Context, command: String): Boolean {
        val p = process(c, command) ?: return false
        return runCatching {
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

    suspend fun checkRoot(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val p = ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start()
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroy()
                return@runCatching false
            }
            p.exitValue() == 0 && p.inputStream.bufferedReader().readText().trim() == "0"
        }.getOrDefault(false)
    }

    fun shizukuReady(): Boolean = runCatching {
        Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun shizukuRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    suspend fun requestShizuku(): Boolean? {
        if (!shizukuRunning()) return null
        if (shizukuReady()) return true
        return withTimeoutOrNull(60_000) {
            suspendCancellableCoroutine { cont ->
                val code = 0x5c2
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

    private fun shizukuProcess(cmd: Array<String>): Process? = runCatching {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        m.invoke(null, cmd, null, null) as Process
    }.onFailure { Log.w(TAG, "Shizuku process", it) }.getOrNull()
}
