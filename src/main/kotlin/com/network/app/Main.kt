package com.network.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.awt.Desktop
import java.util.Base64
import java.awt.FileDialog
import java.awt.Frame
import java.awt.image.BufferedImage
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.*

fun main() {
    Core.init()
    application {
        var visible by remember { mutableStateOf(true) }
        val tray = rememberTrayState()
        LaunchedEffect(Unit) { Core.notifier = { t, m -> tray.sendNotification(Notification(t, m)) } }
        Tray(state = tray, icon = painterResource("logo.png"), tooltip = "Network", onAction = { visible = true },
            menu = { Item("Open Network", onClick = { visible = true }); Item("Quit", onClick = { Core.flush(true); exitApplication() }) })
        Window(onCloseRequest = { visible = false }, visible = visible, title = "Network", icon = painterResource("logo.png"),
            state = rememberWindowState(size = DpSize(1100.dp, 740.dp))) {
            NetTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { App() } }
        }
    }
}

// ---------------------------------------------------------------- theme
private val LightC = lightColorScheme(
    primary = Color(0xFF16408F), onPrimary = Color.White, primaryContainer = Color(0xFFDCE6FA), onPrimaryContainer = Color(0xFF0F2A5C),
    secondary = Color(0xFF0E9F94), secondaryContainer = Color(0xFFD3F4F0), onSecondaryContainer = Color(0xFF064E48),
    background = Color(0xFFF4F6FB), surface = Color.White, surfaceVariant = Color(0xFFE9EDF5), onSurfaceVariant = Color(0xFF55627A),
    outlineVariant = Color(0xFFD7DDEA), errorContainer = Color(0xFFFFE7D6), onErrorContainer = Color(0xFF5A2A00))
private val DarkC = darkColorScheme(
    primary = Color(0xFF9DB8F5), onPrimary = Color(0xFF0F2A5C), primaryContainer = Color(0xFF1E3A78), onPrimaryContainer = Color(0xFFDCE6FA),
    secondary = Color(0xFF4FD1C5), secondaryContainer = Color(0xFF0B4A45), onSecondaryContainer = Color(0xFFD3F4F0),
    background = Color(0xFF0B1220), surface = Color(0xFF131C2E), surfaceVariant = Color(0xFF1E2940), onSurfaceVariant = Color(0xFFA7B3C9),
    outlineVariant = Color(0xFF2B3852), errorContainer = Color(0xFF4A2A10), onErrorContainer = Color(0xFFFFDCC2))

@Composable fun NetTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkC else LightC,
    shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(24.dp)), content = content)

// ---------------------------------------------------------------- helpers
@Composable inline fun rv(): Int = Core.ver
fun fmt(t: Long): String = SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(t))
fun ago(t: Long): String { val d = System.currentTimeMillis() - t
    return when { d < 60_000 -> "now"; d < 3_600_000 -> "${d / 60_000}m"; d < 86_400_000 -> "${d / 3_600_000}h"; else -> fmt(t) } }
fun sizeText(b: Long) = when { b < 1024 -> "$b B"; b < 1_048_576 -> "${b / 1024} KB"; else -> "%.1f MB".format(b / 1_048_576.0) }
/** Pick one or more files (Ctrl / Shift-click for several). */
fun pickFiles(): List<File> {
    val d = FileDialog(null as Frame?, "Choose files (Ctrl-click to pick several)", FileDialog.LOAD)
    d.isMultipleMode = true; d.isVisible = true
    return d.files?.toList() ?: emptyList()
}
fun pickFile(save: String? = null): File? {
    val d = FileDialog(null as Frame?, if (save != null) "Save" else "Choose a file", if (save != null) FileDialog.SAVE else FileDialog.LOAD)
    if (save != null) d.file = save
    d.isVisible = true
    val f = d.file ?: return null
    return File(d.directory, f)
}
fun qr(s: String): ImageBitmap {
    val m = QRCodeWriter().encode(s, BarcodeFormat.QR_CODE, 420, 420)
    val b = BufferedImage(420, 420, BufferedImage.TYPE_INT_RGB)
    for (x in 0 until 420) for (y in 0 until 420) b.setRGB(x, y, if (m[x, y]) 0x000000 else 0xFFFFFF)
    return b.toComposeImageBitmap()
}
fun myAddresses(): List<String> = try {
    NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().map { it.hostAddress }
} catch (_: Exception) { emptyList() }
fun isWindows() = System.getProperty("os.name").lowercase().startsWith("windows")
/** Adds inbound Windows Firewall rules for Network (asks for administrator approval). */
fun fixFirewall() {
    val script = "netsh advfirewall firewall delete rule name='Network app TCP'; netsh advfirewall firewall delete rule name='Network app UDP'; " +
        "netsh advfirewall firewall add rule name='Network app TCP' dir=in action=allow protocol=TCP localport=47631 profile=any; " +
        "netsh advfirewall firewall add rule name='Network app UDP' dir=in action=allow protocol=UDP localport=47632 profile=any"
    val b64 = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
    try { ProcessBuilder("powershell", "-NoProfile", "-Command", "Start-Process powershell -Verb RunAs -ArgumentList '-NoProfile','-EncodedCommand','$b64'").start(); Core.say("Approve the Windows prompt, then wait a few seconds") }
    catch (_: Exception) { Core.say("Couldn't start PowerShell") }
}
fun openPath(f: File) { try { Desktop.getDesktop().open(f) } catch (_: Exception) { Core.say("Couldn't open that") } }

private val Online = Color(0xFF22C55E)
private val Away = Color(0xFF9AA5B8)
private val palette = listOf(0xFF2563EB, 0xFF0E9F94, 0xFF7C3AED, 0xFFD97706, 0xFFDB2777, 0xFF059669, 0xFF4F46E5).map { Color(it) }

