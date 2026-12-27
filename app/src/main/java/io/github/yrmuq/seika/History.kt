package io.github.yrmuq.seika

import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

internal fun chatStamp(raw: String, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String =
    runCatching {
        val local = Instant.parse(raw).atZone(zone)
        when (local.toLocalDate()) {
            today -> local.format(DateTimeFormatter.ofPattern("HH:mm"))
            today.minusDays(1) -> t("yesterday")
            else -> local.format(DateTimeFormatter.ofPattern(if (local.year == today.year) "dd.MM" else "dd.MM.yy"))
        }
    }.getOrDefault("")

fun relativeStamp(raw: String, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String =
    runCatching {
        val local = Instant.parse(raw).atZone(zone)
        val day =
            when (local.toLocalDate()) {
                today -> t("today")
                today.minusDays(1) -> t("yesterday")
                else -> local.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
            }
        day + " " + t("at") + " " + local.format(DateTimeFormatter.ofPattern("HH:mm"))
    }
    .getOrDefault("")

fun seenStatus(peer: Obj?, today: LocalDate): String {
    if (peer == null) return ""
    val stamp = relativeStamp(peer.str("last_seen_at"), today)
    if (stamp.isEmpty()) return ""
    val label =
        when (peer.str("last_seen_form")) {
            "feminine" -> "Last seen (feminine)"
            "plural" -> "Last seen (plural)"
            else -> "Last seen"
        }
    return t(label).let { if (it == label) "Last seen" else it } + " " + stamp
}

val LocalToday = compositionLocalOf { LocalDate.now() }

@Composable
fun CalendarDay(content: @Composable () -> Unit) {
    val today by
        produceState(LocalDate.now()) {
            while (isActive) {
                val now = ZonedDateTime.now()
                value = now.toLocalDate()
                val next = value.plusDays(1).atStartOfDay(now.zone)
                delay(Duration.between(now, next).toMillis().coerceAtLeast(1L))
            }
        }
    CompositionLocalProvider(LocalToday provides today, content = content)
}

fun historyLabel(c: Obj, uid: String, group: Boolean): String {
    val active = c.optBoolean("active")
    val answered = c.optBoolean("answered")
    val out = c.str("initiator") == uid
    return t(
        when {
            active && (group || answered) -> "Call in progress"
            group -> "Group call"
            active || answered -> if (out) "Outgoing call" else "Incoming call"
            out -> "No answer"
            else -> "Missed call"
        }
    )
}

fun historyDuration(c: Obj, uid: String, group: Boolean, now: Instant): String {
    val elapsed =
        if (c.optBoolean("active"))
            runCatching {
                    Duration.between(Instant.parse(c.str("measured_at")), now)
                        .seconds
                        .coerceAtLeast(0)
                }
                .getOrDefault(0)
        else 0
    fun clock(v: Long) = "%02d:%02d:%02d".format(v / 3600, v / 60 % 60, v % 60)
    return when {
        group -> clock(c.optLong("total_seconds") + elapsed)
        c.optBoolean("answered") ->
            t("Conversation") +
                " " +
                clock(c.optLong("talk_seconds") + if (c.optBoolean("talking")) elapsed else 0)
        !c.optBoolean("active") && c.str("initiator") != uid ->
            t("Wait") + " " + clock(c.optLong("wait_seconds"))
        else -> ""
    }
}

@Composable
fun History(s: Settings, c: Obj, uid: String, group: Boolean) {
    val active = c.optBoolean("active")
    val duration by
        produceState(historyDuration(c, uid, group, Instant.now()), c, uid, group) {
            do {
                value = historyDuration(c, uid, group, Instant.now())
                if (!active || !group && !c.optBoolean("talking")) break
                delay(1000)
            } while (isActive)
        }
    val date = relativeStamp(c.str("started_at"), LocalToday.current)
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = scheme.surface,
            contentColor = scheme.onSurface,
            border = BorderStroke(1.dp, scheme.outlineVariant),
        ) {
            Row(
                Modifier.padding(s.metric("card_padding").dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.Call,
                    null,
                    Modifier.size(20.dp),
                    tint =
                        when {
                            active -> scheme.callGreen
                            c.optBoolean("answered") -> scheme.onSoftAccent
                            else -> scheme.callRed
                        },
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        historyLabel(c, uid, group),
                        fontSize = s.metric("message").sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        listOf(c.str("name"), date, duration)
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        fontSize = s.metric("time").sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
