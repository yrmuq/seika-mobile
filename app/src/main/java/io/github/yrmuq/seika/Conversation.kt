package io.github.yrmuq.seika

import android.Manifest.permission.*
import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import java.io.File
import java.time.*
import java.time.temporal.ChronoUnit
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.json.JSONArray
import org.jsoup.Jsoup

class Draft(val h: Hub, val a: Account, val chat: String) {
    var text by mutableStateOf("")
    var reply by mutableStateOf("")
    var edit by mutableStateOf("")
    var files by mutableStateOf(listOf<Obj>())
    var loaded by mutableStateOf(false)
    var busy by mutableStateOf(false)
    private var last = 0L
    private var write: Job? = null
    private val slot = "draft/$chat"

    private fun data() =
        json(
            "content" to text,
            "edit" to edit,
            "reply_to" to reply,
            "attachments" to JSONArray(files),
        )

    suspend fun load() {
        h.db.get(a.key, slot)?.let { set(Obj(it)) }
        loaded = true
    }

    fun set(obj: Obj) {
        text = obj.str("content")
        reply = obj.str("reply_to")
        edit = obj.str("edit")
        files = obj.items("attachments")
    }

    fun change(value: String) {
        val action = if (value.length < text.length) "erasing" else "typing"
        text = value
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - last > 900 || value.isEmpty()) {
            last = now
            h.scope.launch {
                runCatching {
                    a.post(
                        "chats/$chat/typing",
                        json("action" to if (value.isEmpty()) "idle" else action),
                    )
                }
            }
        }
        save()
    }

    fun save() {
        val obj = data().toString()
        write?.cancel()
        write = h.task { h.db.put(Local(a.key, slot, obj)) }
    }

    fun add(obj: Obj) {
        files = files + obj
        save()
    }

    fun remove(obj: Obj) {
        files = files - obj
        save()
        val path = obj.str("local")
        if (path.isNotBlank()) {
            h.listening.stop()
            File(path).delete()
        }
    }

    fun send() {
        if (busy || !loaded || (files.isEmpty() && text.isBlank())) return
        busy = true
        val body = data()
        h.task {
            try {
                write?.join()
                h.enqueue(a, chat, body)
                set(Obj())
                h.listening.stop()
            } finally {
                busy = false
            }
        }
    }
}