@Composable fun Avatar(name: String, size: Dp = 44.dp, online: Boolean? = null) {
    val c = palette[(name.hashCode() and 0x7fffffff) % palette.size]
    Box(Modifier.size(size)) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(c), contentAlignment = Alignment.Center) {
            Text(name.trim().take(1).uppercase().ifEmpty { "?" }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.4f).sp)
        }
        if (online != null) Box(Modifier.size(size / 3.2f).align(Alignment.BottomEnd).clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface).padding(2.dp).clip(CircleShape).background(if (online) Online else Away))
    }
}
@Composable fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Card(modifier, shape = MaterialTheme.shapes.medium, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(0.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), content = content)
@Composable fun Header(title: String, sub: String? = null, back: (() -> Unit)? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } else Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        trailing()
    }
}
@Composable fun Section(text: String) = Text(text.uppercase(), Modifier.padding(start = 4.dp, top = 18.dp, bottom = 6.dp),
    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
@Composable fun Empty(icon: ImageVector, title: String, text: String) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)); Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
@Composable fun NearbyChip() {
    rv(); val n = Core.peers.size
    Surface(shape = CircleShape, color = if (n > 0) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (n > 0) Online else Away)); Spacer(Modifier.width(6.dp))
            Text("$n connected", style = MaterialTheme.typography.labelMedium)
        }
    }
}
@Composable fun Ask(title: String, onOk: (String) -> Unit, onDismiss: () -> Unit) {
    var t by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { OutlinedTextField(t, { t = it }, singleLine = true, shape = RoundedCornerShape(14.dp)) },
        confirmButton = { TextButton({ if (t.isNotBlank()) onOk(t.trim()); onDismiss() }) { Text("OK") } }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}
@Composable fun InputBar(hint: String, send: (String) -> Unit) {
    var t by remember { mutableStateOf("") }
    fun go() { if (t.isNotBlank()) { send(t.trim()); t = "" } }
    Surface(shadowElevation = 6.dp, color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(t, { t = it }, Modifier.weight(1f).onPreviewKeyEvent { e ->
                if (e.key == Key.Enter && e.type == KeyEventType.KeyDown && !e.isShiftPressed) { go(); true } else false },
                placeholder = { Text("$hint  (Enter to send)", maxLines = 1) }, shape = RoundedCornerShape(24.dp), maxLines = 4)
            Spacer(Modifier.width(8.dp))
            FilledIconButton({ go() }, enabled = t.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
    }
}
@Composable fun ChatList(list: List<JSONObject>, modifier: Modifier, showName: Boolean) {
    val st = rememberLazyListState(); val cs = MaterialTheme.colorScheme
    LaunchedEffect(list.size) { if (list.isNotEmpty()) st.animateScrollToItem(list.size - 1) }
    if (list.isEmpty()) { Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Text("No messages yet. Say hello 👋", color = cs.onSurfaceVariant) }; return }
    LazyColumn(modifier.fillMaxWidth(), state = st, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val _lv = Core.ver
        items(list, key = { it.getString("id") }) { m ->
            rv()
            if (m.optString("type") == "hist") { HistCard(m); return@items }
            val mine = m.getString("from") == Core.myId
            Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                Surface(shape = RoundedCornerShape(18.dp, 18.dp, if (mine) 4.dp else 18.dp, if (mine) 18.dp else 4.dp), color = if (mine) cs.primary else cs.surface,
                    shadowElevation = if (mine) 0.dp else 1.dp, modifier = Modifier.widthIn(max = 480.dp)) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        if (showName && !mine) Text(m.getString("fromName"), style = MaterialTheme.typography.labelMedium, color = cs.secondary, fontWeight = FontWeight.Bold)
                        Text(m.getString("text"), color = if (mine) cs.onPrimary else cs.onSurface)
                    }
                }
                val pending = mine && m.has("sent") && !m.getBoolean("sent")
                Text(ago(m.getLong("t")) + if (pending) " · scheduled" else "", Modifier.padding(horizontal = 4.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            }
        }
    }
}
@Composable fun FileRow(f: JSONObject) {
    rv()
    val who = if (f.optString("by") == Core.myId) "Shared by you" else f.optString("from").ifEmpty { f.optString("byName") }.let { if (it.isEmpty()) "" else "From $it" }
    val file = File(f.getString("path"))
    Panel(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.InsertDriveFile, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(f.getString("name"), fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(listOf(who, sizeText(file.length())).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(file.parent ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary, maxLines = 1)
            }
            IconButton({ openPath(file) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open") }
            IconButton({ file.parentFile?.let { openPath(it) } }) { Icon(Icons.Filled.FolderOpen, "Show folder") }
        }
    }
}
@Composable fun Transfers() {
    rv(); val list = Core.xfers.values.toList().asReversed().take(8)
    if (list.isEmpty()) return
    Section("Transfers")
    list.forEach { x ->
        val state = x.optString("state"); val out = x.getBoolean("out"); val pct = x.optInt("pct", 0)
        Panel(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (out) Icons.Filled.Upload else Icons.Filled.Download, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(10.dp))
                    Text(x.optString("name"), Modifier.weight(1f), maxLines = 1, fontWeight = FontWeight.SemiBold)
                    Text(when (state) { "done" -> "Done"; "failed" -> "Failed"; else -> "$pct%" }, style = MaterialTheme.typography.labelMedium,
                        color = if (state == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state == "active") LinearProgressIndicator(progress = { pct / 100f }, Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
    }
    TextButton({ Core.clearXfers() }) { Text("Clear finished") }
}

// ---------------------------------------------------------------- shell
@Composable fun App() {
    var name by remember { mutableStateOf(Core.myName) }
    if (name.isBlank()) { NameScreen { Core.setName(it); name = it }; return }
    var tab by remember { mutableIntStateOf(0) }
    var group by remember { mutableStateOf<String?>(null) }
    var dm by remember { mutableStateOf<String?>(null) }
    var extra by remember { mutableStateOf<String?>(null) }      // which Extras screen is open
    val v = Core.ver
    // Friends and Audio (now "Media group") live in Extras
    val items = listOf("Groups" to Icons.Filled.Groups, "Posts" to Icons.AutoMirrored.Filled.Article, "Inbox" to Icons.Filled.Mail, "Extras" to Icons.Filled.Apps, "Me" to Icons.Filled.Person)
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            NavigationRail(containerColor = MaterialTheme.colorScheme.surface, header = { Image(painterResource("logo.png"), null, Modifier.padding(vertical = 14.dp).size(44.dp)) }) {
                items.forEachIndexed { i, (t, ic) ->
                    NavigationRailItem(selected = tab == i && group == null && dm == null, onClick = { if (i == 3) extra = null; tab = i; group = null; dm = null }, label = { Text(t) }, icon = {
                        rv(); if (i == 2 && Core.incoming.isNotEmpty()) BadgedBox(badge = { Badge { Text("${Core.incoming.size}") } }) { Icon(ic, t) } else Icon(ic, t)
                    })
                }
            }
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 880.dp).fillMaxHeight()) {
                    when {
                        dm != null -> DmScreen(dm!!) { dm = null }
                        group != null -> if (Core.groups[group!!]?.optString("type") == "audio") AudioRoom(group!!) { group = null } else GroupScreen(group!!, { group = null }) { group = it }
                        tab == 0 -> GroupsTab { group = it }
                        tab == 1 -> PostsTab { dm = it }
                        tab == 2 -> InboxTab { dm = it }
                        tab == 3 -> when (extra) {
                            "media" -> AudioTab({ group = it }) { extra = null }
                            "calls" -> CallsScreen { extra = null }
                            "friends" -> FriendsTab({ dm = it }) { extra = null }
                            else -> ExtrasTab { extra = it }
                        }
                        else -> MeTab()
                    }
                }
            }
        }
        Mesh.call?.let { CallOverlay(it) }        // ringing / running call covers the window
        Core.toast?.let { t ->
            LaunchedEffect(t) { delay(3500); if (Core.toast == t) Core.toast = null }
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.BottomCenter) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 6.dp) {
                    Text(t, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.inverseOnSurface)
                }
            }
        }
    }
}
@Composable fun NameScreen(ok: (String) -> Unit) {
    var t by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource("logo.png"), null, Modifier.size(104.dp)); Spacer(Modifier.height(20.dp))
        Text("Welcome to Network", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Connect with people on your Wi-Fi, no internet needed.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))
        OutlinedTextField(t, { t = it }, Modifier.width(360.dp), label = { Text("Display name") }, singleLine = true, shape = RoundedCornerShape(16.dp))
        Spacer(Modifier.height(20.dp))
        Button({ if (t.isNotBlank()) ok(t.trim()) }, Modifier.width(360.dp).height(52.dp), enabled = t.isNotBlank()) { Text("Continue") }
    }
}

