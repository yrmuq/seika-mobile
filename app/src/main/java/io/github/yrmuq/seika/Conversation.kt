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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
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
    private var editVersion: String? = null
    var files by mutableStateOf(listOf<Obj>())
    var shares by mutableStateOf(listOf<Obj>())
    var loaded by mutableStateOf(false)
    var busy by mutableStateOf(false)
    private var last = 0L
    private var write: Job? = null
    private val slot = "draft/$chat"

    private var original: Obj? = null

    fun startEdit(message: Obj) {
        if (!loaded || busy) return
        val before = original ?: data()
        set(message)
        original = before
        edit = message.id
        editVersion = message.str("edited_at")
        save()
    }

    fun finishEdit() = set(original ?: Obj())

    private fun data() =
        json(
            "original" to original,
            "body" to text,
            "edit" to edit,
            "edit_version" to editVersion,
            "reply" to reply,
            "attachments" to JSONArray(files),
            "shares" to JSONArray(shares),
        )

    suspend fun load() {
        h.db.get(a.key, slot)?.let { set(Obj(it)) }
        loaded = true
    }

    fun set(obj: Obj) {
        original = obj.optJSONObject("original")
        text = obj.str("body").ifBlank { obj.str("content") }
        reply = obj.str("reply").ifBlank { obj.str("reply_to") }
        edit = obj.str("edit")
        editVersion = obj.str("edit_version").takeIf { obj.has("edit_version") }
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
                finishEdit()
                h.listening.stop()
            } finally {
                busy = false
            }
        }
    }
}

internal fun historyPosition(key: String, index: Int, offset: Int) =
    when {
        index == 0 && offset == 0 -> ""
        offset == 0 -> key
        else -> "$key:$offset"
    }

internal fun shouldLoadEarlier(
    oldest: String?,
    requested: String?,
    count: Int,
    lastVisible: Int,
) = oldest != null && oldest != requested && lastVisible >= 0 && count - lastVisible <= 10

