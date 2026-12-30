package io.github.yrmuq.seika

import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import java.net.URI
import kotlinx.coroutines.*
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup

private val extensions =
    listOf(
        org.commonmark.ext.gfm.strikethrough.StrikethroughExtension.create(),
        org.commonmark.ext.gfm.tables.TablesExtension.create(),
    )
private val md = Parser.builder().extensions(extensions).build()
private val html = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).build()
private val plain =
    Regex(
        """(?i)(?<![\w.@/])(?:https?://|www\.|(?:(?:m\.|music\.)?youtube\.com|youtu\.be)(?=/|\s|$))[^\s<>()"']*"""
    )

private sealed class RichSegment {
    data class Plain(val text: String) : RichSegment()

    data class Spoiler(val title: String, val body: String) : RichSegment()

    data class CopyBox(val body: String, val hidden: Boolean) : RichSegment()

    data class Code(val body: String) : RichSegment()
}

private fun findBoxClose(src: String, from: Int): Triple<Int, Int, Boolean>? {
    var i = from
    while (i < src.length) {
        if (src[i] == '[') {
            if (src.startsWith("[/box]", i, ignoreCase = true)) {
                return Triple(i, i + "[/box]".length, false)
            }
            if (src.startsWith("[/hide]", i, ignoreCase = true)) {
                return Triple(i, i + "[/hide]".length, true)
            }
        }
        i++
    }
    return null
}

internal fun flattenBoxText(src: String): String =
    src.trim('\r', '\n').replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')

internal fun maskBoxText(src: String): String {
    val flat = flattenBoxText(src)
    return if (flat.isEmpty()) "" else "•".repeat(flat.length.coerceIn(8, 16))
}

private fun matchSpoilerOpen(src: String, start: Int): Pair<String, Int>? {
    if (start + 9 > src.length || !src.substring(start, start + 8).equals("[spoiler", true)) {
        return null
    }
    if (src[start + 8] == ']') return "" to (start + 9)
    if (src.startsWith("=\"", start + 8)) {
        val end = src.indexOf("\"]", start + 10)
        if (end < 0) return null
        val title = src.substring(start + 10, end)
        if (title.contains('\n')) return null
        return title.trim() to (end + 2)
    }
    return null
}

private fun findSpoilerClose(src: String, from: Int): Int {
    var i = from
    var inFence = false
    var inInline = false
    while (i < src.length) {
        if (!inInline && src.startsWith("```", i)) {
            inFence = !inFence
            i += 3
            continue
        }
        if (!inFence && src[i] == '`') {
            inInline = !inInline
            i++
            continue
        }
        if (!inFence && !inInline && src.startsWith("[/spoiler]", i, ignoreCase = true)) {
            return i
        }
        i++
    }
    return -1
}

private fun splitRich(raw: String, allowSpoilers: Boolean = true): List<RichSegment>? {
    val out = mutableListOf<RichSegment>()
    var last = 0
    var i = 0
    var inFence = false
    var inInline = false
    while (i < raw.length) {
        if (!inInline && raw.startsWith("```", i)) {
            if (!inFence) {
                val closeAt = raw.indexOf("```", i + 3)
                if (closeAt >= 0) {
                    if (i > last) out.add(RichSegment.Plain(raw.substring(last, i)))
                    val nl = raw.indexOf('\n', i + 3)
                    val bodyStart = if (nl in (i + 3) until closeAt) nl + 1 else i + 3
                    out.add(RichSegment.Code(raw.substring(bodyStart, closeAt).trim('\r', '\n')))
                    i = closeAt + 3
                    last = i
                    continue
                }
            }
            inFence = !inFence
            i += 3
            continue
        }
        if (!inFence && raw[i] == '`') {
            inInline = !inInline
            i++
            continue
        }
        if (!inFence && !inInline && raw[i] == '[') {
            if (raw.startsWith("[box]", i, ignoreCase = true)) {
                val close = findBoxClose(raw, i + "[box]".length)
                if (close != null) {
                    if (i > last) out.add(RichSegment.Plain(raw.substring(last, i)))
                    out.add(
                        RichSegment.CopyBox(
                            flattenBoxText(raw.substring(i + "[box]".length, close.first)),
                            close.third,
                        )
                    )
                    i = close.second
                    last = i
                    continue
                }
            }
            if (allowSpoilers) {
                val open = matchSpoilerOpen(raw, i)
                if (open != null) {
                    val closeAt = findSpoilerClose(raw, open.second)
                    if (closeAt >= 0) {
                        if (i > last) out.add(RichSegment.Plain(raw.substring(last, i)))
                        out.add(
                            RichSegment.Spoiler(
                                open.first,
                                raw.substring(open.second, closeAt).trim(),
                            )
                        )
                        i = closeAt + "[/spoiler]".length
                        last = i
                        continue
                    }
                }
            }
        }
        i++
    }
    if (out.isEmpty()) return null
    if (last < raw.length) out.add(RichSegment.Plain(raw.substring(last)))
    return out
}

