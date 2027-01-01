package io.github.yrmuq.seika

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray

private const val landscape = "55cf3458-5cc2-4c0f-b347-267008d71904"
private const val recording = "f19c45ca-4808-47b6-b405-6d51ee73011e"

/** Exercise the Android notification manager with offline messages on the smoke emulator. */
internal suspend fun checkNotificationStacks(h: Hub, a: Account) {
    val nm = h.app.getSystemService(NotificationManager::class.java)
    val channel = "reference-messages"
    nm.createNotificationChannel(NotificationChannel(channel, "Sample", NotificationManager.IMPORTANCE_LOW))
    val groups = h.alerts.groups
    fun active() = nm.activeNotifications.filter { it.notification.channelId == channel }
    suspend fun expectStacks(keys: Set<String>) = withTimeout(5000) {
        while (true) {
            val stacks = active().groupBy { it.notification.group }
            if (stacks.keys == keys && stacks.values.all { entries ->
                    entries.count { it.id == MESSAGE_ID } == 2 && entries.count {
                        it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 &&
                            it.notification.groupAlertBehavior == Notification.GROUP_ALERT_CHILDREN
                    } == 1
                }) break
            delay(100)
        }
    }
    try {
        val keys = listOf("first", "second").map { chat ->
            val key = senderGroup(a.key, chat, json("sender_user_id" to chat))
            repeat(2) { index ->
                val item = "$chat-$index"
                val builder = Notification.Builder(h.app, channel).setSmallIcon(R.drawable.status)
                    .setContentTitle("Alex").addExtras(android.os.Bundle().apply {
                        putString("account", a.key)
                        putString("chat", chat)
                        putString("message_id", item)
                    })
                groups.prepare(builder, key, "Alex")
                groups.post(messageTag(a.key, chat, item, "", true, key), builder, key)
            }
            key
        }
        expectStacks(keys.toSet())
        h.alerts.dismiss(a, "first")
        expectStacks(setOf(keys.last()))
    } finally {
        active().forEach { nm.cancel(it.tag, it.id) }
        nm.deleteNotificationChannel(channel)
    }
}

/** Optional reference images are supplied to the debug app locally, never bundled. */
private fun landscapeFile(target: File) {
    val bitmap = Bitmap.createBitmap(800, 580, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap).apply { scale(1f, 580f / 450f) }
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader = LinearGradient(
        0f, 0f, 0f, 450f, intArrayOf(0xff70bcf3.toInt(), 0xffc7e9ef.toInt(),
            0xff77c7be.toInt(), 0xff2e7a89.toInt()), null, Shader.TileMode.CLAMP,
    )
    canvas.drawRect(0f, 0f, 800f, 450f, p)
    p.shader = null
    p.color = 0xfffdf3be.toInt()
    canvas.drawCircle(562f, 115f, 50f, p)
    for (layer in 0..2) {
        p.color = listOf(0xff6887aa, 0xff436b80, 0xff245554)[layer].toInt()
        val path = Path().apply {
            moveTo(0f, 256f)
            lineTo(0f, 102f + layer * 45f)
            lineTo(150f, 52f + layer * 82f)
            lineTo(348f, 173f + layer * 36f)
            lineTo(465f, 115f + layer * 63f)
            lineTo(552f, 186f + layer * 34f)
            lineTo(800f, 32f + layer * 74f)
            lineTo(800f, 256f + layer * 9f)
            close()
        }
        canvas.drawPath(path, p)
    }
    target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
}

