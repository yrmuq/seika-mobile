package io.github.yrmuq.seika

import android.Manifest.permission.*
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.selection.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import java.net.URLEncoder
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import org.json.JSONArray

fun stamp(value: String) = runCatching {
    Instant.parse(value).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
}
    .getOrDefault("")

fun duration(n: Int) = "%d:%02d".format(n / 60, n % 60)

@Composable
fun AvatarImage(bytes: ByteArray, sizeDp: Int) {
    val ctx = LocalContext.current
    val px = with(LocalDensity.current) { sizeDp.dp.roundToPx().coerceAtLeast(32) }
    val request =
        remember(bytes, px) {
            ImageRequest.Builder(ctx)
                .data(bytes)
                .size(px, px)
                .scale(Scale.FILL)
                .precision(Precision.EXACT)
                .build()
        }
    AsyncImage(
        model = request,
        contentDescription = null,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
        filterQuality = FilterQuality.High,
    )
}

@Composable
fun Avatar(a: Account, item: Obj?, title: String, size: Int) {
    val ctx = LocalContext.current
    val path = item?.str("avatar_url").orEmpty()
    val px = with(LocalDensity.current) { size.dp.roundToPx().coerceAtLeast(32) }
    val rev = a.avatarRevision
    var bitmap by
        remember(a.key, path, rev, px) {
            mutableStateOf(
                if (path.isNotBlank()) AvatarCache.peekBitmap(a.key, path, rev, px) else null
            )
        }
    LaunchedEffect(a.key, path, rev, px) {
        if (path.isBlank()) {
            bitmap = null
            return@LaunchedEffect
        }
        if (bitmap == null) {
            bitmap = AvatarCache.loadBitmap(ctx, a, path, rev, px)
        }
        val fresh = AvatarCache.revalidateIfNeeded(ctx, a, path)
        if (fresh != null) {
            withContext(Dispatchers.Default) { AvatarCache.decodeSquareBitmap(fresh, px) }
                ?.let { decoded ->
                    AvatarCache.putBitmap(a.key, path, rev, px, decoded)
                    bitmap = decoded
                }
        }
    }
    val identity = item?.str("user_id").orEmpty().ifBlank { item?.id.orEmpty() }.ifBlank { title }
    Box(
        Modifier.size(size.dp).clip(CircleShape)
            .background(avatarPalette[Math.floorMod(identity.hashCode(), avatarPalette.size)]),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null)
            Image(
                bitmap = bitmap!!,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
            )
        else
            Text(
                if (title.isBlank()) "" else String(Character.toChars(title.codePointAt(0))).uppercase(),
                fontSize = (size * 0.42).sp,
                lineHeight = (size * 0.52).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                color = Color.White,
            )
    }
}

private val avatarPalette = listOf(0xffb25732, 0xff7550b4, 0xff3572ae, 0xff297970, 0xffab4665, 0xff5964bd).map { Color(it) }

@Composable
internal fun PresenceAvatar(
    a: Account,
    person: Obj?,
    title: String,
    size: Int,
    surface: Color,
    showPresence: Boolean = true,
) {
    Box {
        Avatar(a, person, title, size)
        if (showPresence && person?.optBoolean("online") == true) {
            val diameter = (size / 4 + 4).coerceIn(10, 25)
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .size(diameter.dp)
                    .background(MaterialTheme.colorScheme.callGreen, CircleShape)
                    .border((if (diameter > 18) 3 else 2).dp, surface, CircleShape),
            )
        }
    }
}

@Composable
internal fun AccountRow(a: Account, size: Int, padding: Dp, edit: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val owner = a.user.str("display_name").ifBlank { a.user.str("username") }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).clickable(onClick = edit)
        .padding(horizontal = padding, vertical = if (size == 54) 8.dp else 13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Avatar(a, a.user, owner, size)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(owner, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            val login = a.user.str("username")
            if (login.isNotBlank()) Text("@$login", color = scheme.onSurfaceVariant, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(LineIcons.Pencil, t("Edit"), Modifier.size(19.dp), tint = scheme.onSoftAccent)
    }
}

@Composable
private fun UnavailableMessages(h: Hub, a: Account) {
    val pending by remember(a.key) { h.db.pending(a.key) }.collectAsState(emptyList())
    val rows = remember(pending, h.chats) { unavailableMessages(pending, h.chats) }
    if (rows.isEmpty()) return

    var open by remember { mutableStateOf(false) }
    val title = t("Messages in unavailable chats")
    TextButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text("$title · ${rows.size}", color = MaterialTheme.colorScheme.onSoftAccent)
    }
    if (!open) return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(rows, key = { it.slot }) { row ->
                    val body = remember(row) { Obj(row.value) }
                    val original = body.draftText()
                    var cancel by remember(row) { mutableStateOf(false) }
                    var copyHidden by remember(row) { mutableStateOf(false) }
                    fun copy() {
                        val clip = ClipData.newPlainText(t("Message pending"), original)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            body.pendingPreview().ifBlank { t("Message pending") },
                            modifier = Modifier.weight(1f),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (original.isNotBlank()) Tool(LineIcons.Copy, "Copy") {
                            if (original.contains("[/hide]", true) || original.contains("[/spoiler]", true))
                                copyHidden = true
                            else copy()
                        }
                        Tool(LineIcons.X, "Cancel sending") { cancel = true }
                    }
                    if (cancel) Confirm(t("Cancel sending"), { cancel = false }) { h.discard(a, row) }
                    if (copyHidden)
                        Confirm(t("Copy the original, including hidden text?"), { copyHidden = false }) { copy() }
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text(t("Close")) } },
    )
}

