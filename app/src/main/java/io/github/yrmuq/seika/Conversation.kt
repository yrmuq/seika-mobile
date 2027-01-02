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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.sync.withLock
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
        private set
    var copying by mutableIntStateOf(0)
        private set
    var copied by mutableIntStateOf(0)
        private set
    private var detached = false
    private var last = 0L
    private var revision = 0L
    private val slot = "draft/$chat"

    private var original: Obj? = null

    fun startEdit(message: Obj) {
        if (!loaded || busy || h.recorder.recording) return
        val replaced = if (edit.isNotEmpty()) data().stagedPaths() else emptySet()
        val before = original ?: data()
        set(message)
        original = before
        edit = message.id
        editVersion = message.str("edited_at")
        save(replaced)
    }

    fun cancelContext() {
        if (busy) return
        val replaced = if (edit.isNotEmpty()) data().stagedPaths() else emptySet()
        if (edit.isNotEmpty()) set(original ?: Obj()) else reply = ""
        save(replaced)
    }

    fun detach() {
        detached = true
    }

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
        h.draftWrites.withLock { h.db.get(a.key, slot)?.let { set(Obj(it)) } }
        loaded = true
    }

    private fun set(obj: Obj) {
        original = obj.optJSONObject("original")
        text = obj.str("body").ifBlank { obj.str("content") }
        reply = obj.str("reply").ifBlank { obj.str("reply_to") }
        edit = obj.str("edit")
        editVersion = obj.str("edit_version").takeIf { obj.has("edit_version") }
        files = obj.items("attachments")
        shares = obj.items("shares")
    }

    fun change(value: String) {
        if (busy) return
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

    fun save(released: Set<String> = emptySet()) {
        if (detached || a.removed || a.signingOut) return
        val version = ++revision
        val obj = data().toString()
        h.task {
            h.draftWrites.withLock {
                if (!a.removed && !a.signingOut && (version == revision || released.isNotEmpty()))
                    h.db.put(Local(a.key, slot, obj))
            }
            h.releaseStaged(a, released)
        }
    }

    fun add(obj: Obj) {
        if (detached || a.removed || a.signingOut || busy) {
            h.task { h.releaseStaged(a, setOf(obj.str("local"))) }
            return
        }
        files = files + obj
        save()
    }

    fun importFiles(uris: List<Uri>) {
        if (busy || detached || uris.isEmpty() || h.recorder.recording) return
        busy = true
        copying = uris.size
        copied = 0
        val batch = mutableListOf<Obj>()
        h.task {
            try {
                for (uri in uris) {
                    if (detached || a.removed || a.signingOut) return@task
                    batch.add(h.attach(a, uri))
                    copied++
                }
                if (detached || a.removed || a.signingOut) return@task
                files = files + batch
                save()
                batch.clear()
            } finally {
                busy = false
                copying = 0
                h.releaseStaged(a, batch.mapTo(mutableSetOf()) { it.str("local") })
            }
        }
    }

    fun remove(obj: Obj) {
        if (busy) return
        files = files - obj
        val path = obj.str("local")
        if (path.isNotBlank()) h.listening.stop()
        save(if (path.isBlank()) emptySet() else setOf(path))
    }

    fun addShare(obj: Obj) {
        if (busy) return
        if (shares.none { it.str("kind") == obj.str("kind") && it.id == obj.id }) {
            draftError("", shares.size + 1)?.let { h.error = it; return }
            shares = shares + obj
            save()
        }
    }

    fun removeShare(obj: Obj) {
        if (busy) return
        shares = shares - obj
        save()
    }

    fun send() {
        if (busy || !loaded || (files.isEmpty() && shares.isEmpty() && text.isBlank())) return
        draftError(text, shares.size)?.let { h.error = it; return }
        busy = true
        val body = data()
        h.task {
            try {
                h.draftWrites.withLock { h.enqueue(a, chat, body) }
                set(original ?: Obj())
                h.listening.stop()
            } finally {
                busy = false
            }
        }
    }

    fun recover(row: Local, latest: Obj?) {
        if (busy || !loaded || detached || h.recorder.recording) return
        if (edit.isNotBlank() || reply.isNotBlank() || text.isNotEmpty() || files.isNotEmpty() || shares.isNotEmpty()) {
            h.error = "[SEIKA-MOB-1303] " + t("Send or clear the current draft first")
            return
        }
        busy = true
        h.task {
            try {
                a.sending.withLock {
                    h.draftWrites.withLock {
                        if (detached || a.removed || a.signingOut) return@task
                        val restored = recoverDraft(Obj(row.value), latest)
                        if (h.db.recover(row, Local(a.key, slot, restored.toString()))) set(restored)
                        else h.error = "[SEIKA-MOB-1004] " + t("Message pending")
                    }
                }
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun ReviewMessage(d: Draft, row: Local, body: Obj, close: () -> Unit) {
    val edit = body.str("edit").takeIf { it.isNotBlank() && !body.recoverAsNew() }
    val expired = body.str("failure") == EXPIRED_EDIT
    var latest by remember(row) { mutableStateOf<Obj?>(null) }
    var loading by remember(row) { mutableStateOf(edit != null) }
    LaunchedEffect(row) {
        if (edit != null) {
            try {
                latest = d.a.list("chats/${d.chat}/messages?id=$edit").singleOrNull()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                d.h.error = "[SEIKA-MOB-1004] " + t("Check the latest message before retrying this edit")
                close()
            } finally {
                loading = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(t("Review message")) },
        text = {
            Column(Modifier.elasticScroll(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                @Composable fun version(label: String, message: Obj?) {
                    Text(t(label), fontWeight = FontWeight.Bold)
                    if (message == null) Text(t("Message unavailable"))
                    else SelectionContainer {
                        Text(buildList {
                            val text = plainPreview(message.draftText())
                            if (text.isNotBlank()) add(text)
                            for (file in message.items("attachments")) add(file.str("filename"))
                            for (card in message.items("shares")) add(card.str("name"))
                        }.joinToString("\n"))
                    }
                }
                if (body.str("failure") == REVIEW_CHAT) Text(t("This chat was cleared. Review before sending"))
                if (expired) Text(t("Editing has expired. Use the content for a new message?"))
                version("On this device", body)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (edit != null) version("Latest version", latest)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    d.recover(row, latest)
                    close()
                },
                enabled = !loading && d.loaded && !d.busy && !d.h.recorder.recording,
            ) {
                Text(if (expired) t("Create new draft") else t("Return to draft"))
            }
        },
        dismissButton = { TextButton(close) { Text(t("Cancel")) } },
    )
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

internal fun Calls.openChatCall(a: Account, chat: Obj) {
    val callId = chat.str("active_call_id")
    begin(a, chat.id, if (callId.isNotBlank()) Incoming(a, chat.id, callId, chat.title(a.uid)) else null)
}

@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
fun Conversation(h: Hub, a: Account, id: String) {
    val s = h.config
    val scheme = MaterialTheme.colorScheme
    var lastChat by remember(id) { mutableStateOf<Obj?>(null) }
    var lastMessages by remember(id) { mutableStateOf(emptyList<Obj>()) }
    val current = h.selected == id
    val chat = if (current) h.chat else lastChat
    val mic = permission(RECORD_AUDIO)
    val d = remember(a, id) { Draft(h, a, id) }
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
    LaunchedEffect(search, q) {
        if (search && q.isNotBlank()) list.scrollToItem(0)
    }
    val filtered =
        remember(messages, q) {
            if (q.isEmpty()) messages.asReversed()
            else messages.asReversed().filter {
                it.str("body").contains(q, true) || it.str("title").contains(q, true)
            }
        }
    val pick =
        rememberLauncherForActivityResult(OpenMultipleDocuments()) { files -> d.importFiles(files) }
    LaunchedEffect(d) { d.load() }
    DisposableEffect(d) { onDispose { d.detach(); h.recorder.stop() } }
    val sameCall = h.calls.owner === a && h.calls.chat == id
    if (profile && chat != null) Profile(h, a, chat) { profile = false }
    fun back() {
        when {
            profile -> profile = false
            search -> { search = false; q = "" }
            else -> h.open("")
        }
    }
    BackHandler { back() }
    val compact = LocalConfiguration.current.screenWidthDp <= 362
    val short = LocalConfiguration.current.screenHeightDp <= 700
    val headerHeight = if (short && s["dev.chat_header_height"].isBlank()) 60 else s.metric("chat_header_height")
    Row(
        Modifier.fillMaxWidth()
            .then(if (profile) Modifier.blur(4.dp) else Modifier)
            .background(scheme.surface)
            .safeDrawingPadding()
            .heightIn(min = headerHeight.dp)
            .padding(start = 2.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Tool(LineIcons.ArrowLeft, "Back", scheme.onSurface, ::back)
        if (search) {
            SearchPill(q, { q = it }, modifier = Modifier.weight(1f), placeholder = "Search messages", close = ::back)
        } else if (chat != null) {
            val title = chat.title(a.uid)
            val peer = chat.peer(a.uid) ?: chat.items("bots").firstOrNull()
            Row(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .clickable { profile = true }
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PresenceAvatar(
                    a,
                    if (chat.str("kind") == "group") chat
                    else peer ?: chat.items("bots").firstOrNull(),
                    title,
                    s.metric("header_avatar") + if (compact) 0 else 3,
                    scheme.surface,
                    category(chat) == "People",
                )
                Column(Modifier.weight(1f).padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        title,
                        color = scheme.onSurface,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        fontSize = (s.metric("chat_name") + 1).sp,
                        lineHeight = 1.28.em,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val status = if (sameCall) t("In call") + " · " + callDuration(h.calls) else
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
                    if (status.isNotEmpty())
                        Text(
                            status,
                            color = when {
                                sameCall -> scheme.callGreen
                                h.writing.isNotEmpty() -> scheme.onSoftAccent
                                status == t("Online") -> scheme.callGreen
                                else -> scheme.onSurfaceVariant
                            },
                            fontSize = (s.metric("status") - .5f).sp,
                            lineHeight = 1.3.em,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                }
            }
        } else Spacer(Modifier.weight(1f))
        if (!search) {
            Tool(LineIcons.Search, "Search messages", scheme.onSurfaceVariant) { search = true }
            if (chat != null && !chat.optBoolean("is_bot_dm") && !chat.optBoolean("peer_deleted") &&
                (sameCall || h.calls.owner == null))
                IconButton({
                    if (sameCall) h.calls.minimized = false else mic { h.calls.openChatCall(a, chat) }
                }, Modifier.size(48.dp)) {
                    Box(Modifier.size(42.dp).background(scheme.callButton, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(LineIcons.Phone, t(if (sameCall) "Back to call" else "Call"),
                            Modifier.size(20.dp), tint = Color.White)
                    }
                }
        }
    }
    HorizontalDivider(color = scheme.outlineVariant)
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
    val authors = remember(chat) { MessageAuthors(chat) }
    val today = LocalToday.current
    Column(
        Modifier.fillMaxSize().then(if (profile) Modifier.blur(4.dp) else Modifier).background(scheme.background),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (current && search && q.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val summary = when {
                    h.hasOlder -> t("Matches in loaded messages")
                    filtered.isEmpty() -> t("Nothing found")
                    else -> t("Matches")
                }
                Text(
                    if (filtered.isEmpty() && !h.hasOlder) summary else "$summary · ${filtered.size}",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                )
                if (h.hasOlder) TextButton({ earlier() }, enabled = !h.loadingOlder) {
                    Text(t(if (h.loadingOlder) "Searching…" else "Search earlier"))
                }
            }
        }
        Box(Modifier.weight(1f).widthIn(max = 1000.dp)) {
            LazyColumn(
                Modifier.fillMaxSize().stretchChatList(list, reverseLayout = true),
                list,
                overscrollEffect = null,
                reverseLayout = true,
                contentPadding = PaddingValues(horizontal = s.metric("card_padding").dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                itemsIndexed(filtered, key = { _, msg -> msg.id }) { index, msg ->
                    val created = msg.str("created_at")
                    val previous = filtered.getOrNull(index + 1)?.str("created_at")
                    val heading = remember(created, previous, today) { dateHeading(created, previous, today) }
                    if (heading.isNotEmpty())
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            HorizontalDivider(Modifier.weight(1f), color = scheme.outlineVariant)
                            Text(heading, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            HorizontalDivider(Modifier.weight(1f), color = scheme.outlineVariant)
                        }
                    Bubble(h, a, msg, d, authors)
                }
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
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = scheme.surface,
                        contentColor = scheme.primary,
                    ),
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
            var review by remember(row) { mutableStateOf(false) }
            Row(
                Modifier.widthIn(max = 976.dp).fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .background(scheme.surface, RoundedCornerShape(18.dp))
                    .padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    val failureLabel =
                        body
                            .str("failure")
                            .takeIf { failed && it.isNotBlank() }
                            ?.let {
                                when (it) {
                                    REVIEW_EDIT -> " · " + t("Check the latest message before retrying this edit")
                                    REVIEW_CHAT -> " · " + t("This chat was cleared. Review before sending")
                                    EXPIRED_EDIT -> " · " + t("Edit window expired")
                                    else -> " ($it)"
                                }
                            }
                            .orEmpty()
                    Text(
                        t("Message pending") + " · " + pending.size + failureLabel,
                        color = if (failed) scheme.callRed else scheme.onSurface,
                        fontSize = s.metric("time").sp,
                    )
                    Text(
                        remember(row) { body.pendingPreview() },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (failed) Tool(LineIcons.Pencil, "Review message") { review = true }
                if (!body.needsReview())
                    Tool(LineIcons.RefreshCw, "Retry sending") { h.task { h.flush(a, only = row.slot) } }
                Tool(LineIcons.X, "Cancel") { cancel = true }
            }
            if (cancel) Confirm(t("Cancel sending"), { cancel = false }) { h.discard(a, row) }
            if (review) ReviewMessage(d, row, body) { review = false }
        }
        var focused by remember(d) { mutableStateOf(false) }
        val fieldColor = scheme.surfaceContainer
        val border = if (focused) scheme.onSoftAccent else scheme.onSurfaceVariant.copy(alpha = .34f)
        if (d.loaded && (chat?.optBoolean("peer_deleted") != true || d.edit.isNotEmpty()))
            Column(
                Modifier.widthIn(max = 1000.dp).fillMaxWidth()
                    .padding(horizontal = if (compact) 6.dp else 10.dp).padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(fieldColor)
                    .border(1.dp, border, RoundedCornerShape(18.dp))
                    .padding(4.dp),
            ) {
            if (d.copying > 0) {
                Text(
                    t("Copying files") + " · ${d.copied}/${d.copying}",
                    Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    color = scheme.onSurfaceVariant,
                )
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (d.reply.isNotEmpty() || d.edit.isNotEmpty())
                Row(
                    Modifier.padding(4.dp)
                        .background(scheme.surfaceContainer, RoundedCornerShape(16.dp))
                        .padding(start = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (d.edit.isNotEmpty()) LineIcons.Pencil else LineIcons.Reply,
                        null,
                        Modifier.size(18.dp),
                        tint = scheme.onSoftAccent,
                    )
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
                        overflow = TextOverflow.Ellipsis,
                        color = scheme.onSurface,
                        fontSize = s.metric("preview").sp,
                    )
                    Tool(LineIcons.X, "Close") { d.cancelContext() }
                }
            if (d.files.isNotEmpty() || d.shares.isNotEmpty())
                Row(Modifier.heightIn(max = 160.dp).horizontalScroll(rememberScrollState())) {
                    d.shares.forEach { card ->
                        Box(Modifier.padding(5.dp)) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = scheme.surfaceContainer,
                                contentColor = scheme.onSurface,
                            ) {
                                Row(
                                    Modifier.padding(start = 10.dp, end = 48.dp, top = 8.dp, bottom = 8.dp),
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
                                Modifier.align(Alignment.TopEnd).size(48.dp),
                            ) {
                                Icon(LineIcons.X, t("Remove"),
                                    Modifier.size(24.dp).background(Red, CircleShape).padding(5.dp), tint = Color.White)
                            }
                        }
                    }
                    d.files.forEach { f ->
                        Box(Modifier.width(232.dp).padding(5.dp)) {
                            Media(h, a, f, true)
                            IconButton(
                                { d.remove(f) },
                                Modifier.align(Alignment.TopEnd).size(48.dp),
                            ) {
                                Icon(LineIcons.X, t("Remove"),
                                    Modifier.size(24.dp).background(Red, CircleShape).padding(5.dp), tint = Color.White)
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
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    Tool(LineIcons.Paperclip, "Attach", scheme.onSurfaceVariant) {
                        if (d.busy || h.recorder.recording) return@Tool
                        if (shareGroups.isEmpty() && shareBots.isEmpty()) pick.launch(arrayOf("*/*"))
                        else plusMenu = !plusMenu
                    }
                    TouchMenu(plusMenu, { plusMenu = false }) {
                        if (shareGroups.isNotEmpty()) ActionRow("Group", LineIcons.Users, sheet = true) {
                            plusMenu = false
                            pickShare = "group"
                        }
                        if (shareBots.isNotEmpty()) ActionRow("Bot", LineIcons.Bot, sheet = true) {
                            plusMenu = false
                            pickShare = "bot"
                        }
                        ActionRow("File", LineIcons.File, sheet = true) {
                            plusMenu = false
                            pick.launch(arrayOf("*/*"))
                        }
                    }
                }
                val rec = h.recorder
                if (rec.recording) {
                    Tool(LineIcons.Trash2, "Cancel", scheme.callRed) { rec.stop(true) }
                    Column(Modifier.weight(1f)) {
                        Text(
                            duration(rec.elapsed) + (if (rec.fixed) " 🔒" else " ↑  ←"),
                            color = scheme.callRed,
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
                    val style = LocalTextStyle.current.copy(
                        color = scheme.onSurface,
                        fontSize = s.metric("composer").sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 1.45.em,
                    )
                    BasicTextField(
                        d.text,
                        d::change,
                        Modifier.weight(1f).heightIn(min = 48.dp).onFocusChanged { focused = it.isFocused },
                        enabled = !d.busy,
                        textStyle = style,
                        maxLines = 5,
                        cursorBrush = SolidColor(scheme.primary),
                        decorationBox = { input ->
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (d.text.isEmpty())
                                    Text(
                                        t("Message"),
                                        style = style,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                input()
                            }
                        },
                    )
                    IconButton({ emojiPicker = true }, enabled = !d.busy) {
                        Icon(LineIcons.Smile, t("Emoji"), tint = scheme.onSurfaceVariant)
                    }
                }
                val empty = d.text.isBlank() && d.files.isEmpty() && d.shares.isEmpty()
                val action = if (!empty) Modifier.clickable(enabled = !d.busy && !rec.recording) { d.send() }
                    else Modifier.semantics {
                        onClick(label = t("Start recording")) {
                            if (d.busy || rec.recording) return@onClick false
                            mic {
                                if (h.selected == id && h.active === a && !d.busy && !rec.recording &&
                                    d.text.isBlank() && d.files.isEmpty() && d.shares.isEmpty()) {
                                    h.listening.stop()
                                    rec.start(a, d::add)
                                    rec.fixed = true
                                }
                            }
                            true
                        }
                    }.pointerInput(d) {
                        awaitEachGesture {
                            val start = awaitFirstDown()
                            start.consume()
                            val short = withTimeoutOrNull(350) { waitForUpOrCancellation() != null }
                            if (short == true && !rec.recording) mic {}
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
                    }
                Box(Modifier.size(48.dp).clip(CircleShape).then(action), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape).background(scheme.secondary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (empty) LineIcons.Mic else LineIcons.SendHorizontal,
                            t(if (empty) "Microphone" else "Send"),
                            Modifier.size(22.dp),
                            tint = scheme.onSecondary,
                        )
                    }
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
        // Fill the touch target so Material adds no transparent gap above the button.
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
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

// Measure rich text once and give the timestamp its own line only when needed.
@Composable
private fun StampedText(gap: Dp, stamp: @Composable () -> Unit, body: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content = {
        Column { body() }
        Box { stamp() }
    }) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val message = children[0].measure(loose)
        val time = children[1].measure(loose)
        val row = message.width + 12.dp.roundToPx() + time.width
        val inline = row <= constraints.maxWidth
        val w = if (inline) row else maxOf(message.width, time.width)
        val h = if (inline) maxOf(message.height, time.height) else message.height + gap.roundToPx() + time.height
        layout(w, h) {
            message.placeRelative(0, 0)
            time.placeRelative(w - time.width, h - time.height)
        }
    }
}

@Composable
private fun MessageStamp(
    s: Settings,
    a: Account,
    m: Obj,
    chat: Obj?,
    time: Instant,
    mine: Boolean,
    color: Color,
    background: Color,
) {
    val font = s.metric("time").sp
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.End),
    ) {
        if (m.str("edited_at").isNotBlank())
            Text(t("edited"), fontSize = font, color = color, lineHeight = 1.3.em)
        Text(
            stamp(m.str("created_at")),
            color = color,
            fontSize = font,
            lineHeight = 1.3.em,
            fontWeight = FontWeight.Medium,
        )
        if (mine && chat?.optBoolean("is_bot_dm") != true) {
            val others = chat?.readRecipients(a.uid, time).orEmpty()
            val readers = others.filter { it.readThrough(time) }
            var show by remember { mutableStateOf(false) }
            Box {
                val read = readers.isNotEmpty() &&
                    (chat?.str("kind") != "group" || readers.size == others.size)
                Icon(
                    if (read) LineIcons.CheckCheck else LineIcons.Check,
                    if (readers.isEmpty()) null else readers.joinToString { it.str("display_name") },
                    Modifier.size((s.metric("time") + 3).dp)
                        .clickable(enabled = readers.isNotEmpty()) { show = !show },
                    tint = if (readers.isEmpty()) color else MaterialTheme.colorScheme.onSoftAccent.readableOn(background, color),
                )
                DropdownMenu(
                    expanded = show,
                    onDismissRequest = { show = false },
                    shadowElevation = 0.dp,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                        readers.forEach {
                            Avatar(a, it, it.str("display_name"), s.metric("read_avatar"))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Bubble(
    h: Hub,
    a: Account,
    m: Obj,
    d: Draft,
    authors: MessageAuthors = MessageAuthors(h.chats.firstOrNull { it.id == d.chat }),
) {
    val mine = m.str("sender_user_id") == a.uid && m.str("sender_bot_id").isBlank()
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
    val chat = authors.chat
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
    val scheme = MaterialTheme.colorScheme
    val sender = if (mine) a.user else authors.sender(m)
    val author = if (mine) t("You") else authors.name(m, sender)
    val background = s.bubbleColor(mine, scheme)
    val customColors = !s.appearance.fixed && !s.flag("material")
    val manualAttachment = !mine && customColors &&
        (s["attachment"].isNotBlank() || s["incoming"].isNotBlank())
    val standardSent = s.appearance.fixed ||
        (customColors && s["outgoing"].isBlank() && s["accent"].isBlank())
    val preferredInk = if (mine && standardSent) scheme.onSecondary else scheme.onBackground
    val foreground = preferredInk.readableOn(background, background.ink())
    val stampColor = foreground.copy(alpha = .76f).readableOn(background, foreground)
    val title = m.str("title").trim()
    val imageFile = m.str("image_file")
    val imageUrl = m.str("image_url")
    val attachments = m.items("attachments")
    val shares = m.items("shares")
    val inlineTime = text.isNotBlank() && attachments.isEmpty() && shares.isEmpty() &&
        title.isBlank() && imageFile.isBlank() && imageUrl.isBlank() && m.optJSONObject("quote") == null
    val titleOnly = title.isNotEmpty() && text.isBlank() && imageFile.isBlank() &&
        (imageUrl.isBlank() || !web(imageUrl)) && attachments.isEmpty() && shares.isEmpty() && m.optJSONObject("quote") == null
    val shape = RoundedCornerShape(
        topStart = 19.dp, topEnd = 19.dp,
        bottomStart = if (hasButtons) 4.dp else if (mine) 19.dp else 5.dp,
        bottomEnd = if (hasButtons) 4.dp else if (mine) 5.dp else 19.dp,
    )
    val side = s.metric("message_avatar")
    val showFace = group && LocalConfiguration.current.screenWidthDp >= 286 + side
    val align = if (mine) Alignment.End else Alignment.Start
    val face: @Composable () -> Unit = {
        PresenceAvatar(a, sender, author, side, scheme.background,
            showPresence = !mine && m.str("sender_bot_id").isBlank())
    }
    val stamp: @Composable () -> Unit = {
        MessageStamp(s, a, m, chat, time, mine, stampColor, background)
    }
    val inset = if (showFace) 8.dp else
        ((LocalConfiguration.current.screenWidthDp - 2 * s.metric("card_padding")) * .16f).coerceIn(0f, 90f).dp
    Row(
        Modifier.fillMaxWidth().padding(start = if (mine) inset else 0.dp, end = if (mine) 0.dp else inset),
        horizontalArrangement = Arrangement.spacedBy(8.dp, align),
    ) {
        if (showFace && !mine) face()
        Column(
            Modifier.weight(1f, fill = false).widthIn(max = 620.dp),
            horizontalAlignment = align,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Box {
                Column(
                    Modifier.then(if (hasButtons) Modifier.fillMaxWidth() else Modifier)
                        .clip(shape).background(background)
                        .semantics {
                            onLongClick(label = t("Message actions")) {
                                tapPos = Offset.Zero
                                menu = true
                                true
                            }
                        }
                        .pointerInput(m.id) {
                            detectTapGestures(
                                onLongPress = { pos ->
                                    tapPos = pos
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    menu = true
                                }
                            )
                        }
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .padding(start = 13.dp, end = 13.dp, top = 12.dp, bottom = 9.dp),
                ) {
                    if (group && !mine) {
                        Row(
                            Modifier.padding(bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                author, Modifier.weight(1f, fill = false),
                                fontWeight = FontWeight.SemiBold, fontSize = s.metric("author").sp,
                                color = scheme.onSoftAccent.readableOn(background, foreground),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (m.str("sender_bot_id").isNotBlank())
                                Text(t("Bot"), Modifier.background(scheme.softAccent, RoundedCornerShape(5.dp))
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                    color = scheme.onSoftAccent, fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold, lineHeight = 1.25.em)
                        }
                    }
                    CompositionLocalProvider(
                        LocalContentColor provides foreground,
                        LocalAttachmentBackground provides scheme.messageAttachment(mine, background, manualAttachment),
                    ) {
                        Column {
                            m.optJSONObject("quote")?.let {
                                Surface(
                                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    color = attachmentBackground,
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
                                                .background(scheme.primary.readableOn(attachmentBackground, scheme.onTertiaryContainer))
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
                                                color = scheme.onTertiaryContainer.copy(alpha = .85f)
                                                    .readableOn(attachmentBackground, scheme.onTertiaryContainer),
                                            )
                                        }
                                    }
                                }
                            }
                            if (titleOnly) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                ) {
                                    Text(
                                        title.replace('\n', ' ').replace('\r', ' '),
                                        Modifier.weight(1f, fill = false), maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                                        fontSize = s.metric("message").sp,
                                    )
                                    stamp()
                                }
                            } else if (title.isNotEmpty()) {
                                Text(title, Modifier.padding(bottom = 6.dp),
                                    fontWeight = FontWeight.SemiBold, fontSize = s.metric("message").sp)
                            }
                            val hasAboveImage =
                                m.optJSONObject("quote") != null ||
                                    m.str("title").isNotBlank()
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
                                                runCatching { linkMedia(imageUrl, true, true).image }
                                                    .getOrNull()
                                    }
                                    poster?.let {
                                        if (hasAboveImage) Spacer(Modifier.height(10.dp))
                                        Picture(it, "ext:$imageUrl")
                                    }
                                } else {
                                    if (hasAboveImage) Spacer(Modifier.height(10.dp))
                                    TextButton({ consent = true }) { Text(t("Load image"), color = foreground) }
                                }
                            }
                            if (text.isNotBlank()) {
                                if (imageFile.isNotBlank() || imageUrl.isNotBlank()) Spacer(Modifier.height(6.dp))
                                if (inlineTime) StampedText(s.metric("message_footer_gap").dp, stamp) {
                                    Formatted(h, text, background = background)
                                } else Formatted(h, text, background = background)
                            }
                            for (f in attachments) Media(h, a, f, false)
                            for (card in shares) ShareCard(h, a, m.id, card)
                        }
                    }
                    if (!titleOnly && !inlineTime) {
                        Box(Modifier.align(Alignment.End).padding(top = s.metric("message_footer_gap").dp)) {
                            stamp()
                        }
                    }
                }
                Box(Modifier.offset { IntOffset(tapPos.x.roundToInt(), tapPos.y.roundToInt()) }) {
                    TouchMenu(menu, { menu = false }) {
                        if (chat?.optBoolean("peer_deleted") != true) ActionRow("Reply", LineIcons.Reply, sheet = true) {
                            menu = false
                            if (!d.busy && d.loaded) {
                                d.reply = m.id
                                d.save()
                            }
                        }
                        if (text.isNotBlank()) {
                            ActionRow("Copy", LineIcons.Copy, sheet = true) {
                                menu = false
                                clipboard.setText(AnnotatedString(text))
                            }
                            ActionRow("Select", LineIcons.Text, sheet = true) { menu = false; select = true }
                        }
                        if (editable) ActionRow("Edit", LineIcons.Pencil, sheet = true) {
                            menu = false
                            d.startEdit(m)
                        }
                        if (mine || authors.canDeleteBotMessage(m, a.uid))
                            ActionRow("Delete", LineIcons.Trash2, sheet = true, danger = true) {
                                menu = false
                                confirm = true
                            }
                    }
                }
            }
            if (hasButtons) {
                val btnColors =
                    ButtonDefaults.buttonColors(
                        containerColor = scheme.tertiaryContainer,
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
                            Modifier.fillMaxWidth(),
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
        if (showFace && mine) face()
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
                        Tool(LineIcons.ArrowDownToLine, "Save") { save.launch(name) }
                    }
                }
        }
    } else if (voice(f)) {
        VoicePlayer(h, a, f, local) { save.launch(name) }
    } else {
        val fileRow: @Composable () -> Unit = {
            val foreground = LocalContentColor.current
            Row(
                Modifier.width(270.dp)
                    .padding(
                        start = if (local) 4.dp else 12.dp,
                        end = if (local) 28.dp else 2.dp,
                        top = 7.dp,
                        bottom = 7.dp,
                    ),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(LineIcons.File, null, Modifier.size(24.dp), tint = foreground)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        name,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                        fontSize = s.metric("filename").sp,
                        lineHeight = 1.3.em,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        size, fontSize = s.metric("bytes").sp, lineHeight = 1.3.em,
                        color = foreground.copy(alpha = .85f)
                            .readableOn(attachmentBackground, foreground),
                    )
                }
                if (!local) Tool(LineIcons.ArrowDownToLine, "Save", foreground) { save.launch(name) }
            }
        }
        if (local) fileRow()
        else
            Surface(
                Modifier.padding(vertical = 3.dp),
                shape = RoundedCornerShape(15.dp),
                color = attachmentBackground,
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
        Modifier.widthIn(max = 440.dp).fillMaxWidth()
            .heightIn(min = 80.dp, max = 320.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable { open = true },
    )
    if (open)
        Dialog({ open = false }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            DialogSystemBars(Color.Black)
            var scale by remember { mutableFloatStateOf(1f) }
            var pos by remember { mutableStateOf(Offset.Zero) }
            Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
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
                    Modifier.align(Alignment.TopEnd),
                ) {
                    Icon(LineIcons.X, t("Close"), tint = Color.White)
                }
            }
        }
}
