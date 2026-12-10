package com.network.app

import java.util.concurrent.ConcurrentHashMap
import javax.bluetooth.*
import javax.microedition.io.Connector
import javax.microedition.io.StreamConnection
import javax.microedition.io.StreamConnectionNotifier

/**
 * Bluetooth (classic RFCOMM) link for the PC app, so phones that are NOT on the same Wi-Fi can still reach it.
 * Same service id and same framed protocol as the phone app (Lan.attach), so everything works over it.
 * Uses BlueCove: if this PC has no Bluetooth adapter, or the library can't load on this OS, the Bluetooth link just stays off
 * and the Wi-Fi link keeps working.
 */
object Bt {
    /** Same value as the phone app (8f1d4c2a-5b3e-4a67-9c10-7e2b4d8a1f33). */
    private const val SERVICE = "8f1d4c2a5b3e4a679c107e2b4d8a1f33"
    @Volatile var listening = false
    @Volatile var lastError = ""
    @Volatile var found = 0
    @Volatile var tries = 0
    @Volatile private var started = false
    private val active = ConcurrentHashMap.newKeySet<String>()
    private val nextTry = ConcurrentHashMap<String, Long>()
    private val fails = ConcurrentHashMap<String, Int>()

    /** Everything this PC's Bluetooth has heard (phones, headphones, watches...), whether or not it runs Network. */
    class Sight(val addr: String, var name: String, val kind: String, var last: Long)
    private val sights = ConcurrentHashMap<String, Sight>()
    private fun kindOf(major: Int?): String = when (major) {
        0x200 -> "phone"; 0x100 -> "computer"; 0x400 -> "audio"; 0x500 -> "input device"; 0x700 -> "wearable"; 0x900 -> "health"; 0x600 -> "printer/camera"; 0x300 -> "network"
        null -> "unknown"; else -> "other"
    }
    private fun sighted(d: RemoteDevice, c: DeviceClass?) {
        val a = d.bluetoothAddress; val now = System.currentTimeMillis()
        val old = sights[a]
        if (old != null) { old.last = now; return }
        val name = try { d.getFriendlyName(false) } catch (_: Throwable) { null } ?: ""
        val sg = Sight(a, name, kindOf(c?.majorDeviceClass), now); sights[a] = sg; found = sights.size
        NLog.add("Bluetooth saw: ${if (name.isNotEmpty()) name else "(no name)"} [$a] ${sg.kind}")
    }
    fun nearbyText(): String {
        val now = System.currentTimeMillis()
        val l = sights.values.filter { now - it.last < 10 * 60_000 }.sortedByDescending { it.last }
        if (l.isEmpty()) return "Bluetooth nearby: nothing heard yet (scan runs every ~25 s; devices must be visible)"
        val sb = StringBuilder("Bluetooth nearby: ${l.size} device${if (l.size == 1) "" else "s"} heard in the last 10 min")
        l.take(12).forEach { sb.append("\n  • ").append(if (it.name.isNotEmpty()) it.name else "(no name)").append(" [").append(it.addr).append("] ").append(it.kind).append(", ").append((now - it.last) / 1000).append(" s ago") }
        if (l.size > 12) sb.append("\n  … and ${l.size - 12} more")
        return sb.toString()
    }

    @Volatile var paired = 0
    @Volatile var lastDial = ""
    @Volatile var adapter = ""
    private val wake = Object()
    /** Forget the "try again later" delays and look again soon. */
    fun kick() { nextTry.clear(); fails.clear(); synchronized(wake) { wake.notifyAll() } }

    fun diag() = "Bluetooth link ${if (listening) "ready" else "off"}${if (adapter.isNotEmpty()) " ($adapter)" else ""} · paired: $paired · scans found: $found · tries: $tries" +
        (if (lastError.isNotEmpty()) " · $lastError" else "") + (if (lastDial.isNotEmpty()) "\nLast try: $lastDial" else "") +
        (if (!listening && lastError.isEmpty()) "\nStarting..." else "") +
        (if (listening && paired == 0 && found == 0) "\nTip: pair this PC with the phone once in Windows Bluetooth settings. Paired devices are tried first and need no scan." else "")
    private fun bg(f: () -> Unit) = Thread { try { f() } catch (_: Throwable) {} }.apply { isDaemon = true }.start()

    /** Call after Lan.start(). Safe to call more than once. */
    fun start() {
        if (started) return; started = true
        bg { serve() }; bg { dialLoop() }
    }

    private fun plausible(c: DeviceClass?): Boolean {
        val major = c?.majorDeviceClass ?: return true
        return major == 0x100 || major == 0x200 || major == 0x1F00 || major == 0x000      // computer, phone, uncategorised
    }

    private fun serve() {
        while (true) {
            try {
                val local = LocalDevice.getLocalDevice()
                adapter = "${local.friendlyName ?: "adapter"} ${local.bluetoothAddress ?: ""}".trim()
                try { local.setDiscoverable(DiscoveryAgent.GIAC) } catch (e: Exception) { NLog.add("Bluetooth: could not make this PC visible (${e.message}); pair it from the phone's Bluetooth settings instead") }
                val n = Connector.open("btspp://localhost:$SERVICE;name=Network;authenticate=false;encrypt=false") as StreamConnectionNotifier
                listening = true; lastError = ""; NLog.add("Bluetooth link: listening")
                try { while (true) { val c = n.acceptAndOpen(); bg { link(c, true) } } } finally { listening = false; try { n.close() } catch (_: Exception) {} }
            } catch (e: Throwable) {
                val m = (e.message ?: e.javaClass.simpleName).take(120)
                if (m != lastError) NLog.add("Bluetooth link: not available: $m (${e.javaClass.simpleName}). Needs a Bluetooth adapter that is turned on.")
                lastError = m; listening = false; Thread.sleep(30_000)
            }
        }
    }

