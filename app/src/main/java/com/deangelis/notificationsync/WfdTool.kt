package com.deangelis.notificationsync

import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Miracast (Wi-Fi Display) control, run through `app_process` as root or the ADB shell like
 * [CastServer]: Android's own Miracast support is there on these devices but only system apps may
 * use it (CONFIGURE_WIFI_DISPLAY). Prints one JSON object per line on stdout.
 *
 * - `scan <seconds>`: looks for Miracast receivers, printing {"displays":[{address,name,available}]}
 *   whenever the list changes.
 * - `connect <address> <seconds>`: connects, printing {"state": "connecting"|"connected"|"failed"};
 *   exits 0 once connected. The connection stays up after this process ends.
 * - `disconnect`: ends the current Miracast connection.
 */
object WfdTool {
    private const val STATE_CONNECTED = 2
    private const val STATE_CONNECTING = 1
    private const val FEATURE_ON = 3

    private val dmgClass by lazy { Class.forName("android.hardware.display.DisplayManagerGlobal") }
    private val dmg by lazy { dmgClass.getMethod("getInstance").invoke(null)!! }

    private fun call(name: String, vararg args: Any): Any? {
        val m = dmgClass.methods.first { it.name == name && it.parameterTypes.size == args.size }
        return m.invoke(dmg, *args)
    }

    private fun status(): Any = call("getWifiDisplayStatus")!!
    private fun Any.int(name: String) = javaClass.getMethod(name).invoke(this) as Int
    private fun Any.str(name: String) = javaClass.getMethod(name).invoke(this) as String?
    private fun Any.bool(name: String) = javaClass.getMethod(name).invoke(this) as Boolean

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val code = runCatching {
            when (args.getOrNull(0)) {
                "scan" -> { scan(args[1].toLong()); 0 }
                "connect" -> if (connect(args[1], args[2].toLong())) 0 else 1
                "disconnect" -> { call("disconnectWifiDisplay"); 0 }
                else -> 2
            }
        }.getOrElse {
            val e = (it as? java.lang.reflect.InvocationTargetException)?.targetException ?: it
            System.err.println("WfdTool: $e")
            e.printStackTrace()
            out(JSONObject().put("error", e.toString()))
            1
        }
        System.exit(code)
    }

    private fun out(j: JSONObject) {
        println(j.toString())
        System.out.flush()
    }

    /**
     * Display manager only takes Miracast calls from a process listening to display events, so
     * register a do-nothing listener (its signature differs between Android versions).
     */
    private fun listen() {
        val listener = object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {}
        }
        val m = dmgClass.methods.first {
            it.name == "registerDisplayListener" && it.parameterTypes.firstOrNull() == android.hardware.display.DisplayManager.DisplayListener::class.java
        }
        val args = m.parameterTypes.mapIndexed { i, t ->
            when {
                i == 0 -> listener
                t == android.os.Handler::class.java -> android.os.Handler(Looper.getMainLooper())
                t == Long::class.javaPrimitiveType -> 1L // EVENT_FLAG_DISPLAY_ADDED
                t == Int::class.javaPrimitiveType -> 0
                t == Boolean::class.javaPrimitiveType -> false
                t == String::class.java -> "com.android.shell"
                t == java.util.concurrent.Executor::class.java -> java.util.concurrent.Executor { it.run() }
                else -> null
            }
        }
        m.invoke(dmg, *args.toTypedArray())
    }

    /** Miracast is a setting that's off until something turns it on; scanning needs it on. */
    private fun enable() {
        listen()
        if (status().int("getFeatureState") == FEATURE_ON) return
        Runtime.getRuntime().exec(arrayOf("settings", "put", "global", "wifi_display_on", "1")).waitFor()
        val until = System.currentTimeMillis() + 3000
        while (status().int("getFeatureState") != FEATURE_ON && System.currentTimeMillis() < until) Thread.sleep(100)
    }

    private fun displays(): JSONArray {
        val a = JSONArray()
        @Suppress("UNCHECKED_CAST")
        val list = status().javaClass.getMethod("getDisplays").invoke(status()) as Array<Any>
        for (d in list) {
            a.put(JSONObject().put("address", d.str("getDeviceAddress")).put("name", runCatching { d.str("getFriendlyDisplayName") }.getOrNull() ?: d.str("getDeviceName"))
                .put("available", d.bool("isAvailable")))
        }
        return a
    }

    private fun scan(seconds: Long) {
        enable()
        call("startWifiDisplayScan")
        var last = ""
        val until = System.currentTimeMillis() + seconds * 1000
        try {
            while (System.currentTimeMillis() < until) {
                val text = displays().toString()
                if (text != last) { last = text; out(JSONObject().put("displays", JSONArray(text))) }
                Thread.sleep(500)
            }
        } finally {
            runCatching { call("stopWifiDisplayScan") }
        }
    }

    private fun connect(address: String, seconds: Long): Boolean {
        enable()
        call("startWifiDisplayScan")
        val until = System.currentTimeMillis() + seconds * 1000
        try {
            // The receiver has to be found again before Android will connect to it.
            while (System.currentTimeMillis() < until) {
                val a = displays()
                if ((0 until a.length()).any { a.getJSONObject(it).optString("address") == address && a.getJSONObject(it).optBoolean("available") }) break
                Thread.sleep(300)
            }
            out(JSONObject().put("state", "connecting"))
            call("connectWifiDisplay", address)
            var seenConnecting = false
            while (System.currentTimeMillis() < until) {
                val s = status()
                val state = s.int("getActiveDisplayState")
                val active = s.javaClass.getMethod("getActiveDisplay").invoke(s)?.str("getDeviceAddress")
                if (state == STATE_CONNECTED && active == address) {
                    out(JSONObject().put("state", "connected"))
                    return true
                }
                if (state == STATE_CONNECTING) seenConnecting = true
                // It was trying and gave up (the receiver said no, or didn't answer).
                if (seenConnecting && state == 0) break
                Thread.sleep(250)
            }
        } finally {
            runCatching { call("stopWifiDisplayScan") }
        }
        out(JSONObject().put("state", "failed"))
        return false
    }
}
