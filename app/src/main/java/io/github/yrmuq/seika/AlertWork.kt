package io.github.yrmuq.seika

import android.content.Context
import androidx.work.*
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

internal const val NOTIFICATION_BYTES = 4L * 1024 * 1024
internal const val RING_WINDOW = 45_000L

internal fun notificationTime(raw: String?): Instant? =
    if (raw.isNullOrBlank()) null else runCatching { Instant.parse(raw) }.getOrNull()

internal fun notificationDeadline(now: Long, previous: Long?, critical: Boolean): Long =
    if (critical) now else previous?.takeIf { it > now } ?: (now + 1400L)

internal fun missedMessages(items: List<Obj>, since: Instant, uid: String): List<Obj> =
    items.filter { m ->
        val created = notificationTime(m.str("created_at"))
        // Older servers omit bot priority in history. Never turn a silent post into an alert.
        created != null && created > since && m.optJSONObject("call_history") == null &&
            m.str("sender_user_id") != uid &&
            (m.str("sender_user_id").isNotEmpty() ||
                m.str("sender_bot_id").isNotEmpty() && m.str("priority").isNotEmpty()) &&
            m.str("priority") != "silent"
    }

// History is oldest first. Collapse only alerts which would replace each other on Android.
internal fun recoveredAlerts(
    items: List<Obj>, since: Instant, uid: String, group: Boolean, muted: Boolean,
    grouping: NotificationGrouping,
) =
    missedMessages(items, since, uid)
        .filter { !muted || (it.str("priority") == "critical" && it.optBoolean("bypass_mute")) }
        .asReversed()
        .distinctBy { message ->
            // All messages in a recovery page belong to one account and chat.
            val sender = if (grouping == NotificationGrouping.SENDER) senderGroup("", "", message) else null
            messageTag("", "", message.id, message.str("collapse"), group, sender)
        }

internal fun incomingCaller(state: Obj, call: String, uid: String, recovering: Boolean = false): String? {
    if (call.isBlank() || state.str("call_id") != call || !state.optBoolean("active", true)) return null
    val participants = state.items("participants")
    if (participants.none { it.str("user_id").isNotBlank() } ||
        participants.any { it.str("user_id") == uid }) return null
    val starter = state.str("started_by")
    val host = participants.find { starter.isNotBlank() && it.str("user_id") == starter }
    // Any remaining participant may ring an absent member, even the original host.
    // A snapshot by itself is not evidence that someone asked the host to return.
    if (recovering && host == null) return null
    return host?.str("display_name").orEmpty()
}

// Only references and delivery policy go into Android's work database, never message text.
internal data class AlertEvent(
    val account: String,
    val chat: String,
    val item: String,
    val type: String,
    val priority: String = "",
    val collapse: String = "",
    val bypassMute: Boolean = false,
    val created: String = "",
    val queued: Long = System.currentTimeMillis(),
) {
    val call get() = type.startsWith("call.")
    fun expired(now: Long) = now - queued >= if (call) 30_000L else TimeUnit.DAYS.toMillis(1)
    fun key() = "alert/$account/$type/$chat/$item"
    fun enqueue(context: Context, urgent: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<AlertWork>()
            .setInputData(workDataOf("account" to account, "chat" to chat, "item" to item,
                "type" to type, "priority" to priority, "collapse" to collapse,
                "bypass" to bypassMute, "created" to created, "queued" to queued))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .addTag("alerts/$account")
        if (urgent) request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        WorkManager.getInstance(context).enqueueUniqueWork(key(), ExistingWorkPolicy.KEEP, request.build())
    }

    companion object {
        fun fromPush(data: Obj): AlertEvent? {
            val type = data.str("event")
            if (type !in setOf("message.created", "call.ringing", "call.answered", "call.ended")) return null
            val key = data.str("installation")
            val chat = data.str("chat_id")
            val item = data.str(if (type == "message.created") "message_id" else "call_id")
            if (listOf(key, chat, item).any { runCatching { UUID.fromString(it).toString() != it }.getOrDefault(true) })
                return null
            return AlertEvent(key, chat, item, type, data.str("priority").take(16),
                data.str("collapse").take(256), data.optBoolean("bypass_mute"), data.str("created_at").take(64))
        }
    }
}

class AlertWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Main.immediate) {
        val h = applicationContext.hub
        val event = with(inputData) {
            AlertEvent(getString("account").orEmpty(), getString("chat").orEmpty(),
                getString("item").orEmpty(), getString("type").orEmpty(), getString("priority").orEmpty(),
                getString("collapse").orEmpty(), getBoolean("bypass", false),
                getString("created").orEmpty(), getLong("queued", 0))
        }
        while (!h.ready && !event.expired(System.currentTimeMillis())) delay(100)
        val a = h.accounts.find { it.key == event.account && !it.signingOut && !it.removed }
            ?: return@withContext Result.success()
        if (event.expired(System.currentTimeMillis())) return@withContext Result.success()
        try {
            val handled =
                if (event.call) {
                    val left = (event.queued + 30_000L - System.currentTimeMillis()).coerceIn(0, 30_000L)
                    withTimeoutOrNull(left) { h.alerts.process(a, event) } ?: true
                } else h.alerts.process(a, event)
            if (handled) Result.success() else Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isRetryable(e)) Result.retry() else Result.failure()
        }
    }
}