@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
fun Conversation(h: Hub, a: Account, id: String) {
    val s = h.config
    val chat = h.chat
    val mic = permission(RECORD_AUDIO)
    val d = remember { Draft(h, a, id) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var profile by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var q by remember { mutableStateOf("") }
    val slot = a.key + ".position." + id
    val messages = h.messages
    val filtered =
        remember(messages, q) {
            messages.asReversed().filter { it.str("content").contains(q, true) }
        }
    val pick =
        rememberLauncherForActivityResult(OpenMultipleDocuments()) { files ->
            h.task { for (file in files) d.add(h.attach(a, file)) }
        }
    LaunchedEffect(d) { d.load() }
    DisposableEffect(d) { onDispose { h.recorder.stop() } }
    if (profile && chat != null) {
        Profile(h, a, chat) { profile = false }
        return
    }
    BackHandler {
        if (search) {
            search = false
            q = ""
        } else h.open("")
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Tool(Icons.Default.KeyboardArrowLeft, "Back") { h.open("") }
        if (chat != null) {
            val title = chat.title(a.uid)
            val peer = chat.peer(a.uid)
            Row(
                Modifier.weight(1f).clickable { profile = true },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Avatar(
                    a,
                    if (chat.str("kind") == "group") chat
                    else peer ?: chat.items("bots").firstOrNull(),
                    title,
                    s.metric("header_avatar"),
                )
                Column {
                    Text(
                        title,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        fontSize = s.metric("chat_name").sp,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val status =
                        when (h.writing) {
                            "typing" -> t("Typing…")
                            "erasing" -> t("Erasing…")
                            else ->
                                if (chat.str("kind") == "group")
                                    chat.items("members").size.toString() + " " + t("members")
                                else if (peer?.optBoolean("online") == true) t("Online") else ""
                        }
                    if (status.isNotEmpty()) Text(status, fontSize = s.metric("preview").sp)
                }
            }
        } else Spacer(Modifier.weight(1f))
        Tool(Icons.Default.Search, "Search") {
            search = !search
            q = ""
        }
        if (chat != null && !chat.optBoolean("is_bot_dm") && h.calls.owner == null)
            FilledIconButton(
                {
                    mic {
                        val call = chat.str("active_call_id")
                        h.calls.begin(
                            a,
                            id,
                            if (call.isNotBlank()) Incoming(a, id, call, chat.title(a.uid))
                            else null,
                        )
                    }
                },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Green),
            ) {
                Icon(Icons.Default.Call, t("Call"), tint = Color.White)
            }
    }
    if (search) Form(q, "Search") { q = it }
    val ready = messages.isNotEmpty()
    val newest = messages.lastOrNull()?.id
    LaunchedEffect(newest) {
        if (!search && list.firstVisibleItemIndex <= 1 && s[slot].isBlank()) list.scrollToItem(0)
    }
    LaunchedEffect(ready, search) {
        if (!ready || search) return@LaunchedEffect
        val index = filtered.indexOfFirst { it.id == s[slot] }
        if (index > 0) list.scrollToItem(index)
        snapshotFlow { list.firstVisibleItemIndex to list.isScrollInProgress }
            .collect { (i, scroll) ->
                if (!scroll && list.layoutInfo.totalItemsCount > 0)
                    s[slot] = if (i == 0) "" else h.messages.asReversed().getOrNull(i)?.id.orEmpty()
            }
    }
    LaunchedEffect(h.visible, messages.lastOrNull()?.id, search) {
        if (h.visible && !search)
            snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String }
                .filterNotNull()
                .debounce(250)
                .collect { h.read(it) }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            LazyColumn(
                Modifier.fillMaxSize(),
                list,
                reverseLayout = true,
                contentPadding = PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered, key = { it.id }) { msg -> Bubble(h, a, msg, d) }
                if (messages.size >= 100)
                    item { TextButton({ h.sync(true) }) { Text(t("Earlier messages")) } }
            }
            val showLatest by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 0 } }
            if (showLatest)
                FilledIconButton(
                    { scope.launch { list.animateScrollToItem(0) } },
                    Modifier.align(Alignment.BottomCenter),
                ) {
                    Icon(Icons.Default.ArrowDownward, t("Latest"))
                }
        }
        val pending by
            remember(a.key, id) {
                    h.db.pending(a.key).map { rows ->
                        rows.mapNotNull { row ->
                            val data = Obj(row.value)
                            if (data.str("chat") != id) null else row to data
                        }
                    }
                }
                .collectAsState(emptyList())
        if (pending.isNotEmpty()) {
            val (row, body) = pending.first()
            val failed = body.has("failure")
            var cancel by remember(row.slot) { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        t("Message pending") + " · " + pending.size,
                        color = if (failed) Red else LocalContentColor.current,
                        fontSize = s.metric("time").sp,
                    )
                    Text(
                        body.str("content").ifBlank {
                            body.items("attachments").firstOrNull()?.str("filename").orEmpty()
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Tool(Icons.Default.Refresh, "Retry sending") { h.task { h.flush(a, retry = true) } }
                Tool(Icons.Default.Close, "Cancel") { cancel = true }
            }
            if (cancel) Confirm(t("Cancel sending"), { cancel = false }) { h.discard(a, row) }
        }
        if (d.loaded) {
            if (d.reply.isNotEmpty() || d.edit.isNotEmpty())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (d.edit.isNotEmpty()) t("Edit")
                        else
                            t("Reply") +
                                " · " +
                                messages.find { it.id == d.reply }?.str("content").orEmpty(),
                        Modifier.weight(1f),
                        maxLines = 1,
                    )
                    Tool(Icons.Default.Close, "Close") {
                        if (d.edit.isNotEmpty()) d.set(Obj()) else d.reply = ""
                        d.save()
                    }
                }
            if (d.files.isNotEmpty())
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    d.files.forEach { f ->
                        Box(Modifier.width(232.dp).padding(5.dp)) {
                            Media(h, a, f, true)
                            IconButton(
                                { d.remove(f) },
                                Modifier.align(Alignment.TopEnd)
                                    .background(Red, CircleShape)
                                    .size(28.dp),
                            ) {
                                Icon(Icons.Default.Close, t("Remove"), tint = Color.White)
                            }
                        }
                    }
                }
            Row(
                Modifier.fillMaxWidth().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tool(Icons.Default.AttachFile, "Attach") { pick.launch(arrayOf("*/*")) }
                val rec = h.recorder
                if (rec.recording) {
                    Tool(Icons.Default.Delete, "Cancel", Red) { rec.stop(true) }
                    Column(Modifier.weight(1f)) {
                        Text(
                            duration(rec.elapsed) + (if (rec.fixed) " 🔒" else " ↑  ←"),
                            color = Red,
                        )
                        LinearProgressIndicator({ rec.level.coerceIn(0f, 1f) })
                    }
                    if (rec.fixed) Tool(Icons.Default.Stop, "Stop") { rec.stop() }
                } else
                    OutlinedTextField(
                        d.text,
                        d::change,
                        Modifier.weight(1f),
                        enabled = !d.busy,
                        maxLines = 5,
                        shape = RoundedCornerShape(24.dp),
                        placeholder = { Text(t("Message")) },
                    )
                Box(
                    Modifier.size(52.dp).pointerInput(d) {
                        awaitEachGesture {
                            val start = awaitFirstDown()
                            start.consume()
                            val short = withTimeoutOrNull(350) { waitForUpOrCancellation() != null }
                            if (short == true) {
                                if (d.text.isBlank() && d.files.isEmpty()) mic {} else d.send()
                            }
                            if (short == null && !rec.recording && !d.busy) {
                                if (
                                    h.app.checkSelfPermission(RECORD_AUDIO) !=
                                        android.content.pm.PackageManager.PERMISSION_GRANTED
                                ) {
                                    mic {}
                                    return@awaitEachGesture
                                }
                                h.listening.stop()
                                rec.start(a, d::add)
                                var cancel = true
                                try {
                                    while (true) {
                                        val p =
                                            awaitPointerEvent().changes.firstOrNull {
                                                it.id == start.id
                                            } ?: break
                                        val offset = p.position - start.position
                                        p.consume()
                                        if (offset.x < -80.dp.toPx()) break
                                        if (offset.y < -72.dp.toPx()) {
                                            rec.fixed = true
                                            break
                                        }
                                        if (!p.pressed) {
                                            cancel = false
                                            break
                                        }
                                    }
                                } finally {
                                    if (!rec.fixed) rec.stop(cancel)
                                }
                            }
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (d.text.isBlank() && d.files.isEmpty()) Icons.Default.Mic
                        else Icons.Default.Send,
                        t("Send"),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
fun Bubble(h: Hub, a: Account, m: Obj, d: Draft) {
    val mine = m.str("sender_user_id") == a.uid
    val call = m.optJSONObject("call_history")
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var select by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val text = m.str("content")
    val time = runCatching { Instant.parse(m.str("created_at")) }.getOrDefault(Instant.EPOCH)
    val chat = h.chat
    val s = h.config
    val group = chat?.str("kind") == "group"
    val editable = mine && call == null && Instant.now().isBefore(time.plus(3, ChronoUnit.HOURS))
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            Modifier.fillMaxWidth(if (call != null) 1f else 0.85f)
                .wrapContentWidth(if (mine) Alignment.End else Alignment.Start)
                .combinedClickable(onClick = {}, onLongClick = { menu = true }),
            shape = RoundedCornerShape(18.dp),
            color =
                if (mine) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(12.dp, 8.dp)) {
                if (group && !mine) Text(m.str("sender_name"), fontWeight = FontWeight.Bold)
                m.optJSONObject("quote")?.let {
                    Text(
                        "│ " + it.str("name") + " · " + it.str("text"),
                        maxLines = 2,
                        fontStyle = FontStyle.Italic,
                    )
                }
                if (call != null) {
                    var extra by remember { mutableIntStateOf(0) }
                    if (call.optBoolean("active"))
                        LaunchedEffect(call) {
                            while (isActive) {
                                delay(1000)
                                extra++
                            }
                        }
                    Text(call.str("name") + " · " + callLabel(call))
                    val key = if (call.optBoolean("answered")) "talk_seconds" else "wait_seconds"
                    Text(duration(call.optInt(key) + extra))
                } else {
                    if (text.isNotBlank()) Formatted(h, text)
                    for (f in m.items("attachments")) Media(h, a, f, false)
                    for (b in m.items("buttons")) {
                        var ask by remember { mutableStateOf(false) }
                        fun act() {
                            h.task { a.post("messages/" + m.id + "/actions/" + Uri.encode(b.id)) }
                        }
                        OutlinedButton({
                            if (b.str("confirm").isNotBlank()) ask = true else act()
                        }) {
                            Text(b.str("label"))
                        }
                        if (ask) Confirm(b.str("confirm"), { ask = false }) { act() }
                    }
                }
                Row(
                    Modifier.align(Alignment.End),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (mine && call == null) {
                        val others =
                            chat?.items("members").orEmpty().filter { it.str("user_id") != a.uid }
                        val readers = others.filter { u ->
                            runCatching { !Instant.parse(u.str("last_read_at")).isBefore(time) }
                                .getOrDefault(false)
                        }
                        var show by remember { mutableStateOf(false) }
                        Text(
                            if (readers.isEmpty()) "–"
                            else if (group && readers.size == others.size) "✓✓" else "✓",
                            Modifier.clickable { show = !show },
                            fontSize = s.metric("time").sp,
                        )
                        DropdownMenu(show, { show = false }) {
                            Row { readers.forEach { Avatar(a, it, it.str("display_name"), 30) } }
                        }
                    }
                    if (m.str("edited_at").isNotBlank())
                        Text(t("edited"), fontSize = s.metric("time").sp)
                    Text(stamp(m.str("created_at")), fontSize = s.metric("time").sp)
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(t("Reply")) },
                        onClick = {
                            menu = false
                            d.reply = m.id
                            d.save()
                        },
                    )
                    if (text.isNotBlank()) {
                        DropdownMenuItem(
                            text = { Text(t("Copy")) },
                            onClick = {
                                menu = false
                                clipboard.setText(AnnotatedString(text))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(t("Select")) },
                            onClick = {
                                menu = false
                                select = true
                            },
                        )
                    }
                    if (editable)
                        DropdownMenuItem(
                            text = { Text(t("Edit")) },
                            onClick = {
                                menu = false
                                d.set(m)
                                d.edit = m.id
                                d.save()
                            },
                        )
                    if (mine && call == null)
                        DropdownMenuItem(
                            text = { Text(t("Delete")) },
                            onClick = {
                                menu = false
                                confirm = true
                            },
                        )
                }
            }
        }
    }
    if (confirm)
        Confirm(t("Delete for everyone"), { confirm = false }) {
            h.task {
                a.request("chats/" + d.chat + "/messages/" + m.id, "DELETE")
                h.sync()
                h.reload()
            }
        }
    if (select)
        Dialog({ select = false }) {
            Surface {
                SelectionContainer {
                    Text(text, Modifier.verticalScroll(rememberScrollState()).padding(16.dp))
                }
            }
        }
}

