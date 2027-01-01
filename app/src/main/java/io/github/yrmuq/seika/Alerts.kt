package io.github.yrmuq.seika

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.Icon
import android.media.*
import android.os.IBinder
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.work.WorkManager
import java.io.File
import java.nio.ByteBuffer
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.unifiedpush.android.connector.*
import org.unifiedpush.android.connector.data.*

private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
private const val ONGOING = 22

internal class NotificationReads {
    private class Cursor(val raw: String, val at: Instant)
    private val through = mutableMapOf<String, MutableMap<String, Cursor>>()

    fun advance(account: String, chat: String, raw: String?): Boolean {
        val previous = through[account]?.get(chat)
        if (raw.isNullOrBlank() || raw == previous?.raw) return false
        val at = notificationTime(raw) ?: return false
        if (previous != null && previous.at >= at) return false
        through.getOrPut(account) { mutableMapOf() }[chat] = Cursor(raw, at)
        return true
    }

    fun covers(account: String, chat: String, createdAt: Instant?): Boolean {
        val at = through[account]?.get(chat)?.at ?: return false
        return createdAt != null && createdAt <= at
    }

    fun clear(account: String) {
        through.remove(account)
    }
}

@SuppressLint("MissingPermission")
class Alerts(val h: Hub) {
    private val app = h.app
    private val nm = app.getSystemService(NotificationManager::class.java)
    internal val groups = NotificationGroups(h, nm)
    private class Pending(val account: String, val chat: String, val tag: String, val deadline: Long,
        var createdAt: Instant?, val job: Deferred<Boolean>)
    private class Posted(val chat: String, val tag: String, val createdAt: Instant)
    private val reads = NotificationReads()
    private val waiting = mutableMapOf<String, Pending>()
    private val posted = linkedMapOf<String, Posted>()
    private val rings = linkedMapOf<String, Incoming>()
    private val cancelled = linkedSetOf<String>()
    private val prefs = app.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    private val reconnecting = mutableSetOf<Account>()
    private val modes = mutableMapOf<String, DeliveryChoice>()
    private val registrations = mutableMapOf<String, Mutex>()

    private val appName by lazy { app.applicationInfo.loadLabel(app.packageManager).toString() }

