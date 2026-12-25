package io.github.yrmuq.seika

import android.graphics.Paint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.emoji2.text.EmojiCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class EmojiEntry(
    val emoji: String,
    val groupId: String,
    val searchText: String,
)

data class EmojiCategory(
    val id: String,
    val icon: String,
    val labelKey: String,
)

/**
 * Unicode emoji catalog backed directly by `net.fellbaum:jemoji` and `net.fellbaum:jemoji-languages`
 * JSON resources (English + Russian search).
 */
object EmojiCatalog {
    val Categories =
        listOf(
            EmojiCategory("Smileys & Emotion", "😀", "Smileys"),
            EmojiCategory("People & Body", "👋", "People"),
            EmojiCategory("Animals & Nature", "🌿", "Nature"),
            EmojiCategory("Food & Drink", "🍕", "Food"),
            EmojiCategory("Travel & Places", "✈️", "Travel"),
            EmojiCategory("Activities", "⚽", "Activities"),
            EmojiCategory("Objects", "💡", "Objects"),
            EmojiCategory("Symbols", "❤️", "Symbols"),
            EmojiCategory("Flags", "🚩", "Flags"),
        )

    private val knownCategoryIds = Categories.map { it.id }.toSet()
    private val hiddenFelines =
        setOf(
            "😺",
            "😸",
            "😹",
            "😻",
            "😼",
            "😽",
            "🙀",
            "😿",
            "😾",
            "🐱",
            "🐈",
            "🐈\u200D⬛",
            "🦁",
            "🐯",
            "🐅",
            "🐆",
        )
    private val felineDescRegex =
        Regex(
            "\\b(cat|cats|kitten|kitty|lion|tiger|leopard|panther|jaguar|cheetah|puma|lynx|cougar|bobcat|ocelot|feline)\\b",
            RegexOption.IGNORE_CASE,
        )

    internal fun isHiddenFeline(emoji: String, group: String, enDesc: String): Boolean {
        if (emoji in hiddenFelines) return true
        return (group == "Smileys & Emotion" || group == "Animals & Nature") &&
            felineDescRegex.containsMatchIn(enDesc)
    }

    @Volatile private var cached: List<EmojiEntry>? = null

    private fun readResourceText(path: String): String? {
        val clean = path.trimStart('/')
        val stream =
            EmojiCatalog::class.java.classLoader?.getResourceAsStream(clean)
                ?: EmojiCatalog::class.java.getResourceAsStream("/$clean")
                ?: return null
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun normalizeSearch(text: String): String = text.lowercase().replace('ё', 'е')

    fun load(): List<EmojiEntry> {
        cached?.let {
            return it
        }
        synchronized(this) {
            cached?.let {
                return it
            }
            val rawEmojis = readResourceText("jemoji/emojis.json") ?: return emptyList()
            val arr = runCatching { JSONArray(rawEmojis) }.getOrNull() ?: return emptyList()
            val ruDescriptions =
                readResourceText("emoji_sources/description/ru.json")?.let {
                    runCatching { JSONObject(it) }.getOrNull()
                }
            val ruKeywords =
                readResourceText("emoji_sources/keyword/ru.json")?.let {
                    runCatching { JSONObject(it) }.getOrNull()
                }

            val result = ArrayList<EmojiEntry>(2048)
            val seen = HashSet<String>(2048)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("qualification") != "fully-qualified") continue
                if (obj.optBoolean("hasFitzpatrick") || obj.optBoolean("hasHairStyle")) continue
                val emoji = obj.optString("emoji")
                if (emoji.isBlank() || !seen.add(emoji)) continue
                val group = obj.optString("group").ifBlank { "Symbols" }
                val enDesc = obj.optString("description")
                if (isHiddenFeline(emoji, group, enDesc)) continue
                val normalizedGroup = if (group in knownCategoryIds) group else "Symbols"

                val sb = StringBuilder(96)
                sb.append(emoji)
                if (enDesc.isNotBlank()) sb.append(' ').append(enDesc)

                val enKw = obj.optJSONArray("keywords")
                if (enKw != null) {
                    for (k in 0 until enKw.length()) {
                        val kw = enKw.optString(k)
                        if (kw.isNotBlank()) sb.append(' ').append(kw)
                    }
                }
                val ghAliases = obj.optJSONArray("githubAliases")
                if (ghAliases != null) {
                    for (k in 0 until ghAliases.length()) {
                        val alias = ghAliases.optString(k).trim(':').replace('_', ' ')
                        if (alias.isNotBlank()) sb.append(' ').append(alias)
                    }
                }

                val noVs = emoji.replace("\uFE0F", "")
                val ruDesc =
                    ruDescriptions?.optString(emoji)?.takeIf { it.isNotBlank() && it != "null" }
                        ?: ruDescriptions?.optString(noVs)?.takeIf {
                            it.isNotBlank() && it != "null"
                        }
                if (!ruDesc.isNullOrBlank()) sb.append(' ').append(ruDesc)

                val ruKwArr = ruKeywords?.optJSONArray(emoji) ?: ruKeywords?.optJSONArray(noVs)
                if (ruKwArr != null) {
                    for (k in 0 until ruKwArr.length()) {
                        val kw = ruKwArr.optString(k)
                        if (kw.isNotBlank()) sb.append(' ').append(kw)
                    }
                }

                result.add(
                    EmojiEntry(
                        emoji = emoji,
                        groupId = normalizedGroup,
                        searchText = normalizeSearch(sb.toString()),
                    )
                )
            }
            cached = result
            return result
        }
    }

    fun search(entries: List<EmojiEntry>, query: String): List<EmojiEntry> {
        val clean = normalizeSearch(query.trim())
        if (clean.isEmpty()) return entries
        val tokens = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return entries
        return entries.filter { entry -> tokens.all { token -> entry.searchText.contains(token) } }
    }
}

