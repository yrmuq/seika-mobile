package io.github.yrmuq.seika

import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.net.URLEncoder
import kotlinx.coroutines.*

@Composable
fun AvatarPicker(h: Hub, a: Account, route: String) {
    val pick =
        rememberLauncherForActivityResult(GetContent()) { uri ->
            if (uri != null)
                h.task {
                    val bytes =
                        withContext(Dispatchers.IO) {
                            h.app.contentResolver.openInputStream(uri)!!.use {
                                it.readNBytes(5242881)
                            }
                        }
                    a.changeAvatar(route, bytes)
                    withContext(Dispatchers.IO) { AvatarCache.evictAccount(h.app, a.key) }
                    if (route == "users/me") {
                        a.data.put("user", Obj(a.request(route)))
                        a.persist()
                        a.avatarRevision++
                    }
                    h.reload()
                }
        }
    if (route == "users/me") {
        val scheme = MaterialTheme.colorScheme
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(Modifier.clip(MaterialTheme.shapes.large).clickable { pick.launch("image/*") }
                .padding(12.dp, 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box {
                    Avatar(a, a.user, a.user.str("display_name"), h.config.metric("profile_avatar"))
                    Icon(androidx.compose.material.icons.Icons.Default.PhotoCamera, null,
                        Modifier.align(Alignment.BottomEnd).size(34.dp).background(scheme.secondary, CircleShape)
                            .border(3.dp, scheme.surfaceContainerLow, CircleShape).padding(8.dp),
                        tint = scheme.onSecondary)
                }
                Text(t("Change avatar"), fontSize = 14.sp, color = scheme.onSoftAccent)
            }
        }
    } else OutlinedButton({ pick.launch("image/*") }) { Text(t("Change avatar")) }
}

@Composable
fun Membership(h: Hub, a: Account, c: Obj, refresh: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var users by remember(query, adding) { mutableStateOf(emptyList<Obj>()) }
    val shared = c.str("governance_mode") == "communist"
    val current = c.items("members") + c.items("bots")
    val existing = current.map { it.str("bot_id").ifEmpty { it.str("user_id") } }
    Row {
        TextButton({
            adding = !adding
            removing = false
        }) {
            Text(t("Add member"))
        }
        TextButton({
            removing = !removing
            adding = false
        }) {
            Text(t("Remove member"))
        }
    }
    if (adding) {
        SearchPill(query, { query = it })
        LaunchedEffect(query) {
            delay(300)
            runCatching {
                val people = a.list("users?q=" + URLEncoder.encode(query, "UTF-8"))
                val bots =
                    a.list("bots").filter {
                        it.str("name").contains(query, true) ||
                            it.str("username").contains(query, true)
                    }
                if (isActive) users = people + bots
            }
                .onFailure { if (isActive) h.error = "[SEIKA-MOB-1401] " + t("Search failed") }
        }
    }
    if (!adding && !removing) return
    val options =
        if (adding) users.filter { it.id !in existing }
        else current.filter { it.str("user_id") != a.uid }
    for (p in options) {
        val bot = p.has("bot_id") || p.has("name")
        val field = if (bot) "bot_id" else "user_id"
        val id = p.str(field).ifEmpty { p.id }
        val path = "chats/" + c.id
        val base = path + if (bot) "/bots" else "/members"
        val name = p.str("display_name").ifBlank { p.str("name") } + " · @" + p.str("username")
        var ask by remember(id, adding) { mutableStateOf(false) }
        TextButton({ ask = true }) { Text(name) }
        if (ask)
            Confirm(
                t(if (adding) "Add member" else "Remove member") + " · " + name,
                { ask = false },
            ) {
                val add = adding
                adding = false
                removing = false
                h.task {
                    if (shared) {
                        val kind = (if (add) "add_" else "remove_") + (if (bot) "bot" else "member")
                        a.post("$path/votes", json("kind" to kind, "target_$field" to id))
                        refresh()
                    } else if (add) a.post(base, json(field to id))
                    else a.request("$base/$id", "DELETE")
                    h.reload()
                }
            }
    }
}

@Composable
fun BotProfile(h: Hub, a: Account, bot: Obj) {
    val route = "bots/" + bot.str("bot_id")
    val info by
        produceState<Obj?>(null, route) {
            value = runCatching { Obj(a.request(route)) }.getOrNull()
        }
    val data = info ?: return
    if (bot.str("owner_id") != a.uid) {
        Text(data.str("description"))
        return
    }
    AvatarPicker(h, a, route)
    val edits = remember(data) { mutableStateMapOf<String, String>() }
    val flags = remember(data) { mutableStateMapOf<String, Boolean>() }
    for ((field, label) in
        mapOf(
            "name" to "Name",
            "username" to "Username",
            "description" to "Description",
        )) {
        Form(edits[field] ?: data.str(field), label) { edits[field] = it }
    }
    for ((field, label) in
        mapOf(
            "is_private" to "Private",
            "critical_push" to "Critical alerts",
        )) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t(label), Modifier.weight(1f))
            val defaultVal = field == "is_private"
            if (field == "is_private")
                Checkbox(flags[field] ?: data.optBoolean(field, defaultVal), { flags[field] = it })
            else Switch(flags[field] ?: data.optBoolean(field), { flags[field] = it })
        }
    }
    Button(
        {
            h.task {
                val body = Obj()
                edits.forEach { (k, v) -> body.put(k, v) }
                flags.forEach { (k, v) -> body.put(k, v) }
                a.request(route, "PATCH", body)
                h.reload()
            }
        },
        enabled = edits.isNotEmpty() || flags.isNotEmpty(),
    ) {
        Text(t("Save"))
    }
    var value by remember(route) { mutableStateOf("") }
    if (value.isNotEmpty()) SelectionContainer { Text(value) }
    for ((action, label) in
        mapOf(
            "reroll-token" to
                (if (value.isEmpty() && data.str("token_prefix").isBlank()) "Issue bot token"
                else "Replace bot token"),
            "delete" to "Delete bot",
        )) {
        var ask by remember { mutableStateOf(false) }
        TextButton({ ask = true }) { Text(t(label)) }
        if (ask)
            Confirm(t(label), { ask = false }) {
                h.task {
                    if (action == "delete") {
                        a.request(route, "DELETE")
                        h.open("")
                        h.reload()
                    } else {
                        value = a.post("$route/$action").str("api_token")
                    }
                }
            }
    }
}