    private fun channels() {
        nm.createNotificationChannel(
            NotificationChannel("connection", appName, NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel("messages", t("Messages"), NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel("high", t("High priority"), NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel("critical", t("Critical alerts"), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    setSound(
                        Settings.System.DEFAULT_NOTIFICATION_URI,
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .build(),
                    )
                    enableVibration(true)
                }
        )
        nm.createNotificationChannel(
            NotificationChannel("calls", t("Calls"), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    Settings.System.DEFAULT_RINGTONE_URI,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .build(),
                )
                enableVibration(true)
            }
        )
    }

    fun service() {
        if (!h.ready) return
        channels()
        val intent = Intent(app, Connection::class.java)
        if (h.accounts.none { h.config.mode(it) == "websocket" } && h.calls.owner == null) {
            app.stopService(intent)
            return
        }
        if (h.visible || h.calls.owner != null || Connection.running)
            runCatching { app.startForegroundService(intent) }
                .onFailure {
                    h.error = "[SEIKA-MOB-1101] " + t("Background connection unavailable")
                }
    }

    private fun intent(
        a: Account,
        chat: String,
        action: String = "open",
        call: String = "",
    ): PendingIntent {
        val i =
            Intent(app, Main::class.java)
                .setAction(action)
                .setIdentifier(a.key + chat + call)
                .putExtra("nonce", h.nonce)
                .putExtra("account", a.key)
                .putExtra("chat", chat)
                .putExtra("call", call)
                .putExtra("offered_at", android.os.SystemClock.elapsedRealtime())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(app, (a.key + chat + call + action).hashCode(), i, FLAGS)
    }

    fun ongoing(): Notification {
        channels()
        val a = h.calls.owner
        val builder =
            Notification.Builder(app, "connection")
                .setSmallIcon(R.drawable.status)
                .setOngoing(true)
                .setContentTitle(appName)
                .setContentText(t(if (a == null) "Connected" else "Call in progress"))
        val target = a ?: h.active
        if (target != null) builder.setContentIntent(intent(target, h.calls.chat))
        if (a != null)
            builder.setStyle(
                Notification.CallStyle.forOngoingCall(
                    Person.Builder().setName(appName).build(),
                    PendingIntent.getBroadcast(
                        app,
                        1,
                        Intent(app, Actions::class.java)
                            .setAction("end")
                            .putExtra("call", h.calls.call),
                        FLAGS,
                    ),
                )
            )
        return builder.build()
    }

    fun clearAccount(a: Account) {
        reads.clear(a.key)
        cancelPending { it.account == a.key }
        reconnecting.remove(a)
        modes.remove(a.key)
        registrations.remove(a.key)
        WorkManager.getInstance(app).cancelAllWorkByTag("alerts/" + a.key)
        prefs.edit().remove(a.key).remove(a.key + ".seen").apply()
        posted.entries.removeAll { it.key.startsWith(a.key + ":") }
        rings.values.filter { it.account.key == a.key }.forEach { cancelCall(a, it.call) }
        runCatching {
            nm.activeNotifications.filter { it.tag?.startsWith(a.key) == true }
                .forEach { nm.cancel(it.tag, it.id) }
        }
        File(app.cacheDir, "notify_media").listFiles()?.filter { it.name.startsWith(a.key + "_") }
            ?.forEach { it.delete() }
    }

    fun replaced(a: Account) {
        reconnecting.remove(a)
        cancelPending { it.account == a.key }
        rings.values.filter { it.account === a }.forEach { cancelCall(a, it.call, false) }
    }

    private fun cancelPending(matches: (Pending) -> Boolean) {
        val jobs = synchronized(waiting) {
            waiting.filterValues(matches).keys.mapNotNull { waiting.remove(it)?.job }
        }
        jobs.forEach { it.cancel() }
    }

    fun readThrough(a: Account, id: String, at: String) {
        if (reads.advance(a.key, id, at)) dismissRead(a)
    }

    fun syncReads(a: Account, chats: List<Obj>) {
        if (a.removed || a.signingOut) return
        checkpoint(a, chats)
        var changed = false
        for (chat in chats) {
            val own = chat.items("members").find { it.str("user_id") == a.uid }
            if (reads.advance(a.key, chat.id, own?.str("last_read_at"))) changed = true
        }
        if (changed) dismissRead(a)
    }

    private fun dismissRead(a: Account) {
        cancelPending { it.account == a.key && reads.covers(a.key, it.chat, it.createdAt) }
        // Android may still report the previous alert while a group replacement is being posted.
        val latest = posted.filterKeys { it.startsWith(a.key + ":") }.values.associateBy { it.tag }
        runCatching {
            for (entry in nm.activeNotifications) {
                if (entry.id != MESSAGE_ID) continue
                val extras = entry.notification.extras
                if (extras.getString("account") != a.key) continue
                val chat = extras.getString("chat") ?: continue
                if (entry.tag in latest) continue
                // Older notifications only record whole milliseconds. Keep an ambiguous last one.
                val sent = notificationTime(extras.getString("created_at"))
                    ?: Instant.ofEpochMilli(entry.notification.`when`).plusNanos(999_999)
                if (reads.covers(a.key, chat, sent)) nm.cancel(entry.tag, MESSAGE_ID)
            }
        }
        for (entry in latest.values) {
            if (reads.covers(a.key, entry.chat, entry.createdAt)) nm.cancel(entry.tag, MESSAGE_ID)
        }
        posted.entries.removeAll { (key, entry) ->
            key.startsWith(a.key + ":") && reads.covers(a.key, entry.chat, entry.createdAt)
        }
        groups.changed()
    }

    fun dismiss(a: Account, id: String) {
        cancelPending { it.account == a.key && it.chat == id }
        rings.values.filter { it.account.key == a.key && it.chat == id }
            .forEach { cancelCall(a, it.call, false) }
        posted.entries.removeAll { (key, entry) -> key.startsWith(a.key + ":") && entry.chat == id }
        nm.cancel(a.key + id, MESSAGE_ID)
        runCatching {
            nm.activeNotifications
                .filter {
                    it.id == MESSAGE_ID &&
                        it.notification.extras.getString("account") == a.key &&
                        it.notification.extras.getString("chat") == id
                }
                .forEach { nm.cancel(it.tag, MESSAGE_ID) }
        }
        groups.changed()
    }

    fun deleted(a: Account, chat: String, item: String) {
        if (item.isBlank()) return
        val delivery = a.key + ":" + item
        waiting.remove(delivery)?.job?.cancel()
        val latest = posted.filterKeys { it.startsWith(a.key + ":") }.entries.associateBy { it.value.tag }
        val record = posted.remove(delivery)
        if (record != null && latest[record.tag]?.key == delivery) nm.cancel(record.tag, MESSAGE_ID)
        // The system can outlive our process. Never retract a newer replacement in the same group.
        runCatching {
            for (entry in nm.activeNotifications) {
                val extras = entry.notification.extras
                if (entry.id == MESSAGE_ID && entry.tag !in latest && extras.getString("account") == a.key &&
                    extras.getString("chat") == chat && extras.getString("message_id") == item)
                    nm.cancel(entry.tag, MESSAGE_ID)
            }
        }
        groups.changed()
        rememberDelivery(a, item)
    }

    private fun seen(a: Account, item: String) =
        prefs.getString(a.key + ".seen", "").orEmpty().split(',').contains(item)

    private fun rememberDelivery(a: Account, item: String) {
        val key = a.key + ".seen"
        val recent = prefs.getString(key, "").orEmpty().split(',').filter { it.isNotBlank() && it != item }
        prefs.edit().putString(key, (recent.takeLast(511) + item).joinToString(",")).apply()
    }

    fun reconnect(a: Account) {
        if (h.config.mode(a) != "websocket" || !reconnecting.add(a)) return
        // Normally the existing chat-list request supplies the snapshot. Retry if it fails.
        h.scope.launch {
            delay(5000)
            if (a in reconnecting && !a.removed && !a.signingOut)
                AlertEvent(a.key, "", "", "snapshot").enqueue(app)
        }
    }

    private fun checkpoint(a: Account, chats: List<Obj>) {
        val recover = reconnecting.remove(a) && h.config.mode(a) == "websocket"
        // The launch-time HTTP request can finish before the socket opens.
        // Leave the last connected snapshot intact for recovery in that case.
        if (!recover && h.config.mode(a) == "websocket" && !h.connectedTo(a)) return
        val previous = if (recover) prefs.getString(a.key, null)?.let {
            runCatching { Obj(it) }.getOrNull()
        } else null
        val now = Instant.now()
        val snapshot = json("observed" to now.toString())
        for (chat in chats) {
            val call = chat.str("active_call_id")
            val latest = chat.str("last_message_at")
            snapshot.put(chat.id, latest)
            if (previous == null) continue
            if (!chat.muted() && call.isNotBlank() && !seen(a, "call/$call")) {
                AlertEvent(a.key, chat.id, call, "call.recover").enqueue(app, urgent = true)
            }
            if (chat.optInt("unread_count") <= 0) continue
            val since = notificationTime(previous.str(chat.id))
                ?: notificationTime(previous.str("observed")) ?: continue
            val at = notificationTime(latest) ?: continue
            if (at > since && at > now.minusSeconds(86400) && !reads.covers(a.key, chat.id, at))
                AlertEvent(a.key, chat.id, latest, "gap", created = since.toString()).enqueue(app)
        }
        prefs.edit().putString(a.key, snapshot.toString()).apply()
    }

    fun message(
        a: Account,
        id: String,
        item: String,
        priority: String = "",
        collapse: String = "",
        bypassMute: Boolean = false,
        createdAt: String = "",
    ) {
        val event = AlertEvent(a.key, id, item, "message.created", priority, collapse, bypassMute, createdAt)
        h.scope.launch {
            if (!post(a, event)) event.enqueue(app)
        }
    }

    internal suspend fun process(a: Account, event: AlertEvent): Boolean {
        if (a.removed || a.signingOut || a.key != event.account) return true
        when (event.type) {
            "message.created" -> return post(a, event)
            "snapshot" -> if (h.config.mode(a) == "websocket") {
                val list = a.list("chats")
                if (a.removed || a.signingOut) return true
                reconnecting.add(a)
                syncReads(a, list)
            }
            "gap" -> {
                val since = notificationTime(event.created) ?: return true
                val chat = Obj(a.request("chats/${event.chat}"))
                if (chat.optInt("unread_count") <= 0) return true
                val items = a.list("chats/${event.chat}/messages?limit=20")
                val cutoff = maxOf(since, Instant.now().minusSeconds(86400))
                val missed = recoveredAlerts(
                    items, cutoff, a.uid, chat.str("kind") == "group", chat.muted(), h.config.grouping,
                )
                for (m in missed) {
                    if (a.removed || a.signingOut) return true
                    if (seen(a, m.id) || reads.covers(a.key, event.chat, notificationTime(m.str("created_at"))))
                        continue
                    AlertEvent(a.key, event.chat, m.id, "message.created",
                        m.str("priority"), m.str("collapse"), m.optBoolean("bypass_mute"),
                        m.str("created_at"), event.queued).enqueue(app)
                }
            }
            "transport" -> {
                if (wanted(a) == "websocket") registerNow(a, "websocket", a.key, ticket(a))
            }
            "unifiedpush" -> {
                val issued = event.item.toLongOrNull() ?: return true
                val endpoint = choice(a).pendingEndpoint(issued) ?: return true
                registerNow(a, "unifiedpush", endpoint, issued)
            }
            "call.ended", "call.answered" -> cancelCall(a, event.item, event.type == "call.ended")
            "call.ringing", "call.recover" -> {
                val name = verifiedCaller(a, event.chat, event.item, event.type == "call.recover")
                if (name != null && !event.expired(System.currentTimeMillis()))
                    ring(a, event.chat, event.item, name)
            }
        }
        return true
    }

    private suspend fun post(a: Account, event: AlertEvent): Boolean {
        val id = event.chat
        val item = event.item
        val priority = event.priority
        val collapse = event.collapse
        val bypassMute = event.bypassMute
        if (!h.ready || a.removed || a.signingOut || item.isEmpty() || priority == "silent") return true
        val delivery = a.key + ":" + item
        if (delivery in posted || seen(a, item)) return true
        val critical = priority == "critical"
        val sent = notificationTime(event.created)
        if (reads.covers(a.key, id, sent)) return true
        val isGroupHint = h.active === a && h.chats.find { it.id == id }?.str("kind") == "group"
        // The push contains no author. Keep every item until its sender is known.
        val waitTag = if (sent == null || h.config.grouping == NotificationGrouping.SENDER)
            a.key + ":msg:" + item
        else messageTag(a.key, id, item, collapse, isGroupHint, null)
        waiting[delivery]?.let { return waitFor(it.job) }
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = waiting.values.firstOrNull { it.tag == waitTag && it.deadline > now }
        if (sent != null && previous?.createdAt?.isAfter(sent) == true) return true
        val deadline = notificationDeadline(now, previous?.deadline, critical)
        previous?.job?.cancel()
        val job = h.scope.async(start = CoroutineStart.LAZY) {
            try {
                delay((deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
                val chat = Obj(a.request("chats/$id"))
                if ((!(critical && bypassMute) && chat.muted()) || chat.optInt("unread_count") == 0)
                    return@async true
                val m = a.list("chats/$id/messages?id=$item&limit=1").find { it.id == item }
                    ?: return@async true
                val created = Instant.parse(m.str("created_at"))
                waiting[delivery]?.createdAt = created
                val read = chat.items("members").find { it.str("user_id") == a.uid }?.str("last_read_at")
                if (reads.covers(a.key, id, created) || notificationTime(read)?.isBefore(created) == false)
                    return@async true
                channels()
                val level = h.config.number(a.key + ".privacy", 0)
                val styleMode = h.config["notification_style"].ifBlank { "a" }
                val sender = m.str("sender_name").ifBlank { appName }
                val msgTitle = m.str("title").trim()
                val localBody = plainPreview(m.str("body"), t("Spoiler"), t("Hidden"))
                val (headerLine, bodyText) =
                    formatNotificationText(msgTitle, localBody, "", t("Attachment"))
                val isGroup = chat.str("kind") == "group"
                val groupName = chat.str("name").ifBlank { t("Group") }
                val displayBody = if (level == 0) bodyText else t("New message")
                val collapsedBody =
                    if (level == 0) collapseNotificationLine(bodyText)
                    else t("New message")
                val contentTitle =
                    when {
                        level >= 2 -> appName
                        isGroup && level == 0 && headerLine.isNotEmpty() ->
                            "$groupName · $sender: $headerLine"
                        isGroup -> "$groupName · $sender"
                        level == 0 && headerLine.isNotEmpty() -> "$sender: $headerLine"
                        else -> sender
                    }
                val sentAt = created.toEpochMilli()
                val builder =
                    Notification.Builder(app, if (critical) "critical" else if (priority == "high") "high" else "messages")
                        .setSmallIcon(R.drawable.status)
                        .setContentTitle(contentTitle)
                        .setContentText(collapsedBody)
                        .setWhen(sentAt)
                        .setShowWhen(true)
                        .setAutoCancel(true)
                        .setContentIntent(intent(a, id))
                        .setVisibility(Notification.VISIBILITY_PRIVATE)
                        .addExtras(
                            android.os.Bundle().apply {
                                putString("account", a.key)
                                putString("chat", id)
                                putString("message_id", item)
                                putString("created_at", created.toString())
                            }
                        )
                val group = senderGroup(a.key, id, m)
                val notifyTag = messageTag(a.key, id, item, collapse, isGroup,
                    group.takeIf { h.config.grouping == NotificationGrouping.SENDER })
                coroutineContext.ensureActive()
                if (a.removed || a.signingOut || delivery in posted || seen(a, item) ||
                    reads.covers(a.key, id, created)) return@async true
                if ((isGroup || collapse.isNotBlank()) &&
                    posted.values.any { it.tag == notifyTag && it.createdAt > created }) return@async true
                groups.prepare(builder, group, sender.takeIf { level < 2 })
                groups.post(notifyTag, builder, group)
                val record = Posted(id, notifyTag, created)
                posted[delivery] = record
                if (posted.size > 512) posted.remove(posted.keys.first())
                rememberDelivery(a, item)
                if (level >= 2) return@async true
                withContext(Dispatchers.IO) {
                    val botId = m.str("sender_bot_id")
                    val userId = m.str("sender_user_id")
                    val avatarPath =
                        when {
                            botId.isNotBlank() -> {
                                val botEntry =
                                    chat.items("bots").find { it.str("bot_id") == botId }
                                botEntry?.str("avatar_url").orEmpty().ifBlank {
                                    if (botEntry == null) "/api/v1/bots/$botId/avatar"
                                    else ""
                                }
                            }
                            userId.isNotBlank() ->
                                chat
                                    .items("members")
                                    .find { it.str("user_id") == userId }
                                    ?.str("avatar_url")
                                    .orEmpty()
                            else -> ""
                        }
                    val avatarBitmap =
                        avatarPath
                            .takeIf { it.isNotBlank() }
                            ?.let { path ->
                                runCatching { AvatarCache.loadBytes(app, a, path) }.getOrNull()
                                    ?.let { bytes -> circleAvatar(bytes) }
                            } ?: monogramAvatar(sender)
                    val mediaBytes: ByteArray? =
                        if (level == 0) {
                            val imageFileId = m.str("image_file")
                            val imageAtt =
                                m.items("attachments")
                                    .firstOrNull { isImageAttachment(it) }

                            val posterUrl = m.str("image_url")
                            when {
                                imageFileId.isNotBlank() ->
                                    runCatching { notificationBytes(a.file(app, imageFileId, NOTIFICATION_BYTES)) }
                                        .getOrNull()
                                imageAtt != null && imageAtt.optLong("size_bytes") <= NOTIFICATION_BYTES ->
                                    runCatching { notificationBytes(a.file(app, imageAtt.id, NOTIFICATION_BYTES)) }
                                        .getOrNull()
                                h.config.flag("external", true) && posterUrl.isNotBlank() && web(posterUrl) ->
                                    runCatching { linkMedia(posterUrl, true, true)?.image }
                                        .getOrNull()
                                else -> null
                            }
                        } else null
                    if (styleMode == "b") {
                        val mePerson =
                            Person.Builder()
                                .setName(a.user.str("display_name").ifBlank { appName })
                                .setKey(a.uid.ifBlank { a.key })
                                .build()
                        val senderKey =
                            when {
                                botId.isNotBlank() -> "bot:$botId"
                                userId.isNotBlank() -> "user:$userId"
                                else -> "sender:$sender"
                            }
                        val senderLabel =
                            if (level == 0 && headerLine.isNotEmpty())
                                "$sender: $headerLine"
                            else sender
                        val senderPerson =
                            Person.Builder()
                                .setName(senderLabel)
                                .setKey(senderKey)
                                .setIcon(Icon.createWithBitmap(avatarBitmap))
                                .build()
                        val style = Notification.MessagingStyle(mePerson)
                        if (isGroup) {
                            style
                                .setGroupConversation(true)
                                .setConversationTitle(groupName)
                        }
                        val saved =
                            mediaBytes?.let { saveNotificationMedia(app, a.key + "_" + item, it) }
                        if (saved != null) {
                            if (displayBody.isNotBlank()) {
                                style.addMessage(
                                    Notification.MessagingStyle.Message(
                                        displayBody,
                                        sentAt,
                                        senderPerson,
                                    )
                                )
                            }
                            style.addMessage(
                                Notification.MessagingStyle.Message(
                                        collapsedBody.ifBlank { t("Attachment") },
                                        sentAt,
                                        senderPerson,
                                    )
                                    .setData(saved.second, saved.first)
                            )
                        } else {
                            style.addMessage(
                                Notification.MessagingStyle.Message(
                                    displayBody,
                                    sentAt,
                                    senderPerson,
                                )
                            )
                        }
                        builder.setStyle(style)
                    } else {
                        builder.setLargeIcon(avatarBitmap)
                        val pictureBmp = mediaBytes?.let { decodeNotificationPicture(it) }
                        if (pictureBmp != null) {
                            builder.setStyle(
                                Notification.BigPictureStyle()
                                    .bigPicture(pictureBmp)
                                    .setBigContentTitle(contentTitle)
                                    .setSummaryText(collapsedBody)
                            )
                        } else {
                            builder.setStyle(
                                Notification.BigTextStyle()
                                    .setBigContentTitle(contentTitle)
                                    .bigText(displayBody)
                            )
                        }
                    }
                }
                // Add media only to this still-active card, without a second sound or a resurrection.
                coroutineContext.ensureActive()
                if (!a.removed && !a.signingOut && posted.values.lastOrNull { it.tag == notifyTag } === record &&
                    h.config.number(a.key + ".privacy", 0) == level &&
                    nm.activeNotifications.any { it.tag == notifyTag && it.id == MESSAGE_ID &&
                        it.notification.extras.getString("message_id") == item })
                    groups.post(notifyTag, builder, group, update = true)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                !isRetryable(e)
            } finally {
                if (waiting[delivery]?.job === coroutineContext[Job]) waiting.remove(delivery)
            }
        }
        waiting[delivery] = Pending(a.key, id, waitTag, deadline, sent, job)
        job.start()
        return waitFor(job)
    }

    private suspend fun waitFor(job: Deferred<Boolean>): Boolean = try {
        job.await()
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        true
    }

    private fun saveIncoming(
        a: Account, chat: String, id: String, name: String, remaining: Long = RING_WINDOW,
    ): Incoming {
        val key = a.key + id
        val inc = Incoming(a, chat, id, name.ifBlank { appName })
        rings[key] = inc
        h.incoming = inc
        rememberDelivery(a, "call/$id")
        h.scope.launch {
            delay(remaining)
            if (isRinging(inc)) cancelCall(a, id, false)
        }
        return inc
    }

    fun isRinging(inc: Incoming) =
        !inc.account.removed && !inc.account.signingOut && rings[inc.account.key + inc.call] === inc

    fun callerTitle(inc: Incoming) =
        if (h.config.number(inc.account.key + ".privacy", 0) == 2) appName else inc.name

    private suspend fun verifiedCaller(a: Account, chat: String, id: String, recentOnly: Boolean): String? {
        val state = Obj(a.request("chats/$chat/call"))
        val name = incomingCaller(state, id, a.uid, recovering = recentOnly)
        if (name == null) {
            // A concurrent recovery must not dismiss a valid, explicit repeat invitation.
            if (!recentOnly || incomingCaller(state, id, a.uid) == null)
                cancelCall(a, id, state.str("call_id") != id)
            return null
        }
        if (recentOnly) {
            val started = notificationTime(state.str("started_at")) ?: return null
            if (started.isBefore(Instant.now().minusMillis(RING_WINDOW)) || seen(a, "call/$id")) return null
        }
        if (Obj(a.request("chats/$chat")).muted()) return null
        if (a.removed || a.signingOut || a.key + id in cancelled || id == h.calls.call) return null
        return name
    }

    suspend fun selectIncoming(a: Account, chat: String, id: String, offeredAt: Long): Incoming? {
        if (id.isBlank() || chat.isBlank() || a.key + id in cancelled) return null
        val current = rings[a.key + id]
        if (current != null && isRinging(current) && current.chat == chat) {
            h.incoming = current
            return current
        }
        // A notification can survive the process that originally created it.
        return try {
            val caller = verifiedCaller(a, chat, id, false) ?: return null
            val remaining = ringRemaining(offeredAt, android.os.SystemClock.elapsedRealtime())
            if (remaining <= 0) return null
            saveIncoming(a, chat, id, caller, remaining)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            h.error = "[SEIKA-MOB-1202] " + t("Could not join the call")
            null
        }
    }

    fun ring(a: Account, chat: String, id: String, name: String) {
        if (a.removed || a.signingOut || id.isBlank() || a.key + id in cancelled ||
            id == h.calls.call || rings[a.key + id]?.let(::isRinging) == true) return
        val r = saveIncoming(a, chat, id, name)
        channels()
        val reject =
            PendingIntent.getBroadcast(
                app,
                id.hashCode(),
                Intent(app, Actions::class.java).setAction("reject").setIdentifier(a.key + id)
                    .putExtra("account", a.key).putExtra("call", id),
                FLAGS,
            )
        val show = intent(a, chat, "ring", id)
        val notification =
            Notification.Builder(app, "calls")
                .setSmallIcon(R.drawable.status)
                .setOngoing(true)
                .setTimeoutAfter(RING_WINDOW)
                .setContentIntent(show)
                .setCategory(Notification.CATEGORY_CALL)
                .setStyle(
                    Notification.CallStyle.forIncomingCall(
                        Person.Builder().setName(callerTitle(r)).build(),
                        reject,
                        intent(a, chat, "answer", id),
                    )
                )
        if (nm.canUseFullScreenIntent()) notification.setFullScreenIntent(show, true)
        nm.notify(a.key + id, 3, notification.build())
    }

    fun cancelCall(a: Account, id: String, permanent: Boolean = true) {
        val key = a.key + id
        if (permanent) {
            cancelled.add(key)
            if (cancelled.size > 128) cancelled.remove(cancelled.first())
        }
        val removed = rings.remove(key)
        if (removed != null && h.incoming === removed)
            h.incoming = rings.values.lastOrNull(::isRinging)
        nm.cancel(key, 3)
    }

    fun wake(data: Obj) {
        AlertEvent.fromPush(data)?.enqueue(app, urgent = true)
    }

    private fun choice(a: Account) = modes.getOrPut(a.key) {
        DeliveryChoice(h.config[a.key + ".deliveryTarget"].ifEmpty { h.config.mode(a) })
    }

    internal fun ticket(a: Account) = choice(a).version
    internal fun wanted(a: Account) = choice(a).mode
    internal fun expects(a: Account, mode: String, version: Long) =
        !a.removed && !a.signingOut && choice(a).accepts(mode, version)

    private suspend fun registerNow(a: Account, mode: String, endpoint: String, version: Long) {
        registrations.getOrPut(a.key) { Mutex() }.withLock {
            if (!expects(a, mode, version)) return
            if (mode == "unifiedpush" && choice(a).pendingEndpoint(version) != endpoint) return
            a.request(
                "push/device",
                "PUT",
                json(
                    "installation_id" to a.key,
                    "endpoint" to endpoint,
                    "transport" to mode,
                    "device_label" to android.os.Build.MODEL,
                ),
            )
            if (!expects(a, mode, version)) return
            choice(a).confirmed(version)
            h.config[a.key + ".mode"] = mode
            h.config[a.key + ".deliveryTarget"] = ""
            if (mode != "unifiedpush") UnifiedPush.unregister(app, a.key)
            h.background()
        }
    }

    fun register(a: Account, mode: String, endpoint: String, version: Long = ticket(a)) = h.scope.launch {
        try {
            registerNow(a, mode, endpoint, version)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!expects(a, mode, version)) return@launch
            if (isRetryable(e)) {
                when (mode) {
                    "websocket" -> AlertEvent(a.key, "", "", "transport").enqueue(app)
                    "unifiedpush" -> AlertEvent(a.key, "", version.toString(), "unifiedpush").enqueue(app)
                }
            }
            h.error = "[SEIKA-MOB-1103] " + t("Push registration failed")
        }
    }

    fun restoreDelivery(a: Account) {
        if (prefs.contains(a.key)) reconnect(a)
        if (h.config[a.key + ".deliveryTarget"].isNotBlank()) enable(a, wanted(a))
        else if (wanted(a) == "firebase") FirebaseMode.enable(h, a)
    }

    private fun awaitRegistration(a: Account, mode: String) {
        // Keep receiving directly until the new delivery channel is confirmed by the server.
        h.config[a.key + ".deliveryTarget"] = mode
        h.config[a.key + ".mode"] = "websocket"
        h.background()
    }

    internal fun newEndpoint(a: Account, endpoint: String) {
        if (a.removed || a.signingOut) return
        val issued = choice(a).offerEndpoint(endpoint) ?: return
        // The distributor can rotate an endpoint independently of the settings screen.
        if (h.config[a.key + ".deliveryTarget"] != "unifiedpush") awaitRegistration(a, "unifiedpush")
        register(a, "unifiedpush", endpoint, issued)
    }

    fun enable(a: Account, mode: String) {
        if (a.removed || a.signingOut) return
        val distributor = if (mode == "unifiedpush") UnifiedPush.getDistributors(app).firstOrNull() else null
        if (mode == "unifiedpush" && distributor == null) {
            h.error = "[SEIKA-MOB-1102] " + t("Install a UnifiedPush distributor")
            return
        }
        choice(a).moveTo(mode)
        awaitRegistration(a, mode)
        when (mode) {
            "websocket" -> register(a, mode, a.key)
            "firebase" -> FirebaseMode.enable(h, a)
            "unifiedpush" -> {
                UnifiedPush.saveDistributor(app, checkNotNull(distributor))
                UnifiedPush.register(app, a.key)
            }
        }
    }
}

internal fun ringRemaining(offeredAt: Long, now: Long) =
    if (offeredAt < 0 || offeredAt > now) 0L else (RING_WINDOW - (now - offeredAt)).coerceAtLeast(0)

internal class DeliveryChoice(initial: String) {
    var mode: String = initial
        private set
    var version: Long = 0
        private set
    // WorkManager stores only the version. After process death restoreDelivery asks
    // the distributor for the current endpoint again.
    private var endpoint: String? = null

    fun moveTo(next: String) {
        mode = next
        version++
        endpoint = null
    }

    fun accepts(target: String, issued: Long) = mode == target && version == issued

    fun offerEndpoint(value: String): Long? {
        if (mode != "unifiedpush" || value.isBlank()) return null
        version++
        endpoint = value
        return version
    }

    fun pendingEndpoint(issued: Long) = endpoint?.takeIf { accepts("unifiedpush", issued) }

    fun confirmed(issued: Long) {
        if (version == issued) endpoint = null
    }
}

class Connection : Service() {
    companion object {
        var running = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private val screen =
        object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                hub.calls.screenLocked(i.action == Intent.ACTION_SCREEN_OFF)
                if (i.action == Intent.ACTION_SCREEN_OFF) hub.recorder.stop()
            }
        }

    override fun onCreate() {
        super.onCreate()
        running = true
        registerReceiver(
            screen,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val c = hub.calls
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        if (c.owner != null) {
            type =
                type or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (c.camera) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        runCatching { startForeground(ONGOING, hub.alerts.ongoing(), type) }
            .onFailure {
                stopSelf()
                hub.error = "[SEIKA-MOB-1101] " + t("Background connection unavailable")
            }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        unregisterReceiver(screen)
        super.onDestroy()
    }
}

class Actions : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val h = c.hub
        if (i.action == DISMISS_MESSAGE) h.alerts.groups.changed()
        if (i.action == "end")
            i.getStringExtra("call")?.let { id -> h.task { h.calls.end(expectedCall = id) } }
        if (i.action == "reject") {
            val id = i.getStringExtra("call") ?: return
            val key = i.getStringExtra("account") ?: return
            val pending = goAsync()
            h.scope.launch {
                try {
                    withTimeoutOrNull(8000) {
                        while (!h.ready) delay(100)
                        h.accounts.find { it.key == key }?.let { h.alerts.cancelCall(it, id, false) }
                    }
                } finally {
                    pending.finish()
                }
            }
        }
    }
}

class Distributor : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        hub.task {
            while (!hub.ready) delay(100)
            hub.accounts.find { it.key == instance }?.let { hub.alerts.newEndpoint(it, endpoint.url) }
        }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        runCatching { Obj(String(message.content)) }
            .getOrNull()
            ?.takeIf { it.str("installation") == instance }
            ?.let { hub.alerts.wake(it) }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        disconnected(instance, true)
    }

