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
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.core.content.FileProvider
import java.io.File
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import org.unifiedpush.android.connector.*
import org.unifiedpush.android.connector.data.*

private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
private const val ONGOING = 22

@SuppressLint("MissingPermission")
class Alerts(val h: Hub) {
    private val app = h.app
    private val nm = app.getSystemService(NotificationManager::class.java)
    private val waiting = mutableMapOf<String, Pair<String, Job>>()
    private val rings = mutableSetOf<String>()
    private val cancelled = linkedSetOf<String>()

    private fun channels() {
        nm.createNotificationChannel(
            NotificationChannel("connection", "Seika", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel("messages", t("Messages"), NotificationManager.IMPORTANCE_DEFAULT)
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
                .putExtra("nonce", h.nonce)
                .putExtra("account", a.key)
                .putExtra("chat", chat)
                .putExtra("call", call)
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
                .setContentTitle("Seika")
                .setContentText(t(if (a == null) "Connected" else "Call in progress"))
        val target = a ?: h.active
        if (target != null) builder.setContentIntent(intent(target, h.calls.chat))
        if (a != null)
            builder.setStyle(
                Notification.CallStyle.forOngoingCall(
                    Person.Builder().setName("Seika").build(),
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

    fun dismiss(a: Account, id: String) {
        val chatKey = a.key + ":" + id
        val jobs =
            synchronized(waiting) {
                val matched = waiting.entries.filter { it.value.first == chatKey }.map { it.key }
                matched.mapNotNull { waiting.remove(it)?.second }
            }
        jobs.forEach { it.cancel() }
        nm.cancel(a.key + id, 2)
        runCatching {
            nm.activeNotifications
                .filter {
                    it.id == 2 &&
                        it.notification.extras.getString("account") == a.key &&
                        it.notification.extras.getString("chat") == id
                }
                .forEach { nm.cancel(it.tag, 2) }
        }
    }

    fun message(
        a: Account,
        id: String,
        item: String,
        priority: String = "",
        pushTitle: String = "",
        pushBody: String = "",
        imageUrl: String = "",
        collapse: String = "",
    ) {
        if (!h.ready || a.removed || item.isEmpty() || priority == "silent") return
        val critical = priority == "critical"
        val chatKey = a.key + ":" + id
        val isGroupHint = h.active === a && h.chats.find { it.id == id }?.str("kind") == "group"
        val waitTag =
            when {
                collapse.isNotBlank() -> a.key + ":" + id + ":" + collapse
                isGroupHint -> a.key + id
                else -> a.key + ":msg:" + item
            }
        synchronized(waiting) { waiting.remove(waitTag)?.second }?.cancel()
        val job =
            h.scope.launch {
                try {
                    if (!critical) delay(1400)
                    runCatching {
                        val chat = Obj(a.request("chats/$id"))
                        if ((!critical && chat.muted()) || chat.optInt("unread_count") == 0)
                            return@launch
                        val m =
                            a.list("chats/$id/messages?limit=20").find { it.id == item }
                                ?: return@launch
                        val read =
                            chat
                                .items("members")
                                .find { it.str("user_id") == a.uid }
                                ?.str("last_read_at")
                        if (
                            !read.isNullOrEmpty() &&
                                !Instant.parse(read).isBefore(Instant.parse(m.str("created_at")))
                        )
                            return@launch
                        channels()
                        val level = h.config.number(a.key + ".privacy", 0)
                        val sender = m.str("sender_name").ifBlank { "Seika" }
                        val msgTitle = m.str("title").trim()
                        val localBody = plainPreview(m.str("body"), t("Spoiler"), t("Hidden"))
                        val (headerLine, bodyText) =
                            formatNotificationText(msgTitle, localBody, pushBody, t("Attachment"))
                        val plainBody =
                            if (level == 0) {
                                if (headerLine.isNotEmpty()) "$headerLine\n$bodyText" else bodyText
                            } else t("New message")
                        val contentTitle =
                            if (level < 2) {
                                if (level == 0 && headerLine.isNotEmpty()) "$sender: $headerLine"
                                else sender
                            } else "Seika"
                        val sentAt =
                            runCatching { Instant.parse(m.str("created_at")).toEpochMilli() }
                                .getOrElse { System.currentTimeMillis() }
                        val builder =
                            Notification.Builder(app, if (critical) "critical" else "messages")
                                .setSmallIcon(R.drawable.status)
                                .setContentTitle(contentTitle)
                                .setContentText(plainBody)
                                .setWhen(sentAt)
                                .setShowWhen(true)
                                .setAutoCancel(true)
                                .setContentIntent(intent(a, id))
                                .setVisibility(Notification.VISIBILITY_PRIVATE)
                                .addExtras(
                                    android.os.Bundle().apply {
                                        putString("account", a.key)
                                        putString("chat", id)
                                    }
                                )
                        if (level < 2) {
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
                                        runCatching { a.avatar(path) }
                                            .getOrNull()
                                            ?.let { bytes -> circleAvatar(bytes) }
                                    } ?: monogramAvatar(sender)
                            val mePerson =
                                Person.Builder()
                                    .setName(a.user.str("display_name").ifBlank { "Seika" })
                                    .setKey(a.uid.ifBlank { a.key })
                                    .build()
                            val senderKey =
                                when {
                                    botId.isNotBlank() -> "bot:$botId"
                                    userId.isNotBlank() -> "user:$userId"
                                    else -> "sender:$sender"
                                }
                            val senderPerson =
                                Person.Builder()
                                    .setName(sender)
                                    .setKey(senderKey)
                                    .setIcon(Icon.createWithBitmap(avatarBitmap))
                                    .build()
                            val styledText: CharSequence =
                                if (level == 0 && headerLine.isNotEmpty()) {
                                    SpannableStringBuilder().apply {
                                        append(headerLine)
                                        setSpan(
                                            StyleSpan(Typeface.BOLD),
                                            0,
                                            headerLine.length,
                                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                                        )
                                        append('\n')
                                        append(bodyText)
                                    }
                                } else plainBody
                            val style = Notification.MessagingStyle(mePerson)
                            if (chat.str("kind") == "group") {
                                style
                                    .setGroupConversation(true)
                                    .setConversationTitle(
                                        chat.str("title").ifBlank { t("Group") }
                                    )
                            }
                            val posterUrl = imageUrl.ifBlank { m.str("image_url") }
                            if (level == 0 && posterUrl.isNotBlank() && web(posterUrl)) {
                                val posterBytes =
                                    runCatching { linkMedia(posterUrl, true, true)?.image }
                                        .getOrNull()
                                if (posterBytes != null) {
                                    val saved = saveNotificationMedia(app, item, posterBytes)
                                    if (saved != null) {
                                        style.addMessage(
                                            Notification.MessagingStyle.Message(
                                                    headerLine.ifBlank { t("Attachment") },
                                                    sentAt,
                                                    senderPerson,
                                                )
                                                .setData(saved.second, saved.first)
                                        )
                                    }
                                }
                            }
                            style.addMessage(
                                Notification.MessagingStyle.Message(styledText, sentAt, senderPerson)
                            )
                            builder.setStyle(style)
                        }
                        val notifyTag =
                            when {
                                collapse.isNotBlank() -> a.key + ":" + id + ":" + collapse
                                chat.str("kind") == "group" -> a.key + id
                                else -> a.key + ":msg:" + item
                            }
                        nm.notify(notifyTag, 2, builder.build())
                    }
                } finally {
                    val current = coroutineContext[Job]
                    synchronized(waiting) {
                        if (waiting[waitTag]?.second === current) waiting.remove(waitTag)
                    }
                }
            }
        synchronized(waiting) {
            if (job.isActive) waiting[waitTag] = chatKey to job
        }
    }

    fun ring(a: Account, chat: String, id: String, name: String) {
        if (
            a.removed ||
                id.isBlank() ||
                a.key + id in cancelled ||
                id == h.calls.call ||
                !rings.add(a.key + id)
        )
            return
        val r = Incoming(a, chat, id, name.ifBlank { "Seika" })
        h.incoming = r
        val reject =
            PendingIntent.getBroadcast(
                app,
                id.hashCode(),
                Intent(app, Actions::class.java).setAction("reject").putExtra("call", id),
                FLAGS,
            )
        val show = intent(a, chat, "ring", id)
        val notification =
            Notification.Builder(app, "calls")
                .setSmallIcon(R.drawable.status)
                .setOngoing(true)
                .setTimeoutAfter(45000)
                .setContentIntent(show)
                .setCategory(Notification.CATEGORY_CALL)
                .setStyle(
                    Notification.CallStyle.forIncomingCall(
                        Person.Builder()
                            .setName(
                                if (h.config.number(a.key + ".privacy", 0) == 2) "Seika" else r.name
                            )
                            .build(),
                        reject,
                        intent(a, chat, "answer", id),
                    )
                )
        if (nm.canUseFullScreenIntent()) notification.setFullScreenIntent(show, true)
        nm.notify(a.key + id, 3, notification.build())
        h.scope.launch {
            delay(45000)
            if (h.incoming === r) cancelCall(a, id, false)
        }
        h.scope.launch {
            delay(3500)
            rings.remove(a.key + id)
        }
    }

    fun cancelCall(a: Account, id: String, permanent: Boolean = true) {
        if (permanent) {
            cancelled.add(a.key + id)
            if (cancelled.size > 128) cancelled.remove(cancelled.first())
        }
        if (h.incoming?.account === a && h.incoming?.call == id) h.incoming = null
        nm.cancel(a.key + id, 3)
    }

    fun wake(data: Obj) =
        h.scope.launch {
            while (!h.ready) delay(100)
            val a = h.accounts.find { it.key == data.str("installation") } ?: return@launch
            val chat = data.str("chat_id")
            val id = data.str("call_id")
            runCatching {
                UUID.fromString(chat)
                if (data.str("event") == "message.created") {
                    message(
                        a,
                        chat,
                        data.str("message_id"),
                        priority = data.str("priority"),
                        pushTitle = data.str("title"),
                        pushBody = data.str("body"),
                        imageUrl = data.str("image_url"),
                        collapse = data.str("collapse"),
                    )
                    return@launch
                }
                UUID.fromString(id)
                val state = Obj(a.request("chats/$chat/call"))
                if (
                    state.str("call_id") != id ||
                        state.items("participants").any { it.str("user_id") == a.uid }
                )
                    cancelCall(a, id)
                else if (data.str("event") == "call.ringing") {
                    if (Obj(a.request("chats/$chat")).muted()) return@launch
                    val name =
                        state
                            .items("participants")
                            .find { it.str("user_id") == state.str("started_by") }
                            ?.str("display_name")
                    ring(a, chat, id, name.orEmpty())
                }
            }
        }

    fun register(a: Account, mode: String, endpoint: String) = h.task {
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
        h.config[a.key + ".mode"] = mode
        if (mode != "unifiedpush") UnifiedPush.unregister(app, a.key)
        h.background()
    }

    fun enable(a: Account, mode: String) {
        if (mode == "websocket") register(a, mode, a.key)
        else if (mode == "firebase") FirebaseMode.enable(h, a)
        else {
            val distributor = UnifiedPush.getDistributors(app).firstOrNull()
            if (distributor == null) {
                h.error = "[SEIKA-MOB-1102] " + t("Install a UnifiedPush distributor")
                return
            }
            UnifiedPush.saveDistributor(app, distributor)
            UnifiedPush.register(app, a.key)
        }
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
        if (i.action == "end" && h.calls.call == i.getStringExtra("call")) h.task { h.calls.end() }
        if (i.action == "reject")
            h.incoming
                ?.takeIf { it.call == i.getStringExtra("call") }
                ?.let { h.alerts.cancelCall(it.account, it.call, false) }
    }
}

class Distributor : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        hub.task {
            while (!hub.ready) delay(100)
            hub.accounts
                .find { it.key == instance }
                ?.let { hub.alerts.register(it, "unifiedpush", endpoint.url) }
        }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        runCatching { Obj(String(message.content)) }
            .getOrNull()
            ?.takeIf { it.str("installation") == instance }
            ?.let { hub.alerts.wake(it) }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        hub.error = "[SEIKA-MOB-1103] " + t("Push registration failed")
    }

    override fun onUnregistered(instance: String) {
        hub.accounts
            .find { it.key == instance && hub.config.mode(it) == "unifiedpush" }
            ?.let { hub.alerts.register(it, "websocket", it.key) }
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
            dir.listFiles()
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