// ---------------------------------------------------------------- groups
@Composable fun GroupRow(g: JSONObject, sub: Boolean, open: (String) -> Unit) {
    rv(); val id = g.getString("id"); val j = id in Core.joined
    val mem = g.getJSONObject("members"); val by = mem.optString(g.getString("by"), "?")
    Panel(Modifier.fillMaxWidth().padding(start = if (sub) 28.dp else 0.dp).padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().clickable(enabled = j) { open(id) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(g.getString("name"), if (sub) 38.dp else 46.dp); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(g.getString("name"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                Text("${mem.length()} members · by $by", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (j) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) else FilledTonalButton({ Core.join(id) }) { Text("Join") }
        }
    }
}
@Composable fun GroupsTab(open: (String) -> Unit) {
    val v = Core.ver; var dlg by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Header("Groups", Core.status) { NearbyChip(); Spacer(Modifier.width(8.dp)) }
            if (Core.groups.isEmpty()) Empty(Icons.Filled.Groups, "No groups yet", "Create the first one, or wait for people on your network. Groups appear here automatically.")
            val tops = Core.groups.values.filter { it.getString("parent").isEmpty() && it.optString("type") != "audio" }
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp)) {
                val _lv = Core.ver
                tops.forEach { g ->
                    item(g.getString("id")) { GroupRow(g, false, open) }
                    Core.groups.values.filter { it.getString("parent") == g.getString("id") }.forEach { s -> item(s.getString("id")) { GroupRow(s, true, open) } }
                }
            }
        }
        ExtendedFloatingActionButton(onClick = { dlg = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp), icon = { Icon(Icons.Filled.Add, null) }, text = { Text("New group") })
    }
    if (dlg) Ask("Group name", { Core.createGroup(it, null) }, { dlg = false })
}
@Composable fun GroupScreen(gid: String, back: () -> Unit, open: (String) -> Unit) {
    val v = Core.ver; var t by remember { mutableIntStateOf(0) }; var dlg by remember { mutableStateOf(false) }
    val g = Core.groups[gid] ?: return
    val isSub = g.getString("parent").isNotEmpty(); val mem = Core.members(gid)
    val pend = Core.pendingOffers.values.count { it.optString("g") == gid }
    Column(Modifier.fillMaxSize()) {
        Header(g.getString("name"), "${mem.size} members · ${mem.keys.count { it != Core.myId && Core.near(it) }} connected", back)
        TabRow(t, containerColor = Color.Transparent) { listOf("Chat", "Files", "Members", "Settings").forEachIndexed { i, s -> Tab(t == i, { t = i }, text = { Text(if (i == 1 && pend > 0) "$s ($pend)" else s) }) } }
        when (t) {
            0 -> { ChatList(Core.groupThread(gid), Modifier.weight(1f), true); InputBar("Message the group") { Core.sendGroupMsg(gid, it) } }
            1 -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp)) {
                val _lv = Core.ver
                item { FilledTonalButton({ pickFile()?.let { f -> Core.shareToGroup(gid, f) { Core.say(it) } } }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.AttachFile, null); Spacer(Modifier.width(8.dp)); Text("Share a file with this group") } }
                items(Core.pendingOffers.values.filter { it.optString("g") == gid }.toList()) { OfferRow(it) }
                item { Transfers() }
                val files = Core.gfiles.filter { it.getString("g") == gid }
                if (files.isEmpty()) item { Empty(Icons.Filled.FolderOpen, "No files yet", "Files shared in this group show up here. Members who are away get them when they connect.") }
                items(files) { FileRow(it) }
            }
            3 -> GroupSettings(gid, back)
            else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp)) {
                val _lv = Core.ver
                items(mem.entries.toList()) { (id, n) ->
                    rv()
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(n, 42.dp, Core.near(id)); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (id == Core.myId) "$n (you)" else n, fontWeight = FontWeight.SemiBold)
                            Text(if (Core.near(id)) "Connected" else "Away", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (id != Core.myId && !Core.friends.containsKey(id)) IconButton({ Core.addFriend(id, n) }) { Icon(Icons.Filled.PersonAdd, "Add friend") }
                        if (id != Core.myId && Core.near(id)) IconButton({ Core.shareHistory(id) }) { Icon(Icons.Filled.History, "Share my history") }
                    }
                }
                if (!isSub) {
                    item { Section("Subgroups") }
                    item { OutlinedButton({ dlg = true }, Modifier.fillMaxWidth()) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text("Create subgroup") } }
                    items(Core.groups.values.filter { it.getString("parent") == gid }.toList()) { GroupRow(it, false, open) }
                }
            }
        }
    }
    if (dlg) Ask("Subgroup name", { Core.createGroup(it, gid) }, { dlg = false })
}