fun plainPreview(
    raw: String,
    spoilerLabel: String = t("Spoiler"),
    hiddenLabel: String = t("Hidden"),
): String {
    if (raw.isEmpty()) return ""
    val segments = splitRich(raw) ?: listOf(RichSegment.Plain(raw))
    val out = StringBuilder()
    for (part in segments) {
        when (part) {
            is RichSegment.Spoiler -> out.append(part.title.ifBlank { spoilerLabel })
            is RichSegment.CopyBox -> out.append(if (part.hidden) hiddenLabel else part.body)
            is RichSegment.Code -> out.append(part.body)
            is RichSegment.Plain -> {
                val chunk = part.text
                if (chunk.isBlank()) {
                    out.append(chunk)
                    continue
                }
                val leadNl = chunk.takeWhile { it == '\n' }.length
                repeat(leadNl) { out.append('\n') }
                val core = chunk.trim('\n')
                val leadIndent = core.takeWhile { it == ' ' || it == '\t' }
                val doc = Jsoup.parseBodyFragment(html.render(md.parse(core)))
                val sb = StringBuilder()
                if (leadIndent.isNotEmpty() && !core.startsWith("```")) sb.append(leadIndent)
                fun walk(node: org.jsoup.nodes.Node, depth: Int) {
                    if (depth > 32) return
                    if (node is org.jsoup.nodes.TextNode) {
                        val v = node.wholeText
                        if (v.isBlank() && v.contains('\n')) return
                        sb.append(v)
                    } else if (node is org.jsoup.nodes.Element) {
                        val tag = node.normalName()
                        if (tag == "br") {
                            sb.append('\n')
                            return
                        }
                        val block =
                            tag in
                                setOf(
                                    "p",
                                    "li",
                                    "tr",
                                    "div",
                                    "blockquote",
                                    "pre",
                                    "h1",
                                    "h2",
                                    "h3",
                                    "h4",
                                    "h5",
                                    "h6",
                                )
                        if (block && sb.isNotEmpty() && !sb.endsWith('\n')) sb.append('\n')
                        node.childNodes().forEach { walk(it, depth + 1) }
                        if (block && sb.isNotEmpty() && !sb.endsWith('\n')) sb.append('\n')
                    }
                }
                walk(doc.body(), 0)
                out.append(sb.toString().trimEnd('\n'))
                val trailNl = chunk.takeLastWhile { it == '\n' }.length
                repeat(trailNl) { out.append('\n') }
            }
        }
    }
    return out.toString().trimEnd('\n')
}

fun youtube(host: String) =
    host.lowercase() in
        setOf(
            "youtube.com",
            "youtu.be",
            "www.youtu.be",
            "www.youtube.com",
            "m.youtube.com",
            "music.youtube.com",
        )

fun normalize(raw: String) = if (raw.contains("://")) raw else "https://$raw"

fun web(raw: String) = runCatching {
    val uri = URI(raw)
    uri.host != null && uri.rawUserInfo == null && uri.scheme?.lowercase() in setOf("http", "https")
}
    .getOrDefault(false)

