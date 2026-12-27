package io.github.yrmuq.seika

import androidx.activity.compose.BackHandler
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import kotlinx.coroutines.delay
import org.json.JSONArray

internal fun Obj.muted(now: Long = Instant.now().epochSecond): Boolean {
    val until = optLong("muted_until")
    return until == -1L || until > now
}

internal fun Obj.unreadBadge() =
    optInt("unread_count").coerceAtLeast(if (optBoolean("manual_unread")) 1 else 0)

internal fun shareableGroups(chats: List<Obj>, uid: String): List<Obj> =
    chats.filter {
        it.str("kind") == "group" &&
            (!it.optBoolean("is_private", true) ||
                it.str("governance_mode") == "communist" ||
                it.str("owner_id") == uid)
    }

@Composable
internal fun muteClock(chats: List<Obj>): Long {
    val clock by
        produceState(Instant.now().epochSecond, chats) {
            while (true) {
                value = Instant.now().epochSecond
                val next =
                    chats.map { it.optLong("muted_until") }.filter { it > value }.minOrNull()
                        ?: break
                delay((next * 1000 - System.currentTimeMillis()).coerceAtLeast(1))
            }
        }
    return clock
}

@Composable
internal fun SegmentedPill(
    labels: List<String>,
    selected: Int,
    position: Float = selected.toFloat(),
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    val s = LocalContext.current.hub.config
    val surface = MaterialTheme.colorScheme.surfaceContainerHigh
    val pill = MaterialTheme.colorScheme.primaryContainer
    val count = labels.size.coerceAtLeast(1)
    Box(
        modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(surface)
            .padding(4.dp)
    ) {
        Box(
            Modifier.matchParentSize().drawBehind {
                val width = size.width / count
                val x = position.coerceIn(0f, (count - 1).toFloat())
                drawRoundRect(
                    pill,
                    Offset(width * x, 0f),
                    Size(width, size.height),
                    CornerRadius(size.height / 2),
                )
            }
        )
        Row(
            Modifier.fillMaxWidth().selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { i, label ->
                val active = selected == i
                Text(
                    t(label),
                    Modifier.weight(1f)
                        .selectable(active, role = Role.Tab) { onSelect(i) }
                        .heightIn(min = (s.metric("tabs_height") - 8).dp)
                        .wrapContentHeight(Alignment.CenterVertically),
                    fontSize = s.metric("tab").sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color =
                        if (active) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
internal fun SearchPill(
    value: String,
    change: (String) -> Unit,
    autofocus: Boolean = true,
    modifier: Modifier = Modifier.padding(12.dp, 6.dp),
    close: (() -> Unit)? = null,
) {
    val s = LocalContext.current.hub.config
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val currentClose by rememberUpdatedState(close)
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .height(s.metric("tabs_height").dp)
            .clip(CircleShape)
            .background(scheme.surfaceContainerHigh)
            .padding(horizontal = 14.dp)
            .pointerInput(Unit) {
                if (currentClose == null) return@pointerInput
                var drag = 0f
                detectVerticalDragGestures(
                    onDragStart = { drag = 0f },
                    onDragEnd = { if (drag > 32.dp.toPx()) currentClose?.invoke() },
                ) { c, dy ->
                    c.consume()
                    drag += dy
                }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Default.Search, null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty())
                Text(
                    t("Search"),
                    color = scheme.onSurfaceVariant,
                    fontSize = s.metric("tab").sp,
                    maxLines = 1,
                )
            BasicTextField(
                value,
                change,
                Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true,
                textStyle = TextStyle(color = scheme.onSurface, fontSize = s.metric("tab").sp),
                cursorBrush = SolidColor(scheme.primary),
            )
        }
    }
    LaunchedEffect(autofocus) {
        if (autofocus) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
}

@Composable
internal fun BotField(value: String, label: String, attempt: Int, change: (String) -> Unit) {
    val pulse = remember { Animatable(0f) }
    val empty = value.isBlank()
    LaunchedEffect(attempt) {
        pulse.snapTo(0f)
        if (attempt > 0 && empty)
            repeat(2) {
                pulse.animateTo(1f, tween(145))
                pulse.animateTo(0f, tween(230))
            }
    }
    val strength = if (empty) pulse.value else 0f
    val scheme = MaterialTheme.colorScheme
    OutlinedTextField(
        value,
        change,
        Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(t(label)) },
        colors =
            OutlinedTextFieldDefaults.colors(
                focusedBorderColor =
                    androidx.compose.ui.graphics.lerp(scheme.primary, Red, strength),
                unfocusedBorderColor =
                    androidx.compose.ui.graphics.lerp(scheme.outline, Red, strength),
            ),
    )
}

@Composable
internal fun ShareCard(h: Hub, a: Account, messageId: String, card: Obj) {
    val kind = card.str("kind")
    val isGroup = kind == "group"
    val exists = card.optBoolean("exists", true)
    val name = card.str("name").ifBlank { t(if (isGroup) "Group" else "Bot") }
    val alreadyMember =
        isGroup && (h.chats.any { it.id == card.id } || card.optBoolean("is_member"))
    val subtitle =
        if (!exists) t("Unavailable")
        else if (isGroup) "${card.optInt("member_count")} ${t("members")} · ${t("Group")}"
        else "@${card.str("username")} · ${t("Bot")}"
    val scheme = MaterialTheme.colorScheme
    Surface(
        Modifier.widthIn(min = 216.dp, max = 286.dp).padding(vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = scheme.tertiaryContainer,
        contentColor = scheme.onTertiaryContainer,
        border = BorderStroke(1.dp, scheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Avatar(a, card, name, 40)
            Column(Modifier.weight(1f)) {
                Text(
                    name,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = scheme.onTertiaryContainer.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (exists) {
                FilledTonalButton(
                    onClick = {
                        h.task {
                            val result =
                                if (isGroup)
                                    a.post(
                                        "chats/${card.id}/join",
                                        json("from_message_id" to messageId),
                                    )
                                else
                                    a.post(
                                        "bots/${card.id}/open",
                                        json("from_message_id" to messageId),
                                    )
                            h.reload()
                            h.open(result.id)
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Text(
                        t(if (isGroup && !alreadyMember) "Join" else "Open"),
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun RowScope.SelectionBar(
    h: Hub,
    a: Account,
    selected: List<Obj>,
    now: Long,
    clear: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    val allMuted = selected.all { it.muted(now) }
    fun apply(action: String, seconds: Int = 0) {
        menu = false
        if (pending || selected.isEmpty()) return
        val ids = selected.map { it.id }
        pending = true
        h.task {
            try {
                h.chatAction(a, ids, action, seconds)
                clear()
            } finally {
                pending = false
            }
        }
    }
    BackHandler { clear() }
    Tool(Icons.Default.Close, "Close", action = clear)
    Box(Modifier.weight(1f)) { Heading(selected.size.toString()) }
    Box {
        Tool(
            if (allMuted) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
            if (allMuted) "Enable notifications" else "Mute notifications",
        ) {
            if (allMuted) apply("mute") else menu = true
        }
        DropdownMenu(menu, { menu = false }) {
            for ((label, seconds) in
                listOf("1 hour" to 3600, "8 hours" to 28800, "1 day" to 86400, "Forever" to -1)) {
                DropdownMenuItem(text = { Text(t(label)) }, onClick = { apply("mute", seconds) })
            }
        }
    }
    Tool(Icons.Default.RadioButtonChecked, "Mark as unread") { apply("unread") }
    Tool(Icons.Default.Delete, "Delete") {
        when {
            selected.any {
                it.str("kind") == "group" &&
                    it.str("governance_mode") == "owner" &&
                    it.str("owner_id") == a.uid &&
                    it.items("members").size > 1
            } -> h.error = t("Transfer ownership before leaving the group")
            h.calls.owner === a && selected.any { it.id == h.calls.chat } ->
                h.error = t("Leave the call first")
            else -> deleting = true
        }
    }
    val queued by remember(a.key) { h.db.pending(a.key) }.collectAsState(emptyList())
    val outgoing = queued.count { row -> selected.any { it.id == Obj(row.value).str("chat") } }
    if (deleting)
        Confirm(
            t(
                if (selected.any { it.str("kind") == "group" })
                    "Delete selected chats and leave selected groups?"
                else "Delete selected chats for yourself?"
            ) + if (outgoing > 0) "\n" + t("Pending messages to cancel") + " · $outgoing" else "",
            { deleting = false },
        ) {
            apply("delete")
        }
}

internal suspend fun Hub.chatAction(
    a: Account,
    ids: List<String>,
    action: String,
    seconds: Int = 0,
) {
    val body = json("action" to action, "chat_ids" to JSONArray(ids))
    if (action == "mute") body.put("seconds", seconds)
    if (action == "delete") {
        a.sending.withLock {
            a.post("chats/actions", body)
            cancelQueued(a, ids)
        }
    } else a.post("chats/actions", body)
    if (action == "delete" || (action == "mute" && seconds != 0)) clearAlerts(a, ids)
    if (action == "delete") clearLocalChats(a, ids)
    if (active === a) reload()
}

internal fun Hub.clearAlerts(a: Account, ids: List<String>) {
    ids.forEach { alerts.dismiss(a, it) }
    incoming
        ?.takeIf { it.account === a && it.chat in ids }
        ?.let { alerts.cancelCall(a, it.call, permanent = false) }
}

internal suspend fun Hub.cancelQueued(a: Account, ids: List<String>) {
    val removed = db.removeOutgoing(a.key, ids)
    withContext(Dispatchers.IO) {
        for (row in removed) {
            for (file in Obj(row.value).items("attachments")) {
                val path = file.str("local")
                if (path.isNotBlank() && isInsideStaging(File(path), staging(a))) File(path).delete()
            }
        }
    }
}

internal suspend fun Hub.clearLocalChats(a: Account, ids: List<String>) {
    a.sending.withLock { cancelQueued(a, ids) }
    if (active === a) {
        if (selected in ids) open("")
        chats = chats.filterNot { it.id in ids }
    }
    db.get(a.key, "chats")?.let { cached ->
        val kept = JSONArray(cached).objects().filterNot { it.id in ids }
        db.put(Local(a.key, "chats", JSONArray(kept).toString()))
    }
    for (id in ids) {
        db.delete(a.key, "history/$id")
        db.delete(a.key, "draft/$id")
        config[a.key + ".position." + id] = ""
    }
}