fun voice(f: Obj) = f.str("filename").let { it.startsWith("voice-") && it.endsWith(".ogg", true) }

@Composable
fun Media(h: Hub, a: Account, f: Obj, local: Boolean) {
    val name = f.str("filename")
    val image =
        name.substringAfterLast('.', "").lowercase() in
            listOf("png", "jpg", "jpeg", "webp", "gif", "avif", "heic")
    val play = h.listening
    suspend fun file() =
        if (local && f.str("local").isNotEmpty()) File(f.str("local")) else a.file(h.app, f.id)
    val save =
        rememberLauncherForActivityResult(CreateDocument("*/*")) { uri ->
            if (uri != null)
                h.task {
                    withContext(Dispatchers.IO) {
                        file().inputStream().use { input ->
                            h.app.contentResolver.openOutputStream(uri)!!.use { input.copyTo(it) }
                        }
                    }
                }
        }
    val size = android.text.format.Formatter.formatShortFileSize(h.app, f.optLong("size_bytes"))
    if (image) {
        val model by produceState<File?>(null, a, f) { value = runCatching { file() }.getOrNull() }
        Box {
            model?.let { Picture(it) }
            if (!local)
                Surface(
                    Modifier.align(Alignment.BottomEnd),
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Black.copy(alpha = .65f),
                    contentColor = Color.White,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(size, Modifier.padding(start = 8.dp))
                        Tool(Icons.Default.FileDownload, "Save") { save.launch(name) }
                    }
                }
            else if (model == null) Text(name)
        }
    } else if (voice(f)) {
        val active = play.playing == f.id.ifEmpty { f.str("local") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Tool(
                if (active && !play.paused) Icons.Default.Pause else Icons.Default.PlayArrow,
                "Play",
            ) {
                val rest =
                    if (local) emptyList()
                    else
                        h.messages
                            .flatMap { it.items("attachments") }
                            .filter(::voice)
                            .dropWhile { it.id != f.id }
                            .drop(1)
                play.play(a, f, rest)
            }
            Column(Modifier.weight(1f)) {
                if (active) Slider(play.progress, play::seek)
                Text(if (active) duration(play.seconds) else t("Voice message"))
            }
            if (active)
                TextButton({
                    h.config["speed"] =
                        when (h.config.number("speed", 10)) {
                            10 -> "15"
                            15 -> "20"
                            else -> "10"
                        }
                    play.speed()
                }) {
                    Text((h.config.number("speed", 10) / 10f).toString() + "×")
                }
            if (!local) Tool(Icons.Default.FileDownload, "Save") { save.launch(name) }
        }
    } else
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Icon(Icons.Default.InsertDriveFile, null)
                Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Column {
                Text(size)
                if (!local) Tool(Icons.Default.FileDownload, "Save") { save.launch(name) }
            }
        }
}

