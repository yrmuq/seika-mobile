package io.github.yrmuq.seika

import android.Manifest.permission.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.selection.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.Role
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
}
    .getOrDefault("")

fun duration(n: Int) = "%d:%02d".format(n / 60, n % 60)

@Composable
fun Avatar(a: Account, item: Obj?, title: String, size: Int) {
    val path = item?.str("avatar_url").orEmpty()
    val avatar by
        produceState<ByteArray?>(null, a, path, a.avatarRevision) {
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
    val categories = remember(h.chats) { chatTabs(h.chats) }
    val picked = remember(a.key) { mutableStateListOf<String>() }
    val selected = h.chats.filter { it.id in picked }
    val now = muteClock(h.chats)
    LaunchedEffect(h.chats) { picked.retainAll(h.chats.map { it.id }.toSet()) }
    fun closeSearch() {
        search = false
        q = ""
    }
    BackHandler(enabled = search && selected.isEmpty()) { closeSearch() }
    fun toggle(id: String) {
        if (!picked.remove(id)) picked.add(id)
    }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    @Composable
    fun row(chat: Obj) {
        ChatRow(
            h,
            a,
            chat,
            chat.id in picked,
            chat.muted(now),
            tap = { if (picked.isEmpty()) h.open(chat.id) else toggle(chat.id) },
            hold = {
                keyboard?.hide()
                toggle(chat.id)
            },
        )
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected.isNotEmpty()) {
            SelectionBar(h, a, selected, now) { picked.clear() }
        } else {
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
            Tool(Icons.Default.Add, "Create") { m.find = true }
            Tool(Icons.Default.Settings, "Settings") { m.settings = true }
        }
    }
    AnimatedVisibility(
        search,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        SearchPill(q, { q = it }, ::closeSearch)
    }
    val scope = rememberCoroutineScope()
    val pages = rememberPagerState { categories.size }
    var last by rememberSaveable(a.key) { mutableStateOf("All") }
    LaunchedEffect(categories) {
        pages.scrollToPage(categories.indexOf(last).coerceAtLeast(0))
        snapshotFlow { pages.settledPage }.collect { last = categories.getOrNull(it) ?: "All" }
    }
    if (categories.size > 1) {
        val surface = MaterialTheme.colorScheme.surfaceContainerHigh
        val pill = MaterialTheme.colorScheme.primaryContainer
        val count = categories.size
        Box(
            Modifier.padding(12.dp, 6.dp)
                .fillMaxWidth()
                .clip(CircleShape)
                .background(surface)
                .padding(4.dp)
        ) {
            Box(
                Modifier.matchParentSize().drawBehind {
                    val width = size.width / count
                    val x =
                        (pages.currentPage + pages.currentPageOffsetFraction).coerceIn(
                            0f,
                            count - 1f,
                        )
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
                categories.forEachIndexed { i, label ->
                    val active = pages.currentPage == i
                    Text(
                        t(label),
                        Modifier.weight(1f)
                            .selectable(active, role = Role.Tab) {
                                scope.launch { pages.animateScrollToPage(i) }
                            }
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
    // Reserve exactly one heading above the first row on every page, even with custom fonts.
    val measurer = rememberTextMeasurer()
    val headingStyle = LocalTextStyle.current
    val headingHeight =
        with(LocalDensity.current) {
            val font = maxOf(s.metric("section"), s.metric("badge"))
            val textHeight =
                measurer.measure("Ag", style = headingStyle.copy(fontSize = font.sp)).size.height
            maxOf(18.dp, textHeight.toDp()) + 12.dp
        }
    val platform = LocalViewConfiguration.current
    val swipes =
        remember(platform) {
            object : ViewConfiguration by platform {
                override val minimumFlingVelocity
                    get() = platform.minimumFlingVelocity * .65f

                override val touchSlop
                    get() = platform.touchSlop * .85f
            }
        }
    CompositionLocalProvider(LocalViewConfiguration provides swipes) {
        HorizontalPager(
            pages,
            Modifier.fillMaxSize(),
            flingBehavior =
                PagerDefaults.flingBehavior(state = pages, snapPositionalThreshold = .14f),
            verticalAlignment = Alignment.Top,
            key = { categories.getOrNull(it) ?: "removed-$it" },
        ) { page ->
            val cat = categories.getOrNull(page) ?: return@HorizontalPager
            val sections =
                remember(h.chats, cat, q) {
                    chatSections(
                        h.chats.filter {
                            it.title(a.uid).contains(q, true) ||
                                it.str("last_message_preview").contains(q, true)
                        },
                        cat,
                    )
                }
            CompositionLocalProvider(LocalViewConfiguration provides platform) {
                val listState = rememberLazyListState()
                LazyColumn(
                    Modifier.fillMaxSize().stretchChatList(listState, search) {
                        if (picked.isEmpty()) {
                            if (search) closeSearch() else search = true
                        }
                    },
                    state = listState,
                    overscrollEffect = null,
                ) {
                    if (cat != "All") {
                        item("category-top") { Spacer(Modifier.height(headingHeight)) }
                        for (chats in sections.values) {
                            items(chats, key = { it.id }) { chat -> row(chat) }
                        }
                        return@LazyColumn
                    }
                    for ((section, chats) in sections) {
                        val folded = a.key + ".fold." + cat + "." + section
                        val hidden = s.flag(folded) && q.isEmpty()
                        item("section-$section") {
                            Row(
                                Modifier.fillMaxWidth()
                                    .height(headingHeight)
                                    .clickable { s[folded] = (!hidden).toString() }
                                    .padding(14.dp, 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (hidden) Icons.Default.ChevronRight
                                    else Icons.Default.ExpandMore,
                                    null,
                                    Modifier.size(18.dp),
                                )
                                Text(
                                    t(section),
                                    Modifier.weight(1f).padding(start = 6.dp),
                                    fontSize = s.metric("section").sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val count = chats.sumOf { it.unreadBadge() }
                                if (count > 0)
                                    Text(
                                        count.toString(),
                                        fontSize = s.metric("badge").sp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                            }
                        }
                        if (!hidden) items(chats, key = { it.id }) { chat -> row(chat) }
                    }
                }
            }
        }
    }
}

fun category(c: Obj) =
    when {
        c.optBoolean("is_bot_dm") -> "Bots"
        c.str("kind") == "group" -> "Groups"
        else -> "People"
    }

fun chatTabs(chats: List<Obj>): List<String> {
    val present = chats.map(::category).toSet()
    return if (present.size < 2) listOf("All")
    else listOf("All") + listOf("People", "Groups", "Bots").filter { it in present }
}

fun chatSections(chats: List<Obj>, cat: String): Map<String, List<Obj>> {
    val grouped =
        chats
            .filter { cat == "All" || category(it) == cat }
            .groupBy {
                val k = category(it)
                if (it.unreadBadge() == 0) k
                else
                    when (k) {
                        "Groups" -> "Unread groups"
                        "Bots" -> "Unread bots"
                        else -> "Unread"
                    }
            }
    return listOf("Unread groups", "Unread", "Unread bots", "Groups", "People", "Bots")
        .mapNotNull { label -> grouped[label]?.let { label to it } }
        .toMap()
}

@Composable
private fun ChatRow(
    h: Hub,
    a: Account,
    chat: Obj,
    checked: Boolean,
    muted: Boolean,
    tap: () -> Unit,
    hold: () -> Unit,
) {
    val s = h.config
    val title = chat.title(a.uid)
    val group = chat.str("kind") == "group"
    val peer = if (group) chat else chat.peer(a.uid) ?: chat.items("bots").firstOrNull()
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = s.metric("chat_row_height").dp)
            .background(
                if (checked) MaterialTheme.colorScheme.primaryContainer
                else androidx.compose.ui.graphics.Color.Transparent
            )
            .combinedClickable(onClick = tap, onLongClick = hold, onLongClickLabel = t("Select"))
            .padding(14.dp, ((s.metric("chat_row_height") - 46) / 2).coerceIn(2, 10).dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box {
            Avatar(a, peer, title, s.metric("chat_avatar"))
            if (checked)
                Icon(
                    Icons.Default.Check,
                    t("Selected"),
                    Modifier.align(Alignment.BottomEnd)
                        .size(19.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                        .padding(2.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            else if (category(chat) == "People" && peer?.optBoolean("online") == true)
                Box(
                    Modifier.size(12.dp)
                        .align(Alignment.BottomEnd)
                        .clip(CircleShape)
                        .background(Green)
                        .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
                )
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    Modifier.weight(1f, fill = false),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = s.metric("chat_name").sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (muted)
                    Icon(
                        Icons.Default.VolumeOff,
                        t("Notifications muted"),
                        Modifier.padding(start = 5.dp).size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
            }
            Text(
                chat.optJSONObject("last_call_history")?.let {
                    if (it.optBoolean("active")) t("Call started")
                    else historyLabel(it, a.uid, group)
                } ?: chat.str("last_message_preview"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = s.metric("preview").sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            if (
                chat.str("active_call_id").isNotEmpty() ||
                    chat.optJSONObject("last_call_history")?.optBoolean("active") == true
            )
                Icon(Icons.Default.Call, t("Call"), tint = Green)
            else {
                val hist = chat.optJSONObject("last_call_history")
                if (
                    hist != null &&
                        !hist.optBoolean("answered") &&
                        !group &&
                        hist.str("initiator") != a.uid
                )
                    Icon(
                        Icons.Default.CallMissed,
                        t("Missed call"),
                        tint = Red,
                        modifier = Modifier.size(18.dp),
                    )
                Text(stamp(chat.str("last_message_at")), fontSize = s.metric("time").sp)
            }
            if (chat.optInt("unread_count") > 0)
                Badge {
                    Text(chat.optInt("unread_count").toString(), fontSize = s.metric("badge").sp)
                }
            else if (chat.optBoolean("manual_unread")) Badge(Modifier.size(10.dp))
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
    var attempt by remember { mutableIntStateOf(0) }
    var token by remember { mutableStateOf("") }
    LaunchedEffect(q, mode) {
        if (mode == 2) return@LaunchedEffect
        delay(220)
        runCatching {
            users = a.list("users?q=" + URLEncoder.encode(q, "UTF-8")).filter { it.id != a.uid }
        }
            .onFailure { if (isActive) h.error = t("Search failed") }
    }
    LaunchedEffect(mode) {
        if (mode != 0) runCatching { bots = a.list("bots") }
    }
    fun open(chat: Obj) {
        h.reload()
        h.open(chat.id)
        close()
    }
    Page(t("Create"), close) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("Direct Chat", "Group", "Bot").forEachIndexed { i, v ->
                FilterChip(
                    i == mode,
                    {
                        mode = i
                        title = ""
                        q = ""
                        token = ""
                        attempt = 0
                    },
                    label = { Text(t(v)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (mode == 1) Form(title, "Name") { title = it }
        if (mode == 2) BotField(title, "Name", attempt) { title = it }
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
            BotField(q, "Username", attempt) { q = it }
            Button({
                if (title.isBlank() || q.isBlank()) {
                    attempt++
                    return@Button
                }
                h.task {
                    val result =
                        a.post("bots", json("username" to q.trim(), "name" to title.trim()))
                    token = result.str("api_token")
                    h.reload()
                    bots = a.list("bots")
                }
            }) {
                Text(t("Create bot"))
            }
            if (token.isNotBlank()) SelectionContainer { Text(token) }
        } else SearchPill(q, { q = it })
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
                    else h.task { open(a.post("bots/${person.id}/open")) }
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Avatar(a, person, title, h.config.metric("people_avatar"))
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
                Avatar(
                    a,
                    user,
                    name,
                    h.config.metric(if (user.has("bot_id")) "bot_avatar" else "profile_avatar"),
                )
                Column {
                    Heading(name)
                    Text("@" + user.str("username"))
                }
            }
        }
        if (c.optBoolean("is_bot_dm")) c.items("bots").firstOrNull()?.let { BotProfile(h, a, it) }
        val shared = c.str("governance_mode") == "communist"
        if (group && (shared || c.str("owner_id") == a.uid)) {
            if (!shared) AvatarPicker(h, a, "chats/$chat")
            Membership(h, a, c) { load() }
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
        }
        if (group) {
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