    override fun onUnregistered(instance: String) {
        disconnected(instance, false)
    }

    private fun disconnected(instance: String, failed: Boolean) {
        hub.task {
            while (!hub.ready) delay(100)
            val a = hub.accounts.find { it.key == instance } ?: return@task
            if (hub.alerts.wanted(a) != "unifiedpush") return@task
            hub.alerts.enable(a, "websocket")
            if (failed) hub.error = "[SEIKA-MOB-1103] " + t("Push registration failed")
        }
    }
}

internal fun formatNotificationText(
    msgTitle: String,
    localBody: String,
    pushBody: String,
    fallback: String,
): Pair<String, String> {
    val cleanTitle = msgTitle.trim()
    val resolvedBody = localBody.trim().ifEmpty { pushBody.trim() }
    if (resolvedBody.isNotEmpty()) {
        return if (cleanTitle.isNotEmpty() && resolvedBody != cleanTitle) {
            cleanTitle to resolvedBody
        } else {
            "" to resolvedBody
        }
    }
    return "" to cleanTitle.ifEmpty { fallback }
}

internal fun collapseNotificationLine(text: String): String =
    text.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

internal fun isImageAttachment(att: Obj): Boolean {
    if (att.str("content_type").startsWith("image/", true)) return true
    val ext = att.str("filename").substringAfterLast('.', "").lowercase()
    return ext in setOf("png", "jpg", "jpeg", "webp", "gif", "avif", "heic")
}

