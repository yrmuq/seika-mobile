package io.github.yrmuq.seika

import android.Manifest.permission.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import coil3.compose.AsyncImage
import java.net.URLEncoder
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import org.json.JSONArray

fun stamp(value: String) = runCatching {
    Instant.parse(value).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
}.getOrDefault("")

fun duration(n: Int) = "%d:%02d".format(n / 60, n % 60)

fun callLabel(call: Obj) =
    when {
        call.optBoolean("active") -> t("Call started")
        call.optBoolean("answered") -> t("Call ended")
        else -> t("Missed call")
    }

@Composable
fun Avatar(a: Account, item: Obj?, title: String, size: Int) {
    val path = item?.str("avatar_url").orEmpty()
    val avatar by
        produceState<ByteArray?>(null, a, path) {
            value = if (path.isNotBlank()) runCatching { a.avatar(path) }.getOrNull() else null
        }
    Box(
        Modifier.size(size.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (avatar != null)
            AsyncImage(avatar, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else
            Text(
                title.take(1).uppercase(),
                fontSize = (size * 0.44).sp,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
    }
}

@Composable
fun Home(h: Hub, a: Account, m: MobileModel) {
    val s = h.config
    var switcher by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var q by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    fun kind(obj: Obj) =
        when {
            obj.optBoolean("is_bot_dm") -> "Bots"
            obj.str("kind") == "group" -> "Groups"
            else -> ""
        }
    val categories =
        listOf("", "Groups", "Bots").filter { cat ->
            cat.isBlank() || h.chats.any { kind(it) == cat }
        }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.clickable { switcher = true }) {
            Avatar(a, a.user, a.user.str("display_name"), s.metric("header_avatar"))
            DropdownMenu(switcher, { switcher = false }) {
                h.accounts.forEach { account ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    account.user.str("display_name") +
                                        "  " +
                                        (h.unread[account.key]?.takeIf { it > 0 } ?: "")
                                )
                                Text(account.server, fontSize = 12.sp)
                            }
                        },
                        onClick = {
                            switcher = false
                            h.choose(account)
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(t("Add account")) },
                    onClick = {
                        switcher = false
                        m.adding = true
                    },
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) { Heading("Seika") }
        Tool(Icons.Default.Add, "New chat") { m.find = true }
        Tool(Icons.Default.Search, "Search") {
            search = !search
            q = ""
        }
        Tool(Icons.Default.Settings, "Settings") { m.settings = true }
    }
    if (search) Form(q, "Search") { q = it }
    if (categories.size > 1)
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            categories.forEach { cat ->
                FilterChip(
                    category == cat,
                    { category = cat },
                    label = { Text(t(cat.ifBlank { "All" })) },
                )
            }
        }
    LazyColumn {
        items(
            h.chats.filter {
                (category.isBlank() || category !in categories || kind(it) == category) &&
                    (it.title(a.uid).contains(q, true) ||
                        it.str("last_message_preview").contains(q, true))
            },
            key = { it.id },
        ) { chat ->
            val title = chat.title(a.uid)
            val group = chat.str("kind") == "group"
            val peer = if (group) chat else chat.peer(a.uid) ?: chat.items("bots").firstOrNull()
            Row(
                Modifier.fillMaxWidth().clickable { h.open(chat.id) }.padding(14.dp, 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Avatar(a, peer, title, s.metric("chat_avatar"))
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = s.metric("chat_name").sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        chat.optJSONObject("last_call_history")?.let(::callLabel)
                            ?: chat.str("last_message_preview"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = s.metric("preview").sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    if (chat.str("active_call_id").isNotEmpty())
                        Icon(Icons.Default.Call, t("Call"), tint = Green)
                    else Text(stamp(chat.str("last_message_at")), fontSize = s.metric("time").sp)
                    if (chat.optInt("unread_count") > 0)
                        Badge { Text(chat.optInt("unread_count").toString()) }
                }
            }
        }
    }
}

