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
    val date =
        remember(c) {
            runCatching {
                    Instant.parse(c.str("started_at"))
                        .atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))
                }
                .getOrDefault("")
        }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                            active -> Green
                            c.optBoolean("answered") -> LocalContentColor.current
                            else -> Red
                        },
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(historyLabel(c, uid, group), fontSize = s.metric("message").sp)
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