@Composable
fun Picture(model: Any) {
    var open by remember { mutableStateOf(false) }
    AsyncImage(
        model,
        null,
        Modifier.fillMaxWidth()
            .heightIn(min = 80.dp, max = 320.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable { open = true },
    )
    if (open)
        Dialog({ open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            var scale by remember { mutableFloatStateOf(1f) }
            var pos by remember { mutableStateOf(Offset.Zero) }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AsyncImage(
                    model,
                    null,
                    Modifier.fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = pos.x,
                            translationY = pos.y,
                        )
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 10f)
                                pos = if (scale == 1f) Offset.Zero else pos + pan
                            }
                        },
                    contentScale = ContentScale.Fit,
                )
                IconButton(
                    { open = false },
                    Modifier.align(Alignment.TopEnd).safeDrawingPadding(),
                ) {
                    Icon(Icons.Default.Close, t("Close"), tint = Color.White)
                }
            }
        }
}

private val md = Parser.builder().build()
private val html = HtmlRenderer.builder().build()
private val plain = Regex("""https?://[^\s<>()]+""", RegexOption.IGNORE_CASE)

fun youtube(host: String) =
    host.lowercase() in
        setOf("youtube.com", "youtu.be", "www.youtube.com", "m.youtube.com", "music.youtube.com")

