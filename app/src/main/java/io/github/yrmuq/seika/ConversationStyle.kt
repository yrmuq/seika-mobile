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

    fun name(message: Obj, sender: Obj?): String =
        message.str("sender_name").ifBlank {
            sender?.str("display_name").orEmpty().ifBlank {
                sender?.str("name").orEmpty().ifBlank {
                    t(if (message.str("sender_bot_id").isNotBlank()) "Bot" else "Participant")
                }
            }
        }
}