@Composable
fun Directory(h: Hub, a: Account, close: () -> Unit) {
    var q by remember { mutableStateOf("") }
    var mode by remember { mutableIntStateOf(0) }
    var users by remember { mutableStateOf(listOf<Obj>()) }
    var bots by remember { mutableStateOf(listOf<Obj>()) }
    var title by remember { mutableStateOf("") }
    var shared by remember { mutableStateOf(false) }
    val members = remember { mutableStateListOf<String>() }
    val selected = remember { mutableStateListOf<String>() }
    var token by remember { mutableStateOf("") }
    LaunchedEffect(q, mode) {
        delay(220)
        runCatching {
                users = a.list("users?q=" + URLEncoder.encode(q, "UTF-8")).filter { it.id != a.uid }
            }
            .onFailure { if (isActive) h.error = t("Search failed") }
        if (mode != 0) runCatching { bots = a.list("bots") }
    }
    fun open(chat: Obj) {
        h.reload()
        h.open(chat.id)
        close()
    }
    Page(t("New chat"), close) {
        Row {
            listOf("People", "Groups", "Bots").forEachIndexed { i, v ->
                FilterChip(
                    i == mode,
                    {
                        mode = i
                        title = ""
                    },
                    label = { Text(t(v)) },
                )
            }
        }
        if (mode != 0) Form(title, "Name") { title = it }
        if (mode == 1) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(shared, { shared = it })
                Text(t("Shared governance"))
            }
            Button(
                {
                    h.task {
                        open(
                            a.post(
                                "chats/group",
                                json(
                                    "name" to title,
                                    "governance_mode" to if (shared) "communist" else "owner",
                                    "member_ids" to JSONArray(members.toList()),
                                    "bot_ids" to JSONArray(selected.toList()),
                                ),
                            )
                        )
                    }
                },
                enabled = title.isNotBlank(),
            ) {
                Text(t("Create group"))
            }
        }
        if (mode == 2) {
            Form(q, "Username") { q = it }
            Button({
                h.task {
                    val result = a.post("bots", json("username" to q, "name" to title))
                    token = result.str("api_token")
                    bots = a.list("bots")
                }
            }) {
                Text(t("Create bot"))
            }
            if (token.isNotBlank()) SelectionContainer { Text(token) }
        } else Form(q, "Search") { q = it }
        val items =
            when (mode) {
                0 -> users
                1 -> users + bots
                else -> bots
            }
        for (person in items) {
            val bot = person.has("name")
            val title = person.str(if (bot) "name" else "display_name")
            val set = if (bot) selected else members
            Row(
                Modifier.fillMaxWidth().clickable {
                    if (mode == 1) {
                        if (!set.remove(person.id)) set.add(person.id)
                    } else if (!bot)
                        h.task { open(a.post("chats/direct", json("peer_user_id" to person.id))) }
                    else
                        h.chats
                            .find {
                                it.optBoolean("is_bot_dm") &&
                                    it.items("bots").any { b -> b.str("bot_id") == person.id }
                            }
                            ?.let(::open)
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Avatar(a, person, title, h.config.metric("chat_avatar"))
                Column(Modifier.weight(1f)) {
                    Text(title)
                    Text("@" + person.str("username"))
                }
                if (mode == 1) Checkbox(person.id in set, null)
            }
        }
    }
}

@Composable
fun Profile(h: Hub, a: Account, c: Obj, close: () -> Unit) {
    var votes by remember { mutableStateOf(listOf<Obj>()) }
    var title by remember { mutableStateOf("") }
    val group = c.str("kind") == "group"
    val chat = c.id
    fun load() {
        h.task { votes = a.list("chats/$chat/votes") }
    }
    LaunchedEffect(chat) { if (group && c.str("governance_mode") == "communist") load() }
    Page(c.title(a.uid), close) {
        for (user in c.items("members") + c.items("bots")) {
            if (!group && user.str("user_id") == a.uid) continue
            val name = user.str("display_name").ifBlank { user.str("name") }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Avatar(a, user, name, h.config.metric("profile_avatar"))
                Column {
                    Heading(name)
                    Text("@" + user.str("username"))
                }
            }
        }
        if (group) {
            Form(title, "Name") { title = it }
            Button(
                {
                    h.task {
                        if (c.str("governance_mode") == "communist") {
                            a.post(
                                "chats/$chat/votes",
                                json("kind" to "change_name", "initial_name" to title),
                            )
                            load()
                        } else a.request("chats/$chat", "PATCH", json("name" to title))
                        h.reload()
                    }
                },
                enabled = title.isNotBlank(),
            ) {
                Text(t("Rename"))
            }
            for (v in votes) {
                Text(v.str("kind") + " · " + v.str("status"))
                fun cast(body: Obj) {
                    h.task {
                        a.post("votes/" + v.id + "/cast", body)
                        load()
                        h.reload()
                    }
                }
                if (v.items("options").isEmpty())
                    Row {
                        TextButton({ cast(json("approve" to true)) }) {
                            Text("✓ " + v.optInt("yes_votes"))
                        }
                        TextButton({ cast(json("approve" to false)) }) {
                            Text("× " + v.optInt("no_votes"))
                        }
                    }
                v.items("options").forEach { o ->
                    TextButton({ cast(json("option_id" to o.id)) }) {
                        Text(o.str("label") + " · " + o.optInt("votes"))
                    }
                }
            }
            var confirm by remember { mutableStateOf(false) }
            TextButton({ confirm = true }) { Text(t("Leave group")) }
            if (confirm)
                Confirm(t("Leave group"), { confirm = false }) {
                    h.task {
                        a.post("chats/$chat/leave")
                        h.open("")
                        h.reload()
                    }
                }
        }
    }
}

@Composable
fun Confirm(label: String, cancel: () -> Unit, go: () -> Unit) {
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(label) },
        confirmButton = {
            TextButton({
                cancel()
                go()
            }) {
                Text(t("Confirm"))
            }
        },
        dismissButton = { TextButton(cancel) { Text(t("Cancel")) } },
    )
}
