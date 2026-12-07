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

    fun diag() = "Bluetooth link ${if (listening) "ready" else "off"} · scans found: $found · tries: $tries" + if (lastError.isNotEmpty()) " · $lastError" else ""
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
                try { local.setDiscoverable(DiscoveryAgent.GIAC) } catch (_: Exception) {}
                val n = Connector.open("btspp://localhost:$SERVICE;name=Network;authenticate=false;encrypt=false") as StreamConnectionNotifier
                listening = true; lastError = ""; NLog.add("Bluetooth link: listening")
                try { while (true) { val c = n.acceptAndOpen(); bg { link(c) } } } finally { listening = false; try { n.close() } catch (_: Exception) {} }
            } catch (e: Throwable) { lastError = (e.message ?: e.javaClass.simpleName).take(80); listening = false; Thread.sleep(30_000) }
        }
    }

    private fun link(c: StreamConnection) {
        val addr = try { RemoteDevice.getRemoteDevice(c).bluetoothAddress } catch (_: Throwable) { "?" }
        if (!active.add(addr)) { try { c.close() } catch (_: Exception) {}; return }
        try {
            fails.remove(addr)
            Lan.attach(c.openInputStream(), c.openOutputStream(), addr, "Bluetooth") { try { c.close() } catch (_: Exception) {} }
        } finally { active.remove(addr); nextTry[addr] = System.currentTimeMillis() + 20_000; try { c.close() } catch (_: Exception) {} }
    }

    private fun dialLoop() {
        Thread.sleep(8000)
        while (true) {
            try {
                val local = LocalDevice.getLocalDevice(); val agent = local.discoveryAgent
                val cands = LinkedHashMap<String, RemoteDevice>()
                for (kind in intArrayOf(DiscoveryAgent.PREKNOWN, DiscoveryAgent.CACHED)) agent.retrieveDevices(kind)?.forEach { cands[it.bluetoothAddress] = it }
                inquiry(agent).forEach { if (cands.put(it.bluetoothAddress, it) == null) found++ }
                val now = System.currentTimeMillis()
                for ((a, d) in cands) {
                    if (a in active || now < (nextTry[a] ?: 0L)) continue
                    dial(agent, a, d)
                }
            } catch (e: Throwable) { lastError = (e.message ?: e.javaClass.simpleName).take(80) }
            Thread.sleep(if (Lan.linkCount() == 0) 25_000 else 90_000)
        }
    }

    /** Scan for visible devices (blocks until the scan is over). */
    private fun inquiry(agent: DiscoveryAgent): List<RemoteDevice> {
        val out = ArrayList<RemoteDevice>(); val lock = Object(); var done = false
        val l = object : DiscoveryListener {
            override fun deviceDiscovered(d: RemoteDevice, c: DeviceClass?) { if (plausible(c)) synchronized(out) { out.add(d) } }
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
            val url = urls.firstOrNull() ?: throw java.io.IOException("Network not running there")
            val c = Connector.open(url) as StreamConnection
            NLog.add("Bluetooth link: connected to $addr")
            bg { link(c) }
        } catch (_: Throwable) {
            val n = (fails[addr] ?: 0) + 1; fails[addr] = n
            nextTry[addr] = System.currentTimeMillis() + minOf(10 * 60_000L, 30_000L * n)
        }
    }
}
