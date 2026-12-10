package com.network.app

import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import javax.sound.sampled.*
import java.util.UUID
import javax.swing.SwingUtilities

fun JSONArray.objs() = (0 until length()).map { getJSONObject(it) }
private fun w(k: String, d: JSONObject) = JSONObject().put("k", k).put("d", d)

/** All app state and protocol logic for the PC app. Same protocol as the phone app, carried over the local network. */
object Core : LanHost, MeshHost {
    var ver by mutableIntStateOf(0)
    override var myId = ""
    override var myName = ""
    var status by mutableStateOf("Looking for people on your network…")
    var toast by mutableStateOf<String?>(null)
    var notifier: ((String, String) -> Unit)? = null
    val groups = LinkedHashMap<String, JSONObject>()
    val joined = mutableSetOf<String>()
    val posts = LinkedHashMap<String, JSONObject>()
    val msgs = LinkedHashMap<String, JSONObject>()
    val history = LinkedHashMap<String, JSONObject>()
    val incoming = mutableListOf<JSONObject>()
    val received = mutableListOf<JSONObject>()
    val friends = LinkedHashMap<String, String>()
    val gfiles = mutableListOf<JSONObject>()
    val qrShares = LinkedHashMap<String, JSONObject>()
    val xfers = LinkedHashMap<Long, JSONObject>()
    val peers = HashMap<String, String>()            // link -> "deviceId|name"
    private val offers = HashMap<String, JSONObject>()
    private val pidFid = HashMap<Long, String>()
    private val tmpOut = HashMap<String, File>()
    private val wanted = mutableSetOf<String>()
    private val pendingReq = mutableListOf<Pair<String, String>>()
    private var inited = false

    val dir = File(System.getProperty("user.home"), ".networkapp")
    val pubRoot = File(System.getProperty("user.home"), "Networkapp")
    override val tmpDir: File get() = File(dir, "tmp").apply { mkdirs() }
    override fun runMain(r: () -> Unit) { SwingUtilities.invokeLater(r) }
    fun say(m: String) { toast = m }