fun web(raw: String) = runCatching {
    java.net.URI(raw).let {
        it.host != null && it.rawUserInfo == null && it.scheme in listOf("https", "http")
    }
}
    .getOrDefault(false)

fun preview(raw: String): String? {
    if (!web(raw)) return null
    val uri = java.net.URI(raw)
    if (!youtube(uri.host)) return null
    val id =
        if (
            uri.host == "youtu.be" ||
                uri.path.startsWith("/shorts/") ||
                uri.path.startsWith("/live/")
        )
            uri.path.substringAfterLast('/')
        else uri.query?.split('&')?.find { it.startsWith("v=") }?.drop(2)
    return id?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{11}")) }
        ?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
}

@Composable
fun Formatted(h: Hub, raw: String) {
    val tone = LocalContentColor.current
    val open = LocalUriHandler.current
    val (styled, images) =
        remember(raw, tone) {
            val doc = Jsoup.parseBodyFragment(html.render(md.parse(raw)))
            val urls = mutableListOf<String>()
            val pictures = mutableListOf<String>()
            val rich = buildAnnotatedString {
                fun link(url: String, title: String?) {
                    if (!web(url)) {
                        append(title ?: url)
                        return
                    }
                    urls.add(url)
                    val host = java.net.URI(url).host
                    val label = title ?: if (youtube(host)) "YouTube" else host
                    val style =
                        SpanStyle(
                            fontWeight = FontWeight.Bold,
                            textDecoration = TextDecoration.Underline,
                            background =
                                if (title == null) tone.copy(alpha = .12f) else Color.Transparent,
                        )
                    withLink(
                        LinkAnnotation.Clickable(url, TextLinkStyles(style)) {
                            runCatching { open.openUri(url) }
                        }
                    ) {
                        append(label)
                    }
                }
                fun show(node: org.jsoup.nodes.Node, depth: Int) {
                    if (depth > 32) return
                    if (node is org.jsoup.nodes.TextNode) {
                        val v = node.wholeText
                        var last = 0
                        plain.findAll(v).forEach { m ->
                            append(v.substring(last, m.range.first))
                            val url = m.value.trimEnd('.', ',', '!', ':', ';')
                            link(url, null)
                            last = m.range.first + url.length
                        }
                        append(v.substring(last))
                    } else if (node is org.jsoup.nodes.Element) {
                        val tag = node.normalName()
                        when (tag) {
                            "script",
                            "style",
                            "object",
                            "iframe",
                            "embed",
                            "video",
                            "audio",
                            "form" -> return
                            "a" -> {
                                link(node.attr("href"), node.text())
                                return
                            }
                            "img" -> {
                                val src = node.attr("src")
                                if (web(src) && src.startsWith("https://")) pictures.add(src)
                                return
                            }
                            "br" -> {
                                append("\n")
                                return
                            }
                            "li" -> append("• ")
                            "blockquote" -> append("│ ")
                        }
                        val style =
                            when (tag) {
                                "b",
                                "strong",
                                "h1",
                                "h2",
                                "h3",
                                "h4" -> SpanStyle(fontWeight = FontWeight.Bold)
                                "i",
                                "em" -> SpanStyle(fontStyle = FontStyle.Italic)
                                "u" -> SpanStyle(textDecoration = TextDecoration.Underline)
                                "s",
                                "del" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                                "code",
                                "pre" ->
                                    SpanStyle(
                                        fontFamily = FontFamily.Monospace,
                                        background = tone.copy(alpha = .1f),
                                    )
                                else -> SpanStyle()
                            }
                        withStyle(style) { node.childNodes().forEach { show(it, depth + 1) } }
                    }
                }
                show(doc.body(), 0)
            }
            urls.singleOrNull()?.let(::preview)?.let { pictures.add(it) }
            rich to pictures.take(8)
        }
    val single = plain.matches(raw)
    if (!single && styled.isNotBlank()) Text(styled, fontSize = h.config.metric("message").sp)
    images.forEach { url ->
        var load by remember(url) { mutableStateOf(false) }
        if (load || h.config.flag("external", true)) Picture(url)
        else TextButton({ load = true }) { Text(t("Load image")) }
    }
    if (single) Text(styled, fontSize = h.config.metric("message").sp)
}