// ---------------------------------------------------------------- posts, friends, inbox
@Composable fun PostsTab(dm: (String) -> Unit) {
    val v = Core.ver; var cf by remember { mutableStateOf<String?>(null) }; var draft by remember { mutableStateOf("") }; val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Header("Posts", "Public updates from people on your network")
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            val _lv = Core.ver
            item {
                Panel(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), placeholder = { Text("What's happening?") }, shape = RoundedCornerShape(14.dp), minLines = 2)
                        Button({ if (draft.isNotBlank()) { Core.post(draft.trim()); draft = "" } }, Modifier.align(Alignment.End).padding(top = 8.dp), enabled = draft.isNotBlank()) { Text("Post") }
                    }
                }
            }
            if (Core.posts.isEmpty()) item { Empty(Icons.AutoMirrored.Filled.Article, "No posts yet", "Posts from people you meet collect here, even after they leave.") }
            items(Core.posts.values.sortedByDescending { it.getLong("t") }, key = { it.getString("id") }) { p ->
                rv(); val by = p.getString("by"); val near = Core.near(by); val liked = Core.liked(p); val lc = Core.likeCount(p)
                Panel(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Avatar(p.getString("byName"), 40.dp, near); Spacer(Modifier.width(10.dp))
                            Column { Text(p.getString("byName"), fontWeight = FontWeight.Bold)
                                Text("${ago(p.getLong("t"))} · ${if (near) "connected" else "not connected"}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
                        }
                        Text(p.getString("text"), Modifier.padding(top = 10.dp, bottom = 6.dp), style = MaterialTheme.typography.bodyLarge)
                        val comments = p.getJSONArray("comments").objs()
                        if (comments.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(cs.surfaceVariant).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            comments.forEach { c -> Text(buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(c.getString("name") + "  ") }; append(c.getString("text")) }) }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton({ Core.toggleLike(p.getString("id")) }) { Icon(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "Like", tint = if (liked) Color(0xFFE11D48) else cs.onSurfaceVariant) }
                            if (lc > 0) Text("$lc", fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.weight(1f))
                            if (by != Core.myId) {
                                if (near) IconButton({ cf = p.getString("id") }) { Icon(Icons.Filled.ChatBubbleOutline, "Comment", tint = cs.onSurfaceVariant) }
                                IconButton({ dm(by) }) { Icon(if (near) Icons.AutoMirrored.Filled.Send else Icons.Filled.Schedule, if (near) "Message" else "Schedule message", tint = cs.onSurfaceVariant) }
                                if (!Core.friends.containsKey(by)) IconButton({ Core.addFriend(by, p.getString("byName")) }) { Icon(Icons.Filled.PersonAdd, "Add friend", tint = cs.onSurfaceVariant) }
                            }
                        }
                        if (lc > 0) Text("Liked by ${Core.likers(p)}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }
    cf?.let { id -> Ask("Add a comment", { Core.comment(id, it) }, { cf = null }) }
}
@Composable fun PersonRow(id: String, name: String, sub: String, onClick: (() -> Unit)?, trailing: @Composable RowScope.() -> Unit = {}) {
    rv()
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable { onClick() } else Modifier).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(name, 46.dp, Core.near(id)); Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        trailing()
    }
}
@Composable fun FriendsTab(open: (String) -> Unit, back: (() -> Unit)? = null) {
    val v = Core.ver
    val nearby = Core.peers.values.map { it.substringBefore('|') to it.substringAfter('|') }.filter { !Core.friends.containsKey(it.first) }
    Column(Modifier.fillMaxSize()) {
        Header("Friends", "${Core.friends.keys.count { Core.near(it) }} connected", back) { NearbyChip(); Spacer(Modifier.width(8.dp)) }
        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp)) {
            val _lv = Core.ver
            if (Core.friends.isEmpty()) item { Empty(Icons.Filled.People, "No friends yet", "Add people from the list below, a group or a post. You'll get a notification when they connect.") }
            items(Core.friends.entries.toList()) { (id, n) ->
                PersonRow(id, n, if (Core.near(id)) "Connected" else if (Mesh.canReach(id)) "Reachable through others" else "Away", { open(id) }) {
                    CallButton(id, n)
                    IconButton({ open(id) }) { Icon(Icons.AutoMirrored.Filled.Send, "Message") }
                    IconButton({ Core.removeFriend(id) }) { Icon(Icons.Filled.Close, "Remove") }
                }
            }
            if (nearby.isNotEmpty()) item { Section("Connected people") }
            items(nearby) { (id, n) -> PersonRow(id, n, "Connected", null) { FilledTonalButton({ Core.addFriend(id, n) }) { Text("Add") } } }
        }
    }
}
@Composable fun InboxTab(open: (String) -> Unit) {
    val v = Core.ver; val users = Core.knownUsers()
    val threads = users.entries.filter { Core.dmThread(it.key).isNotEmpty() }.sortedByDescending { Core.dmThread(it.key).last().getLong("t") }
    val others = users.entries.filter { Core.dmThread(it.key).isEmpty() }
    Column(Modifier.fillMaxSize()) {
        Header("Inbox", "Private messages and shared histories")
        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp)) {
            val _lv = Core.ver
            items(Core.incoming.toList()) { h ->
                Panel(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Text("${h.getString("from")} shared their history", fontWeight = FontWeight.Bold)
                        Text("${h.getJSONArray("entries").length()} entries. Accepting adds them to yours, in time order.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.padding(top = 6.dp)) { Button({ Core.acceptHistory(h.getString("id")) }) { Text("Accept") }; Spacer(Modifier.width(8.dp)); OutlinedButton({ Core.rejectHistory(h.getString("id")) }) { Text("Reject") } }
                    }
                }
            }
            if (threads.isEmpty() && others.isEmpty() && Core.incoming.isEmpty()) item { Empty(Icons.Filled.Mail, "Nothing here yet", "Message someone from their post, a group or the Friends tab.") }
            items(threads) { (id, n) -> val last = Core.dmThread(id).last()
                PersonRow(id, n, last.getString("text"), { open(id) }) { Text(ago(last.getLong("t")), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            if (others.isNotEmpty()) item { Section("Start a chat") }
            items(others) { (id, n) -> PersonRow(id, n, if (Core.near(id)) "Connected" else "Away", { open(id) }) }
        }
    }
}
@Composable fun DmScreen(uid: String, back: () -> Unit) {
    val v = Core.ver; val near = Core.near(uid); val n = Core.knownUsers()[uid] ?: "Unknown"
    Column(Modifier.fillMaxSize()) {
        Header(n, if (near) "Connected" else if (Mesh.canReach(uid)) "Reachable through others" else "Away", back) { CallButton(uid, n); Avatar(n, 38.dp, near); Spacer(Modifier.width(8.dp)) }
        if (!near) Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Schedule, null, tint = MaterialTheme.colorScheme.onSecondaryContainer); Spacer(Modifier.width(8.dp))
                Text("Not connected. Messages are saved and delivered when they're back.", color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.bodySmall)
            }
        }
        ChatList(Core.dmThread(uid), Modifier.weight(1f), false)
        InputBar(if (near) "Message" else "Schedule a message") { Core.sendDm(uid, it) }
    }
}