private fun notificationBytes(file: File): ByteArray? {
    val limit = NOTIFICATION_BYTES.toInt()
    if (file.length() !in 1L..limit.toLong()) return null
    return file.inputStream().use { it.readNBytes(limit + 1).takeIf { bytes -> bytes.size <= limit } }
}

private fun decodeNotificationPicture(bytes: ByteArray, maxDim: Int = 1024): Bitmap? =
    runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) {
                decoder,
                info,
                _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width.coerceAtLeast(1)
                val h = info.size.height.coerceAtLeast(1)
                val longest = maxOf(w, h)
                if (longest > maxDim) {
                    val scale = maxDim.toFloat() / longest
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1),
                    )
                }
            }
        }
        .getOrNull()

internal fun detectImageMime(bytes: ByteArray): String =
    when {
        bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() &&
            bytes[3] == 'G'.code.toByte() -> "image/png"
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte() -> "image/jpeg"
        bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte() -> "image/webp"
        bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() -> "image/gif"
        else -> "image/jpeg"
    }

private fun circleAvatar(bytes: ByteArray, size: Int = 192): Bitmap? =
    runCatching {
            val decoded =
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) {
                    decoder,
                    info,
                    _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val srcW = info.size.width.coerceAtLeast(1)
                    val srcH = info.size.height.coerceAtLeast(1)
                    val minSide = minOf(srcW, srcH)
                    if (minSide > size) {
                        val scale = size.toFloat() / minSide
                        decoder.setTargetSize(
                            (srcW * scale).toInt().coerceAtLeast(size),
                            (srcH * scale).toInt().coerceAtLeast(size),
                        )
                    }
                }
            val side = minOf(decoded.width, decoded.height)
            val cropped =
                if (decoded.width != decoded.height) {
                    Bitmap.createBitmap(
                        decoded,
                        (decoded.width - side) / 2,
                        (decoded.height - side) / 2,
                        side,
                        side,
                    )
                } else decoded
            val scaled =
                if (cropped.width != size || cropped.height != size) {
                    Bitmap.createScaledBitmap(cropped, size, size, true)
                } else cropped
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint =
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
                    .apply {
                        shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    }
            val r = size / 2f
            canvas.drawCircle(r, r, r, paint)
            if (scaled !== cropped) scaled.recycle()
            if (cropped !== decoded) cropped.recycle()
            decoded.recycle()
            out
        }
        .getOrNull()

