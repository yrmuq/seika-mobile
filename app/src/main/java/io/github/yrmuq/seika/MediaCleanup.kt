package io.github.yrmuq.seika

import android.app.NotificationManager
import android.content.Context
import java.io.File

internal fun activeNotificationMedia(context: Context): Set<String> {
    val directory = File(context.cacheDir, "notify_media")
    return runCatching {
        context.getSystemService(NotificationManager::class.java).activeNotifications.mapNotNull {
            val extras = it.notification.extras
            val key = extras.getString("account") ?: return@mapNotNull null
            val message = extras.getString("message_id") ?: return@mapNotNull null
            "${key}_$message"
        }.toSet()
    }.getOrElse { directory.listFiles().orEmpty().map { it.nameWithoutExtension }.toSet() }
}

internal fun clearNotificationMedia(context: Context, key: String) {
    val active = activeNotificationMedia(context)
    File(context.cacheDir, "notify_media").listFiles().orEmpty()
        .filter { it.name.startsWith("${key}_") && it.nameWithoutExtension !in active }
        .forEach { it.delete() }
}

internal fun trimMediaCache(
    roots: List<File>, notifications: File, active: Set<String>, cutoff: Long, limit: Long,
) {
    val files = (roots + notifications).asSequence()
        .flatMap { it.walkTopDown().asSequence() }
        .filter { it.isFile }
        .sortedByDescending { it.lastModified() }
        .toList()
    fun protected(file: File) =
        (file.parentFile == notifications && file.nameWithoutExtension in active) ||
            file.name.endsWith(".tmp")
    var kept = files.filter(::protected).sumOf { it.length() }
    for (file in files) {
        if (protected(file)) continue
        val size = file.length()
        if (file.lastModified() < cutoff || (limit > 0 && kept + size > limit)) {
            if (file.delete()) continue
        }
        kept += size
    }
}
