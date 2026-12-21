package io.github.yrmuq.seika

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import java.time.Instant
import kotlinx.coroutines.delay
import org.json.JSONArray

internal fun Obj.muted(now: Long = Instant.now().epochSecond): Boolean {
    val until = optLong("muted_until")
    return until == -1L || until > now
}

internal fun Obj.unreadBadge() =
    optInt("unread_count").coerceAtLeast(if (optBoolean("manual_unread")) 1 else 0)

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
internal fun SearchPill(value: String, change: (String) -> Unit, close: (() -> Unit)? = null) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val currentClose by rememberUpdatedState(close)
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    TextField(
        value,
        change,
        modifier =
            Modifier.fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .focusRequester(focus)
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
        leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(19.dp)) },
        placeholder = { Text(t("Search")) },
        singleLine = true,
        shape = CircleShape,
        colors =
            TextFieldDefaults.colors(
                focusedContainerColor = color,
                unfocusedContainerColor = color,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
    )
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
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
    if (deleting)
        Confirm(
            t(
                if (selected.any { it.str("kind") == "group" })
                    "Delete selected chats and leave selected groups?"
                else "Delete selected chats for yourself?"
            ),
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
    a.post("chats/actions", body)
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

internal suspend fun Hub.clearLocalChats(a: Account, ids: List<String>) {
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
