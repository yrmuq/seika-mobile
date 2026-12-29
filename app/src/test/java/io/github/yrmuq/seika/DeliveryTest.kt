package io.github.yrmuq.seika

import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class DeliveryTest {
    @Test
    fun applyServerLimitsBeforeReplacingTheDraft() {
        assertNull(draftError("  " + "я".repeat(8000) + "\n", 10))
        assertTrue(draftError("я".repeat(8001), 0)!!.contains("1301"))
        assertTrue(draftError("📦".repeat(4001), 1)!!.contains("1301"))
        assertTrue(draftError("", 11)!!.contains("1302"))
    }

    @Test
    fun aDelayedUploadOnlyBlocksItsOwnConversation() = runBlocking {
        val rows = listOf("A", "A", "B", "B", "C", "A").mapIndexed { n, id ->
            Local("u", "out/$n", json("chat" to id).toString())
        }
        val attempts = mutableListOf<String>()
        val failure = runCatching {
            deliverInOrder(rows) {
                attempts.add(it.slot)
                if (it == rows.first()) throw IOException("offline")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(listOf("out/0", "out/2", "out/3", "out/4"), attempts)
    }

    @Test
    fun hiddenFieldsStayMaskedInPendingMessages() {
        val queued = json("body" to "[box]private[/hide]")
        assertEquals(t("Hidden"), queued.pendingPreview())
        assertFalse(queued.pendingPreview().contains("private"))
        assertEquals("[box]private[/hide]", recoverDraft(queued, null).str("body"))
    }

    @Test
    fun retryHonorsBothServerExpiryAndLocalSevenDayRetention() {
        val day = 86_400_000L
        val time = Instant.parse("2026-03-05T00:00:00Z").toEpochMilli()
        val f = json("id" to "file", "local" to "photo.jpg", "expires_at" to "2026-03-06T00:00:00Z")
        assertFalse(uploadExpired(f, time, time + day - 1))
        assertTrue(uploadExpired(f, time, time + day))
        f.put("expires_at", "").put("uploaded_at", time + day)
        assertFalse(uploadExpired(f, time, time + 7 * day))
        assertTrue(uploadExpired(f, time, time + 8 * day))
        f.remove("expires_at")
        assertTrue(uploadExpired(f, time, time + 2 * day))
        f.remove("local")
        assertFalse(uploadExpired(f, time, time + 8 * day))
    }

    @Test
    fun missingOrClearedChatRequiresReviewEvenForOldQueueRows() {
        val posted = json("id" to "chat")
        val cleared = json("id" to "chat", "cleared_at" to "yesterday")
        assertTrue(clearanceMatches(json(), posted))
        assertFalse(clearanceMatches(json(), null))
        assertFalse(clearanceMatches(json(), cleared))
        val draft = json("expected_cleared_at" to "yesterday")
        assertTrue(clearanceMatches(draft, cleared))
        assertFalse(clearanceMatches(draft, cleared.put("cleared_at", "today")))
        val held = json("body" to "local", "reply" to "old", "failure" to REVIEW_CHAT)
        assertTrue(held.needsReview())
        assertEquals("", recoverDraft(held, null).str("reply"))
    }

    @Test
    fun unavailableChatsExposeFailedRowsWithoutRevealingHiddenText() {
        fun row(chat: String, failure: String?) = Local(
            "a", "out/$chat",
            json("chat" to chat, "failure" to failure, "body" to "[box]private[/hide]").toString(),
        )
        val gone = row("gone", REVIEW_CHAT)
        val rows = listOf(gone, row("cleared", REVIEW_CHAT), row("new", null))
        val available = listOf(json("id" to "cleared"))
        assertEquals(listOf(gone), unavailableMessages(rows, available))
        assertTrue(unavailableMessages(rows, available + json("id" to "gone")).isEmpty())
        val draft = Obj(gone.value)
        assertEquals(t("Hidden"), draft.pendingPreview())
        assertEquals("[box]private[/hide]", draft.draftText())
    }

    @Test
    fun expiredEditCanOnlyReturnAsANewDraftWithItsContent() = runBlocking {
        val queued = json(
            "chat" to "one", "failure" to "SEIKA-SRV-2008", "body" to "local",
            "edit" to "old", "edit_version" to "v1", "reply" to "prior", "reply_to" to "prior",
            "attachments" to JSONArray().put(json("local" to "photo.jpg")),
            "shares" to JSONArray().put(json("kind" to "bot", "id" to "example")),
        )
        assertTrue(queued.needsReview())
        val restored = recoverDraft(queued, json("id" to "old", "edited_at" to "v2"))
        assertFalse(restored.needsReview())
        for (field in listOf("edit", "edit_version", "reply", "reply_to", "failure")) {
            assertFalse(field, restored.has(field))
        }
        assertEquals("local", restored.draftText())
        assertEquals(setOf("photo.jpg"), restored.stagedPaths())
        assertEquals("example", restored.items("shares").single().id)
        val row = Local("a", "out/1", queued.toString())
        val cache = MemoryCache()
        cache.put(row)
        assertTrue(cache.recover(row, Local("a", "draft/one", restored.toString())))
        assertNull(cache.get("a", row.slot))
        assertEquals(restored.toString(), cache.get("a", "draft/one"))
    }

    @Test
    fun lostPatchResponseIsCheckedBeforeReplacingExpiredUploadIds() = runBlocking {
        val expired = json("local" to "photo.jpg", "id" to "saved", "expires_at" to "2020-01-01T00:00:00Z")
        val draft = json(
            "edit" to "msg", "edit_version" to "v1", "attempted" to true,
            "attachments" to JSONArray().put(expired),
        )
        val body = json("body" to "new")
        val remote = json(
            "id" to "msg", "edited_at" to "v2", "body" to "new",
            "attachments" to JSONArray().put(json("id" to "saved")),
        )
        var uploads = 0
        suspend fun prepare() = prepareDelivery(draft, body, remote) {
            uploads++
            JSONArray().put("replacement")
        }
        assertTrue(uploadExpired(expired, 0, Instant.parse("2026-03-05T00:00:00Z").toEpochMilli()))
        assertEquals(EditRetry.Delivered, prepare())
        remote.put("body", "later change")
        assertEquals(EditRetry.Review, prepare())
        assertEquals(0, uploads)
        remote.put("edited_at", "v1")
        assertEquals(EditRetry.Send, prepare())
        assertEquals(1, uploads)
        assertEquals("replacement", body.getJSONArray("attachments").getString(0))
    }

    @Test
    fun onlyExplicitRecoveryAdoptsTheLatestEditVersion() {
        val local = json("body" to "local", "edit" to "msg", "edit_version" to "", "attachments" to JSONArray())
        val remote = json("body" to "desktop", "id" to "msg", "edited_at" to "today")
        assertEquals(EditRetry.Review, editRetry(local, local, remote))
        val restored = recoverDraft(local.put("failure", REVIEW_EDIT), remote)
        assertEquals("local", restored.str("body"))
        assertEquals("today", restored.str("edit_version"))
        assertFalse(restored.needsReview())
        assertEquals(EditRetry.Send, editRetry(restored, restored, remote))
        assertEquals(EditRetry.Review, editRetry(restored, restored, remote.put("edited_at", "later")))
    }

    @Test
    fun stagedFileReferencesIncludeTheOriginalDraft() {
        fun files(path: String) = JSONArray().put(json("local" to path))
        val original = json("attachments" to files("before"))
        val edit = json("attachments" to files("after"), "original" to original)
        assertEquals(setOf("before", "after"), edit.stagedPaths())
        assertEquals(setOf("before"), original.stagedPaths())
    }

    @Test
    fun recoveryRequiresAnUnchangedQueueRowAndAnEmptyComposer() = runBlocking {
        val cache = MemoryCache()
        val queued = Local("a", "out/1", json("chat" to "one", "body" to "first").toString())
        val draft = Local("a", "draft/one", json("body" to "first").toString())
        cache.put(queued)
        cache.put(draft.copy(value = json("body" to "second").toString()))
        assertFalse(cache.recover(queued, draft))
        assertEquals(queued.value, cache.get("a", "out/1"))
        cache.delete("a", "draft/one")
        assertFalse(cache.recover(queued.copy(value = json("chat" to "one").toString()), draft))
        assertTrue(cache.recover(queued, draft))
        assertEquals(draft.value, cache.get("a", "draft/one"))
        assertNull(cache.get("a", "out/1"))
    }

    @Test
    fun readAcknowledgementsOnlyRemoveTheExactSavedCursor() = runBlocking {
        val cache = MemoryCache()
        val first = Local("a", "read/one", "10")
        cache.recordRead(first)
        cache.recordRead(first.copy(value = "11"))
        cache.recordRead(first.copy(value = "09"))
        cache.recordRead(first.copy(account = "b"))
        cache.recordRead(first.copy(slot = "read/two"))
        assertEquals(0, cache.deleteUnchanged("a", "read/one", "10"))
        assertEquals("11", cache.get("a", "read/one"))
        assertEquals(1, cache.deleteUnchanged("a", "read/one", "11"))
        assertEquals("10", cache.get("a", "read/two"))
        assertEquals("10", cache.get("b", "read/one"))
    }

    private class MemoryCache : Cache {
        private val rows = mutableMapOf<Pair<String, String>, String>()
        override suspend fun put(row: Local) { rows[row.account to row.slot] = row.value }
        override suspend fun get(account: String, slot: String) = rows[account to slot]
        override suspend fun delete(account: String, slot: String) { rows.remove(account to slot) }
        override suspend fun deleteUnchanged(account: String, slot: String, value: String) =
            if (rows.remove(account to slot, value)) 1 else 0
        override suspend fun purge(account: String) { rows.keys.removeAll { it.first == account } }
        override suspend fun staged(account: String) = emptyList<Local>()
        override suspend fun pendingReads(account: String) = emptyList<Local>()
        override suspend fun queue(account: String) = emptyList<Local>()
        override fun pending(account: String) = emptyFlow<List<Local>>()
    }
}
