package com.deangelis.notificationsync

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * Miracast receivers (TVs, dongles, a PC set to "Project to this PC", a Galaxy tablet's Second Screen)
 * as a second screen's output. Android connects to them itself; [WfdTool] asks it to, with root or
 * Shizuku. Once connected the receiver is a display of this device, and the second screen's picture
 * is shown on it full screen ([SecondScreenOutputActivity]).
 */
object Miracast {
    private const val TAG = "Miracast"

    data class Receiver(val address: String, val name: String, val available: Boolean)

    private val _receivers = MutableStateFlow<List<Receiver>>(emptyList())
    val receivers: StateFlow<List<Receiver>> = _receivers

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    private fun tool(ctx: Context, args: String) =
        Privileged.process(ctx, "CLASSPATH=${ctx.applicationInfo.sourceDir} app_process / com.deangelis.notificationsync.WfdTool $args")

    /** Looks for receivers for [seconds], updating [receivers] as they're found. */
    fun scan(ctx: Context, seconds: Int = 15) {
        if (_scanning.value || !Privileged.enabled(ctx)) return
        _scanning.value = true
        val app = ctx.applicationContext
        Thread({
            try {
                val p = tool(app, "scan $seconds") ?: return@Thread
                drainErrors(p)
                p.inputStream.bufferedReader().forEachLine { line ->
                    val a = runCatching { JSONObject(line).optJSONArray("displays") }.getOrNull() ?: return@forEachLine
                    _receivers.value = (0 until a.length()).map { a.getJSONObject(it) }.map {
                        Receiver(it.optString("address"), it.optString("name").ifEmpty { "Miracast display" }, it.optBoolean("available"))
                    }
                }
                p.waitFor()
            } catch (e: Exception) {
                Log.w(TAG, "scan", e)
            } finally {
                _scanning.value = false
            }
        }, "miracast-scan").start()
    }

    /**
     * Connects to [address] and returns the display Android made for it, or null. Blocks for up to
     * about half a minute: the receiver may ask for the connection to be accepted on its side.
     */
    fun connect(ctx: Context, address: String): Display? {
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val before = dm.displays.map { it.displayId }.toSet()
        // Miracast needs Wi-Fi Direct for itself: our own link between devices has to make way.
        WifiDirect.release()
        val p = tool(ctx, "connect $address 30") ?: return null
        drainErrors(p)
        var connected = false
        runCatching {
            p.inputStream.bufferedReader().forEachLine { line ->
                if (runCatching { JSONObject(line).optString("state") }.getOrNull() == "connected") connected = true
            }
            p.waitFor()
        }
        if (!connected) return null
        // The receiver turns up as a new presentation display shortly after.
        val until = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < until) {
            dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                .firstOrNull { it.displayId !in before }?.let { return it }
            Thread.sleep(200)
        }
        Log.w(TAG, "connected, but no display showed up")
        return null
    }

    /** Ends the Miracast connection. Off the main thread. */
    fun disconnect(ctx: Context) {
        val p = tool(ctx, "disconnect") ?: return
        drainErrors(p)
        runCatching { p.inputStream.readBytes(); p.waitFor() }
    }

    private fun drainErrors(p: Process) {
        Thread { runCatching { p.errorStream.bufferedReader().forEachLine { Log.i(TAG, "tool| $it") } } }
            .apply { isDaemon = true }.start()
    }
}