private fun filterRenderableEmojis(entries: List<EmojiEntry>): List<EmojiEntry> {
    val paint = Paint()
    val readyCompat =
        runCatching { if (EmojiCompat.isConfigured()) EmojiCompat.get() else null }
            .getOrNull()
            ?.takeIf { it.loadState == EmojiCompat.LOAD_STATE_SUCCEEDED }
    return entries.filter { entry ->
        paint.hasGlyph(entry.emoji) ||
            (readyCompat != null &&
                readyCompat.getEmojiMatch(entry.emoji, Int.MAX_VALUE) ==
                    EmojiCompat.EMOJI_SUPPORTED)
    }
}

@Composable
fun EmojiPickerDialog(
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val tabScrollState = rememberScrollState()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { EmojiCatalog.Categories.size })

    var entries by remember { mutableStateOf<List<EmojiEntry>?>(null) }
    var searchQuery by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        entries = withContext(Dispatchers.IO) { filterRenderableEmojis(EmojiCatalog.load()) }
    }

    val grouped =
        remember(entries) {
            val all = entries ?: return@remember emptyMap<String, List<EmojiEntry>>()
            all.groupBy { it.groupId }
        }

    val searchResults =
        remember(entries, searchQuery) {
            val all = entries ?: return@remember emptyList()
            if (searchQuery.isBlank()) emptyList() else EmojiCatalog.search(all, searchQuery)
        }

    LaunchedEffect(pagerState.currentPage) {
        val stepPx = with(density) { 40.dp.toPx() }
        val target = ((pagerState.currentPage - 2).coerceAtLeast(0) * stepPx).toInt()
        tabScrollState.animateScrollTo(target)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.92f).heightIn(min = 340.dp, max = 520.dp),
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = t("Emoji"),
                        style =
                            MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = t("Close"),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                SearchPill(
                    searchQuery,
                    { searchQuery = it },
                    autofocus = false,
                    modifier = Modifier,
                ) {
                    searchQuery = ""
                }

                if (searchQuery.isBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(tabScrollState),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            EmojiCatalog.Categories.forEachIndexed { idx, cat ->
                                val selected = pagerState.currentPage == idx
                                Box(
                                    modifier =
                                        Modifier.size(36.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(
                                                if (selected) colors.secondaryContainer
                                                else Color.Transparent
                                            )
                                            .clickable {
                                                scope.launch { pagerState.animateScrollToPage(idx) }
                                            },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(cat.icon, fontSize = 19.sp)
                                }
                            }
                        }
                        val currentCat = EmojiCatalog.Categories[pagerState.currentPage]
                        Text(
                            text = t(currentCat.labelKey),
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Medium
                                ),
                            color = colors.onSurfaceVariant,
                        )
                    }
                }

                Box(
                    modifier = Modifier.fillMaxWidth().height(300.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        entries == null ->
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.5.dp,
                            )
                        searchQuery.isNotBlank() && searchResults.isEmpty() ->
                            Text(
                                text = t("No emojis found"),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        searchQuery.isNotBlank() ->
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 42.dp),
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                items(searchResults, key = { it.emoji }) { entry ->
                                    Box(
                                        modifier =
                                            Modifier.size(42.dp)
                                                .clip(RoundedCornerShape(9.dp))
                                                .clickable { onSelect(entry.emoji) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(entry.emoji, fontSize = 23.sp)
                                    }
                                }
                            }
                        else ->
                            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) {
                                pageIdx ->
                                val pageCat = EmojiCatalog.Categories[pageIdx]
                                val pageItems = grouped[pageCat.id].orEmpty()
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(minSize = 42.dp),
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    items(pageItems, key = { it.emoji }) { entry ->
                                        Box(
                                            modifier =
                                                Modifier.size(42.dp)
                                                    .clip(RoundedCornerShape(9.dp))
                                                    .clickable { onSelect(entry.emoji) },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(entry.emoji, fontSize = 23.sp)
                                        }
                                    }
                                }
                            }
                    }
                }
            }
        }
    }
}