@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
fun Conversation(h: Hub, a: Account, id: String) {
    val s = h.config
    var lastChat by remember(id) { mutableStateOf<Obj?>(null) }
    var lastMessages by remember(id) { mutableStateOf(emptyList<Obj>()) }
    val current = h.selected == id
    val chat = if (current) h.chat else lastChat
    val mic = permission(RECORD_AUDIO)
    val d = remember(a.key, id) { Draft(h, a, id) }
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
            if (q.isEmpty()) messages.asReversed()
            else messages.asReversed().filter {
                it.str("body").contains(q, true) || it.str("title").contains(q, true)
            }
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
    val restoring = current && h.restoreThrough != null
    val newest = messages.lastOrNull()?.id
    // Capture the position before the new row moves the previous first item.
    val following = remember(newest) { !list.isScrollInProgress && !list.canScrollBackward }
    LaunchedEffect(newest) {
        if (current && !search && ready && following && !list.isScrollInProgress && s[slot].isBlank())
            list.scrollToItem(0)
    }
    LaunchedEffect(slot, current, ready, search, restoring) {
        if (!current || !ready || search) return@LaunchedEffect
        if (restoring) {
            // An explicit gesture on cached rows takes precedence over a delayed restore.
            snapshotFlow { list.isScrollInProgress }.first { it }
            if (h.active === a && h.selected == id) h.restoreThrough = null
            return@LaunchedEffect
        }
        val saved = s[slot]
        val key = saved.substringBefore(':')
        val index = if (key.isEmpty()) 0 else filtered.indexOfFirst { it.id <= key }
        val offset = if (filtered.getOrNull(index)?.id == key)
            saved.substringAfter(':', "").toIntOrNull()?.coerceAtLeast(0) ?: 0
        else 0
        if (index >= 0 && !list.isScrollInProgress && (index > 0 || offset > 0 || list.canScrollBackward))
            list.scrollToItem(index, offset)
        snapshotFlow {
                if (list.isScrollInProgress) return@snapshotFlow null
                val first = list.firstVisibleItemIndex
                val visible = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == first }
                (visible?.key as? String)?.let {
                    historyPosition(it, first, list.firstVisibleItemScrollOffset)
                }
            }
            .filterNotNull()
            .collect { position ->
                if (h.active === a && h.selected == id && s[slot] != position) s[slot] = position
            }
    }
    var requested by remember(slot) { mutableStateOf<String?>(null) }
    fun earlier() {
        if (!h.hasOlder || h.active !== a || h.selected != id) return
        requested = h.messages.firstOrNull()?.id ?: return
        h.sync(true)
    }
    LaunchedEffect(slot, current, search) {
        if (!current || search) return@LaunchedEffect
        // A failed request keeps the same boundary. Only the button may retry it.
        snapshotFlow {
                h.visible && !h.locked && h.hasOlder &&
                    shouldLoadEarlier(
                        h.messages.firstOrNull()?.id,
                        requested,
                        h.messages.size,
                        list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1,
                    )
            }
            .collect { if (it) earlier() }
    }
    LaunchedEffect(h.visible, current, newest, search, restoring) {
        if (h.visible && current && !search && !restoring)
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
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(filtered, key = { it.id }) { msg -> Bubble(h, a, msg, d) }
                if (current && h.hasOlder && !search)
                    item {
                        TextButton({ earlier() }, enabled = !h.loadingOlder) {
                            Text(t("Earlier messages"))
                        }
                    }
            }
            val showLatest by remember(list) { derivedStateOf { list.canScrollBackward } }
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
                    val failureLabel =
                        body
                            .str("failure")
                            .takeIf { failed && it.isNotBlank() }
                            ?.let {
                                if (it == "review-edit") " · " + t("Check the latest message before retrying this edit")
                                else " ($it)"
                            }
                            .orEmpty()
                    Text(
                        t("Message pending") + " · " + pending.size + failureLabel,
                        color = if (failed) Red else LocalContentColor.current,
                        fontSize = s.metric("time").sp,
                    )
                    Text(
                        body.str("body").ifBlank { body.str("content") }.ifBlank {
                            body.items("attachments").firstOrNull()?.str("filename")
                                ?: body.items("shares").firstOrNull()?.str("name").orEmpty()
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Tool(Icons.Default.Refresh, "Retry sending") { h.task { h.flush(a, only = row.slot) } }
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
                                messages.find { it.id == d.reply }?.let {
                                    plainPreview(it.str("title").ifBlank { it.str("body") })
                                }.orEmpty(),
                        Modifier.weight(1f),
                        maxLines = 1,
                    )
                    Tool(Icons.Default.Close, "Close") {
                        if (d.edit.isNotEmpty()) d.finishEdit() else d.reply = ""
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
                } else {
                    var emojiPicker by remember { mutableStateOf(false) }
                    if (emojiPicker) {
                        EmojiPickerDialog(
                            onSelect = { emoji -> d.change(d.text + emoji) },
                            onDismiss = { emojiPicker = false },
                        )
                    }
                    OutlinedTextField(
                        d.text,
                        d::change,
                        Modifier.weight(1f),
                        enabled = !d.busy,
                        textStyle = LocalTextStyle.current.copy(fontSize = s.metric("composer").sp),
                        maxLines = 5,
                        shape = RoundedCornerShape(24.dp),
                        placeholder = { Text(t("Message")) },
                        trailingIcon = {
                            IconButton({ emojiPicker = true }, enabled = !d.busy) {
                                Icon(Icons.Default.Mood, t("Emoji"))
                            }
                        },
                    )
                }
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
private fun LinkArrowIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(10.dp)) {
        val stroke = 1.8.dp.toPx()
        drawLine(
            color = color,
            start = Offset(size.width * 0.2f, size.height * 0.8f),
            end = Offset(size.width * 0.8f, size.height * 0.2f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.32f, size.height * 0.2f),
            end = Offset(size.width * 0.8f, size.height * 0.2f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.8f, size.height * 0.2f),
            end = Offset(size.width * 0.8f, size.height * 0.68f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun LinkButton(
    sign: String,
    url: String,
    shape: RoundedCornerShape,
    modifier: Modifier,
    colors: ButtonColors,
    fontSize: TextUnit,
) {
    val openUrl = LocalUriHandler.current
    Button(
        onClick = { runCatching { openUrl.openUri(url) } },
        modifier = modifier,
        shape = shape,
        contentPadding = PaddingValues(0.dp),
        colors = colors,
    ) {
        Box(Modifier.fillMaxWidth().defaultMinSize(minHeight = 40.dp)) {
            Text(
                sign,
                Modifier.align(Alignment.Center).padding(horizontal = 12.dp, vertical = 8.dp),
                fontSize = fontSize,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            LinkArrowIcon(
                LocalContentColor.current,
                Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 5.dp),
            )
        }
    }
}

@Composable
fun Bubble(h: Hub, a: Account, m: Obj, d: Draft) {
    val mine = m.str("sender_user_id") == a.uid
    val call = m.optJSONObject("call_history")
    var menu by remember { mutableStateOf(false) }
    var tapPos by remember { mutableStateOf(Offset.Zero) }
    var confirm by remember { mutableStateOf(false) }
    var select by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current
    val openUrl = LocalUriHandler.current
    val text =
        m.str("body")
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
    val validButtons =
        m.items("buttons").mapNotNull { b ->
            val link = b.str("url").takeIf { it.isNotBlank() && web(it) } ?: return@mapNotNull null
            val sign = b.str("sign").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            sign to link
        }
    val hasButtons = validButtons.isNotEmpty()
    val bubbleShape =
        if (hasButtons)
            RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = 4.dp,
                bottomEnd = 4.dp,
            )
        else RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier.fillMaxWidth(0.85f)
                .wrapContentWidth(if (mine) Alignment.End else Alignment.Start)
                .let { if (hasButtons) it.width(IntrinsicSize.Max) else it },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(if (hasButtons) Modifier.fillMaxWidth() else Modifier) {
            Surface(
                (if (hasButtons) Modifier.fillMaxWidth() else Modifier)
                    .pointerInput(m.id) {
                        detectTapGestures(
                            onLongPress = { pos ->
                                tapPos = pos
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                menu = true
                            }
                        )
                    },
                shape = bubbleShape,
                color =
                    if (mine) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Column(
                    Modifier.let {
                            if (hasButtons) it.fillMaxWidth() else it.width(IntrinsicSize.Max)
                        }
                        .padding(s.metric("card_padding").dp, 8.dp)
                ) {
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
                                    plainPreview(it.str("text")),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = s.metric("preview").sp,
                                    color = LocalContentColor.current.copy(alpha = 0.8f),
                                )
                            }
                        }
                    }
                }
                m.str("title").takeIf { it.isNotBlank() }?.let { title ->
                    Text(
                        title,
                        Modifier.padding(bottom = 6.dp),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = s.metric("message").sp,
                    )
                }
                if (text.isNotBlank()) Formatted(h, text)
                val imageFile = m.str("image_file")
                val imageUrl = m.str("image_url")
                val hasAboveImage =
                    (group && !mine) ||
                        m.optJSONObject("quote") != null ||
                        m.str("title").isNotBlank() ||
                        text.isNotBlank()
                if (imageFile.isNotBlank()) {
                    var poster by
                        remember(a.key, imageFile) { mutableStateOf(a.cachedFile(h.app, imageFile)) }
                    LaunchedEffect(a.key, imageFile) {
                        if (poster == null)
                            poster = runCatching { a.file(h.app, imageFile) }.getOrNull()
                    }
                    poster?.let {
                        if (hasAboveImage) Spacer(Modifier.height(10.dp))
                        Picture(it, "file:${a.key}:$imageFile")
                    }
                } else if (imageUrl.isNotBlank() && web(imageUrl)) {
                    var consent by remember(m.id, imageUrl) { mutableStateOf(false) }
                    val allow = h.config.flag("external", true) || consent
                    if (allow) {
                        var poster by
                            remember(imageUrl) {
                                mutableStateOf(cachedLinkMedia(imageUrl, true, true)?.image)
                            }
                        LaunchedEffect(imageUrl) {
                            if (poster == null)
                                poster =
                                    runCatching { linkMedia(imageUrl, true, true)?.image }
                                        .getOrNull()
                        }
                        poster?.let {
                            if (hasAboveImage) Spacer(Modifier.height(10.dp))
                            Picture(it, "ext:$imageUrl")
                        }
                    } else {
                        if (hasAboveImage) Spacer(Modifier.height(10.dp))
                        TextButton({ consent = true }) { Text(t("Load image")) }
                    }
                }
                for (f in m.items("attachments")) Media(h, a, f, false)
                for (card in m.items("shares")) ShareCard(h, a, m.id, card)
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
            }
        }
            Box(Modifier.offset { IntOffset(tapPos.x.roundToInt(), tapPos.y.roundToInt()) }) {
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
                                d.startEdit(m)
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
            if (hasButtons) {
                val btnColors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                val fontSize = s.metric("bot_button").sp
                when (validButtons.size) {
                    1 -> {
                        val (sign, url) = validButtons[0]
                        LinkButton(
                            sign,
                            url,
                            RoundedCornerShape(
                                topStart = 4.dp,
                                topEnd = 4.dp,
                                bottomStart = 18.dp,
                                bottomEnd = 18.dp,
                            ),
                            Modifier.fillMaxWidth(),
                            btnColors,
                            fontSize,
                        )
                    }
                    2 -> {
                        val (s0, u0) = validButtons[0]
                        val (s1, u1) = validButtons[1]
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            LinkButton(
                                s0,
                                u0,
                                RoundedCornerShape(
                                    topStart = 4.dp,
                                    topEnd = 0.dp,
                                    bottomStart = 18.dp,
                                    bottomEnd = 0.dp,
                                ),
                                Modifier.weight(1f),
                                btnColors,
                                fontSize,
                            )
                            LinkButton(
                                s1,
                                u1,
                                RoundedCornerShape(
                                    topStart = 0.dp,
                                    topEnd = 4.dp,
                                    bottomStart = 0.dp,
                                    bottomEnd = 18.dp,
                                ),
                                Modifier.weight(1f),
                                btnColors,
                                fontSize,
                            )
                        }
                    }
                    else -> {
                        Column(
                            Modifier.fillMaxWidth().padding(top = 2.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            for (pair in validButtons.chunked(2)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    for ((sign, url) in pair) {
                                        LinkButton(
                                            sign,
                                            url,
                                            RoundedCornerShape(12.dp),
                                            Modifier.weight(1f),
                                            btnColors,
                                            fontSize,
                                        )
                                    }
                                }
                            }
                        }
                    }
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
        val fileId = f.id
        val localPath = f.str("local")
        var model by
            remember(a.key, fileId, local, localPath) {
                mutableStateOf(
                    if (local && localPath.isNotEmpty()) File(localPath).takeIf { it.isFile }
                    else a.cachedFile(h.app, fileId)
                )
            }
        LaunchedEffect(a.key, fileId, local, localPath) {
            if (model == null) model = runCatching { file() }.getOrNull()
        }
        Box {
            model?.let { Picture(it, "file:${a.key}:${fileId.ifEmpty { localPath }}") }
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
fun Picture(model: Any, cacheKey: String? = null) {
    var open by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val request =
        remember(model, cacheKey) {
            if (cacheKey != null) {
                ImageRequest.Builder(ctx).data(model).memoryCacheKey(cacheKey).build()
            } else model
        }
    AsyncImage(
        request,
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
                    request,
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