// ---------------------------------------------------------------- me
@Composable fun MeTab() {
    val v = Core.ver; val cs = MaterialTheme.colorScheme; val clip = LocalClipboardManager.current
    var qrLink by remember { mutableStateOf<String?>(null) }; var del by remember { mutableStateOf(false) }; var ipDlg by remember { mutableStateOf(false) }; var logDlg by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    val addrs = remember { myAddresses() }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(2000); tick++ } }
    val diag = remember(tick) { Lan.diag() + "\n" + Bt.diag() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        val _lv = Core.ver
        item {
            rv()
            Panel(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(Core.myName, 60.dp); Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) { Text(Core.myName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text("ID ${Core.myId}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
                }
            }
            Section("Connection")
            Panel(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text(Core.status, fontWeight = FontWeight.SemiBold)
                    Text("Phones and PCs on the same Wi-Fi, hotspot or cable connect automatically. If this PC doesn't show up on a phone, enter this address there: ${addrs.joinToString(", ").ifEmpty { "no network found" }}",
                        Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Text(diag, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall, color = cs.secondary)
                    if (isWindows()) OutlinedButton({ fixFirewall() }, Modifier.padding(top = 8.dp)) { Icon(Icons.Filled.Security, null); Spacer(Modifier.width(8.dp)); Text("Allow Network through Windows Firewall") }
                    OutlinedButton({ ipDlg = true }, Modifier.padding(top = 8.dp)) { Icon(Icons.Filled.Computer, null); Spacer(Modifier.width(8.dp)); Text("Connect to a device by address") }
                    OutlinedButton({ logDlg = true }, Modifier.padding(top = 6.dp)) { Icon(Icons.Filled.BugReport, null); Spacer(Modifier.width(8.dp)); Text("Connection log") }
                }
            }
            Section("Share files")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({ pickFiles().takeIf { it.isNotEmpty() }?.let { fs -> Core.shareWithNetwork(fs) { s -> if (s.isEmpty()) Core.say("Couldn't read those files") else qrLink = s } } }) { Icon(Icons.Filled.QrCode2, null); Spacer(Modifier.width(6.dp)); Text("Share files with Network") }
            }
            Text("Get a file someone shared with the Network: paste the link shown under their QR code.", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(link, { link = it }, Modifier.weight(1f), placeholder = { Text("network://…") }, singleLine = true, shape = RoundedCornerShape(14.dp)); Spacer(Modifier.width(8.dp))
                FilledTonalButton({ Core.say(Core.collect(link)); link = "" }, enabled = link.isNotBlank()) { Text("Get file") }
            }
            Transfers()
            if (Core.qrShares.isNotEmpty()) Section("Shared with Network")
            Core.qrSets().forEach { set ->
                val first = set.first().getString("fid")
                Panel(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (set.size == 1) set[0].getString("name") else "${set.size} files", maxLines = 1, fontWeight = FontWeight.SemiBold)
                            if (set.size > 1) Text(set.joinToString(", ") { it.getString("name") }, maxLines = 1, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        IconButton({ qrLink = Core.qrText(first) }) { Icon(Icons.Filled.QrCode2, "Show QR") }
                        IconButton({ Core.stopQrSet(first) }) { Icon(Icons.Filled.Close, "Stop sharing") }
                    }
                }
            }
            Section("History")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ pickFile("network-history.json")?.let { runCatching { it.writeText(Core.historyJson()); Core.say("History saved") } } }) { Icon(Icons.Filled.Save, null); Spacer(Modifier.width(4.dp)); Text("Save") }
                OutlinedButton({ pickFile()?.let { try { Core.loadHistory(it.readText()); Core.say("History loaded") } catch (_: Exception) { Core.say("Invalid history file") } } }) { Icon(Icons.Filled.FolderOpen, null); Spacer(Modifier.width(4.dp)); Text("Load") }
                OutlinedButton({ del = true }) { Icon(Icons.Filled.DeleteOutline, null); Spacer(Modifier.width(4.dp)); Text("Clear") }
            }
            Spacer(Modifier.height(8.dp))
            if (Core.history.isEmpty()) Empty(Icons.Filled.History, "No history", "Your activity on Network will be recorded here.")
        }
        items(Core.sortedHistory().asReversed(), key = { it.getString("id") }) {
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                Text(fmt(it.getLong("t")), Modifier.width(110.dp), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                Text(it.getString("text"), style = MaterialTheme.typography.bodyMedium)
            }
            HorizontalDivider(color = cs.outlineVariant)
        }
        if (Core.received.isNotEmpty()) item { Section("Received files · saved in ${Core.pubRoot.absolutePath}") }
        items(Core.received.toList()) { FileRow(it) }
    }
    if (logDlg) LogDialog { logDlg = false }
    if (ipDlg) Ask("Address of the phone or PC, e.g. 192.168.1.20", { Core.connectIp(it); Core.say("Connecting…") }, { ipDlg = false })
    if (del) AlertDialog(onDismissRequest = { del = false }, title = { Text("Clear history?") }, text = { Text("This removes your activity history from this PC. Save it first if you want a copy.") },
        confirmButton = { TextButton({ Core.clearHistory(); del = false }) { Text("Clear") } }, dismissButton = { TextButton({ del = false }) { Text("Cancel") } })
    qrLink?.let { l ->
        AlertDialog(onDismissRequest = { qrLink = null }, confirmButton = { TextButton({ qrLink = null }) { Text("Done") } },
            dismissButton = { TextButton({ clip.setText(AnnotatedString(l)); Core.say("Link copied") }) { Text("Copy link") } },
            title = { val n = l.substringAfterLast('/').split(',').size; Text(if (n > 1) "Share $n files" else "Share with Network") },
            text = { Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(qr(l), "QR code", Modifier.size(260.dp).clip(RoundedCornerShape(12.dp)))
                Text("Phones scan this from Me → Scan QR. Other PCs paste the link under 'Get file'. One code gets every file. Keep this app running until they have them.", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall)
                Text(l, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            } })
    }
}

