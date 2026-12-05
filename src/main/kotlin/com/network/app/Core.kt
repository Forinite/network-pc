package com.network.app

import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.sound.sampled.*
import java.util.UUID
import javax.swing.SwingUtilities

fun JSONArray.objs() = (0 until length()).map { getJSONObject(it) }
private fun w(k: String, d: JSONObject) = JSONObject().put("k", k).put("d", d)

/** All app state and protocol logic for the PC app. Same protocol as the phone app, carried over the local network. */
object Core : LanHost {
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
            val o = JSONObject(File(dir, "net.json").readText())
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
        } catch (_: Exception) {}
        if (myName.isNotBlank()) { Lan.start(this); startAudioBeat() }
    }
    private fun save() { try {
        File(dir, "net.json").writeText(JSONObject().put("id", myId).put("name", myName)
            .put("groups", JSONArray(groups.values.toList())).put("joined", JSONArray(joined.toList()))
            .put("posts", JSONArray(posts.values.toList())).put("msgs", JSONArray(msgs.values.toList()))
            .put("history", JSONArray(history.values.toList())).put("incoming", JSONArray(incoming))
            .put("received", JSONArray(received)).put("gfiles", JSONArray(gfiles)).put("qr", JSONArray(qrShares.values.toList()))
            .put("friends", JSONArray(friends.map { JSONObject().put("id", it.key).put("name", it.value) })).toString())
    } catch (_: Exception) {} }
    private fun touch() { ver++; save() }
    fun setName(n: String) { myName = n; touch(); Lan.start(this); startAudioBeat() }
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
                if (ok) { offers[fid] = o; send(from, JSONObject().put("k", "fa").put("fid", fid)) }
            }
            "fa" -> sendFileTo(from, o.getString("fid"))
            "fp" -> {
                val pid = o.getLong("pid"); val fid = o.getString("fid"); pidFid[pid] = fid
                xfers[pid] = JSONObject().put("name", offers[fid]?.optString("name") ?: "file").put("out", false).put("total", offers[fid]?.optLong("size") ?: 0L)
                    .put("done", 0L).put("state", "active").put("pct", 0); ver++
            }
            "fe" -> finishLan(o.getLong("pid"))
            "ap", "aa", "ago", "astop", "at1", "at2" -> handleAudio(from, o)
            "fr" -> { val fid = o.getString("fid"); if (qrShares.containsKey(fid)) fileFor(fid)?.let { offer(from, fid, "f", "", nameOf(fid), it.length()) } }
        }
    }

    // ---------- groups ----------
    private fun mergeGroup(d: JSONObject): Boolean {
        val id = d.getString("id"); val ex = groups[id]
        if (ex == null) { groups[id] = d; touch(); return true }
        val before = ex.toString(); val m = ex.getJSONObject("members"); val dm = d.getJSONObject("members")
        dm.keys().forEach { if (!m.has(it)) m.put(it, dm.get(it)) }
        if (d.getLong("since") < ex.getLong("since")) { ex.put("since", d.getLong("since")); ex.put("by", d.getString("by")) }
        val ch = ex.toString() != before; if (ch) touch(); return ch
    }
    fun createGroup(name: String, parent: String?, type: String = "") {
        val id = UUID.randomUUID().toString().take(8)
        val g = JSONObject().put("id", id).put("name", name).put("parent", parent ?: "").put("type", type).put("since", System.currentTimeMillis())
            .put("by", myId).put("members", JSONObject().put(myId, myName))
        groups[id] = g; joined.add(id); log("Created ${if (type == "audio") "audio room" else if (parent == null) "group" else "subgroup"} \"$name\""); bcast(w("g", g)); touch()
    }
    fun join(id: String) {
        val g = groups[id] ?: return; g.getJSONObject("members").put(myId, myName); joined.add(id)
        log("Joined \"${g.getString("name")}\""); bcast(w("g", g)); touch()
    }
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
        peerEp(to)?.let { send(it, w("m", m)); m.put("sent", true) }
        touch()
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
    fun qrText(fid: String) = "network://$myId/$fid"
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
    fun shareWithNetwork(src: File, onDone: (String) -> Unit) {
        val fid = newFid()
        Thread {
            try {
                val f = copyIn(src, fid)
                runMain { qrShares[fid] = JSONObject().put("fid", fid).put("name", src.name).put("path", f.absolutePath); log("Shared \"${src.name}\" with the Network"); touch(); onDone(qrText(fid)) }
            } catch (_: Exception) { runMain { onDone("") } }
        }.start()
    }
    fun stopQr(fid: String) { qrShares.remove(fid)?.let { File(it.getString("path")).delete() }; touch() }
    /** Receive a file from a network:// link (what a phone's QR code contains). */
    fun collect(link: String): String {
        val m = Regex("network://([^/\\s]+)/(\\S+)").find(link.trim()) ?: return "That isn't a Network link"
        val (owner, fid) = m.destructured
        if (haveFid(fid)) return "You already have this file"
        wanted.add(fid)
        val ep = peerEp(owner)
        return if (ep != null) { send(ep, JSONObject().put("k", "fr").put("fid", fid)); "Requested. Keep both devices connected until it finishes" }
        else { pendingReq.add(owner to fid); "Owner not connected yet. It will start automatically when they are" }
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
        } else if (off.getString("kind") == "au") {
            if (!haveFid(fid)) {
                gfiles.add(JSONObject().put("fid", fid).put("g", g).put("name", name).put("path", dst.absolutePath).put("by", off.optString("by")).put("byName", off.optString("byName")).put("au", true))
                offerToMembers(gfiles.last())
                onAudioReady(fid, g, name, dst.absolutePath, off.optString("by"), off.optString("byName"))
            }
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

    // ---------- synchronized audio rooms ----------
    // 1) the file is offered to every member (and relayed on), 2) each device confirms with an "aa" message,
    // 3) when all present devices confirmed, the starter floods "ago" with a start time >= 16 s away (in the starter's clock),
    // 4) every device converts that time to its own clock using an NTP-style offset measured against the starter.
    private const val LEAD_MS = 16_000L
    val presence = HashMap<String, HashMap<String, Pair<String, Long>>>()   // room -> device -> (name, last seen)
    val aus = LinkedHashMap<String, JSONObject>()                          // audio sessions by file id
    val auTargets = HashMap<String, Map<String, String>>()
    val auAcks = HashMap<String, MutableMap<String, String>>()
    private val pendingCmd = HashMap<String, JSONObject>()
    private val auOff = ConcurrentHashMap<String, Long>()                  // starter id -> (starter clock - my clock)
    private val auRtt = ConcurrentHashMap<String, Long>()
    private val auStop = ConcurrentHashMap.newKeySet<String>()
    private val seenMid = LinkedHashSet<String>()
    private fun after(ms: Int, r: () -> Unit) { javax.swing.Timer(ms) { r() }.apply { isRepeats = false; start() } }
    private var beatOn = false
    fun startAudioBeat() {
        if (beatOn) return; beatOn = true
        javax.swing.Timer(5000) { joined.filter { groups[it]?.optString("type") == "audio" }.forEach { g -> flood(JSONObject().put("k", "ap").put("g", g).put("id", myId).put("name", myName)) } }.apply { initialDelay = 2000; start() }
    }
    private fun once(o: JSONObject): Boolean {
        val m = o.optString("mid"); if (m.isEmpty()) return true
        if (!seenMid.add(m)) return false
        if (seenMid.size > 3000) seenMid.remove(seenMid.first()); return true
    }
    private fun flood(o: JSONObject) { val m = UUID.randomUUID().toString().take(10); o.put("mid", m); seenMid.add(m); bcast(o) }
    fun presentOthers(g: String): Map<String, String> {
        val now = System.currentTimeMillis()
        return presence[g]?.filter { it.key != myId && now - it.value.second < 15_000 }?.mapValues { it.value.first } ?: emptyMap()
    }
    fun startLocal(au: JSONObject): Long { val by = au.optString("by"); return au.optLong("at") - (if (by == myId) 0L else auOff[by] ?: 0L) }
    fun syncInfo(by: String): String = auRtt[by]?.let { "Clock synced (±${it / 2 + 1} ms)" } ?: "Syncing clock…"

    private fun syncWith(sender: String, rounds: Int) {
        var n = 0
        fun tick() { if (n++ >= rounds) return; flood(JSONObject().put("k", "at1").put("to", sender).put("from", myId).put("t0", System.currentTimeMillis())); after(700) { tick() } }
        runMain { tick() }
    }
    private fun handleAudio(from: String, o: JSONObject) {
        when (o.getString("k")) {
            "ap" -> if (once(o)) {
                val g = o.getString("g"); val id = o.getString("id")
                if (id != myId) { val m = presence.getOrPut(g) { HashMap() }; val fresh = !m.containsKey(id); m[id] = o.getString("name") to System.currentTimeMillis(); if (fresh) ver++ }
                bcast(o, from)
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
        flood(JSONObject().put("k", "ago").put("fid", fid).put("g", au.getString("g")).put("by", myId).put("at", at))
        log("Scheduled \"${au.getString("name")}\" to play for everyone in the room")
        if (au.optBoolean("here")) playLocal(fid, myId)
        touch()
    }
    private fun onPlayCmd(o: JSONObject) {
        val fid = o.getString("fid"); val au = aus[fid]
        if (au == null) { pendingCmd[fid] = o; return }          // file still arriving: remember the command
        if (au.optString("state") == "stopped") return
        au.put("at", o.getLong("at")).put("by", o.getString("by")).put("state", "scheduled"); ver++
        syncWith(o.getString("by"), 4)
        playLocal(fid, o.getString("by"))
    }
    private fun onAudioReady(fid: String, g: String, name: String, path: String, by: String, byName: String) {
        aus[fid] = JSONObject().put("fid", fid).put("g", g).put("name", name).put("path", path).put("by", by).put("byName", byName).put("mine", false).put("state", "ready").put("at", 0L)
        prepareAudio(fid, path); syncWith(by, 8)
        flood(JSONObject().put("k", "aa").put("fid", fid).put("g", g).put("id", myId).put("name", myName))
        notify("Audio ready", "\"$name\" from $byName will start soon")
        pendingCmd.remove(fid)?.let { onPlayCmd(it) }
        touch()
    }
    fun audioStart(gid: String, src: File, here: Boolean, onMsg: (String) -> Unit) {
        val targets = presentOthers(gid)
        if (targets.isEmpty()) { onMsg("Nobody else is in this room right now"); return }
        val fid = newFid()
        Thread {
            try {
                val f = copyIn(src, fid)
                runMain { beginAudio(gid, fid, f, here, targets); onMsg("Sending to ${targets.size} device(s)…") }
            } catch (_: Exception) { runMain { onMsg("Couldn't read that file") } }
        }.start()
    }
    private fun beginAudio(gid: String, fid: String, f: File, here: Boolean, targets: Map<String, String>) {
        val name = f.name.substringAfter('_')
        gfiles.add(JSONObject().put("fid", fid).put("g", gid).put("name", name).put("path", f.absolutePath).put("by", myId).put("byName", myName).put("au", true))
        aus[fid] = JSONObject().put("fid", fid).put("g", gid).put("name", name).put("path", f.absolutePath).put("by", myId).put("byName", myName)
            .put("mine", true).put("here", here).put("state", "sending").put("at", 0L)
        auTargets[fid] = targets; auAcks[fid] = mutableMapOf()
        log("Started audio \"$name\" in \"${groups[gid]?.optString("name")}\"")
        offerToMembers(gfiles.last()); if (here) prepareAudio(fid, f.absolutePath); touch()
    }
    fun audioStopAll(fid: String) {
        val au = aus[fid] ?: return
        stopAudio(fid); flood(JSONObject().put("k", "astop").put("fid", fid).put("g", au.getString("g"))); touch()
    }
    private fun stopAudio(fid: String) {
        auStop.add(fid); pendingCmd.remove(fid)
        clips.remove(fid)?.let { try { it.stop(); it.close() } catch (_: Exception) {} }
        aus[fid]?.put("state", "stopped"); ver++
    }
    private val clips = ConcurrentHashMap<String, Clip>()
    private fun prepareAudio(fid: String, path: String) {
        Thread {
            try {
                val ais = AudioSystem.getAudioInputStream(File(path)); val b = ais.format
                val dec = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, b.sampleRate, 16, b.channels, b.channels * 2, b.sampleRate, false)
                val clip = AudioSystem.getClip(); clip.open(AudioSystem.getAudioInputStream(dec, ais)); clips[fid] = clip
            } catch (_: Throwable) { runMain { aus[fid]?.put("state", "error")?.put("err", "This PC can't play that file (supported: MP3, WAV, OGG)"); ver++ } }
        }.start()
    }
    /** Waits (precisely) until the start time in this PC's own clock, then starts the already decoded clip. */
    private fun playLocal(fid: String, by: String) {
        auStop.remove(fid)
        Thread {
            val t0 = System.currentTimeMillis()
            while (clips[fid] == null && System.currentTimeMillis() - t0 < 120_000 && fid !in auStop && aus[fid]?.optString("state") != "error") Thread.sleep(100)
            val clip = clips[fid] ?: return@Thread
            fun target() = (aus[fid]?.optLong("at") ?: 0L) - (if (by == myId) 0L else auOff[by] ?: 0L)
            while (fid !in auStop) {
                val d = target() - System.currentTimeMillis(); if (d <= 0) break
                Thread.sleep(if (d > 100) minOf(d - 50, 200L) else 1L)
            }
            if (fid in auStop) return@Thread
            val late = System.currentTimeMillis() - target()
            try { if (late > 120) clip.microsecondPosition = late * 1000; clip.start() } catch (_: Exception) {}
            runMain {
                aus[fid]?.put("state", "playing")
                clip.addLineListener { e -> if (e.type == LineEvent.Type.STOP && clip.framePosition >= clip.frameLength - 2) runMain { if (fid !in auStop) { aus[fid]?.put("state", "done"); ver++ } } }
                ver++
            }
        }.start()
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