internal suspend fun prepareReference(h: Hub, a: Account, theme: String, screen: String) {
    val today = LocalDate.now()
    fun time(hour: Int, minute: Int, days: Long = 0) =
        today.minusDays(days).atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toString()
    val labels = listOf(
        "Алексей Волков", "Лиза Миронова", "Марк Соколов", "Соня Левина", "Илья Ким",
        "Катя Орлова", "Андрей Смирнов", "Аня Берг", "На выходных", "Студия 12", "Погода", "Маяк",
    )
    val assets = withContext(Dispatchers.IO) {
        val dir = File(mediaCacheDir(h.app), a.key).apply { mkdirs() }
        val avatars = File(dir, "avatars").apply { mkdirs() }
        fun reference(id: String) = File(h.app.cacheDir, "reference-$id.webp")
        val photo = reference("lake")
        if (photo.isFile) photo.copyTo(File(dir, landscape), overwrite = true)
        else landscapeFile(File(dir, landscape))
        h.app.resources.openRawResource(R.raw.sample_wave).use { audio ->
            File(dir, recording).outputStream().use { audio.copyTo(it) }
        }
        labels.indices.associateWith { id ->
            val file = reference(id.toString())
            if (file.isFile) {
                val url = "/avatars/$id"
                file.copyTo(File(avatars, "${cacheKeyHash(url)}.img"), overwrite = true)
                url
            } else ""
        }
    }
    fun chat(
        id: Int,
        body: String,
        at: String,
        unread: Int = 0,
        online: Boolean = false,
        silent: Boolean = false,
    ): Obj {
        val person = json(
            "user_id" to id.toString(), "display_name" to labels[id], "avatar_url" to assets[id],
            "online" to online, "last_read_at" to at,
        )
        if (id == 1) person.put("username", "liza")
        val item = json(
            "id" to id.toString(), "kind" to if (id in 8..9) "group" else "direct",
            "name" to labels[id], "members" to JSONArray().put(person),
            "is_bot_dm" to (id >= 10), "avatar_url" to assets[id],
            "last_message_preview" to body, "last_message_at" to at,
            "unread_count" to unread, "muted_until" to if (silent) -1 else 0,
        )
        if (id == 4) item.put("last_call_history",
            json("initiator" to "4", "started_at" to at, "wait_seconds" to 23))
        return item
    }
    a.user.put("avatar_url", assets[0])
    h.config.loadValues(
        mapOf(
            "theme" to Appearance.read(theme.removePrefix("material-")).key,
            "material" to theme.startsWith("material-").toString(),
            "language" to "ru",
        )
    )
    h.chats = listOf(
        chat(8, "Соня: Я за поездку в горы!", time(14, 36), 4),
        chat(9, "Марк: Отправил финальные файлы", time(13, 10), silent = true),
        chat(3, "Хочу показать тебе кое-что", time(14, 32), 2, true),
        chat(1, "Голосовое сообщение", time(14, 28), online = true),
        chat(2, "Хорошо, до вечера!", time(13, 45)),
        chat(4, "Пропущенный звонок", time(12, 3)),
        chat(5, "Ты видел новый маршрут?", time(18, 30, 1), online = true),
        chat(6, "Спасибо за встречу!", time(16, 0, 1), silent = true),
        chat(7, "Фотографии с прогулки", time(9, 0, 3)),
        chat(10, "Завтра +24°, ясно", time(8, 15)),
        chat(11, "Новая подборка маршрутов", time(13, 20, 1)),
    )
    if (screen == "reference-chat" || screen == "reference-profile") h.selected = "1"
    if (screen != "reference-chat") return
    fun msg(id: Int, text: String, hour: Int, minute: Int, mine: Boolean = false) =
        json("id" to id.toString(), "sender_user_id" to if (mine) "me" else "1",
            "body" to text, "created_at" to time(hour, minute))
    val voice = json("id" to recording, "filename" to "voice-1.ogg", "mime_type" to "audio/ogg")
    h.messages = listOf(
        msg(1, "В субботу точно свободен?", 13, 48),
        msg(2, "Да, весь день. Есть планы?", 13, 51, true),
        msg(3, "Нашла красивое озеро в горах. Давай съездим?", 14, 12),
        msg(4, "Конечно! Покажешь, где это?", 14, 14, true),
        msg(5, "Смотри, там можно взять лодку!", 14, 21).put("image_file", landscape),
        msg(6, "Красота! Поедем пораньше?", 14, 24, true),
        msg(7, "", 14, 28).put("attachments", JSONArray().put(voice)),
    )
    h.db.put(Local(a.key, "draft/1", json("body" to "Давай в восемь у метро?").toString()))
}