// ---------------------------------------------------------------- audio rooms
@Composable fun AudioTab(open: (String) -> Unit, back: (() -> Unit)? = null) {
    val v = Core.ver; var dlg by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Header("Media group", "Play one audio file on every device at the same moment", back)
            val rooms = Core.groups.values.filter { it.optString("type") == "audio" }
            if (rooms.isEmpty()) Empty(Icons.Filled.MusicNote, "No media groups yet", "Create one, or wait for one to appear from people nearby.")
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp)) {
                val _lv = Core.ver
                items(rooms, key = { it.getString("id") }) { GroupRow(it, false, open) }
            }
        }
        ExtendedFloatingActionButton(onClick = { dlg = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            icon = { Icon(Icons.Filled.Add, null) }, text = { Text("New media group") })
    }
    if (dlg) Ask("Media group name", { Core.createGroup(it, null, "audio") }, { dlg = false })
}

@Composable fun AudioRoom(gid: String, back: () -> Unit) {
    val v = Core.ver; val cs = MaterialTheme.colorScheme
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(250); tick++ } }
    var here by remember { mutableStateOf(true) }
    var low by remember { mutableStateOf(false) }
    var leaveDlg by remember { mutableStateOf(false) }

    val g = Core.groups[gid] ?: return
    val others = Core.presentOthers(gid)
    val cur = Core.aus.values.lastOrNull { it.optString("g") == gid }
    Column(Modifier.fillMaxSize()) {
        Header(g.getString("name"), "${others.size + 1} here now", back)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp)) {
            val _lv = Core.ver
            item {
                Panel(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("People here", fontWeight = FontWeight.Bold)
                        Text((listOf("You") + others.values).joinToString(", "), Modifier.padding(top = 4.dp), color = cs.onSurfaceVariant)
                        if (!Core.joined.contains(gid)) Text("Join this media group first.", Modifier.padding(top = 4.dp), color = cs.error)
                    }
                }
                Button({ pickFile()?.let { f -> Core.audioStart(gid, f, here, low) { Core.say(it) } } }, Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp), enabled = Core.joined.contains(gid)) {
                    Icon(Icons.Filled.MusicNote, null); Spacer(Modifier.width(8.dp)); Text("Choose audio & play for everyone")
                }

                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Switch(here, { here = it }); Spacer(Modifier.width(10.dp)); Text("Also play on this device")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(low, { low = it }); Spacer(Modifier.width(10.dp)); Text("Smaller & faster (mono) for slow connections")
                }
                Text("The first part (10% or 1 MB) is sent to everyone first. When every device has it, a start time at least 15 seconds away is set, and the rest streams in while it plays.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            if (cur != null) item { AudioCard(cur, tick) }
            item { Transfers() }
            item {
                OutlinedButton({ leaveDlg = true }, Modifier.fillMaxWidth().padding(top = 20.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error)) {
                    Icon(Icons.AutoMirrored.Filled.ExitToApp, null); Spacer(Modifier.width(8.dp)); Text("Leave this media group")
                }
                if (leaveDlg) AlertDialog(onDismissRequest = { leaveDlg = false }, title = { Text("Leave this media group?") }, text = { Text("You can join again later.") },
                    confirmButton = { TextButton({ Core.leaveGroup(gid); leaveDlg = false; back() }) { Text("Leave") } }, dismissButton = { TextButton({ leaveDlg = false }) { Text("Cancel") } })
            }
        }
    }
}