private fun monogramAvatar(name: String, size: Int = 192): Bitmap {
    val palette =
        intArrayOf(
            0xFF5C6BC0.toInt(),
            0xFF26A69A.toInt(),
            0xFF42A5F5.toInt(),
            0xFF7E57C2.toInt(),
            0xFF66BB6A.toInt(),
            0xFFEC407A.toInt(),
            0xFFFFA726.toInt(),
        )
    val bg = palette[Math.floorMod(name.hashCode(), palette.size)]
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val r = size / 2f
    val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg }
    canvas.drawCircle(r, r, r, circlePaint)
    val letter = name.trim().take(1).uppercase().ifEmpty { "S" }
    val textPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = size * 0.44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    val baseline = r - (textPaint.descent() + textPaint.ascent()) / 2f
    canvas.drawText(letter, r, baseline, textPaint)
    return out
}

private fun saveNotificationMedia(
    app: Context,
    key: String,
    bytes: ByteArray,
): Pair<android.net.Uri, String>? =
    runCatching {
            val mime = detectImageMime(bytes)
            val ext =
                when (mime) {
                    "image/png" -> "png"
                    "image/webp" -> "webp"
                    "image/gif" -> "gif"
                    else -> "jpg"
                }
            val dir = File(app.cacheDir, "notify_media").apply { mkdirs() }
            val safeKey = key.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifEmpty { "media" }
            val file = File(dir, "$safeKey.$ext")
            file.writeBytes(bytes)
            val active = activeNotificationMedia(app)
            dir.listFiles()
                ?.filterNot { it.nameWithoutExtension in active || it == file }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(20)
                ?.forEach { it.delete() }
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
            runCatching {
                app.grantUriPermission(
                    "com.android.systemui",
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            uri to mime
        }
        .getOrNull()
