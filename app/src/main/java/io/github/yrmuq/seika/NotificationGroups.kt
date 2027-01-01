package io.github.yrmuq.seika

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class NotificationGrouping(val key: String, val label: String) {
    SENDER("sender", "Sender"),
    APPLICATION("application", "Application");

    companion object {
        fun from(value: String) = entries.find { it.key == value } ?: SENDER
    }
}

internal val Settings.grouping get() = NotificationGrouping.from(this["notification_grouping"])

internal fun senderGroup(account: String, chat: String, message: Obj): String {
    val bot = message.str("sender_bot_id")
    val user = message.str("sender_user_id")
    val identity = when {
        bot.isNotBlank() -> "bot:$bot"
        user.isNotBlank() -> "user:$user"
        else -> "chat:$chat"
    }
    return "$account:sender:$identity"
}

// A replacement tag identifies one card. The Android group keeps distinct cards in a stack.
internal fun messageTag(
    account: String, chat: String, item: String, collapse: String, groupChat: Boolean, sender: String?,
) = when {
    collapse.isNotBlank() -> "${sender ?: account}:$chat:$collapse"
    groupChat && sender == null -> account + chat
    else -> "$account:msg:$item"
}

internal const val MESSAGE_ID = 2
internal const val DISMISS_MESSAGE = "dismiss-message"
private const val SUMMARY_ID = 23
private const val SENDER_GROUP = "sender_group"
private const val SENDER_LABEL = "sender_label"

@SuppressLint("MissingPermission")
internal class NotificationGroups(private val h: Hub, private val nm: NotificationManager) {
    private var refresh: Job? = null
    private val dismissed by lazy {
        PendingIntent.getBroadcast(
            h.app, 0, Intent(h.app, Actions::class.java).setAction(DISMISS_MESSAGE),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun prepare(builder: Notification.Builder, group: String, sender: String?) {
        builder.setDeleteIntent(dismissed).addExtras(android.os.Bundle().apply {
            putString(SENDER_GROUP, group)
            putString(SENDER_LABEL, sender)
        })
    }

    fun post(tag: String, builder: Notification.Builder, group: String, update: Boolean = false) {
        val bySender = h.config.grouping == NotificationGrouping.SENDER
        builder.setGroup(if (bySender) group else null)
        nm.notify(tag, MESSAGE_ID, builder.setOnlyAlertOnce(update).build())
        if (bySender && !update) changed()
    }

    fun select(value: String) {
        val mode = NotificationGrouping.from(value)
        if (mode == h.config.grouping) return
        h.config["notification_grouping"] = mode.key
        val active = runCatching { nm.activeNotifications }.getOrNull() ?: return
        for (entry in active) {
            if (entry.id != MESSAGE_ID) continue
            val n = entry.notification
            val key = n.extras.getString(SENDER_GROUP) ?: continue
            val group = key.takeIf { mode == NotificationGrouping.SENDER }
            if (n.group == group) continue
            runCatching {
                val builder = Notification.Builder.recoverBuilder(h.app, n)
                nm.notify(entry.tag, MESSAGE_ID, builder.setGroup(group).setOnlyAlertOnce(true).build())
            }
        }
        changed()
    }

    // Read the system's current cards after a burst of posts, cancellations or a mode change.
    fun changed() {
        if (refresh?.isActive == true) return
        refresh = h.scope.launch {
            delay(150)
            sync()
        }
    }

    private fun sync() {
        val active = runCatching { nm.activeNotifications }.getOrNull() ?: return
        val summaries = active.filter { it.id == SUMMARY_ID }.associateBy { it.tag }
        val stacks = active.filter {
            val n = it.notification
            it.id == MESSAGE_ID && n.group != null && n.group == n.extras.getString(SENDER_GROUP)
        }.groupBy { it.notification.group }
        for (key in summaries.keys) {
            // Cancelling a summary can remove all of its children, even the last unread one.
            if (key !in stacks) nm.cancel(key, SUMMARY_ID)
        }
        for ((key, cards) in stacks) {
            val previous = summaries[key]?.notification
            if (cards.size == 1 && previous == null) continue
            val newest = cards.maxBy { it.notification.`when` }.notification
            val extras = newest.extras
            val item = extras.getString("message_id") ?: continue
            val account = extras.getString("account") ?: continue
            val hidden = !h.ready || h.config.number("$account.privacy", 0) >= 2
            val sender = if (hidden) h.app.seikaLabel else extras.getString(SENDER_LABEL) ?: h.app.seikaLabel
            if (previous?.extras?.getString("message_id") == item &&
                previous.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == sender) continue
            val summary = Notification.Builder(h.app, newest.channelId)
                .setSmallIcon(R.drawable.status)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentTitle(sender)
                .setContentText(t("Messages"))
                .setWhen(newest.`when`)
                .setContentIntent(newest.contentIntent)
                .setGroup(key)
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setOnlyAlertOnce(true)
                .addExtras(android.os.Bundle().apply { putString("message_id", item) })
                .build()
            runCatching { nm.notify(key, SUMMARY_ID, summary) }
        }
    }
}
