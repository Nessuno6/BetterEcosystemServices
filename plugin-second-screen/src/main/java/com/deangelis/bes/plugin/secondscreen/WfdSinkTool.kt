package com.deangelis.bes.plugin.secondscreen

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

@SuppressLint("MissingPermission")
object WfdSinkTool {
    private const val CONTROL_PORT = 7236

    private class FakeContext : ContextWrapper(null) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
        override fun getAttributionTag(): String? = null
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(android.os.Process.myUid()).setPackageName("com.android.shell").build()
        override fun getApplicationContext(): Context = this
        override fun getMainLooper(): Looper = Looper.getMainLooper()
        override fun getDeviceId(): Int = 0
        override fun createDeviceContext(deviceId: Int): Context = this
        override fun getDisplay(): android.view.Display = throw UnsupportedOperationException()
    }

    private var withInput = true
    private lateinit var manager: WifiP2pManager
    private lateinit var channel: WifiP2pManager.Channel
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private fun out(j: JSONObject) = synchronized(this) { println(j.toString()); System.out.flush() }
    private fun error(m: String) = out(JSONObject().put("event", "error").put("message", m))

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val name = args.getOrNull(0)?.takeIf { it.isNotEmpty() }
        withInput = args.getOrNull(1) != "noinput"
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
            override fun onSuccess() { if (withInput) advertiseInput(); out(JSONObject().put("event", "ready")); listen() }
            override fun onFailure(reason: Int) = error("setWfdInfo failed ($reason)")
        })
    }

    private fun advertiseInput() {
        val wfd = byteArrayOf(
            0x50, 0x6F, 0x9A.toByte(), 0x0A,
            0x00, 0x00, 0x06, 0x00, 0x11, 0x1C, 0x44, 0x01, 0x2C,
            0x07, 0x00, 0x02, 0x00, 0x01,
        )
        runCatching {
            val ie = android.net.wifi.ScanResult.InformationElement(221, 0, wfd)
            WifiP2pManager::class.java.getMethod(
                "setVendorElements", WifiP2pManager.Channel::class.java, List::class.java, WifiP2pManager.ActionListener::class.java,
            ).invoke(manager, channel, listOf(ie), object : WifiP2pManager.ActionListener {
                override fun onSuccess() { System.err.println("WfdSinkTool: input capability advertised") }
                override fun onFailure(reason: Int) = error("setVendorElements failed ($reason)")
            })
        }.onFailure {
            val t = (it as? java.lang.reflect.InvocationTargetException)?.targetException ?: it
            error("setVendorElements: $t")
        }
    }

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
            if (++ticks % 20 == 0 && !lastConnection.contains("connected\",")) listen()
            main.postDelayed(this, 1000)
        }
    }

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
            runCatching {
                WifiP2pManager::class.java.getMethod(
                    "setVendorElements", WifiP2pManager.Channel::class.java, List::class.java, WifiP2pManager.ActionListener::class.java,
                ).invoke(manager, channel, emptyList<Any>(), null)
            }
            manager.setWfdInfo(channel, WifiP2pWfdInfo().apply { isEnabled = false }, null)
            manager.stopPeerDiscovery(channel, null)
            main.postDelayed({ System.exit(0) }, 300)
        }
    }
}
