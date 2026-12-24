package io.github.yrmuq.seika

import android.Manifest.permission.*
import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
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
import org.json.JSONArray

class Draft(val h: Hub, val a: Account, val chat: String) {
    var text by mutableStateOf("")
    var reply by mutableStateOf("")
    var edit by mutableStateOf("")
    var files by mutableStateOf(listOf<Obj>())
    var shares by mutableStateOf(listOf<Obj>())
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
            "shares" to JSONArray(shares),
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
        shares = obj.items("shares")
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

    fun addShare(obj: Obj) {
        if (shares.none { it.str("kind") == obj.str("kind") && it.id == obj.id }) {
            shares = shares + obj
            save()
        }
    }

    fun removeShare(obj: Obj) {
        shares = shares - obj
        save()
    }

    fun send() {
        if (busy || !loaded || (files.isEmpty() && shares.isEmpty() && text.isBlank())) return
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
    var lastChat by remember(id) { mutableStateOf<Obj?>(null) }
    var lastMessages by remember(id) { mutableStateOf(emptyList<Obj>()) }
    val current = h.selected == id
    val chat = if (current) h.chat else lastChat
    val mic = permission(RECORD_AUDIO)
    val d = remember { Draft(h, a, id) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var profile by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var q by remember { mutableStateOf("") }
    val slot = a.key + ".position." + id
    val messages = if (current) h.messages else lastMessages
    if (current)
        SideEffect {
            lastChat = chat
            lastMessages = messages
        }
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
    Row(
        Modifier.fillMaxWidth().heightIn(min = s.metric("chat_header_height").dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Tool(Icons.Default.KeyboardArrowLeft, "Back") { h.open("") }
        if (chat != null) {
            val title = chat.title(a.uid)
            val peer = chat.peer(a.uid) ?: chat.items("bots").firstOrNull()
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
                                else if (chat.optBoolean("is_bot_dm")) t("Bot")
                                else if (peer?.optBoolean("online") == true) t("Online")
                                else seenStatus(peer, LocalToday.current)
                        }
                    if (status.isNotEmpty()) Text(status, fontSize = s.metric("status").sp)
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
    AnimatedVisibility(
        search,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        SearchPill(q, { q = it }) {
            search = false
            q = ""
        }
    }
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
                if (h.selected == id && !scroll && list.layoutInfo.totalItemsCount > 0)
                    s[slot] = if (i == 0) "" else h.messages.asReversed().getOrNull(i)?.id.orEmpty()
            }
    }
    LaunchedEffect(h.visible, messages.lastOrNull()?.id, search) {
        if (h.visible && !search)
            snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String }
                .filterNotNull()
                .debounce(250)
                .collect { if (h.selected == id) h.read(it) }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            LazyColumn(
                Modifier.fillMaxSize().stretchChatList(list, reverseLayout = true),
                list,
                overscrollEffect = null,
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
                    { scope.launch { list.smoothScrollToBottom() } },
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
                            body.items("attachments").firstOrNull()?.str("filename")
                                ?: body.items("shares").firstOrNull()?.str("name").orEmpty()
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
            if (d.files.isNotEmpty() || d.shares.isNotEmpty())
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    d.shares.forEach { card ->
                        Box(Modifier.padding(5.dp)) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Row(
                                    Modifier.padding(start = 10.dp, end = 34.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Avatar(a, card, card.str("name"), 30)
                                    Column {
                                        Text(card.str("name"), fontWeight = FontWeight.Medium, maxLines = 1)
                                        Text(
                                            t(if (card.str("kind") == "group") "Group" else "Bot"),
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            IconButton(
                                { d.removeShare(card) },
                                Modifier.align(Alignment.TopEnd)
                                    .background(Red, CircleShape)
                                    .size(24.dp),
                            ) {
                                Icon(Icons.Default.Close, t("Remove"), Modifier.size(14.dp), tint = Color.White)
                            }
                        }
                    }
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
            val shareGroups = remember(h.chats, a.uid) { shareableGroups(h.chats, a.uid) }
            val shareBots = h.ownBots
            var plusMenu by remember { mutableStateOf(false) }
            var pickShare by remember { mutableStateOf("") }
            if (pickShare.isNotEmpty()) {
                val isGroup = pickShare == "group"
                val choices = if (isGroup) shareGroups else shareBots
                AlertDialog(
                    onDismissRequest = { pickShare = "" },
                    title = { Text(t(if (isGroup) "Choose group" else "Choose bot")) },
                    text = {
                        Column(Modifier.heightIn(max = 360.dp).elasticScroll()) {
                            for (item in choices) {
                                val title = item.str("name").ifBlank { t("Group") }
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable {
                                            d.addShare(
                                                json(
                                                    "kind" to pickShare,
                                                    "id" to item.id,
                                                    "name" to title,
                                                    "username" to item.str("username"),
                                                    "avatar_url" to item.str("avatar_url"),
                                                )
                                            )
                                            pickShare = ""
                                        }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Avatar(a, item, title, 34)
                                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton({ pickShare = "" }) { Text(t("Cancel")) } },
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    Tool(Icons.Default.Add, "Attach") {
                        if (shareGroups.isEmpty() && shareBots.isEmpty()) pick.launch(arrayOf("*/*"))
                        else plusMenu = true
                    }
                    DropdownMenu(plusMenu, { plusMenu = false }) {
                        if (shareGroups.isNotEmpty())
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.Group, null) },
                                text = { Text(t("Group")) },
                                onClick = {
                                    plusMenu = false
                                    pickShare = "group"
                                },
                            )
                        if (shareBots.isNotEmpty())
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.SmartToy, null) },
                                text = { Text(t("Bot")) },
                                onClick = {
                                    plusMenu = false
                                    pickShare = "bot"
                                },
                            )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.AttachFile, null) },
                            text = { Text(t("File")) },
                            onClick = {
                                plusMenu = false
                                pick.launch(arrayOf("*/*"))
                            },
                        )
                    }
                }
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
                        textStyle = LocalTextStyle.current.copy(fontSize = s.metric("composer").sp),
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
                                if (d.text.isBlank() && d.files.isEmpty() && d.shares.isEmpty()) mic {}
                                else d.send()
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
                        if (d.text.isBlank() && d.files.isEmpty() && d.shares.isEmpty())
                            Icons.Default.Mic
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
    val openUrl = LocalUriHandler.current
    val text =
        m.str("content")
            .takeUnless { raw ->
                m.items("attachments").singleOrNull()?.let {
                    "Uploaded " + it.str("filename") == raw
                } == true
            }
            .orEmpty()
    val time = runCatching { Instant.parse(m.str("created_at")) }.getOrDefault(Instant.EPOCH)
    val chat = h.chats.firstOrNull { it.id == d.chat }
    val s = h.config
    val group = chat?.str("kind") == "group"
    if (call != null) {
        History(s, call, a.uid, group)
        return
    }
    val editable = mine && Instant.now().isBefore(time.plus(3, ChronoUnit.HOURS))
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            Modifier.fillMaxWidth(0.85f)
                .wrapContentWidth(if (mine) Alignment.End else Alignment.Start)
                .combinedClickable(onClick = {}, onLongClick = { menu = true }),
            shape = RoundedCornerShape(18.dp),
            color =
                if (mine) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Column(Modifier.width(IntrinsicSize.Max).padding(s.metric("card_padding").dp, 8.dp)) {
                if (group && !mine)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val sender =
                            chat?.items("members")?.find {
                                it.str("user_id") == m.str("sender_user_id")
                            }
                                ?: chat?.items("bots")?.find {
                                    it.str("bot_id") == m.str("sender_bot_id")
                                }
                        Avatar(a, sender, m.str("sender_name"), s.metric("message_avatar"))
                        Text(
                            m.str("sender_name"),
                            fontWeight = FontWeight.Bold,
                            fontSize = s.metric("author").sp,
                        )
                    }
                m.optJSONObject("quote")?.let {
                    Surface(
                        Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ) {
                        Row(
                            Modifier.height(IntrinsicSize.Min).padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                Modifier.width(3.dp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Column {
                                Text(
                                    it.str("name"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = s.metric("preview").sp,
                                )
                                Text(
                                    it.str("text"),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = s.metric("preview").sp,
                                    color = LocalContentColor.current.copy(alpha = 0.8f),
                                )
                            }
                        }
                    }
                }
                if (text.isNotBlank()) Formatted(h, text)
                m.optJSONObject("card")?.let { card ->
                    val parsedColor =
                        card.str("color").takeIf { it.isNotBlank() }?.let { hex ->
                            runCatching { Color(android.graphics.Color.parseColor(hex)) }
                                .getOrNull()
                        }
                    val bar =
                        parsedColor
                            ?: when (card.str("severity")) {
                                "critical" -> MaterialTheme.colorScheme.error
                                "warning" -> Color(0xFFD97706)
                                "success" -> Color(0xFF22A854)
                                else -> MaterialTheme.colorScheme.primary
                            }
                    Surface(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ) {
                        Row(
                            Modifier.height(IntrinsicSize.Min)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                Modifier.width(3.dp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(bar)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                card.str("subtitle")
                                    .ifBlank { card.str("category") }
                                    .takeIf { it.isNotBlank() }
                                    ?.let { sub ->
                                        Text(
                                            sub,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = s.metric("time").sp,
                                            color = LocalContentColor.current.copy(alpha = 0.72f),
                                        )
                                    }
                                card.str("title").takeIf { it.isNotBlank() }?.let { title ->
                                    Text(
                                        title,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = s.metric("message").sp,
                                    )
                                }
                                card.str("body").takeIf { it.isNotBlank() }?.let { cardBody ->
                                    Formatted(h, cardBody)
                                }
                                val fid =
                                    card.str("image_file_id").ifBlank { card.str("file_id") }
                                val imgUrl = card.str("image_url")
                                if (fid.isNotBlank()) {
                                    val poster by
                                        produceState<File?>(null, a, fid) {
                                            value = runCatching { a.file(h.app, fid) }.getOrNull()
                                        }
                                    poster?.let { Picture(it) }
                                } else if (imgUrl.isNotBlank() && web(imgUrl)) {
                                    val poster by
                                        produceState<ByteArray?>(null, a, imgUrl) {
                                            value =
                                                runCatching { a.proxiedImage(imgUrl) }.getOrNull()
                                        }
                                    poster?.let { Picture(it) }
                                }
                                for (f in card.items("fields")) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            f.str("label") + ":",
                                            fontWeight = FontWeight.Medium,
                                            fontSize = s.metric("preview").sp,
                                            color = LocalContentColor.current.copy(alpha = 0.72f),
                                        )
                                        Text(
                                            f.str("value"),
                                            fontSize = s.metric("preview").sp,
                                        )
                                    }
                                }
                                card.str("footer").takeIf { it.isNotBlank() }?.let { footer ->
                                    Text(
                                        footer,
                                        fontSize = s.metric("time").sp,
                                        color = LocalContentColor.current.copy(alpha = 0.68f),
                                    )
                                }
                            }
                        }
                    }
                }
                for (f in m.items("attachments")) Media(h, a, f, false)
                for (card in m.items("shares")) ShareCard(h, a, m.id, card)
                val buttons = m.items("buttons")
                if (buttons.isNotEmpty()) {
                    val rows =
                        if (buttons.any { it.has("row") }) {
                            buttons.groupBy { it.optInt("row", 0) }.toSortedMap().values.toList()
                        } else {
                            listOf(buttons)
                        }
                    val updatedAt = m.str("updated_at")
                    Column(
                        Modifier.padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (row in rows) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                for (b in row) {
                                    val link = b.str("url").takeIf { it.isNotBlank() && web(it) }
                                    val state = b.str("state")
                                    val isDone = state == "done"
                                    val disabled =
                                        b.optBoolean("disabled") || isDone || state == "disabled"
                                    var busy by remember(m.id, b.id) { mutableStateOf(false) }
                                    var accepted by
                                        remember(m.id, b.id, updatedAt) { mutableStateOf(false) }
                                    var ask by remember(m.id, b.id) { mutableStateOf(false) }
                                    var inputOpen by remember(m.id, b.id) { mutableStateOf(false) }
                                    var inputText by remember(m.id, b.id) { mutableStateOf("") }
                                    if (accepted) {
                                        LaunchedEffect(m.id, b.id, updatedAt) {
                                            delay(30_000)
                                            accepted = false
                                        }
                                    }
                                    val bg =
                                        when (b.str("style")) {
                                            "primary" -> MaterialTheme.colorScheme.primary
                                            "danger" -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.tertiaryContainer
                                        }
                                    val fg =
                                        when (b.str("style")) {
                                            "primary" -> MaterialTheme.colorScheme.onPrimary
                                            "danger" -> MaterialTheme.colorScheme.onError
                                            else -> MaterialTheme.colorScheme.onTertiaryContainer
                                        }
                                    fun act(input: String? = null) {
                                        if (busy || accepted || disabled) return
                                        busy = true
                                        h.task {
                                            try {
                                                val body =
                                                    if (!input.isNullOrBlank())
                                                        json("input" to input.trim())
                                                    else Obj()
                                                val res =
                                                    a.post(
                                                        "messages/" +
                                                            m.id +
                                                            "/actions/" +
                                                            Uri.encode(b.id),
                                                        body,
                                                    )
                                                res.str("ephemeral_notice")
                                                    .takeIf { it.isNotBlank() }
                                                    ?.let { h.error = it }
                                                if (res.optBoolean("accepted")) accepted = true
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    }
                                    Button(
                                        onClick = {
                                            if (link != null) {
                                                runCatching { openUrl.openUri(link) }
                                            } else if (b.str("input_prompt").isNotBlank()) {
                                                inputText = ""
                                                inputOpen = true
                                            } else if (b.str("confirm").isNotBlank()) {
                                                ask = true
                                            } else {
                                                act()
                                            }
                                        },
                                        enabled = !disabled && !busy && !accepted,
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding =
                                            PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        colors =
                                            ButtonDefaults.buttonColors(
                                                containerColor = bg,
                                                contentColor = fg,
                                            ),
                                    ) {
                                        val label =
                                            when {
                                                busy || accepted -> "…"
                                                isDone -> "✓ " + b.str("label")
                                                link != null -> b.str("label") + " ↗"
                                                else -> b.str("label")
                                            }
                                        Text(label, fontSize = s.metric("bot_button").sp)
                                    }
                                    if (ask) Confirm(b.str("confirm"), { ask = false }) { act() }
                                    if (inputOpen) {
                                        AlertDialog(
                                            onDismissRequest = { inputOpen = false },
                                            title = { Text(b.str("input_prompt")) },
                                            text = {
                                                OutlinedTextField(
                                                    value = inputText,
                                                    onValueChange = { inputText = it },
                                                    placeholder =
                                                        b.str("input_placeholder")
                                                            .takeIf { it.isNotBlank() }
                                                            ?.let { ph -> { Text(ph) } },
                                                    maxLines = 4,
                                                )
                                            },
                                            confirmButton = {
                                                TextButton({
                                                    inputOpen = false
                                                    act(inputText)
                                                }) {
                                                    Text(t("Send"))
                                                }
                                            },
                                            dismissButton = {
                                                TextButton({ inputOpen = false }) {
                                                    Text(t("Cancel"))
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(s.metric("message_footer_gap").dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (mine) {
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
                            Row {
                                readers.forEach {
                                    Avatar(a, it, it.str("display_name"), s.metric("read_avatar"))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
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
                    if (mine)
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
                    Text(text, Modifier.elasticScroll().padding(16.dp))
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
    val s = h.config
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
                ?: Text(
                    name,
                    Modifier.padding(bottom = if (local) 0.dp else 52.dp),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            if (!local)
                Surface(
                    Modifier.align(Alignment.BottomEnd).padding(5.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Black.copy(alpha = .65f),
                    contentColor = Color.White,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(size, Modifier.padding(start = 8.dp), fontSize = s.metric("bytes").sp)
                        Tool(Icons.Default.FileDownload, "Save") { save.launch(name) }
                    }
                }
        }
    } else if (voice(f)) {
        VoicePlayer(h, a, f, local) { save.launch(name) }
    } else {
        val fileRow: @Composable () -> Unit = {
            Row(
                Modifier.widthIn(min = 170.dp, max = 280.dp)
                    .padding(
                        start = if (local) 0.dp else 10.dp,
                        end = if (local) 24.dp else 10.dp,
                        top = if (local) 0.dp else 8.dp,
                        bottom = if (local) 0.dp else 8.dp,
                    ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier.weight(1f).alignBy(androidx.compose.ui.layout.LastBaseline),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Default.InsertDriveFile, null, Modifier.size(38.dp))
                    Text(
                        name,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                        fontSize = s.metric("filename").sp,
                        textAlign = TextAlign.Center,
                    )
                }
                // The 24 dp download glyph ends at y=20. Align that edge to the filename baseline.
                val inset = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
                val modifier =
                    if (local) Modifier.align(Alignment.CenterVertically)
                    else Modifier.alignBy { it.measuredHeight - inset }
                Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(size, fontSize = s.metric("bytes").sp)
                    if (!local)
                        Icon(
                            Icons.Default.FileDownload,
                            t("Save"),
                            Modifier.size(32.dp)
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    save.launch(name)
                                }
                                .padding(4.dp),
                        )
                }
            }
        }
        if (local) fileRow()
        else
            Surface(
                Modifier.padding(vertical = 3.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            ) {
                fileRow()
            }
    }
}

@Composable
fun Picture(model: Any) {
    var open by remember { mutableStateOf(false) }
    AsyncImage(
        model,
        null,
        Modifier.width(288.dp)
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