@Composable fun AudioCard(au: JSONObject, tick: Int) {
    val cs = MaterialTheme.colorScheme; val fid = au.getString("fid"); val state = au.optString("state"); val mine = au.optBoolean("mine")
    val left = Core.startLocal(au) - System.currentTimeMillis()
    Panel(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (au.optBoolean("video")) Icons.Filled.Movie else Icons.Filled.GraphicEq, null, tint = cs.primary); Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(au.getString("name"), fontWeight = FontWeight.Bold, maxLines = 1)
                    Text((if (mine) "You started this" else "From ${au.optString("byName")}") + if (au.optBoolean("video")) " · video, audio only here" else "",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }

            Spacer(Modifier.height(12.dp))
            val heading = when {
                state == "error" -> au.optString("err", "Can't play this file")
                state == "stopped" -> "Stopped"
                state == "done" -> "Finished"
                state == "preparing" -> "Preparing the audio…"
                state == "sending" -> "Sending the first part…"
                state == "receiving" -> "Receiving the first part… ${au.optInt("pct")}%"
                state == "ready" -> "Ready. Waiting for the start"
                state == "scheduled" && left > 0 -> "Starts in ${(left + 999) / 1000} s"
                state == "scheduled" && mine && !au.optBoolean("here", true) -> "Playing on the other devices"
                else -> "Playing"
            }
            Text(heading, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = if (state == "error") cs.error else cs.primary)
            if (mine && state == "sending") {
                val targets = Core.auTargets[fid].orEmpty(); val acks = Core.auAcks[fid].orEmpty()
                val ready = targets.keys.count { it in acks }
                Text("$ready of ${targets.size} devices have the first part", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(progress = { if (targets.isEmpty()) 0f else ready / targets.size.toFloat() }, Modifier.fillMaxWidth().padding(vertical = 8.dp))
                targets.forEach { (id, n) ->
                    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (id in acks) Icons.Filled.CheckCircle else Icons.Filled.HourglassEmpty, null, Modifier.size(18.dp), tint = if (id in acks) Color(0xFF22C55E) else cs.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp)); Text(n); Spacer(Modifier.weight(1f))
                        Text(if (id in acks) "has it" else "receiving…", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                    }
                }
                Row(Modifier.padding(top = 10.dp)) {
                    Button({ Core.audioGoNow(fid) }, enabled = acks.isNotEmpty()) { Text("Start with ready devices") }
                    Spacer(Modifier.width(8.dp)); TextButton({ Core.audioStopAll(fid) }) { Text("Cancel") }
                }
            }
            if (mine && (state == "scheduled" || state == "playing") && au.optInt("sentPct", 100) < 100)
                Text("Streaming the rest to the others: ${au.optInt("sentPct")}%", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            if (!mine && (state == "ready" || state == "scheduled" || state == "playing") && au.optInt("pct") < 100)
                Text("Buffered: ${au.optInt("pct")}%", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            if (state == "scheduled" || state == "playing")
                OutlinedButton({ Core.audioStopAll(fid) }, Modifier.padding(top = 12.dp)) { Icon(Icons.Filled.Stop, null); Spacer(Modifier.width(8.dp)); Text("Stop for everyone") }
            if (!mine && (state == "ready" || state == "scheduled"))
                Text(Core.syncInfo(au.optString("by")), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
    }
}

// ---------------------------------------------------------------- group settings, offers, history, log
@Composable fun HistCard(m: JSONObject) {
    rv(); val cs = MaterialTheme.colorScheme; val hid = m.getString("hid"); val mine = m.getString("from") == Core.myId; val st = Core.histState[hid]
    Panel(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.History, null, tint = cs.primary); Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(if (mine) "You shared the group's history" else "${m.optString("fromName")} shared the group's history", fontWeight = FontWeight.SemiBold)
                Text("${m.optInt("count")} messages · ${ago(m.getLong("t"))}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            if (!mine) when (st) {
                "done" -> Text("Received", color = cs.secondary, style = MaterialTheme.typography.labelMedium)
                "receiving" -> Text("Receiving…", style = MaterialTheme.typography.labelMedium)
                else -> Button({ Core.acceptGroupHistory(hid) }) { Text("Accept") }
            }
        }
    }
}

@Composable fun OfferRow(o: JSONObject) {
    rv(); val cs = MaterialTheme.colorScheme
    Panel(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("${o.optString("byName")} wants to share a file", style = MaterialTheme.typography.labelMedium, color = cs.primary)
            Text(o.optString("name"), fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(sizeText(o.optLong("size")), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Row(Modifier.padding(top = 6.dp)) {
                Button({ Core.acceptOffer(o.getString("fid")) }) { Text("Accept") }; Spacer(Modifier.width(8.dp))
                OutlinedButton({ Core.declineOffer(o.getString("fid")) }) { Text("Decline") }
            }
        }
    }
}

@Composable fun GroupSettings(gid: String, back: () -> Unit) {
    rv(); 
    var leave by remember { mutableStateOf(false) }; val cs = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        val _lv = Core.ver
        item {
            rv()
            Panel(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Accept incoming files automatically", fontWeight = FontWeight.SemiBold)
                        Text("Off: you choose Accept or Decline for every file shared in this group.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    Switch(Core.autoAccept.contains(gid), { Core.setAutoAccept(gid, it) })
                }
            }
            Button({ val msg = Core.shareGroupHistory(gid); Core.say(msg) }, Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Icon(Icons.Filled.History, null); Spacer(Modifier.width(8.dp)); Text("Share this group's history")
            }
            Text("Members who accept receive the chat history you have for this group, added to their own.", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            OutlinedButton({ leave = true }, Modifier.fillMaxWidth().padding(top = 24.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error)) {
                Icon(Icons.AutoMirrored.Filled.ExitToApp, null); Spacer(Modifier.width(8.dp)); Text("Leave group")
            }
        }
    }
    if (leave) AlertDialog(onDismissRequest = { leave = false }, title = { Text("Leave this group?") },
        text = { Text("You'll stop receiving its messages and files, and your subgroups here too. You can join again later.") },
        confirmButton = { TextButton({ Core.leaveGroup(gid); leave = false; back() }) { Text("Leave") } }, dismissButton = { TextButton({ leave = false }) { Text("Cancel") } })
}

@Composable fun LogDialog(onDismiss: () -> Unit) {
    val clip = LocalClipboardManager.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    val txt = remember(tick) { "" + Lan.diag() + "\n" + Bt.diag() + "\n" + Bt.nearbyText() + "\nReachable through the mesh: ${Mesh.reachable().size}\n\n" + NLog.text() }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Connection log") },
        confirmButton = { TextButton(onDismiss) { Text("Close") } }, dismissButton = { TextButton({ clip.setText(AnnotatedString(txt)) }) { Text("Copy") } },
        text = { Box(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) { Text(txt, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace) } })
}

