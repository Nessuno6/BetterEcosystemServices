package com.deangelis.notificationsync

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pWfdInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/**
 * The privileged half of the Miracast receiver ([MiracastReceiver]), run through `app_process` as
 * root like [CastServer]. Only system apps may tell Wi-Fi Direct to announce this device as a
 * wireless display (CONFIGURE_WIFI_DISPLAY), so this does that, keeps the device discoverable, and
 * reports Wi-Fi Direct connections as JSON lines on stdout until its stdin closes.
 *
 * Out: {"event":"ready"} | {"event":"peers","peers":[{name,address,wfd}]} |
 *      {"event":"connected","groupOwner":bool,"ownerAddress":ip,"clients":[mac],"interface":name} |
 *      {"event":"disconnected"} | {"event":"error","message":…}
 * In (lines): "listen" (stay discoverable), "quit".
 */
@SuppressLint("MissingPermission")
object WfdSinkTool {
    /** WFD device type "primary sink", session available. */
    private const val CONTROL_PORT = 7236

    private class FakeContext : ContextWrapper(null) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
        override fun getAttributionTag(): String? = null
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(android.os.Process.myUid()).setPackageName("com.android.shell").build()
        override fun getApplicationContext(): Context = this
        override fun getMainLooper(): Looper = Looper.getMainLooper()
        // Android 17's Wi-Fi Direct asks for the context of the default (physical) device.
        override fun getDeviceId(): Int = 0
        override fun createDeviceContext(deviceId: Int): Context = this
        // Not a visual context: Wi-Fi Direct expects exactly this exception from one.
        override fun getDisplay(): android.view.Display = throw UnsupportedOperationException()
    }

    private lateinit var manager: WifiP2pManager
    private lateinit var channel: WifiP2pManager.Channel
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private fun out(j: JSONObject) = synchronized(this) { println(j.toString()); System.out.flush() }
    private fun error(m: String) = out(JSONObject().put("event", "error").put("message", m))

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val name = args.getOrNull(0)
        try {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "wifip2p") as IBinder
            val iface = Class.forName("android.net.wifi.p2p.IWifiP2pManager\$Stub").getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
            manager = WifiP2pManager::class.java.getConstructor(Class.forName("android.net.wifi.p2p.IWifiP2pManager"))
                .newInstance(iface)
            channel = manager.initialize(FakeContext(), Looper.getMainLooper()) { error("channel lost") }
                ?: throw IllegalStateException("no Wi-Fi Direct")
        } catch (e: Throwable) {
            val t = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
            error("init: $t"); t.printStackTrace(); System.exit(1)
        }
        if (name != null) runCatching {
            WifiP2pManager::class.java.getMethod("setDeviceName", WifiP2pManager.Channel::class.java, String::class.java, WifiP2pManager.ActionListener::class.java)
                .invoke(manager, channel, name, null)
        }
        announce()
        Thread(::readCommands, "wfd-sink-in").apply { isDaemon = true }.start()
        main.post(poll)
        Looper.loop()
    }

    private fun announce() {
        val info = WifiP2pWfdInfo().apply {
            isEnabled = true
            deviceType = WifiP2pWfdInfo.DEVICE_TYPE_PRIMARY_SINK
            isSessionAvailable = true
            controlPort = CONTROL_PORT
            maxThroughput = 300
        }
        manager.setWfdInfo(channel, info, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { out(JSONObject().put("event", "ready")); listen() }
            override fun onFailure(reason: Int) = error("setWfdInfo failed ($reason)")
        })
    }

    /** Discoverable: answer the source's search. Peer discovery keeps the radio listening. */
    private fun listen() {
        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {}
            override fun onFailure(reason: Int) {}
        })
    }

    private var lastPeers = ""
    private var lastConnection = ""
    private var ticks = 0

    private val poll = object : Runnable {
        override fun run() {
            manager.requestPeers(channel) { list ->
                val a = JSONArray()
                list?.deviceList?.forEach { d ->
                    a.put(JSONObject().put("name", d.deviceName).put("address", d.deviceAddress).put("wfd", d.wfdInfo != null))
                }
                val text = a.toString()
                if (text != lastPeers) { lastPeers = text; out(JSONObject().put("event", "peers").put("peers", a)) }
            }
            manager.requestConnectionInfo(channel) { info ->
                manager.requestGroupInfo(channel) { group ->
                    val j = if (info != null && info.groupFormed && group != null) {
                        JSONObject().put("event", "connected").put("groupOwner", info.isGroupOwner)
                            .put("ownerAddress", info.groupOwnerAddress?.hostAddress)
                            .put("interface", group.`interface`)
                            .put("network", group.networkName)
                            .put("owner", group.owner?.deviceAddress)
                            .put("clients", JSONArray(group.clientList.map { it.deviceAddress }))
                            .put("clientIps", JSONArray(clientIps(group.`interface`)))
                    } else JSONObject().put("event", "disconnected")
                    val text = j.toString()
                    if (text != lastConnection) { lastConnection = text; out(j) }
                }
            }
            // Discovery stops by itself after a while: keep it going while nothing's connected.
            if (++ticks % 20 == 0 && !lastConnection.contains("connected\",")) listen()
            main.postDelayed(this, 1000)
        }
    }

    /** Addresses handed out on our group, from the neighbour table (we're root). */
    private fun clientIps(iface: String?): List<String> = neighbours(iface).ifEmpty { arp(iface) }

    private fun neighbours(iface: String?): List<String> = runCatching {
        if (iface == null) return emptyList()
        val p = Runtime.getRuntime().exec(arrayOf("ip", "-4", "neigh", "show", "dev", iface))
        p.inputStream.bufferedReader().readLines().map { it.trim().split(' ') }
            .filter { it.size >= 3 && "FAILED" !in it && "INCOMPLETE" !in it }.map { it[0] }
    }.getOrDefault(emptyList())

    private fun arp(iface: String?): List<String> = runCatching {
        java.io.File("/proc/net/arp").readLines().drop(1).map { it.trim().split(Regex("""\s+""")) }
            .filter { it.size >= 6 && it[5] == iface && it[2] != "0x0" }.map { it[0] }
    }.getOrDefault(emptyList())

    private fun readCommands() {
        runCatching {
            System.`in`.bufferedReader().forEachLine { line ->
                when (line.trim()) {
                    "listen" -> main.post { listen() }
                    "quit" -> quit()
                }
            }
        }
        quit()
    }

    private fun quit() {
        main.post {
            manager.setWfdInfo(channel, WifiP2pWfdInfo().apply { isEnabled = false }, null)
            manager.stopPeerDiscovery(channel, null)
            main.postDelayed({ System.exit(0) }, 300)
        }
    }
}