fun domain(raw: String): String {
    val host = URI(normalize(raw)).host
    return if (youtube(host)) "YouTube"
    else if (host.startsWith("www.", true)) host.drop(4) else host
}

fun preview(raw: String): String? {
    val url = normalize(raw)
    if (!web(url)) return null
    val uri = URI(url)
    if (!youtube(uri.host)) return null
    val parts = uri.path.orEmpty().removePrefix("/").split("/")
    val id =
        when {
            uri.host.lowercase() in setOf("youtu.be", "www.youtu.be") -> parts.first()
            parts.first() in listOf("shorts", "live", "embed") -> parts.getOrNull(1)
            parts.first() == "watch" -> uri.query?.split('&')?.find { it.startsWith("v=") }?.drop(2)
            else -> null
        }
    return id?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{11}")) }
        ?.let { "https://i.ytimg.com/vi/$it/mqdefault.jpg" }
}

@Composable
private fun Banner(
    url: String,
    media: LinkMedia?,
    compact: Boolean,
    font: TextUnit,
    height: Int = 0,
    iconSize: Int = 12,
    fullWidth: Boolean = false,
) {
    val open = LocalUriHandler.current
    val bg = MaterialTheme.colorScheme.tertiaryContainer
    val fg = MaterialTheme.colorScheme.onTertiaryContainer
    Row(
        (if (compact) Modifier.fillMaxSize()
            else
                Modifier.heightIn(min = height.dp).let {
                    if (fullWidth) it.fillMaxWidth() else it
                })
            .clip(RoundedCornerShape(if (compact) 7.dp else 13.dp))
            .background(bg)
            .clickable { runCatching { open.openUri(url) } }
            .padding(
                horizontal = if (compact) 5.dp else 12.dp,
                vertical = if (compact) 0.dp else 5.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement =
            Arrangement.spacedBy(
                if (compact) 3.dp else 7.dp,
                if (fullWidth) Alignment.CenterHorizontally else Alignment.Start,
            ),
    ) {
        val icon = Modifier.size(iconSize.dp)
        if (media?.icon != null) {
            val ctx = LocalContext.current
            val iconReq =
                remember(media.icon, url) {
                    ImageRequest.Builder(ctx)
                        .data(media.icon)
                        .memoryCacheKey("ext-icon:$url")
                        .build()
                }
            AsyncImage(iconReq, null, icon)
        } else Icon(Icons.Default.Language, null, icon, tint = fg)
        Text(
            domain(url),
            color = fg,
            fontSize = font,
            lineHeight = font,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun CardImage(media: LinkMedia?, url: String) {
    val open = LocalUriHandler.current
    val ctx = LocalContext.current
    media?.image?.let { bytes ->
        val req =
            remember(bytes, url) {
                ImageRequest.Builder(ctx).data(bytes).memoryCacheKey("ext-card:$url").build()
            }
        AsyncImage(
            req,
            domain(url),
            Modifier.width(288.dp)
                .heightIn(max = 232.dp)
                .padding(vertical = 4.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable { runCatching { open.openUri(url) } },
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun loaded(
    url: String,
    allowed: Boolean,
    single: Boolean,
    inline: Boolean = false,
): LinkMedia? {
    if (!allowed) return null
    var media by
        remember(url, single, inline) { mutableStateOf(cachedLinkMedia(url, single, inline)) }
    val network = LocalContext.current.hub.networkRevision
    LaunchedEffect(url, single, inline, network) {
        if (media?.complete(single) != true) media = linkMedia(url, single, inline)
    }
    return media
}

@Composable
private fun CopyIconButton(text: String, modifier: Modifier = Modifier) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    IconButton({
        clipboard.setText(AnnotatedString(text))
        copied = true
    }, modifier.size(30.dp)) {
        Icon(
            if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
            t("Copy"),
            Modifier.size(16.dp),
            tint = if (copied)
                MaterialTheme.colorScheme.callGreen.readableOn(
                    MaterialTheme.colorScheme.tertiaryContainer,
                    LocalContentColor.current,
                )
            else LocalContentColor.current,
        )
    }
}

@Composable
fun Formatted(
    h: Hub,
    raw: String,
    allowSpoilers: Boolean = true,
    background: Color = MaterialTheme.colorScheme.tertiaryContainer,
) {
    val parts = remember(raw, allowSpoilers) { splitRich(raw, allowSpoilers) }
    if (parts == null) {
        FormattedBlock(h, raw, background)
        return
    }
    val font = h.config.metric("message")
    val code = h.config.metric("code").sp
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((idx, part) in parts.withIndex()) {
            when (part) {
                is RichSegment.Plain -> {
                    val chunk = part.text.trim()
                    if (chunk.isNotEmpty()) FormattedBlock(h, chunk, background)
                }
                is RichSegment.Spoiler -> {
                    var expanded by remember(raw, idx) { mutableStateOf(false) }
                    val label = part.title.ifBlank { t("Spoiler") }
                    Surface(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(13.dp))
                            .clickable { expanded = !expanded },
                        shape = RoundedCornerShape(13.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ) {
                        Column(
                            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                (if (expanded) "▾ " else "▸ ") + label,
                                fontWeight = FontWeight.Medium,
                                fontSize = font.sp,
                            )
                            if (expanded && part.body.isNotEmpty()) {
                                Formatted(h, part.body, allowSpoilers = false)
                            }
                        }
                    }
                }
                is RichSegment.CopyBox -> {
                    var revealed by remember(raw, idx) { mutableStateOf(!part.hidden) }
                    val scrollState = rememberScrollState()
                    LaunchedEffect(revealed) {
                        if (!revealed) scrollState.scrollTo(0)
                    }
                    val attachBg = MaterialTheme.colorScheme.tertiaryContainer
                    val shown = if (revealed) part.body else maskBoxText(part.body)
                    val boxTextStyle =
                        LocalTextStyle.current.copy(
                            platformStyle = PlatformTextStyle(includeFontPadding = false)
                        )
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val textWidth = with(density) { code.toDp() * (.64f * shown.length.coerceAtMost(64)) }
                    val controls = if (part.hidden) 84.dp else 52.dp
                    Surface(
                        Modifier.width((textWidth + controls).coerceIn(112.dp, 296.dp)),
                        shape = RoundedCornerShape(13.dp),
                        color = attachBg,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Box(
                                Modifier.weight(1f)
                                    .defaultMinSize(minHeight = 30.dp)
                                    .clipToBounds()
                                    .drawWithContent {
                                        drawContent()
                                        if (
                                            revealed &&
                                                scrollState.maxValue > 0 &&
                                                scrollState.value < scrollState.maxValue
                                        ) {
                                            val fadeW = 24.dp.toPx().coerceAtMost(size.width)
                                            drawRect(
                                                brush =
                                                    Brush.horizontalGradient(
                                                        listOf(Color.Transparent, attachBg),
                                                        startX = size.width - fadeW,
                                                        endX = size.width,
                                                    ),
                                                topLeft = Offset(size.width - fadeW, 0f),
                                                size = Size(fadeW, size.height),
                                            )
                                        }
                                        if (revealed && scrollState.value > 0) {
                                            val fadeW = 14.dp.toPx().coerceAtMost(size.width)
                                            drawRect(
                                                brush =
                                                    Brush.horizontalGradient(
                                                        listOf(attachBg, Color.Transparent),
                                                        startX = 0f,
                                                        endX = fadeW,
                                                    ),
                                                topLeft = Offset.Zero,
                                                size = Size(fadeW, size.height),
                                            )
                                        }
                                    },
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (revealed) {
                                    Box(
                                        Modifier.fillMaxWidth()
                                            .horizontalScroll(scrollState)
                                            .padding(vertical = 2.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        SelectionContainer {
                                            Text(
                                                shown,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = code,
                                                maxLines = 1,
                                                softWrap = false,
                                                style = boxTextStyle,
                                            )
                                        }
                                    }
                                } else {
                                    Text(
                                        shown,
                                        Modifier.padding(vertical = 2.dp),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = code,
                                        maxLines = 1,
                                        softWrap = false,
                                        style = boxTextStyle,
                                    )
                                }
                            }
                            if (part.hidden) {
                                IconButton({ revealed = !revealed }, Modifier.size(30.dp)) {
                                    Icon(
                                        if (revealed) Icons.Default.VisibilityOff
                                        else Icons.Default.Visibility,
                                        t("Hidden"),
                                        Modifier.size(16.dp),
                                    )
                                }
                            }
                            CopyIconButton(part.body)
                        }
                    }
                }
                is RichSegment.Code -> {
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(13.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ) {
                        Box(Modifier.fillMaxWidth()) {
                            Text(
                                part.body,
                                Modifier.fillMaxWidth()
                                    .padding(
                                        start = 10.dp,
                                        end = 36.dp,
                                        top = 8.dp,
                                        bottom = 8.dp,
                                    ),
                                fontFamily = FontFamily.Monospace,
                                fontSize = code,
                            )
                            CopyIconButton(
                                part.body,
                                Modifier.align(Alignment.TopEnd).padding(2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormattedBlock(h: Hub, raw: String, background: Color) {
    val tone = LocalContentColor.current
    val attachBg = MaterialTheme.colorScheme.tertiaryContainer
    val attachFg = MaterialTheme.colorScheme.onTertiaryContainer
    val accent = MaterialTheme.colorScheme.onSoftAccent
    val linkColor = accent.readableOn(background, tone)
    val quoteLink = accent.readableOn(attachBg, attachFg)
    val open = LocalUriHandler.current
    val (styled, images, links) =
        remember(raw, linkColor, quoteLink, attachBg, attachFg, h.config.metric("code"), open) {
            val doc = Jsoup.parseBodyFragment(html.render(md.parse(raw)))
            val urls = mutableListOf<String>()
            val pictures = mutableListOf<String>()
            val code = h.config.metric("code").sp
            val rich = buildAnnotatedString {
                fun AnnotatedString.Builder.link(url: String, title: String?, quoted: Boolean = false) {
                    if (!web(url)) {
                        append(title ?: url)
                        return
                    }
                    if (title == null) {
                        if (urls.size >= 32) {
                            append(url)
                            return
                        }
                        val id = urls.size.toString()
                        urls.add(url)
                        appendInlineContent(id, domain(url))
                        return
                    }

                    val label = title.ifBlank { domain(url) }
                    val style =
                        SpanStyle(
                            fontWeight = FontWeight.Bold,
                            textDecoration = TextDecoration.Underline,
                            color = if (quoted) quoteLink else linkColor,
                        )
                    withLink(
                        LinkAnnotation.Clickable(url, TextLinkStyles(style)) {
                            runCatching { open.openUri(url) }
                        }
                    ) {
                        append(label)
                    }
                }
                fun show(node: org.jsoup.nodes.Node, depth: Int) {
                    if (depth > 32) return
                    if (node is org.jsoup.nodes.TextNode) {
                        val v = node.wholeText
                        if (node.parent()?.nodeName() in setOf("code", "pre")) {
                            append(v)
                            return
                        }
                        if (v.isBlank() && v.contains('\n')) return
                        var last = 0
                        plain.findAll(v).forEach { m ->
                            append(v.substring(last, m.range.first))
                            val url = m.value.trimEnd('.', ',', '!', ':', ';')
                            link(normalize(url), null)
                            last = m.range.first + url.length
                        }
                        append(v.substring(last))
                    } else if (node is org.jsoup.nodes.Element) {
                        val tag = node.normalName()
                        if (
                            tag in
                                setOf(
                                    "li",
                                    "tr",
                                    "p",
                                    "pre",
                                    "div",
                                    "blockquote",
                                    "h1",
                                    "h2",
                                    "h3",
                                    "h4",
                                    "hr",
                                ) && length > 0
                        )
                            append("\n")
                        when (tag) {
                            "script",
                            "style",
                            "object",
                            "iframe",
                            "embed",
                            "video",
                            "audio",
                            "form" -> return
                            "a" -> {
                                link(
                                    node.attr("href"), node.text(),
                                    node.parents().any { it.normalName() == "blockquote" },
                                )
                                return
                            }
                            "img" -> {
                                val src = node.attr("src")
                                if (web(src) && src.startsWith("https://")) pictures.add(src)
                                return
                            }
                            "br" -> {
                                append("\n")
                                return
                            }
                            "li" ->
                                append(
                                    if (node.parent()?.tagName() == "ol")
                                        "${node.elementSiblingIndex()+1}. "
                                    else "• "
                                )
                            "hr" -> append("────")
                            "td",
                            "th" -> if (node.elementSiblingIndex() > 0) append("  │  ")
                            "blockquote" -> append("│ ")
                        }
                        val style =
                            when (tag) {
                                "b",
                                "strong",
                                "h1",
                                "h2",
                                "h3",
                                "h4",
                                "h5",
                                "h6",
                                "th" -> SpanStyle(fontWeight = FontWeight.Bold)
                                "i",
                                "em" -> SpanStyle(fontStyle = FontStyle.Italic)
                                "u" -> SpanStyle(textDecoration = TextDecoration.Underline)
                                "s",
                                "del" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                                "code",
                                "pre" ->
                                    SpanStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = code,
                                        background = attachBg,
                                        color = attachFg,
                                    )
                                "blockquote" ->
                                    SpanStyle(
                                        background = attachBg,
                                        color = attachFg,
                                        fontStyle = FontStyle.Italic,
                                    )
                                else -> SpanStyle()
                            }
                        withStyle(style) { node.childNodes().forEach { show(it, depth + 1) } }
                    }
                }
                show(doc.body(), 0)
            }
            Triple(rich, pictures.take(8), urls)
        }
    val only = links.singleOrNull()
    val lone = only != null && normalize(raw.trim()) == only
    var consent by remember(raw) { mutableStateOf(false) }
    val allow = h.config.flag("external", true) || consent
    val card = only?.let { loaded(it, allow, true) }
    val font = h.config.metric("message")
    if (lone && only != null) {
        val hasPreview = card?.image != null
        Column(Modifier.width(IntrinsicSize.Max)) {
            CardImage(card, only)
            Banner(
                only,
                card,
                false,
                h.config.metric("link").sp,
                h.config.metric("link_height"),
                h.config.metric("site_icon"),
                fullWidth = hasPreview,
            )
        }
    } else {
        val measurer = rememberTextMeasurer()
        val density = androidx.compose.ui.platform.LocalDensity.current
        val compact =
            LocalTextStyle.current.copy(fontSize = (font * .82f).sp, fontWeight = FontWeight.Medium)
        val inline =
            links
                .mapIndexed { i, url ->
                    val width =
                        remember(url, density, measurer, compact) {
                            val textWidth =
                                measurer.measure(domain(url), compact, softWrap = false).size.width
                            with(density) {
                                (textWidth.toDp() + 27.dp).toSp().value.coerceAtMost(12f * font).sp
                            }
                        }
                    i.toString() to
                        InlineTextContent(
                            Placeholder(
                                width,
                                1.08.em,
                                PlaceholderVerticalAlign.TextCenter,
                            )
                        ) {
                            Banner(
                                url,
                                if (only != null) card else loaded(url, allow, false),
                                true,
                                compact.fontSize,
                            )
                        }
                }
                .toMap()
        if (styled.isNotBlank())
            Text(
                styled,
                color = tone,
                fontSize = (font - .5f).sp,
                lineHeight = 1.55.em,
                fontWeight = FontWeight.Normal,
                letterSpacing = (-.01).em,
                inlineContent = inline,
            )
        if (only != null) CardImage(card, only)
    }
    if (!allow && (only != null || images.isNotEmpty()))
        TextButton({ consent = true }) { Text(t("Load image"), color = linkColor) }
    images.forEach { url -> loaded(url, allow, true, true)?.image?.let { Picture(it) } }
}