// ---------------------------------------------------------------- extras and calls
@Composable fun ExtrasTab(open: (String) -> Unit) {
    val v = Core.ver; val cs = MaterialTheme.colorScheme
    val reach = Mesh.reachable().size
    val entries = listOf(
        Triple("media", "Media group", "Play audio on everyone's device at the same moment") to Icons.Filled.MusicNote,
        Triple("calls", "Calls", if (reach > 0) "$reach ${if (reach == 1) "person" else "people"} you can call right now" else "Talk to anyone connected, even through other people") to Icons.Filled.Call,
        Triple("friends", "Friends", "${Core.friends.size} friend${if (Core.friends.size == 1) "" else "s"} · ${Core.friends.keys.count { Core.near(it) }} connected") to Icons.Filled.People)
    Column(Modifier.fillMaxSize()) {
        Header("Extras", "More things you can do with Network")
        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
            items(entries, key = { it.first.first }) { (t, ic) ->
                val (key, title, sub) = t
                Panel(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { open(key) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(46.dp).clip(CircleShape).background(cs.primaryContainer), contentAlignment = Alignment.Center) { Icon(ic, null, tint = cs.onPrimaryContainer) }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable fun CallButton(id: String, name: String) {
    rv()
    IconButton({ val m = Mesh.startCall(id, name); if (m.isNotEmpty()) Core.say(m) }, enabled = Mesh.canReach(id)) { Icon(Icons.Filled.Call, "Call $name") }
}

@Composable fun CallsScreen(back: () -> Unit) {
    val v = Core.ver; val cs = MaterialTheme.colorScheme
    val people = Mesh.reachable()
    Column(Modifier.fillMaxSize()) {
        Header("Calls", "Talk to anyone connected, even through other people", back)
        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
            item {
                Panel(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Make calls ring", fontWeight = FontWeight.SemiBold)
                            Text(if (Mesh.ringIncoming) "Incoming calls ring and wait for you to answer." else "Incoming calls connect straight away, without ringing.",
                                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        Switch(Mesh.ringIncoming, { Mesh.setRing(it) })
                    }
                }
                Section("Reachable now")
            }
            if (people.isEmpty()) item { Empty(Icons.Filled.Call, "Nobody reachable", "People appear here when they're connected to this PC, or to someone who is.") }
            items(people.entries.toList(), key = { it.key }) { (id, p) ->
                val (name, hops) = p
                PersonRow(id, name, if (hops <= 1) "Connected directly" else "Through ${hops - 1} other device${if (hops > 2) "s" else ""}", null) { CallButton(id, name) }
            }
        }
    }
}

@Composable fun CallOverlay(c: Mesh.Call) {
    rv(); val cs = MaterialTheme.colorScheme
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(c.state) { while (true) { delay(1000); tick++ } }
    val secs = if (c.startedAt > 0) (System.currentTimeMillis() - c.startedAt) / 1000 else 0
    val hops = Mesh.reachable()[c.peer]?.second ?: 0
    val red = Color(0xFFDC2626); val green = Color(0xFF16A34A)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).clickable(enabled = false) {}, contentAlignment = Alignment.Center) {
        Surface(Modifier.width(380.dp), shape = MaterialTheme.shapes.large, color = cs.primaryContainer, shadowElevation = 12.dp) {
            Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(c.peerName, 96.dp); Spacer(Modifier.height(14.dp))
                Text(c.peerName, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = cs.onPrimaryContainer)
                Text(when (c.state) {
                    "calling" -> "Calling…"; "ringing" -> "Ringing…"; "incoming" -> "Incoming call"
                    "active" -> "%d:%02d".format(secs / 60, secs % 60) + if (c.autoAnswered) " · answered automatically" else ""
                    else -> c.reason
                }, Modifier.padding(top = 4.dp), color = cs.onPrimaryContainer)
                if (hops > 1 && c.state != "ended") Text("Through ${hops - 1} other device${if (hops > 2) "s" else ""}", style = MaterialTheme.typography.bodySmall, color = cs.onPrimaryContainer)
                if (c.state == "active" && !c.micOk) Text("No microphone found, so they can't hear you", Modifier.padding(top = 6.dp), color = cs.error)
                Spacer(Modifier.height(22.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (c.state) {
                        "incoming" -> {
                            Button({ Mesh.decline() }, colors = ButtonDefaults.buttonColors(containerColor = red)) { Icon(Icons.Filled.CallEnd, null); Spacer(Modifier.width(6.dp)); Text("Decline") }
                            Button({ Mesh.answer() }, colors = ButtonDefaults.buttonColors(containerColor = green)) { Icon(Icons.Filled.Call, null); Spacer(Modifier.width(6.dp)); Text("Answer") }
                        }
                        "ended" -> {}
                        else -> {
                            if (c.state == "active") OutlinedButton({ Mesh.setMuted(!c.muted) }) { Icon(if (c.muted) Icons.Filled.MicOff else Icons.Filled.Mic, null); Spacer(Modifier.width(6.dp)); Text(if (c.muted) "Unmute" else "Mute") }
                            Button({ Mesh.hangUp() }, colors = ButtonDefaults.buttonColors(containerColor = red)) { Icon(Icons.Filled.CallEnd, null); Spacer(Modifier.width(6.dp)); Text(if (c.state == "active") "Hang up" else "Cancel") }
                        }
                    }
                }
            }
        }
    }
}