    private fun link(c: StreamConnection, incoming: Boolean) {
        val addr = try { RemoteDevice.getRemoteDevice(c).bluetoothAddress } catch (_: Throwable) { "?" }
        if (!active.add(addr)) { try { c.close() } catch (_: Exception) {}; return }
        try {
            fails.remove(addr)
            Lan.attach(c.openInputStream(), c.openOutputStream(), addr, "Bluetooth", close = { try { c.close() } catch (_: Exception) {} }, outgoing = !incoming)
        } finally { active.remove(addr); nextTry[addr] = System.currentTimeMillis() + 20_000; try { c.close() } catch (_: Exception) {} }
    }

    private fun dialLoop() {
        Thread.sleep(8000)
        while (true) {
            try {
                val local = LocalDevice.getLocalDevice(); val agent = local.discoveryAgent
                val cands = LinkedHashMap<String, RemoteDevice>()
                for (kind in intArrayOf(DiscoveryAgent.PREKNOWN, DiscoveryAgent.CACHED)) agent.retrieveDevices(kind)?.forEach { cands[it.bluetoothAddress] = it }
                paired = cands.size
                inquiry(agent).forEach { cands.put(it.bluetoothAddress, it) }
                val now = System.currentTimeMillis()
                NLog.add("Bluetooth: $paired paired/known, ${cands.size - paired} new in scan, trying ${cands.keys.count { it !in active && now >= (nextTry[it] ?: 0L) }}")
                for ((a, d) in cands) {
                    if (a in active || now < (nextTry[a] ?: 0L)) continue
                    dial(agent, a, d)
                }
            } catch (e: Throwable) { lastError = (e.message ?: e.javaClass.simpleName).take(120); NLog.add("Bluetooth scan failed: $lastError") }
            val ms = if (Lan.linkCount() == 0) 25_000L else 90_000L
            try { synchronized(wake) { wake.wait(ms) } } catch (_: InterruptedException) {}
        }
    }

    /** Scan for visible devices (blocks until the scan is over). */
    private fun inquiry(agent: DiscoveryAgent): List<RemoteDevice> {
        val out = ArrayList<RemoteDevice>(); val lock = Object(); var done = false
        val l = object : DiscoveryListener {
            override fun deviceDiscovered(d: RemoteDevice, c: DeviceClass?) { try { sighted(d, c) } catch (_: Throwable) {}; if (plausible(c)) synchronized(out) { out.add(d) } }
            override fun inquiryCompleted(t: Int) { synchronized(lock) { done = true; lock.notifyAll() } }
            override fun servicesDiscovered(t: Int, r: Array<out ServiceRecord>?) {}
            override fun serviceSearchCompleted(t: Int, r: Int) {}
        }
        if (!agent.startInquiry(DiscoveryAgent.GIAC, l)) return emptyList()
        synchronized(lock) { val end = System.currentTimeMillis() + 40_000; while (!done && System.currentTimeMillis() < end) lock.wait(1000) }
        if (!done) try { agent.cancelInquiry(l) } catch (_: Exception) {}
        return synchronized(out) { out.toList() }
    }

    private fun dial(agent: DiscoveryAgent, addr: String, d: RemoteDevice) {
        tries++
        try {
            val urls = ArrayList<String>(); val lock = Object(); var done = false
            val l = object : DiscoveryListener {
                override fun deviceDiscovered(x: RemoteDevice?, c: DeviceClass?) {}
                override fun inquiryCompleted(t: Int) {}
                override fun servicesDiscovered(t: Int, r: Array<out ServiceRecord>?) { r?.forEach { urls.add(it.getConnectionURL(ServiceRecord.NOAUTHENTICATE_NOENCRYPT, false)) } }
                override fun serviceSearchCompleted(t: Int, r: Int) { synchronized(lock) { done = true; lock.notifyAll() } }
            }
            agent.searchServices(null, arrayOf(UUID(SERVICE, false)), d, l)
            synchronized(lock) { val end = System.currentTimeMillis() + 20_000; while (!done && System.currentTimeMillis() < end) lock.wait(1000) }
            val url = urls.firstOrNull() ?: throw java.io.IOException("Network not found there (is the app open and Bluetooth on?)")
            val c = Connector.open(url) as StreamConnection
            lastDial = "connected to $addr"
            NLog.add("Bluetooth link: connected to $addr")
            bg { link(c, false) }
        } catch (e: Throwable) {
            val n = (fails[addr] ?: 0) + 1; fails[addr] = n
            val who = try { d.getFriendlyName(false) } catch (_: Throwable) { null } ?: addr
            lastDial = "$who failed: ${e.message ?: e.javaClass.simpleName}"
            if (n <= 2 || n % 5 == 0) NLog.add("Bluetooth: could not connect to $who (try $n): ${e.message ?: e.javaClass.simpleName}")
            nextTry[addr] = System.currentTimeMillis() + minOf(2 * 60_000L, 20_000L * n)
        }
    }
}