@Composable
fun Home(
    h: Hub, a: Account, m: MobileModel,
    lookup: suspend (Int, String) -> List<Obj> = a::directoryEntries,
) {
    var editAccount by remember(a.key) { mutableStateOf(false) }
    if (editAccount) {
        Preferences(h, a, "General") { editAccount = false }
        return
    }
    val switcher = remember(a.key) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Surface(
            Modifier.fillMaxSize()
                .then(if (switcher.value) Modifier.blur(4.dp) else Modifier)
                .then(if (m.find) Modifier.clearAndSetSemantics {} else Modifier),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            CalendarDay {
                Column(Modifier.safeDrawingPadding()) { ChatList(h, a, m, switcher) { editAccount = true } }
            }
        }
        AnimatedVisibility(
            visible = m.find,
            enter = fadeIn(tween(230)),
            exit = fadeOut(tween(265)),
        ) {
            // Block taps on the list while the page is moving.
            Surface(Modifier.fillMaxSize(), color = Color.Black.copy(alpha = .26f)) {}
            Surface(
                Modifier.fillMaxSize().animateEnterExit(
                    enter = slideInVertically(tween(340, easing = FastOutSlowInEasing)) { it },
                    exit = slideOutVertically(tween(285, easing = FastOutSlowInEasing)) { it },
                ),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Directory(h, a, lookup) { m.find = false }
                }
            }
        }
    }
}