    fun init() {
        if (inited) return; inited = true; dir.mkdirs()
        myId = UUID.randomUUID().toString().take(8)
        try {
            val o = JSONObject(try { File(dir, "net.json").readText() } catch (e: Exception) { File(dir, "net.json.tmp").readText() })
            myId = o.getString("id"); myName = o.optString("name")
            o.getJSONArray("groups").objs().forEach { groups[it.getString("id")] = it }
            val j = o.getJSONArray("joined"); for (i in 0 until j.length()) joined.add(j.getString(i))
            o.getJSONArray("posts").objs().forEach { posts[it.getString("id")] = it }
            o.getJSONArray("msgs").objs().forEach { msgs[it.getString("id")] = it }
            o.getJSONArray("history").objs().forEach { history[it.getString("id")] = it }
            incoming.addAll(o.getJSONArray("incoming").objs()); received.addAll(o.getJSONArray("received").objs())
            o.optJSONArray("friends")?.objs()?.forEach { friends[it.getString("id")] = it.getString("name") }
            o.optJSONArray("gfiles")?.objs()?.let { gfiles.addAll(it) }
            o.optJSONArray("qr")?.objs()?.forEach { qrShares[it.getString("fid")] = it }
            fun strs(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            autoAccept.addAll(strs("auto")); declined.addAll(strs("declined")); histShared.addAll(strs("hshared"))
            o.optJSONObject("hstate")?.let { hs -> hs.keys().forEach { histState[it] = hs.getString(it) } }
            Mesh.ringIncoming = o.optBoolean("ring", true)
        } catch (_: Exception) {}
        if (myName.isNotBlank()) { Lan.start(this); Bt.start(); Mesh.start(this); startAudioLoops() }
    }
    // Saved at most about once a second, written to a temp file and renamed over the real one, so a crash can't leave a half-written (= lost) file.
    private var savePending = false
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true } }
    private fun save() { if (savePending) return; savePending = true; postLater(1000) { flush() } }
    /** Writes now if a save is waiting (also called when the window closes). */
    fun flush(wait: Boolean = false) {
        if (!savePending) return; savePending = false
        val txt = try { buildJson() } catch (_: Exception) { return }
        val job = Runnable { try {
            val f = File(dir, "net.json"); val t = File(dir, "net.json.tmp")
            t.writeText(txt); if (!t.renameTo(f)) { f.delete(); t.renameTo(f) }
        } catch (_: Exception) {} }
        if (wait) job.run() else writer.execute(job)
    }
    private fun buildJson(): String =
        JSONObject().put("id", myId).put("name", myName)
            .put("groups", JSONArray(groups.values.toList())).put("joined", JSONArray(joined.toList()))
            .put("posts", JSONArray(posts.values.toList())).put("msgs", JSONArray(msgs.values.toList()))
            .put("history", JSONArray(history.values.toList())).put("incoming", JSONArray(incoming))
            .put("received", JSONArray(received)).put("gfiles", JSONArray(gfiles)).put("qr", JSONArray(qrShares.values.toList()))
            .put("auto", JSONArray(autoAccept.toList())).put("declined", JSONArray(declined.toList())).put("hshared", JSONArray(histShared.toList())).put("hstate", JSONObject(histState as Map<*, *>))
            .put("ring", Mesh.ringIncoming)
            .put("friends", JSONArray(friends.map { JSONObject().put("id", it.key).put("name", it.value) })).toString()
    private fun touch() { ver++; save() }
    fun setName(n: String) { myName = n; touch(); Lan.start(this); Bt.start(); Mesh.start(this); startAudioLoops() }
    override fun lanBin(link: String, data: ByteArray) { handleBin(link, data) }
    fun connectIp(ip: String) { Lan.connectTo(ip.trim()) }

    // ---------- transport glue ----------
    private fun send(link: String, o: JSONObject) = Lan.sendJson(link, o)
    private fun bcast(o: JSONObject, except: String? = null) = peers.keys.filter { it != except }.forEach { send(it, o) }
    fun peerEp(deviceId: String) = peers.entries.firstOrNull { it.value.startsWith("$deviceId|") }?.key
    fun near(deviceId: String) = deviceId == myId || peerEp(deviceId) != null
    override fun lanUp(link: String, who: String) {
        peers[link] = who; status = "Connected to ${peers.size} device(s)"; onConnected(link); touch()
    }
    override fun lanDown(link: String) { peers.remove(link); status = if (peers.isEmpty()) "Looking for people on your network…" else "Connected to ${peers.size} device(s)"; touch() }
    override fun lanJson(link: String, o: JSONObject) { try { handle(link, o) } catch (_: Exception) {} }
    override fun lanProgress(pid: Long, bytes: Long) {
        xfers[pid]?.let { x -> val t = x.optLong("total"); x.put("done", bytes); if (t > 0) x.put("pct", (bytes * 100 / t).toInt()); ver++ }
    }
    fun notify(title: String, text: String) { notifier?.invoke(title, text) }

    private fun onConnected(ep: String) {
        val pid = peers[ep]!!.substringBefore('|')
        if (friends.containsKey(pid)) {
            val pn = peers[ep]!!.substringAfter('|'); friends[pid] = pn
            notify("Friend nearby", "$pn is in range"); log("Friend $pn came in range")
        }
        groups.values.forEach { send(ep, w("g", it)) }
        posts.values.forEach { send(ep, w("p", it)) }
        msgs.values.toList().forEach { m ->
            val g = m.optString("g")
            if ((g.isNotEmpty() && g in joined) || (m.optString("to") == pid && m.optString("from") == myId)) { send(ep, w("m", m)); if (g.isEmpty()) m.put("sent", true) }
        }
        gfiles.toList().forEach { if (pid in members(it.getString("g"))) offerRec(ep, it) }
        audioOnConnect(ep, pid)
        pendingReq.filter { it.first == pid }.forEach { send(ep, JSONObject().put("k", "fr").put("fid", it.second)); pendingReq.remove(it) }
    }

    private fun handle(from: String, o: JSONObject) {
        when (o.getString("k")) {
            "g" -> if (mergeGroup(o.getJSONObject("d"))) bcast(o, from)
            "p" -> if (mergePost(o.getJSONObject("d"))) bcast(o, from)
            "c" -> { val p = posts[o.getString("pid")] ?: return; if (addComment(p, o.getJSONObject("d"))) { bcast(o, from); touch() } }
            "l" -> { val p = posts[o.getString("pid")] ?: return; if (mergeLike(p, o.getString("u"), o.getJSONObject("d"))) { bcast(o, from); touch() } }
            "m" -> {
                val m = o.getJSONObject("d"); val id = m.getString("id"); val g = m.optString("g")
                if (msgs.containsKey(id)) return
                if (g.isNotEmpty()) { if (g !in joined) return; bcast(o, from) } else if (m.optString("to") != myId) return
                msgs[id] = m; touch()
                notify(m.optString("fromName") + (if (g.isNotEmpty()) " · " + groups[g]?.optString("name") else ""), m.getString("text"))
            }
            "fo" -> {
                val fid = o.getString("fid"); val g = o.optString("g"); val kind = o.getString("kind")
                val ok = !offers.containsKey(fid) && when { kind == "hf" -> true; g.isNotEmpty() -> g in joined && !haveFid(fid); else -> fid in wanted && !haveFid(fid) }
                if (ok) {
                    if (g.isNotEmpty() && kind == "f" && g !in autoAccept && fid !in wanted) {          // ask first
                        if (fid !in declined) {
                            val fresh = !pendingOffers.containsKey(fid); pendingOffers[fid] = o.put("from", from)
                            if (fresh) notify("File offered", "${o.optString("byName")} wants to share \"${o.optString("name")}\" in ${groups[g]?.optString("name")}")
                            touch()
                        }
                    } else { offers[fid] = o; send(from, JSONObject().put("k", "fa").put("fid", fid)) }
                }
            }
            "fa" -> sendFileTo(from, o.getString("fid"))
            "fp" -> {
                val pid = o.getLong("pid"); val fid = o.getString("fid"); pidFid[pid] = fid
                xfers[pid] = JSONObject().put("name", offers[fid]?.optString("name") ?: "file").put("out", false).put("total", offers[fid]?.optLong("size") ?: 0L)
                    .put("done", 0L).put("state", "active").put("pct", 0); ver++
            }
            "fe" -> finishLan(o.getLong("pid"))
            "ap", "as", "an", "aa", "ago", "astop", "at1", "at2" -> handleAudio(from, o)
            "ghr", "ghm" -> handleGroupHistory(from, o)
            "fr" -> { val fid = o.getString("fid"); if (qrShares.containsKey(fid)) fileFor(fid)?.let { offer(from, fid, "f", "", nameOf(fid), it.length()) } }
            "mp", "mu" -> Mesh.handle(from, o)
        }
    }

    // ---------- groups ----------
    fun members(gid: String): Map<String, String> {
        val m = groups[gid]?.getJSONObject("members") ?: return emptyMap()
        return m.keys().asSequence().associateWith { m.getString(it) }
    }
    private fun safe(n: String) = n.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().trim('.').ifEmpty { "Group" }
    fun groupPath(gid: String): String {
        val g = groups[gid] ?: return "Group"
        val par = g.optString("parent"); val pg = if (par.isNotEmpty()) groups[par] else null
        return (if (pg != null) safe(pg.getString("name")) + "/" else "") + safe(g.getString("name"))
    }

    // ---------- messages ----------
    fun sendGroupMsg(gid: String, text: String) {
        val m = JSONObject().put("id", UUID.randomUUID().toString()).put("g", gid).put("from", myId).put("fromName", myName).put("text", text).put("t", System.currentTimeMillis())
        msgs[m.getString("id")] = m; bcast(w("m", m)); touch()
    }
    fun sendDm(to: String, text: String) {
        val m = JSONObject().put("id", UUID.randomUUID().toString()).put("to", to).put("from", myId).put("fromName", myName).put("text", text).put("t", System.currentTimeMillis()).put("sent", false)
        msgs[m.getString("id")] = m
        val ep = peerEp(to)
        if (ep != null) { send(ep, w("m", m)); m.put("sent", true) }
        else Mesh.sendData(to, w("m", m))            // reachable through other people's devices: relayed; "sent" is set when they confirm
        touch()
    }
    /** Private messages that were not confirmed yet: send again whenever the person has become reachable (directly or through others). */
    private fun dmRetry() {
        var ch = false
        msgs.values.filter { it.optString("g").isEmpty() && it.optString("from") == myId && !it.optBoolean("sent") }.forEach { m ->
            val to = m.optString("to"); val ep = peerEp(to)
            if (ep != null) { send(ep, w("m", m)); m.put("sent", true); ch = true } else Mesh.sendData(to, w("m", m))
        }
        if (ch) touch()
        postLater(20_000) { dmRetry() }
    }
    fun dmThread(other: String) = msgs.values.filter {
        it.optString("g").isEmpty() && ((it.optString("from") == myId && it.optString("to") == other) || (it.optString("from") == other && it.optString("to") == myId))
    }.sortedBy { it.getLong("t") }
    fun groupThread(gid: String) = msgs.values.filter { it.optString("g") == gid }.sortedBy { it.getLong("t") }
    fun knownUsers(): Map<String, String> {
        val r = LinkedHashMap<String, String>()
        r.putAll(friends)
        groups.values.forEach { g -> val m = g.getJSONObject("members"); m.keys().forEach { r[it] = m.getString(it) } }
        posts.values.forEach { r[it.getString("by")] = it.getString("byName") }
        msgs.values.forEach { if (it.optString("to") == myId) r[it.getString("from")] = it.getString("fromName") }
        peers.values.forEach { r[it.substringBefore('|')] = it.substringAfter('|') }
        r.remove(myId); return r
    }

    // ---------- posts ----------
    private fun mergePost(d: JSONObject): Boolean {
        val id = d.getString("id"); val ex = posts[id]
        if (ex == null) { posts[id] = d; touch(); return true }
        var ch = false; d.getJSONArray("comments").objs().forEach { if (addComment(ex, it)) ch = true }
        d.optJSONObject("likes")?.let { dl -> dl.keys().forEach { u -> if (mergeLike(ex, u, dl.getJSONObject(u))) ch = true } }
        if (ch) touch(); return ch
    }
    private fun addComment(p: JSONObject, c: JSONObject): Boolean {
        val a = p.getJSONArray("comments")
        if (a.objs().any { it.getString("id") == c.getString("id") }) return false
        a.put(c); return true
    }
    private fun likes(p: JSONObject): JSONObject = p.optJSONObject("likes") ?: JSONObject().also { p.put("likes", it) }
    private fun mergeLike(p: JSONObject, u: String, e: JSONObject): Boolean {
        val ex = likes(p).optJSONObject(u)
        if (ex == null || e.getLong("t") > ex.getLong("t")) { likes(p).put(u, e); return true }
        return false
    }
    private fun likeNames(p: JSONObject) = likes(p).keys().asSequence().map { likes(p).getJSONObject(it) }.filter { it.optBoolean("on") }.map { it.optString("n") }.toList()
    fun likeCount(p: JSONObject) = likeNames(p).size
    fun likers(p: JSONObject) = likeNames(p).joinToString(", ")
    fun liked(p: JSONObject) = likes(p).optJSONObject(myId)?.optBoolean("on") == true
    fun toggleLike(pid: String) {
        val p = posts[pid] ?: return; val on = !liked(p)
        val e = JSONObject().put("n", myName).put("on", on).put("t", System.currentTimeMillis())
        likes(p).put(myId, e); bcast(JSONObject().put("k", "l").put("pid", pid).put("u", myId).put("d", e))
        log(if (on) "Liked a post" else "Removed a like"); touch()
    }
    fun post(text: String) {
        val p = JSONObject().put("id", UUID.randomUUID().toString()).put("by", myId).put("byName", myName).put("text", text)
            .put("t", System.currentTimeMillis()).put("comments", JSONArray()).put("likes", JSONObject())
        posts[p.getString("id")] = p; log("Published a post"); bcast(w("p", p)); touch()
    }
    fun comment(pid: String, text: String) {
        val p = posts[pid] ?: return
        val c = JSONObject().put("id", UUID.randomUUID().toString()).put("by", myId).put("name", myName).put("text", text).put("t", System.currentTimeMillis())
        addComment(p, c); bcast(JSONObject().put("k", "c").put("pid", pid).put("d", c)); log("Commented on a post"); touch()
    }
    fun addFriend(id: String, name: String) { friends[id] = name; log("Added friend $name"); touch() }
    fun removeFriend(id: String) { friends.remove(id); touch() }

    // ---------- files ----------
    private fun newFid() = UUID.randomUUID().toString().take(8)
    private fun haveFid(fid: String) = received.any { it.optString("fid") == fid } || gfiles.any { it.getString("fid") == fid }
    private fun fileFor(fid: String): File? {
        val p = gfiles.firstOrNull { it.getString("fid") == fid }?.getString("path") ?: qrShares[fid]?.getString("path")
        return (p?.let { File(it) } ?: tmpOut[fid])?.takeIf { it.exists() }
    }
    private fun nameOf(fid: String): String {
        val r = gfiles.firstOrNull { it.getString("fid") == fid }?.getString("name") ?: qrShares[fid]?.getString("name")
        return r ?: "file"
    }
    /** Every file shared together (same "set") goes in ONE link / QR code: network://<owner>/<fid>,<fid>,... */
    fun qrText(fid: String): String {
        val set = qrShares[fid]?.optString("set").orEmpty()
        val fids = if (set.isEmpty()) listOf(fid) else qrShares.values.filter { it.optString("set") == set }.map { it.getString("fid") }
        return "network://$myId/" + fids.ifEmpty { listOf(fid) }.joinToString(",")
    }
    fun qrSets(): List<List<JSONObject>> = qrShares.values.groupBy { it.optString("set").ifEmpty { it.getString("fid") } }.values.toList()
    private fun copyIn(src: File, fid: String): File {
        val f = File(File(dir, "out").apply { mkdirs() }, "${fid}_${safe(src.name)}")
        src.copyTo(f, true); return f
    }
    private fun offer(ep: String, fid: String, kind: String, g: String, name: String, size: Long) =
        send(ep, JSONObject().put("k", "fo").put("fid", fid).put("kind", kind).put("g", g).put("name", name).put("size", size).put("by", myId).put("byName", myName))
    private fun offerRec(ep: String, r: JSONObject) = send(ep, JSONObject().put("k", "fo").put("fid", r.getString("fid")).put("kind", if (r.optBoolean("au")) "au" else "f")
        .put("g", r.getString("g")).put("name", r.getString("name")).put("size", File(r.getString("path")).length()).put("by", r.optString("by", myId)).put("byName", r.optString("byName", myName)))
    private fun offerToMembers(rec: JSONObject): Int {
        val mem = members(rec.getString("g")).keys; var n = 0
        peers.forEach { (ep, v) -> if (v.substringBefore('|') in mem) { offerRec(ep, rec); n++ } }
        return n
    }
    private fun sendFileTo(ep: String, fid: String) {
        val f = fileFor(fid) ?: return; val pid = peers[ep]?.substringBefore('|') ?: return
        val g = gfiles.firstOrNull { it.getString("fid") == fid }
        if (g != null && pid !in members(g.getString("g"))) return
        val xid = Math.abs(UUID.randomUUID().mostSignificantBits)
        send(ep, JSONObject().put("k", "fp").put("fid", fid).put("pid", xid))
        val x = JSONObject().put("name", nameOf(fid)).put("out", true).put("total", f.length()).put("done", 0L).put("state", "active").put("pct", 0)
        xfers[xid] = x; ver++
        Thread {
            var ok = true
            try {
                f.inputStream().use { ins ->
                    val buf = ByteArray(65536); var sent = 0L; var last = -1
                    while (true) {
                        val n = ins.read(buf); if (n <= 0) break
                        Lan.sendChunk(ep, xid, buf, n); sent += n
                        val pct = if (f.length() > 0) (sent * 100 / f.length()).toInt() else 100
                        if (pct != last) { last = pct; val s2 = sent; runMain { x.put("done", s2).put("pct", pct); ver++ } }
                    }
                }
            } catch (_: Exception) { ok = false }
            if (ok) Lan.sendJson(ep, JSONObject().put("k", "fe").put("pid", xid))
            runMain { x.put("state", if (ok) "done" else "failed"); ver++ }
        }.start()
    }
    fun shareToGroup(gid: String, src: File, onDone: (String) -> Unit) {
        val fid = newFid()
        Thread {
            try {
                val f = copyIn(src, fid)
                runMain {
                    val rec = JSONObject().put("fid", fid).put("g", gid).put("name", src.name).put("path", f.absolutePath).put("by", myId).put("byName", myName)
                    gfiles.add(rec); log("Shared file \"${src.name}\" with \"${groups[gid]?.optString("name")}\""); touch()
                    val n = offerToMembers(rec)
                    onDone(if (n > 0) "Sending to $n member(s) in range. Others get it when they connect." else "Saved. No group members connected right now; it will send when they connect.")
                }
            } catch (_: Exception) { runMain { onDone("Couldn't read that file") } }
        }.start()
    }
    /** All the given files get ONE link / QR code. Returns its text to the callback (empty if nothing could be read). */
    fun shareWithNetwork(srcs: List<File>, onDone: (String) -> Unit) {
        if (srcs.isEmpty()) { onDone(""); return }
        val fids = srcs.map { newFid() }; val set = fids.first()
        Thread {
            val done = ArrayList<Triple<String, File, String>>()
            srcs.forEachIndexed { i, src -> try { done.add(Triple(fids[i], copyIn(src, fids[i]), src.name)) } catch (_: Exception) {} }
            runMain {
                if (done.isEmpty()) { onDone(""); return@runMain }
                done.forEach { (fid, f, name) -> qrShares[fid] = JSONObject().put("fid", fid).put("name", name).put("path", f.absolutePath).put("set", set) }
                log(if (done.size == 1) "Shared \"${done[0].third}\" with the Network" else "Shared ${done.size} files with the Network")
                touch(); onDone(qrText(done[0].first))
            }
        }.start()
    }
    fun stopQr(fid: String) { qrShares.remove(fid)?.let { File(it.getString("path")).delete() }; touch() }
    fun stopQrSet(fid: String) {
        val set = qrShares[fid]?.optString("set").orEmpty()
        val all = if (set.isEmpty()) listOf(fid) else qrShares.values.filter { it.optString("set") == set }.map { it.getString("fid") }
        all.forEach { f -> qrShares.remove(f)?.let { File(it.getString("path")).delete() } }; touch()
    }
    /** Receive the file(s) from a network:// link (what a phone's QR code contains). */
    fun collect(link: String): String {
        val m = Regex("network://([^/\\s]+)/(\\S+)").find(link.trim()) ?: return "That isn't a Network link"
        val (owner, list) = m.destructured
        val fids = list.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val need = fids.filter { !haveFid(it) }
        if (need.isEmpty()) return if (fids.size == 1) "You already have this file" else "You already have these files"
        val ep = peerEp(owner)
        need.forEach { fid ->
            wanted.add(fid)
            if (ep != null) send(ep, JSONObject().put("k", "fr").put("fid", fid)) else if (pendingReq.none { it.first == owner && it.second == fid }) pendingReq.add(owner to fid)
        }
        val what = if (need.size == 1) "the file" else "${need.size} files"
        return if (ep != null) "Requested $what. Keep both devices connected until it finishes" else "Owner not connected yet. It will start automatically when they are"
    }
    private fun uniqueIn(d: File, fname: String): File {
        d.mkdirs(); var dst = File(d, fname); var n = 1
        val stem = fname.substringBeforeLast('.', fname); val ext = if (fname.contains('.')) "." + fname.substringAfterLast('.') else ""
        while (dst.exists()) { dst = File(d, "$stem ($n)$ext"); n++ }
        return dst
    }
    private fun finishLan(pid: Long) {
        val fid = pidFid[pid] ?: return; val off = offers[fid] ?: return
        val part = File(tmpDir, "$pid.part"); val kind = off.getString("kind"); val g = off.optString("g")
        val dst = when {
            kind == "hf" -> File(tmpDir, "$fid.json")
            kind == "au" -> File(File(dir, "audio").apply { mkdirs() }, "${fid}_${safe(off.optString("name", "file"))}")
            else -> uniqueIn(File(pubRoot, if (g.isEmpty()) "Shared" else groupPath(g)), safe(off.optString("name", "file")))
        }
        Thread {
            val ok = try { dst.parentFile?.mkdirs(); part.copyTo(dst, true); part.delete(); true } catch (_: Exception) { false }
            runMain { completeFile(pid, off, dst, ok) }
        }.start()
    }
    private fun completeFile(pid: Long, off: JSONObject, dst: File, ok: Boolean) {
        val fid = off.getString("fid"); offers.remove(fid); pidFid.remove(pid)
        if (!ok) { xfers[pid]?.put("state", "failed"); ver++; return }
        val name = off.optString("name"); val g = off.optString("g")
        if (off.getString("kind") == "hf") {
            try { incoming.add(JSONObject().put("id", UUID.randomUUID().toString()).put("from", off.optString("byName")).put("entries", JSONArray(dst.readText()))) } catch (_: Exception) {}
            dst.delete(); notify("History received", "${off.optString("byName")} shared their history with you")
        } else if (!haveFid(fid)) {
            received.add(JSONObject().put("fid", fid).put("name", name).put("path", dst.absolutePath).put("from", off.optString("byName")).put("g", g).put("pub", dst.absolutePath))
            if (g.isNotEmpty()) {
                val rec = JSONObject().put("fid", fid).put("g", g).put("name", name).put("path", dst.absolutePath).put("by", off.optString("by")).put("byName", off.optString("byName"))
                gfiles.add(rec); offerToMembers(rec)
            }
            log("Received file \"$name\""); notify("File received", "$name · saved in ${dst.parentFile?.absolutePath}")
        }
        xfers[pid]?.put("state", "done"); touch()
    }
    fun clearXfers() { xfers.entries.removeAll { it.value.optString("state") != "active" }; ver++ }

    // ---------- groups: membership that supports leaving ----------
    // "ms" maps device -> {name, on, t}; the newest change wins when copies of the group merge. "members" is derived from it for the UI.
    private fun ensureMs(g: JSONObject): JSONObject {
        g.optJSONObject("ms")?.let { return it }
        val ms = JSONObject(); val m = g.optJSONObject("members") ?: JSONObject()
        m.keys().forEach { ms.put(it, JSONObject().put("n", m.getString(it)).put("on", true).put("t", 0L)) }
        g.put("ms", ms); return ms
    }
    private fun rebuildMembers(g: JSONObject) {
        val ms = ensureMs(g); val m = JSONObject()
        ms.keys().forEach { val e = ms.getJSONObject(it); if (e.optBoolean("on")) m.put(it, e.optString("n")) }
        g.put("members", m)
    }
    private fun setMember(g: JSONObject, on: Boolean) {
        ensureMs(g).put(myId, JSONObject().put("n", myName).put("on", on).put("t", System.currentTimeMillis())); rebuildMembers(g)
    }
    private fun mergeGroup(d: JSONObject): Boolean {
        val id = d.getString("id"); val ex = groups[id]
        if (ex == null) { ensureMs(d); rebuildMembers(d); groups[id] = d; touch(); return true }
        val before = ex.toString(); val a = ensureMs(ex); val b = ensureMs(d)
        b.keys().forEach { u -> val e = b.getJSONObject(u); val cur = a.optJSONObject(u); if (cur == null || e.optLong("t") > cur.optLong("t")) a.put(u, e) }
        if (d.getLong("since") < ex.getLong("since")) { ex.put("since", d.getLong("since")); ex.put("by", d.getString("by")) }
        rebuildMembers(ex)
        val ch = ex.toString() != before; if (ch) touch(); return ch
    }
    fun createGroup(name: String, parent: String?, type: String = "") {
        val id = UUID.randomUUID().toString().take(8)
        val g = JSONObject().put("id", id).put("name", name).put("parent", parent ?: "").put("type", type).put("since", System.currentTimeMillis()).put("by", myId)
        setMember(g, true)
        groups[id] = g; joined.add(id); log("Created ${if (type == "audio") "audio room" else if (parent == null) "group" else "subgroup"} \"$name\""); bcast(w("g", g)); touch()
    }
    fun join(id: String) {
        val g = groups[id] ?: return; setMember(g, true); joined.add(id)
        log("Joined \"${g.getString("name")}\""); bcast(w("g", g)); touch()
    }
    /** Leaves the group (and its subgroups). The others see you disappear from the member list. */
    fun leaveGroup(id: String) {
        val g = groups[id] ?: return
        groups.values.filter { it.optString("parent") == id && it.getString("id") in joined }.map { it.getString("id") }.forEach { leaveGroup(it) }
        setMember(g, false); joined.remove(id); autoAccept.remove(id)
        pendingOffers.entries.removeAll { it.value.optString("g") == id }
        log("Left \"${g.getString("name")}\""); bcast(w("g", g)); touch()
    }

    // ---------- group settings: accepting files, sharing the group's history ----------
    val autoAccept = mutableSetOf<String>()
    private val declined = mutableSetOf<String>()
    val pendingOffers = LinkedHashMap<String, JSONObject>()        // files offered in groups, waiting for Accept / Decline
    private val histShared = mutableSetOf<String>()                // history packages I announced
    val histState = HashMap<String, String>()                      // history id -> "receiving" | "done"
    private val histSeqs = HashMap<String, MutableSet<Int>>()

    fun setAutoAccept(gid: String, on: Boolean) {
        if (on) { autoAccept.add(gid); pendingOffers.values.filter { it.optString("g") == gid }.map { it.getString("fid") }.forEach { acceptOffer(it) } }
        else autoAccept.remove(gid)
        touch()
    }
    fun acceptOffer(fid: String) {
        val o = pendingOffers.remove(fid) ?: return
        wanted.add(fid); val from = o.optString("from")
        if (peers.containsKey(from)) { offers[fid] = o; send(from, JSONObject().put("k", "fa").put("fid", fid)) }   // otherwise it is accepted when offered again
        touch()
    }
    fun declineOffer(fid: String) { pendingOffers.remove(fid); declined.add(fid); touch() }

    /** Announces my copy of the group's chat history in the group. Members who accept receive what I have. */
    fun shareGroupHistory(gid: String): String {
        val count = msgs.values.count { it.optString("g") == gid && it.optString("type") != "hist" }
        if (count == 0) return "This group has no messages to share yet"
        val hid = newFid(); histShared.add(hid)
        val m = JSONObject().put("id", UUID.randomUUID().toString()).put("g", gid).put("from", myId).put("fromName", myName).put("type", "hist")
            .put("hid", hid).put("count", count).put("text", "shared the group's history ($count messages)").put("t", System.currentTimeMillis())
        msgs[m.getString("id")] = m; bcast(w("m", m)); log("Shared the history of \"${groups[gid]?.optString("name")}\""); touch()
        return "Shared. Members can accept it from the group chat"
    }
    fun acceptGroupHistory(hid: String) {
        val m = msgs.values.firstOrNull { it.optString("hid") == hid } ?: return
        histState[hid] = "receiving"
        flood(JSONObject().put("k", "ghr").put("hid", hid).put("g", m.getString("g")).put("to", m.getString("from")).put("from", myId)); touch()
    }
    private fun handleGroupHistory(from: String, o: JSONObject) {
        if (!once(o)) return
        val to = o.getString("to"); val hid = o.getString("hid"); val gid = o.getString("g")
        if (to != myId) { bcast(o, from); return }                    // not for me: pass it on
        if (o.getString("k") == "ghr") {                               // a member accepted: send them what I have, in batches
            if (hid !in histShared) return
            val all = msgs.values.filter { it.optString("g") == gid && it.optString("type") != "hist" }.sortedBy { it.getLong("t") }.takeLast(3000)
            val batches = ArrayList<JSONArray>(); var cur = JSONArray(); var size = 0
            for (m in all) { val sz = m.toString().length; if (size + sz > 20_000 && cur.length() > 0) { batches.add(cur); cur = JSONArray(); size = 0 }; cur.put(m); size += sz }
            batches.add(cur)
            val req = o.getString("from")
            batches.forEachIndexed { i, arr -> postLater(i * 150L + 10) { flood(JSONObject().put("k", "ghm").put("to", req).put("hid", hid).put("g", gid).put("seq", i).put("total", batches.size).put("msgs", arr)) } }
        } else {                                                       // a batch of the history for me
            if (gid in joined) o.getJSONArray("msgs").objs().forEach { if (!msgs.containsKey(it.getString("id"))) msgs[it.getString("id")] = it }
            val s = histSeqs.getOrPut(hid) { mutableSetOf() }; s.add(o.getInt("seq"))
            if (s.size >= o.getInt("total")) { histState[hid] = "done"; log("Received a group history"); notify("History received", "Added to \"${groups[gid]?.optString("name")}\"") }
            touch()
        }
    }

    // ---------- synchronized audio rooms (progressive streaming) ----------
    // The starter converts the audio to small ADPCM blocks and streams them in packets. The first part (10% or 1 MB, whichever is less)
    // goes out first; every device confirms it; then the starter sets a start time >= 16 s away and floods it. The rest of the audio keeps
    // streaming (and is relayed / re-requested if a packet is missed) into the same buffer that playback reads from, so there are no breaks.
    private const val LEAD_MS = 16_000L
    val presence = HashMap<String, HashMap<String, Pair<String, Long>>>()   // room -> device -> (name, last seen)
    val aus = LinkedHashMap<String, JSONObject>()                          // audio sessions by id
    val auTargets = HashMap<String, Map<String, String>>()
    val auAcks = HashMap<String, MutableMap<String, String>>()
    private val streams = HashMap<String, AStream>()
    private val streamsBySid = HashMap<Int, AStream>()
    private val hdrs = HashMap<String, JSONObject>()
    private val lastCmd = HashMap<String, JSONObject>()
    private val pendingCmd = HashMap<String, JSONObject>()
    private val stalled = HashMap<String, Int>()
    private val auOff = ConcurrentHashMap<String, Long>()                  // starter id -> (starter clock - my clock)
    private val auRtt = ConcurrentHashMap<String, Long>()
    private val auStop: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
    private val seenMid = LinkedHashSet<String>()
    private var loopsOn = false

    private fun startAudioLoops() {
        if (loopsOn) return; loopsOn = true
        audDir().listFiles()?.forEach { it.delete() }
        postLater(2000) { beatTick() }; postLater(2500) { pullTick() }; postLater(20_000) { dmRetry() }
    }
    private fun beatTick() {
        joined.filter { groups[it]?.optString("type") == "audio" }.forEach { g -> flood(JSONObject().put("k", "ap").put("g", g).put("id", myId).put("name", myName)) }
        postLater(5000) { beatTick() }
    }
    /** Every 1.5 s: if a stream stalled, ask neighbours for the first missing block (repairs gaps, serves late joiners and relay chains). */
    private val reapAt = HashMap<String, Long>()
    private fun pullTick() {
        val t = System.currentTimeMillis()
        for ((fid, st) in streams.toMap()) {          // free the file of a stream that finished or was stopped (30 s later, in case someone still asks for blocks)
            val state = aus[fid]?.optString("state")
            if (state == "stopped" || state == "done" || state == "error") {
                val at = reapAt.getOrPut(fid) { t }
                if (t - at > 30_000) { streams.remove(fid); streamsBySid.remove(st.sid); reapAt.remove(fid); st.close(); try { File(audDir(), "$fid.apcm").delete() } catch (_: Exception) {} }
            } else reapAt.remove(fid)
        }
        for ((fid, st) in streams.toMap()) {
            val au = aus[fid] ?: continue
            if (au.optBoolean("mine") || st.have >= st.total || fid in auStop) continue
            val from = st.firstMissingFrom(st.playIdx)
            if (from < st.total && stalled[fid] == from) peers.keys.forEach { send(it, JSONObject().put("k", "an").put("fid", fid).put("i", from)) }
            stalled[fid] = from
        }
        postLater(1500) { pullTick() }
    }
    private fun once(o: JSONObject): Boolean {
        val m = o.optString("mid"); if (m.isEmpty()) return true
        if (!seenMid.add(m)) return false
        if (seenMid.size > 3000) seenMid.remove(seenMid.first()); return true
    }
    private fun flood(o: JSONObject) { val m = UUID.randomUUID().toString().take(10); o.put("mid", m); seenMid.add(m); bcast(o) }
    private fun bcastBin(b: ByteArray, except: String?) = peers.keys.filter { it != except }.forEach { sendBin(it, b) }
    fun presentOthers(g: String): Map<String, String> {
        val now = System.currentTimeMillis()
        return presence[g]?.filter { it.key != myId && now - it.value.second < 15_000 }?.mapValues { it.value.first } ?: emptyMap()
    }
    fun startLocal(au: JSONObject): Long { val by = au.optString("by"); return au.optLong("at") - (if (by == myId) 0L else auOff[by] ?: 0L) }
    fun syncInfo(by: String): String = auRtt[by]?.let { "Clock synced (±${it / 2 + 1} ms)" } ?: "Syncing clock…"

    private fun syncWith(sender: String, rounds: Int) {
        var n = 0
        fun tick() {
            if (n++ >= rounds) return
            flood(JSONObject().put("k", "at1").put("to", sender).put("from", myId).put("t0", System.currentTimeMillis()))
            postLater(700) { tick() }
        }
        postMain { tick() }
    }

    private fun handleAudio(from: String, o: JSONObject) {
        when (o.getString("k")) {
            "ap" -> if (once(o)) {
                val g = o.getString("g"); val id = o.getString("id")
                if (id != myId) { val m = presence.getOrPut(g) { HashMap() }; val fresh = !m.containsKey(id); m[id] = o.getString("name") to System.currentTimeMillis(); if (fresh) ver++ }
                bcast(o, from)
            }
            "as" -> if (once(o)) {   // a stream was announced: get ready to receive it
                val fid = o.getString("fid"); val g = o.getString("g")
                if (g in joined && !streams.containsKey(fid) && o.getString("by") != myId) {
                    val st = AStream(fid, o.getInt("rate"), o.getInt("ch"), o.getInt("total"), o.getInt("head"), File(audDir(), "$fid.apcm"))
                    streams[fid] = st; streamsBySid[st.sid] = st; hdrs[fid] = o
                    aus[fid] = JSONObject().put("fid", fid).put("g", g).put("name", o.getString("name")).put("by", o.getString("by")).put("byName", o.optString("byName"))
                        .put("mine", false).put("video", o.optBoolean("video")).put("state", "receiving").put("at", 0L).put("pct", 0)
                    syncWith(o.getString("by"), 8); ver++
                }
                bcast(o, from)
            }
            "an" -> {   // a neighbour asks for blocks starting at i
                val st = streams[o.getString("fid")] ?: return
                val i = o.getInt("i"); if (!st.has(i)) return
                var n = 1; while (n < st.maxBlocks() && st.has(i + n)) n++
                st.pack(i, n)?.let { sendBin(from, it) }
            }
            "aa" -> if (once(o)) { val fid = o.getString("fid"); auAcks.getOrPut(fid) { mutableMapOf() }[o.getString("id")] = o.getString("name"); maybeSchedule(fid); ver++; bcast(o, from) }
            "ago" -> if (once(o)) { onPlayCmd(o); bcast(o, from) }
            "astop" -> if (once(o)) { stopAudio(o.getString("fid")); bcast(o, from) }
            "at1" -> if (once(o)) {
                if (o.getString("to") == myId) flood(JSONObject().put("k", "at2").put("to", o.getString("from")).put("t0", o.getLong("t0")).put("ts", System.currentTimeMillis()).put("by", myId))
                else bcast(o, from)
            }
            "at2" -> if (once(o)) {
                if (o.getString("to") == myId) {
                    val t3 = System.currentTimeMillis(); val rtt = t3 - o.getLong("t0"); val s = o.getString("by")
                    if (rtt < (auRtt[s] ?: Long.MAX_VALUE)) { auRtt[s] = rtt; auOff[s] = o.getLong("ts") - (o.getLong("t0") + t3) / 2; ver++ }
                } else bcast(o, from)
            }
        }
    }

    /** A packet of audio blocks arrived (from the starter, a relay, or in answer to a request). */
    fun handleBin(from: String, b: ByteArray) {
        if (b.isNotEmpty() && b[0] == 0x56.toByte()) { Mesh.handleBin(from, b); return }     // call audio
        if (b.size < 11 || b[0] != 0x41.toByte()) return
        val bb = ByteBuffer.wrap(b); bb.get()
        val sid = bb.int; val first = bb.int; val count = bb.short.toInt() and 0xFFFF
        val st = streamsBySid[sid] ?: return
        var fresh = 0
        for (k in 0 until count) {
            val off = 11 + k * st.blockBytes; if (off + st.blockBytes > b.size) break
            if (st.put(first + k, b.copyOfRange(off, off + st.blockBytes))) fresh++
        }
        if (fresh > 0) { bcastBin(b, from); checkHead(st) }
    }
    private fun checkHead(st: AStream) {
        val fid = st.fid; val au = aus[fid] ?: return
        val pct = if (st.total > 0) st.have * 100 / st.total else 0
        var changed = pct != au.optInt("pct", -1); au.put("pct", pct)
        if (!st.acked && st.contig >= minOf(st.head, st.total)) {
            st.acked = true
            if (au.optString("state") == "receiving") au.put("state", "ready")
            flood(JSONObject().put("k", "aa").put("fid", fid).put("g", au.getString("g")).put("id", myId).put("name", myName))
            notify("Audio ready", "\"${au.getString("name")}\" from ${au.optString("byName")} will start soon")
            pendingCmd.remove(fid)?.let { onPlayCmd(it) }; changed = true
        }
        if (changed) ver++
    }
    /** Introduce a newly connected neighbour to the sessions we know about. */
    private fun audioOnConnect(ep: String, pid: String) {
        hdrs.forEach { (fid, hd) ->
            if (pid in members(hd.getString("g")) && aus[fid]?.optString("state") !in listOf("stopped", "done", "error")) { send(ep, hd); lastCmd[fid]?.let { send(ep, it) } }
        }
    }

    private fun announce(fid: String, gid: String, st: AStream) {
        val au = aus[fid] ?: return
        val hdr = JSONObject().put("k", "as").put("fid", fid).put("g", gid).put("name", au.getString("name")).put("by", myId).put("byName", myName)
            .put("rate", st.rate).put("ch", st.ch).put("total", st.total).put("head", st.head).put("video", au.optBoolean("video"))
        hdrs[fid] = hdr; au.put("state", "sending").put("total", st.total).put("head", st.head)
        flood(hdr); pump(fid, st); ver++
    }
    /** Pushes packets to directly connected members: the first part at full speed, the rest at about twice real time. */
    private fun pump(fid: String, st: AStream) {
        var ptr = 0
        fun tick() {
            val au = aus[fid] ?: return
            if (fid in auStop || ptr >= st.total) return
            val n = minOf(st.maxBlocks(), st.total - ptr)
            if (st.contig >= ptr + n) {
                val pk = st.pack(ptr, n)
                if (pk != null) { val mem = members(au.getString("g")).keys; peers.forEach { (ep, v) -> if (v.substringBefore('|') in mem) sendBin(ep, pk) } }
                ptr += n
                val pct = ptr * 100 / st.total; if (pct != au.optInt("sentPct", -1)) { au.put("sentPct", pct); ver++ }
                postLater(if (ptr <= st.head) 4L else (n * st.msPerBlock / 2).toLong()) { tick() }
            } else postLater(40) { tick() }
        }
        postMain { tick() }
    }

    private fun maybeSchedule(fid: String) {
        val au = aus[fid] ?: return
        if (!au.optBoolean("mine") || au.optString("state") != "sending") return
        val t = auTargets[fid] ?: return
        if (auAcks[fid]?.keys?.containsAll(t.keys) == true) scheduleAudio(fid)
    }
    fun audioGoNow(fid: String) = scheduleAudio(fid)
    private fun scheduleAudio(fid: String) {
        val au = aus[fid] ?: return; if (au.optString("state") != "sending") return
        val at = System.currentTimeMillis() + LEAD_MS
        au.put("state", "scheduled").put("at", at)
        val cmd = JSONObject().put("k", "ago").put("fid", fid).put("g", au.getString("g")).put("by", myId).put("at", at)
        lastCmd[fid] = cmd; flood(cmd)
        log("Scheduled \"${au.getString("name")}\" to play for everyone in the room")
        if (au.optBoolean("here") && !au.optBoolean("video")) playLocal(fid, myId)      // a video plays itself on this device
        touch()
    }
    private fun onPlayCmd(o: JSONObject) {
        val fid = o.getString("fid"); val au = aus[fid]
        if (au == null) { pendingCmd[fid] = o; return }
        if (au.optString("state") == "stopped") return
        lastCmd[fid] = o
        au.put("at", o.getLong("at")).put("by", o.getString("by")).put("state", "scheduled"); ver++
        syncWith(o.getString("by"), 4)
        playLocal(fid, o.getString("by"))
    }
    fun audioStopAll(fid: String) {
        val au = aus[fid] ?: return
        stopAudio(fid); flood(JSONObject().put("k", "astop").put("fid", fid).put("g", au.getString("g"))); touch()
    }
    private fun stopAudio(fid: String) { auStop.add(fid); pendingCmd.remove(fid); aus[fid]?.put("state", "stopped"); ver++ }

    // ---- PC: platform pieces ----
    private fun sendBin(id: String, b: ByteArray) { Lan.sendBin(id, b) }
    private fun postMain(r: () -> Unit) { runMain(r) }
    private fun postLater(ms: Long, r: () -> Unit) { javax.swing.Timer(ms.toInt()) { r() }.apply { isRepeats = false; start() } }
    private fun audDir() = File(dir, "aud").apply { mkdirs() }

    fun audioStart(gid: String, src: File, here: Boolean, low: Boolean, onMsg: (String) -> Unit) {
        val targets = presentOthers(gid)
        if (targets.isEmpty()) { onMsg("Nobody else is in this room right now"); return }
        val fid = newFid()
        aus[fid] = JSONObject().put("fid", fid).put("g", gid).put("name", src.name).put("by", myId).put("byName", myName).put("mine", true).put("here", here)
            .put("video", false).put("state", "preparing").put("at", 0L).put("pct", 0)
        auTargets[fid] = targets; auAcks[fid] = mutableMapOf()
        log("Started audio \"${src.name}\" in \"${groups[gid]?.optString("name")}\""); touch()
        Thread { encodeFrom(src, fid, gid, low, onMsg) }.start()
    }
    private fun encodeFrom(src: File, fid: String, gid: String, low: Boolean, onMsg: (String) -> Unit) {
        fun fail(m: String) { postMain { aus[fid]?.put("state", "error")?.put("err", m); ver++; onMsg(m) } }
        try {
            val a0 = AudioSystem.getAudioInputStream(src); val b = a0.format
            val dec = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, b.sampleRate, 16, b.channels, b.channels * 2, b.sampleRate, false)
            val bytes = AudioSystem.getAudioInputStream(dec, a0).readAllBytes()
            val inCh = dec.channels; val rate = dec.sampleRate.toInt(); val frames = bytes.size / (inCh * 2)
            if (frames <= 0) { fail("Nothing to play in that file"); return }
            val sch = if (low) 1 else minOf(inCh, 2)
            val total = Math.ceil(frames.toDouble() / Adpcm.S).toInt().coerceAtLeast(1)
            val head = minOf(Math.ceil(total * 0.10).toInt(), 1_000_000 / (sch * Adpcm.CH_BYTES)).coerceIn(1, total)   // 10% or 1 MB, whichever is less
            val st = AStream(fid, rate, sch, total, head, File(audDir(), "$fid.apcm"))
            postMain { streams[fid] = st; streamsBySid[st.sid] = st; announce(fid, gid, st) }
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN); val pcm = ShortArray(Adpcm.S * sch)
            for (blk in 0 until total) {
                if (fid in auStop) return
                for (f in 0 until Adpcm.S) {
                    val fr = blk * Adpcm.S + f
                    if (fr >= frames) { for (c in 0 until sch) pcm[f * sch + c] = 0 }
                    else if (sch == 1) { var sum = 0; for (c in 0 until inCh) sum += bb.getShort((fr * inCh + c) * 2); pcm[f] = (sum / inCh).toShort() }
                    else { pcm[f * 2] = bb.getShort(fr * inCh * 2); pcm[f * 2 + 1] = bb.getShort((fr * inCh + 1) * 2) }
                }
                st.put(blk, Adpcm.encodeBlock(pcm, sch))
            }
        } catch (e: Throwable) { fail("This PC can't read that file (use MP3, WAV or OGG)") }
    }

    private fun playLocal(fid: String, by: String) {
        auStop.remove(fid); val st = streams[fid] ?: return
        Thread { try { engine(fid, by, st) } catch (_: Throwable) { postMain { aus[fid]?.put("state", "error")?.put("err", "Playback failed"); ver++ } } }.start()
    }
    private fun toBytes(pcm: ShortArray): ByteArray { val o = ByteArray(pcm.size * 2); for (i in pcm.indices) { o[i * 2] = pcm[i].toByte(); o[i * 2 + 1] = (pcm[i].toInt() shr 8).toByte() }; return o }
    /** Same scheme as on the phone: pre-fill, start the line at the exact start time, then append blocks as needed. */
    private fun engine(fid: String, by: String, st: AStream) {
        fun target() = (aus[fid]?.optLong("at") ?: 0L) - (if (by == myId) 0L else auOff[by] ?: 0L)
        val ch = st.ch; val rate = st.rate
        val fmt = AudioFormat(rate.toFloat(), 16, ch, true, false)
        val line = AudioSystem.getSourceDataLine(fmt); line.open(fmt, rate * ch * 2)
        try {
            val t0 = System.currentTimeMillis()
            while (st.contig < minOf(st.head, st.total) && fid !in auStop && System.currentTimeMillis() - t0 < 180_000) Thread.sleep(100)
            if (fid in auStop) return
            var idx = 0; val late0 = System.currentTimeMillis() - target()
            if (late0 > 0) idx = (late0 / st.msPerBlock).toInt()
            val first = idx
            fun write(i: Int) {
                var blk = st.get(i); var w = 0
                while (blk == null && w < 400 && fid !in auStop) { Thread.sleep(20); w += 20; blk = st.get(i) }
                val bytes = toBytes(if (blk != null) Adpcm.decodeBlock(blk, ch) else ShortArray(Adpcm.S * ch))
                line.write(bytes, 0, bytes.size)
            }
            val pre = (400 / st.msPerBlock).toInt() + 1
            for (k in 0 until pre) { if (idx < st.total) { write(idx); idx++ } }
            while (fid !in auStop) { val d = target() - System.currentTimeMillis(); if (d <= 0) break; Thread.sleep(if (d > 100) minOf(d - 50, 200L) else 1L) }
            if (fid in auStop) return
            line.start(); postMain { aus[fid]?.put("state", "playing"); ver++ }
            var checks = 0
            while (idx < st.total && fid !in auStop) {
                write(idx); idx++; st.playIdx = idx
                if (++checks % 40 == 0) {
                    val expected = System.currentTimeMillis() - target() + first * st.msPerBlock
                    val played = first * st.msPerBlock + line.microsecondPosition / 1000.0
                    val lag = expected - played
                    if (lag > 300) idx += (lag / st.msPerBlock).toInt()
                }
            }
            if (fid !in auStop) { line.drain(); postMain { aus[fid]?.put("state", "done"); ver++ } }
        } finally { try { line.stop(); line.close() } catch (_: Exception) {} }
    }

    // ---------- mesh + calls (see Mesh.kt) ----------
    override fun meshLinks(): Map<String, String> = peers
    override fun meshSendJson(link: String, o: JSONObject) = send(link, o)
    override fun meshSendBin(link: String, b: ByteArray) = sendBin(link, b)
    override fun meshLater(ms: Long, r: () -> Unit) = postLater(ms, r)
    override fun meshChanged() { ver++ }
    override fun meshSave() { save() }
    override fun meshData(src: String, o: JSONObject) {
        when (o.optString("k")) {
            "m" -> {   // a private message relayed to me: store it and confirm, so the sender stops retrying
                val m = o.getJSONObject("d")
                if (m.optString("g").isEmpty() && m.optString("to") == myId) { handle(src, o); Mesh.sendData(src, JSONObject().put("k", "mack").put("id", m.getString("id"))) }
            }
            "mack" -> msgs[o.getString("id")]?.let { if (!it.optBoolean("sent")) { it.put("sent", true); touch() } }
        }
    }
    override fun canAutoAnswer() = true
    override fun callAudio(): CallAudio = PcAudio
    override fun callStateChanged(c: Mesh.Call?) {
        if (c != null && c.state == "ended" && c.reason == "Missed call") { log("Missed call from ${c.peerName}"); notify("Missed call", c.peerName) }
        if (c != null && c.state == "active" && System.currentTimeMillis() - c.startedAt < 1500) log("Call with ${c.peerName}")
        PcRing.update(c)
    }

    // ---------- history ----------
    fun log(text: String) { val id = UUID.randomUUID().toString(); history[id] = JSONObject().put("id", id).put("t", System.currentTimeMillis()).put("text", text); ver++ }
    fun sortedHistory() = history.values.sortedBy { it.getLong("t") }
    fun historyJson() = JSONArray(sortedHistory()).toString(1)
    fun loadHistory(json: String) { history.clear(); JSONArray(json).objs().forEach { history[it.getString("id")] = it }; touch() }
    fun clearHistory() { history.clear(); touch() }
    fun shareHistory(to: String) {
        val ep = peerEp(to) ?: return
        val fid = newFid(); val f = File(File(dir, "out").apply { mkdirs() }, "${fid}_history.json")
        f.writeText(JSONArray(sortedHistory()).toString()); tmpOut[fid] = f
        offer(ep, fid, "hf", "", "history.json", f.length()); log("Shared my history with ${peers[ep]?.substringAfter('|')}"); touch()
    }
    fun acceptHistory(id: String) {
        val h = incoming.firstOrNull { it.getString("id") == id } ?: return
        h.getJSONArray("entries").objs().forEach { if (!history.containsKey(it.getString("id"))) history[it.getString("id")] = it }
        incoming.remove(h); touch()
    }
    fun rejectHistory(id: String) { incoming.removeAll { it.getString("id") == id }; touch() }
}
