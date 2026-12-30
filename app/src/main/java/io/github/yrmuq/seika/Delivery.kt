package io.github.yrmuq.seika

import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal const val REVIEW_EDIT = "review-edit"
internal const val REVIEW_CHAT = "review-chat"
internal const val EXPIRED_EDIT = "SEIKA-SRV-2008"

internal fun draftError(text: String, cards: Int): String? =
    when {
        text.trim().toByteArray(Charsets.UTF_8).size > 16_000 ->
            "[SEIKA-MOB-1301] " + t("Message exceeds 16,000 bytes")
        cards > 10 -> "[SEIKA-MOB-1302] " + t("A message can contain up to 10 cards")
        else -> null
    }

internal fun Obj.draftText() = str("body").ifBlank { str("content") }

internal fun Obj.hasDraftContent() =
    str("body").isNotEmpty() || str("content").isNotEmpty() ||
        str("edit").isNotBlank() || str("reply").isNotBlank() || str("reply_to").isNotBlank() ||
        items("attachments").isNotEmpty() || items("shares").isNotEmpty() || has("original")

internal fun Obj.pendingPreview() =
    plainPreview(draftText()).ifBlank {
        items("attachments").firstOrNull()?.str("filename")
            ?: items("shares").firstOrNull()?.str("name").orEmpty()
    }

internal fun Obj.recoverAsNew() = str("failure") == REVIEW_CHAT || str("failure") == EXPIRED_EDIT

internal fun Obj.needsReview() = recoverAsNew() || str("failure") == REVIEW_EDIT

internal fun unavailableMessages(rows: List<Local>, chats: List<Obj>): List<Local> {
    if (rows.isEmpty()) return emptyList()
    val available = chats.mapTo(mutableSetOf()) { it.id }
    return rows.filter { row ->
        val draft = Obj(row.value)
        draft.has("failure") && draft.str("chat") !in available
    }
}

internal fun recoverDraft(queued: Obj, latest: Obj?): Obj {
    val asNew = queued.recoverAsNew()
    val edit = queued.str("edit")
    val keepEdit = !asNew && edit.isNotEmpty() && latest?.id == edit
    return json(
        "body" to queued.draftText(),
        "attachments" to queued.optJSONArray("attachments"),
        "shares" to queued.optJSONArray("shares"),
        "reply" to if (asNew) null else queued.str("reply").ifBlank { queued.str("reply_to") },
        "edit" to edit.takeIf { keepEdit },
        "edit_version" to latest?.str("edited_at")?.takeIf { keepEdit },
    )
}

internal suspend fun prepareDelivery(
    draft: Obj,
    body: Obj,
    remote: Obj?,
    upload: suspend () -> JSONArray,
): EditRetry {
    if (draft.str("edit").isNotBlank()) {
        // A PATCH may have succeeded before its response was lost. Keep the IDs it used
        // for comparison even if the corresponding uploads have since expired.
        body.put("attachments", JSONArray(draft.items("attachments").map { it.id }))
        val decision = editRetry(draft, body, remote)
        if (decision != EditRetry.Send) return decision
    }
    body.put("attachments", upload())
    return EditRetry.Send
}

internal fun clearanceMatches(draft: Obj, current: Obj?): Boolean {
    if (current == null) return false
    // Queues from before version tracking are safe to replay only in an uncleared chat.
    return draft.str("expected_cleared_at") == current.str("cleared_at")
}

internal fun uploadExpired(file: Obj, queuedAt: Long, now: Long): Boolean {
    if (file.str("local").isBlank() || file.id.isBlank()) return false
    // Older versions never persisted the server's expiry, which may be shorter than seven days.
    if (!file.has("expires_at")) return true
    val uploaded = file.optLong("uploaded_at", queuedAt)
    if (now - uploaded >= TimeUnit.DAYS.toMillis(7)) return true
    val expiry = file.str("expires_at").ifBlank { return false }
    return runCatching { Instant.parse(expiry).toEpochMilli() <= now }.getOrDefault(true)
}

// Keep order in a delayed conversation while other chats continue to drain.
internal suspend fun deliverInOrder(rows: List<Local>, send: suspend (Local) -> Unit) {
    val blocked = mutableSetOf<String>()
    var pending: Exception? = null
    for (row in rows) {
        val chat = Obj(row.value).str("chat")
        if (chat in blocked) continue
        try {
            send(row)
        } catch (e: Exception) {
            if (e is CancellationException || !isRetryable(e)) throw e
            blocked.add(chat)
            if (pending == null) pending = e
        }
    }
    pending?.let { throw it }
}

internal fun Obj.stagedPaths(): Set<String> = buildSet {
    for (file in items("attachments")) file.str("local").takeIf { it.isNotBlank() }?.let(::add)
    optJSONObject("original")?.let { addAll(it.stagedPaths()) }
}

internal suspend fun Hub.releaseStaged(a: Account, candidates: Set<String>) {
    if (candidates.isEmpty()) return
    withContext(Dispatchers.IO) {
        val retained = db.staged(a.key).flatMapTo(mutableSetOf()) { Obj(it.value).stagedPaths() }
        val root = File(app.filesDir, a.key)
        for (path in candidates - retained) {
            val file = File(path)
            if (file.isFile && isInsideStaging(file, root)) {
                file.delete()
                file.parentFile?.takeIf { it != root && isInsideStaging(it, root) }?.delete()
            }
        }
    }
}

internal suspend fun Hub.pruneStaging(a: Account) = withContext(Dispatchers.IO) {
    // Recent unreferenced files may still be copying or waiting for the composer to save.
    val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
    val root = File(app.filesDir, a.key)
    val paths = root.walkTopDown().maxDepth(2)
        .filter { it.isFile && it.lastModified() < cutoff }
        .map { it.absolutePath }.toSet()
    releaseStaged(a, paths)
}