@Composable
private fun ChatList(h: Hub, a: Account, m: MobileModel, switcher: MutableState<Boolean>, edit: () -> Unit) {
    val s = h.config
    val scheme = MaterialTheme.colorScheme
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var signOut by remember(a.key) { mutableStateOf(false) }
    if (signOut)
        Confirm(t("Sign out"), { signOut = false }) {
            signOut = false
            h.logout(a)
        }
    var search by remember(a.key) { mutableStateOf(false) }
    var q by remember(a.key) { mutableStateOf("") }
    val categories = remember(h.chats) { chatTabs(h.chats) }
    val screen = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val compact = LocalConfiguration.current.screenWidthDp <= 362
    val short = LocalConfiguration.current.screenHeightDp <= 700
    val showTime = with(LocalDensity.current) { screen.width.toDp() >= 320.dp && fontScale < 1.5f }
    val picked = remember(a.key) { mutableStateListOf<String>() }
    val selected = h.chats.filter { it.id in picked }
    val now = muteClock(h.chats)
    LaunchedEffect(h.chats) { picked.retainAll(h.chats.map { it.id }.toSet()) }
    fun closeSearch() {
        focus.clearFocus()
        search = false
        q = ""
    }
    BackHandler(enabled = (search || q.isNotEmpty()) && selected.isEmpty()) { closeSearch() }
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
            showTime,
            tap = { if (picked.isEmpty()) h.open(chat.id) else toggle(chat.id) },
            hold = {
                keyboard?.hide()
                toggle(chat.id)
            },
        )
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (short) 60.dp else 68.dp)
            .padding(start = if (compact) 10.dp else 18.dp, end = if (compact) 5.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected.isNotEmpty()) {
            SelectionBar(h, a, selected, now) { picked.clear() }
        } else {
            val owner = a.user.str("display_name").ifBlank { a.user.str("username") }
            Box(Modifier.weight(1f)) {
                Row(
                    Modifier.heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(onClickLabel = t("Accounts")) { switcher.value = true }
                        .semantics {
                            customActions = listOf(CustomAccessibilityAction(t("Search chats")) {
                                search = true
                                true
                            })
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Avatar(a, a.user, owner, s.metric("header_avatar") + if (compact) 0 else 3)
                    Text(
                        owner.ifBlank { t("Chats") },
                        Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium,
                        fontSize = (s.metric("chat_name") + 1).sp,
                        letterSpacing = (-.3).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (LocalConfiguration.current.screenWidthDp > 331)
                        Icon(LineIcons.ChevronDown, null, Modifier.size(15.dp), tint = scheme.onSurfaceVariant)
                }
                if (switcher.value) TouchSheet(t("My account"), { switcher.value = false }) {
                    AccountRow(a, 54, 10.dp) {
                        switcher.value = false
                        edit()
                    }
                    Rule(10.dp, 8.dp)
                    if (h.accounts.size > 1) h.accounts.forEach { account ->
                        DropdownMenuItem(
                            leadingIcon = { Avatar(account, account.user, account.user.str("display_name"), 34) },
                            trailingIcon = {
                                if (account.key == a.key) Icon(LineIcons.Check, null, tint = scheme.onSoftAccent)
                            },
                            text = {
                                Column {
                                    Text(
                                        account.user.str("display_name") +
                                            "  " +
                                            (h.unread[account.key]?.takeIf { it > 0 } ?: "")
                                    )
                                    Text(account.server, fontSize = 12.sp, color = scheme.onSurfaceVariant)
                                }
                            },
                            onClick = {
                                switcher.value = false
                                h.choose(account)
                            },
                        )
                    }
                    ActionRow("Add account", LineIcons.UserPlus, sheet = true) {
                        switcher.value = false
                        m.adding = true
                    }
                    ActionRow("Settings", LineIcons.Settings, sheet = true) {
                        switcher.value = false
                        m.settings = true
                    }
                    Rule(10.dp, 8.dp)
                    ActionRow("Sign out", LineIcons.LogOut, sheet = true, danger = true) {
                        switcher.value = false
                        signOut = true
                    }
                }
            }
            IconButton(
                {
                    focus.clearFocus()
                    keyboard?.hide()
                    m.find = true
                },
                colors = IconButtonDefaults.iconButtonColors(contentColor = scheme.onSoftAccent),
            ) {
                Icon(LineIcons.SquarePen, t("Create"), Modifier.size(23.dp))
            }
        }
    }
    key(a.key) { UnavailableMessages(h, a) }
    val pillInset = if (compact) 9.dp else 14.dp
    AnimatedVisibility(
        search,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        SearchPill(
            q,
            { q = it },
            modifier = Modifier.padding(horizontal = pillInset).padding(top = 2.dp, bottom = 4.dp),
            placeholder = "Search chats",
            close = ::closeSearch,
        )
    }
    val scope = rememberCoroutineScope()
    val pages = rememberPagerState { categories.size }
    var last by rememberSaveable(a.key) { mutableStateOf("All") }
    LaunchedEffect(categories) {
        pages.scrollToPage(categories.indexOf(last).coerceAtLeast(0))
        snapshotFlow { pages.settledPage }.collect { last = categories.getOrNull(it) ?: "All" }
    }
    if (categories.size > 1) {
        SegmentedPill(
            categories,
            pages.currentPage,
            { pages.currentPage + pages.currentPageOffsetFraction },
            Modifier.padding(horizontal = pillInset).padding(top = 1.dp, bottom = 5.dp),
            s,
        ) { i ->
            scope.launch { pages.animateScrollToPage(i) }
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
            maxOf(48.dp, textHeight.toDp() + 12.dp)
        }
    val platform = LocalViewConfiguration.current
    val swipes =
        remember(platform) {
            object : ViewConfiguration by platform {
                override val minimumFlingVelocity
                    get() = platform.minimumFlingVelocity * .65f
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
                remember(h.chats, cat, q, now) {
                    chatSections(
                        h.chats.filter {
                            it.title(a.uid).contains(q, true) ||
                                it.str("last_message_preview").contains(q, true)
                        },
                        cat, now,
                    )
                }
            CompositionLocalProvider(LocalViewConfiguration provides platform) {
                val listState = rememberLazyListState()
                LazyColumn(
                    Modifier.fillMaxSize().stretchChatList(listState, search) {
                        if (picked.isEmpty() && page == pages.settledPage) {
                            if (search) closeSearch() else search = true
                        }
                    },
                    state = listState,
                    overscrollEffect = null,
                ) {
                    if (sections.isEmpty() && q.isNotEmpty()) {
                        item("no-results") {
                            Text(
                                t("Nothing found"),
                                Modifier.fillMaxWidth().padding(24.dp),
                                color = scheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                        return@LazyColumn
                    }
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
                                    .padding(18.dp, 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (hidden) LineIcons.ChevronRight
                                    else LineIcons.ChevronDown,
                                    null,
                                    Modifier.size(17.dp),
                                    tint = scheme.onSurfaceVariant,
                                )
                                Text(
                                    t(section),
                                    Modifier.widthIn(max = 155.dp).padding(start = 6.dp),
                                    fontSize = s.metric("section").sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                HorizontalDivider(
                                    Modifier.weight(1f).padding(horizontal = 10.dp), color = scheme.outlineVariant,
                                )
                                val count = chats.sumOf { it.unreadBadge() }
                                if (count > 0)
                                    Text(
                                        count.toString(),
                                        fontSize = s.metric("badge").sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = scheme.onSoftAccent,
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
    else listOf("All") + listOf("Groups", "People", "Bots").filter { it in present }
}

private fun Obj.lastMessageInstant(): Instant =
    runCatching { Instant.parse(str("last_message_at")) }.getOrDefault(Instant.EPOCH)

fun chatSections(chats: List<Obj>, cat: String, now: Long = Instant.now().epochSecond): Map<String, List<Obj>> {
    val grouped =
        chats
            .filter { cat == "All" || category(it) == cat }
            .groupBy(::category)
    return listOf("Groups", "People", "Bots")
        .mapNotNull { label ->
            grouped[label]?.let { list ->
                label to
                    list.sortedWith(
                        compareBy<Obj> { it.muted(now) }
                            .thenByDescending { !it.muted(now) && it.unreadBadge() > 0 }
                            .thenByDescending { it.lastMessageInstant() }
                    )
            }
        }
        .toMap()
}

@Composable
private fun ChatRow(
    h: Hub,
    a: Account,
    chat: Obj,
    checked: Boolean,
    muted: Boolean,
    showTime: Boolean,
    tap: () -> Unit,
    hold: () -> Unit,
) {
    val s = h.config
    val title = chat.title(a.uid)
    val group = chat.str("kind") == "group"
    val peer = if (group) chat else chat.peer(a.uid) ?: chat.items("bots").firstOrNull()
    val scheme = MaterialTheme.colorScheme
    val compact = LocalConfiguration.current.screenWidthDp <= 362
    val selected = checked || h.selected == chat.id
    val rowColor = if (selected) scheme.softAccent else scheme.surfaceContainerLow
    val activeCall =
        chat.str("active_call_id").isNotEmpty() ||
            chat.optJSONObject("last_call_history")?.optBoolean("active") == true
    val hist = chat.optJSONObject("last_call_history")
    val missedCall =
        !activeCall &&
            hist != null &&
            !hist.optBoolean("answered") &&
            !group &&
            hist.str("initiator") != a.uid
    val today = LocalToday.current
    val time = chat.str("last_message_at")
    val timestamp = remember(time, today, showTime) {
        if (showTime && time.isNotBlank()) chatStamp(time, today) else ""
    }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = s.metric("chat_row_height").dp)
            .background(rowColor)
            .drawBehind {
                if (selected) drawRect(scheme.onSoftAccent, size = Size(3.dp.toPx(), size.height))
            }
            .combinedClickable(onClick = tap, onLongClick = hold, onLongClickLabel = t("Select"))
            .padding(if (compact) 13.dp else 17.dp, ((s.metric("chat_row_height") - s.metric("chat_avatar")) / 2).coerceIn(2, 9).dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
    ) {
        Box {
            PresenceAvatar(a, peer, title, s.metric("chat_avatar"), rowColor,
                showPresence = !checked && category(chat) == "People")
            if (checked)
                Icon(
                    LineIcons.Check,
                    t("Selected"),
                    Modifier.align(Alignment.BottomEnd)
                        .size(19.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                        .padding(2.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    Modifier.weight(1f, fill = false),
                    fontWeight = FontWeight(650),
                    fontSize = s.metric("chat_name").sp,
                    lineHeight = (s.metric("chat_name") * 1.3f).sp,
                    letterSpacing = (-.2).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (muted)
                    Icon(
                        LineIcons.BellOff,
                        t("Notifications muted"),
                        Modifier.padding(start = 5.dp).size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
            }
            val preview = chat.str("last_message_preview")
            val spoiler = t("Spoiler")
            val hidden = t("Hidden")
            val voice = hist == null && (preview == t("Voice message") || preview == "Voice message")
            val tone = when {
                missedCall -> scheme.callRed
                selected || voice -> scheme.onSoftAccent
                else -> scheme.onSurfaceVariant
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (missedCall || voice)
                    Icon(if (missedCall) LineIcons.PhoneMissed else LineIcons.Mic,
                        null, Modifier.size(15.dp), tint = tone)
                Text(
                    hist?.let {
                        if (it.optBoolean("active")) t("Call started")
                        else historyLabel(it, a.uid, group)
                    } ?: if (voice) t("Voice message") else remember(preview, spoiler, hidden) {
                        plainPreview(preview, spoiler, hidden).trimStart { it == ' ' || it == '\t' }
                    },
                    color = tone,
                    fontSize = s.metric("preview").sp,
                    lineHeight = (s.metric("preview") * 1.45f).sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = s.number("preview_lines", 1).coerceIn(1, 4),
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val unreadCount = chat.optInt("unread_count")
        val manualUnread = chat.optBoolean("manual_unread")
        val indicators = activeCall || unreadCount > 0 || manualUnread
        if (timestamp.isNotEmpty() || indicators)
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (timestamp.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        val receipt = remember(chat, a.uid) { previewReceipt(chat, a.uid) }
                        if (receipt != null) {
                            Icon(
                                if (receipt) LineIcons.CheckCheck else LineIcons.Check,
                                t(if (receipt) "Read" else "Sent"),
                                Modifier.size(15.dp),
                                tint = if (receipt) scheme.onSoftAccent else scheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            timestamp,
                            color = if (selected) scheme.onSoftAccent else scheme.onSurfaceVariant,
                            fontSize = s.metric("time").sp,
                            lineHeight = (s.metric("time") * 1.35f).sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
                if (indicators)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (activeCall)
                            Icon(LineIcons.Phone, t("Call"), Modifier.size(19.dp), tint = scheme.callGreen)
                        if (unreadCount > 0)
                            Box(
                                Modifier.defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                                    .background(scheme.secondary, CircleShape)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                val font = s.metric("badge")
                                Text(
                                    if (unreadCount > 999) "999+" else unreadCount.toString(),
                                    if (unreadCount > 999)
                                        Modifier.semantics { contentDescription = unreadCount.toString() }
                                    else Modifier,
                                    fontSize = font.sp,
                                    lineHeight = (font * 1.3f).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = scheme.onSecondary,
                                )
                            }
                        else if (manualUnread)
                            Box(Modifier.size(10.dp).background(scheme.secondary, CircleShape))
                    }
                else Spacer(Modifier.height(21.dp))
            }
    }
}

private suspend fun Account.directoryEntries(mode: Int, query: String): List<Obj> {
    val encoded = URLEncoder.encode(query, "UTF-8")
    return when (mode) {
        0 -> list("users?q=$encoded").filter { it.id != uid }
        1 -> list("chats/discover?q=$encoded")
        else -> list("bots?include_public=true&q=$encoded")
    }
}

@Composable
private fun Directory(
    h: Hub, a: Account, lookup: suspend (Int, String) -> List<Obj>, close: () -> Unit,
) {
    var q by remember { mutableStateOf("") }
    var mode by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf("") }
    var matches by remember(mode, q) { mutableStateOf(emptyList<Obj>()) }
    var failed by remember(mode, q) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    fun open(chat: Obj) {
        h.reload()
        h.open(chat.id)
        close()
    }
    if (creating == "group") {
        Surface(Modifier.fillMaxSize()) { CreateGroupPage(h, a, { creating = "" }, ::open) }
        return
    }
    if (creating == "bot") {
        Surface(Modifier.fillMaxSize()) { CreateBotPage(h, a) { creating = "" } }
        return
    }
    BackHandler(onBack = close)
    LaunchedEffect(q, mode, retry) {
        failed = false
        delay(200)
        runCatching { lookup(mode, q) }
            .onSuccess { if (isActive) matches = it }
            .onFailure { if (isActive) failed = true }
    }
    val tabPos by
        androidx.compose.animation.core.animateFloatAsState(
            mode.toFloat(),
            androidx.compose.animation.core.spring(stiffness = 380f),
        )
    val heading = t("Compose")
    Column(Modifier.fillMaxSize().semantics { paneTitle = heading }.padding(horizontal = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, top = 7.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(heading, Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            RoundTool(LineIcons.X, "Close", 40, close)
        }
        SearchPill(q, { q = it }, autofocus = false, modifier = Modifier)
        SegmentedPill(listOf("Direct Chat", "Group", "Bot"), mode, { tabPos }, Modifier.padding(vertical = 10.dp)) {
            mode = it
            q = ""
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = 18.dp),
            overscrollEffect = null,
        ) {
            if (mode == 1) item {
                Button({ creating = "group" }, Modifier.fillMaxWidth()) {
                    Icon(LineIcons.Users, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(t("Create group"))
                }
            }
            if (mode == 2) item {
                Button({ creating = "bot" }, Modifier.fillMaxWidth()) {
                    Icon(LineIcons.Bot, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(t("Create bot"))
                }
            }
            if (failed) item {
                TextButton({ retry++ }, Modifier.fillMaxWidth()) {
                    Text("[SEIKA-MOB-1401] " + t("Search failed") + " · " + t("Retry"))
                }
            }
            items(matches) { item ->
                val isGroup = mode == 1
                val isBot = mode == 2
                val title =
                    item.str(if (isGroup || isBot) "name" else "display_name").ifBlank { t("Group") }
                val sub =
                    if (isGroup)
                        "${item.optInt("member_count")} ${t("members")} · " +
                            t(if (item.optBoolean("is_private", true)) "Private" else "Public")
                    else "@" + item.str("username")
                Row(
                    Modifier.fillMaxWidth()
                        .clickable {
                            h.task {
                                when {
                                    isGroup && item.optBoolean("is_member") -> open(item)
                                    isGroup -> open(a.post("chats/${item.id}/join"))
                                    isBot -> open(a.post("bots/${item.id}/open"))
                                    else -> open(a.post("chats/direct", json("peer_user_id" to item.id)))
                                }
                            }
                        }
                        .heightIn(min = 56.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Avatar(a, item, title, h.config.metric("people_avatar"))
                    Column(Modifier.weight(1f)) {
                        Text(title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (isGroup && !item.optBoolean("is_member")) {
                        Text(t("Join"), color = MaterialTheme.colorScheme.onSoftAccent, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateGroupPage(h: Hub, a: Account, back: () -> Unit, onCreated: (Obj) -> Unit) {
    var title by remember { mutableStateOf("") }
    var shared by remember { mutableStateOf(false) }
    var isPrivate by remember { mutableStateOf(true) }
    var q by remember { mutableStateOf("") }
    var users by remember(q) { mutableStateOf(listOf<Obj>()) }
    var bots by remember(q) { mutableStateOf(listOf<Obj>()) }
    var saving by remember { mutableStateOf(false) }
    var previousBody by rememberSaveable { mutableStateOf("") }
    var receipt by rememberSaveable { mutableStateOf("") }
    val members = remember { mutableStateListOf<String>() }
    val selectedBots = remember { mutableStateListOf<String>() }
    LaunchedEffect(q) {
        delay(200)
        val encoded = URLEncoder.encode(q, "UTF-8")
        runCatching {
            val people = a.list("users?q=$encoded").filter { it.id != a.uid }
            val candidates = a.list("bots?include_public=true&q=$encoded")
            if (isActive) {
                users = people
                bots = candidates
            }
        }.onFailure { if (isActive) h.error = "[SEIKA-MOB-1401] " + t("Search failed") }
    }
    Page(t("Create group"), back) {
        Form(title, "Name") { title = it }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(shared, { shared = it })
            Text(t("Shared governance"))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(isPrivate, { isPrivate = it })
            Text(t("Private"))
        }
        Button(
            {
                if (saving) return@Button
                val request = json(
                    "name" to title.trim(),
                    "governance_mode" to if (shared) "communist" else "owner",
                    "is_private" to isPrivate,
                    "member_ids" to JSONArray(members.toList()),
                    "bot_ids" to JSONArray(selectedBots.toList()),
                )
                val payload = request.toString()
                if (previousBody != payload) {
                    receipt = receiptId("group/${System.currentTimeMillis()}/${uuid()}")
                    previousBody = payload
                }
                saving = true
                h.task {
                    try {
                        val group = a.post("chats/group", request.put("client_id", receipt))
                        if (h.active === a && h.selected.isBlank()) onCreated(group) else h.reload()
                    } finally {
                        saving = false
                    }
                }
            },
            Modifier.fillMaxWidth(),
            enabled = title.isNotBlank() && !saving,
        ) {
            Text(t("Create group"))
        }
        SearchPill(q, { q = it }, autofocus = false, modifier = Modifier)
        for (person in users + bots) {
            val bot = person.has("name")
            val label = person.str(if (bot) "name" else "display_name")
            val set = if (bot) selectedBots else members
            Row(
                Modifier.fillMaxWidth()
                    .clickable { if (!set.remove(person.id)) set.add(person.id) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Avatar(a, person, label, h.config.metric("people_avatar"))
                Column(Modifier.weight(1f)) {
                    Text(label)
                    Text("@" + person.str("username"), fontSize = 12.sp)
                }
                Checkbox(person.id in set, null)
            }
        }
    }
}

@Composable
private fun CreateBotPage(h: Hub, a: Account, back: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var isPrivate by remember { mutableStateOf(true) }
    var avatar by remember { mutableStateOf<ByteArray?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var token by remember { mutableStateOf("") }
    var webhookPath by remember { mutableStateOf("") }
    var createdId by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var avatarFailed by remember { mutableStateOf(false) }
    suspend fun applyAvatar(bytes: ByteArray) {
        try {
            a.changeAvatar("bots/$createdId", bytes)
            avatarFailed = false
            h.reload()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            avatarFailed = true
        }
    }
    val pickAvatar =
        rememberLauncherForActivityResult(GetContent()) { uri ->
            if (uri != null && !saving) {
                saving = true
                h.task {
                    try {
                        val bytes = withContext(Dispatchers.IO) {
                            h.app.contentResolver.openInputStream(uri)!!.use { it.readNBytes(5242881) }
                        }
                        if (bytes.size !in 1..5242880) {
                            h.error = "[SEIKA-MOB-1402] " + t("Choose a picture up to 5 MB")
                        } else avatar = bytes
                    } finally {
                        saving = false
                    }
                }
            }
        }
    Page(t("Create bot"), back) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                if (avatar != null) AvatarImage(avatar!!, 56)
                else
                    Text(
                        name.trim().ifEmpty { "B" }.take(1).uppercase(),
                        fontSize = 22.sp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
            }
            OutlinedButton({ pickAvatar.launch("image/*") }) { Text(t("Change avatar")) }
        }
        BotField(name, "Name", attempt) { name = it }
        BotField(username, "Username", attempt) { username = it }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(isPrivate, { isPrivate = it })
            Text(t("Private"))
        }
        Button(
            {
                if (name.isBlank() || username.isBlank()) {
                    attempt++
                    return@Button
                }
                if (saving || createdId.isNotBlank()) return@Button
                saving = true
                h.task {
                    try {
                        val result = a.post("bots", json(
                            "username" to username.trim(),
                            "name" to name.trim(),
                            "is_private" to isPrivate,
                        ))
                        createdId = result.id
                        token = result.str("api_token")
                        webhookPath = a.server + result.str("webhook_path")
                        h.reload()
                        avatar?.let { applyAvatar(it) }
                    } finally {
                        saving = false
                    }
                }
            },
            Modifier.fillMaxWidth(),
            enabled = !saving && createdId.isEmpty(),
        ) {
            Text(t(if (createdId.isEmpty()) "Create bot" else "Bot created"))
        }
        if (avatarFailed) {
            Text("[SEIKA-MOB-1403] " + t("Bot created without a picture"), color = MaterialTheme.colorScheme.error)
            TextButton({
                val bytes = avatar ?: return@TextButton
                saving = true
                h.task {
                    try { applyAvatar(bytes) } finally { saving = false }
                }
            }, enabled = !saving) { Text(t("Retry picture upload")) }
        }
        if (token.isNotBlank()) SelectionContainer { Text(token) }
        if (webhookPath.isNotBlank()) SelectionContainer { Text(webhookPath, fontSize = 12.sp) }
    }
}

@Composable
private fun ProfilePage(
    h: Hub,
    a: Account,
    chat: Obj,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val group = chat.str("kind") == "group"
    val bot = chat.optBoolean("is_bot_dm")
    val name = chat.title(a.uid)
    val peer = if (group) chat else chat.peer(a.uid) ?: chat.items("bots").firstOrNull()
    val mic = permission(android.Manifest.permission.RECORD_AUDIO)
    val avatar = h.config.metric(if (bot) "bot_avatar" else "profile_avatar")
    val muted = (h.chats.firstOrNull { it.id == chat.id } ?: chat).muted(muteClock(h.chats))
    var muteMenu by remember { mutableStateOf(false) }
    fun mute(seconds: Int) {
        muteMenu = false
        h.task { h.chatAction(a, listOf(chat.id), "mute", seconds) }
        close()
    }
    TouchSheet(t(if (group) "About group" else if (bot) "Bot" else "Profile"), close) {
        Row(Modifier.fillMaxWidth().padding(10.dp, 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            PresenceAvatar(a, peer, name, (avatar * if (bot) .78f else .58f).roundToInt(),
                scheme.surface, !group && !bot)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                val status = when {
                    group -> chat.items("members").size.toString() + " " + t("members")
                    bot -> t("Bot")
                    peer?.optBoolean("online") == true -> t("Online")
                    else -> seenStatus(peer, LocalToday.current)
                }
                if (status.isNotBlank()) Text(status, fontSize = 14.sp, color = scheme.onSurfaceVariant)
                val handle = peer?.str("username").orEmpty()
                if (!group && handle.isNotBlank()) SelectionContainer {
                    Text("@$handle", fontSize = 13.sp, color = scheme.onSurfaceVariant)
                }
            }
        }
        Rule(10.dp, 8.dp)
        Box {
            ActionRow(if (muted) "Enable notifications" else "Mute notifications",
                if (muted) LineIcons.Bell else LineIcons.BellOff, sheet = true) {
                if (muted) mute(0) else muteMenu = true
            }
            TouchMenu(muteMenu, { muteMenu = false }) {
                for ((label, seconds) in muteOptions)
                    DropdownMenuItem(text = { Text(t(label)) }, onClick = { mute(seconds) })
            }
        }
        if (!bot && !chat.optBoolean("peer_deleted") && h.calls.owner == null) ActionRow("Call", LineIcons.Phone, sheet = true) {
            mic { close(); h.calls.openChatCall(a, chat) }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            content()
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
    LaunchedEffect(chat, h.votesRevision) { if (group && c.str("governance_mode") == "communist") load() }
    ProfilePage(h, a, c, close) {
        if (group) for (user in c.items("members") + c.items("bots")) {
            val name = user.str("display_name").ifBlank { user.str("name") }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Avatar(a, user, name, h.config.metric("header_avatar"))
                Column {
                    Text(name, fontWeight = FontWeight.SemiBold)
                    if (user.str("username").isNotBlank())
                        Text("@" + user.str("username"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (c.optBoolean("is_bot_dm")) c.items("bots").firstOrNull()?.let { BotProfile(h, a, it) }
        val shared = c.str("governance_mode") == "communist"
        if (group && (shared || c.str("owner_id") == a.uid)) {
            if (!shared) AvatarPicker(h, a, "chats/$chat")
            Membership(h, a, c) { load() }
            val currentPrivate = c.optBoolean("is_private", true)
            if (!shared) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        currentPrivate,
                        { next ->
                            h.task {
                                a.request("chats/$chat", "PATCH", json("is_private" to next))
                                h.reload()
                            }
                        },
                    )
                    Text(t("Private"))
                }
            } else {
                OutlinedButton({
                    h.task {
                        a.post(
                            "chats/$chat/votes",
                            json("kind" to "change_privacy", "target_private" to !currentPrivate),
                        )
                        load()
                        h.reload()
                    }
                }) {
                    Text(t(if (currentPrivate) "Make public" else "Make private"))
                }
            }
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
                val label =
                    if (v.str("kind") == "change_privacy")
                        t(if (v.optBoolean("target_private")) "Make private" else "Make public")
                    else v.str("kind")
                Text(label + " · " + v.str("status"))
                fun cast(body: Obj) {
                    h.task {
                        a.post("votes/" + v.id + "/cast", body)
                        load()
                        h.reload()
                    }
                }
                val closed = v.str("status") != "open" ||
                    runCatching { !java.time.Instant.parse(v.str("expires_at")).isAfter(java.time.Instant.now()) }.getOrDefault(true)
                if (closed) {
                    if (v.items("options").isEmpty()) Text("✓ " + v.optInt("yes_votes") + "   × " + v.optInt("no_votes"))
                    v.items("options").forEach { o -> Text(o.str("label") + " · " + o.optInt("votes")) }
                    continue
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
            val peers = c.items("members").filter { it.str("user_id") != a.uid }
            val transfer = !shared && c.str("owner_id") == a.uid && peers.isNotEmpty()
            var action by remember(chat) { mutableStateOf("") }
            var successor by remember(chat) { mutableStateOf("") }
            if (transfer) {
                Text(t("Transfer ownership before leaving the group"))
                for (member in peers.filter { it.optBoolean("eligible_owner_successor") }) {
                    TextButton({
                        successor = member.str("user_id")
                        action = "transfer"
                    }) { Text(t("Transfer and leave") + " · " + member.str("display_name")) }
                }
                TextButton({ action = "convert_communist" }) { Text(t("Switch to voting and leave")) }
            } else {
                TextButton({ action = if (peers.isEmpty()) "delete" else "leave" }) {
                    Text(t(if (peers.isEmpty()) "Delete group" else "Leave group"))
                }
            }
            if (action.isNotEmpty()) {
                val choice = action
                val label = when (choice) {
                    "transfer" -> t("Transfer and leave") + " · " +
                        peers.find { it.str("user_id") == successor }?.str("display_name").orEmpty()
                    "convert_communist" -> t("Switch to voting and leave")
                    "delete" -> t("Delete group and all its messages?")
                    else -> t("Leave group")
                }
                Confirm(label, { action = "" }) {
                    h.task {
                        val body = json("action" to choice)
                        if (choice == "transfer") body.put("new_owner_id", successor)
                        a.post("chats/$chat/leave", body)
                        h.clearLocalChats(a, listOf(chat))
                        h.reload()
                    }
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
