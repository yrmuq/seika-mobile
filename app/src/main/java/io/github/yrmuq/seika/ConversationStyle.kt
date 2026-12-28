package io.github.yrmuq.seika

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun Color.readableOn(surface: Color, fallback: Color): Color {
    val fg = compositeOver(surface).luminance() + .05f
    val bg = surface.luminance() + .05f
    return if (maxOf(fg, bg) >= 4.5f * minOf(fg, bg)) this else fallback
}

// A message keeps the same list key even when loading another day of history.
internal fun dateHeading(
    current: String,
    previous: String?,
    today: LocalDate,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    fun day(value: String) = runCatching { Instant.parse(value).atZone(zone).toLocalDate() }.getOrNull()
    val date = day(current) ?: return ""
    if (previous != null && date == day(previous)) return ""
    return when (date) {
        today -> t("today").replaceFirstChar { it.uppercase() }
        today.minusDays(1) -> t("yesterday").replaceFirstChar { it.uppercase() }
        else -> date.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
    }
}

internal class MessageAuthors(val chat: Obj?) {
    private val members = chat?.items("members").orEmpty().associateBy { it.str("user_id") }
    private val bots = chat?.items("bots").orEmpty().associateBy { it.str("bot_id") }

    fun sender(message: Obj): Obj? {
        val bot = message.str("sender_bot_id")
        if (bot.isNotBlank()) return bots[bot]
        return message.str("sender_user_id").takeIf { it.isNotBlank() }?.let { members[it] }
    }

    fun canDeleteBotMessage(message: Obj, uid: String): Boolean {
        val bot = message.str("sender_bot_id")
        return uid.isNotBlank() && bot.isNotBlank() && message.str("sender_user_id").isBlank() &&
            message.isNull("call_history") && chat != null && chat.id == message.str("chat_id") &&
            chat.str("kind") == "direct" && chat.optBoolean("is_bot_dm") &&
            bots[bot]?.str("owner_id") == uid
    }

    fun name(message: Obj, sender: Obj?): String =
        message.str("sender_name").ifBlank {
            sender?.str("display_name").orEmpty().ifBlank {
                sender?.str("name").orEmpty().ifBlank {
                    t(if (message.str("sender_bot_id").isNotBlank()) "Bot" else "Participant")
                }
            }
        }
}

// Null means the preview has no outgoing receipt, including older servers with no sender flag.
internal fun previewReceipt(chat: Obj, uid: String): Boolean? {
    if (!chat.optBoolean("last_message_is_mine") || chat.optBoolean("is_bot_dm") ||
        chat.optJSONObject("last_call_history") != null) return null
    val time = runCatching { Instant.parse(chat.str("last_message_at")) }.getOrNull() ?: return null
    val peers = chat.readRecipients(uid, time)
    return peers.isNotEmpty() && peers.all { it.readThrough(time) }
}

internal fun Obj.readRecipients(uid: String, time: Instant) =
    items("members").filter { peer ->
        peer.str("user_id") != uid &&
            runCatching { !Instant.parse(peer.str("joined_at")).isAfter(time) }.getOrDefault(true)
    }

internal fun Obj.readThrough(time: Instant) =
    runCatching { !Instant.parse(str("last_read_at")).isBefore(time) }.getOrDefault(false)
