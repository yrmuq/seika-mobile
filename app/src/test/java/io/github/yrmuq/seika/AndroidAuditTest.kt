package io.github.yrmuq.seika

import java.io.File
import java.net.InetAddress
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AndroidAuditTest {
    private fun rows(size: Int) = (1..size).map { json("id" to it.toString().padStart(6, '0')) }

    @Test
    fun liveMessageRefreshOnlyLoadsOnePageEvenDeepInHistory() = runBlocking {
        for (size in listOf(100, 250, 1000, 10000)) {
            val remote = rows(size + 1)
            var requests = 0
            val (shown, older) = historyWindow(
                remote.dropLast(1), false, latestOnly = true, hadOlder = false,
            ) { before ->
                requests++
                assertNull(before)
                remote.takeLast(101)
            }
            assertEquals(1, requests)
            assertFalse(older)
            assertEquals(remote, shown)
        }
    }

    @Test
    fun liveTailReplacesChangedRowsAndPreservesEarlierPagination() = runBlocking {
        val remote = rows(501)
        val old = rows(500).takeLast(250)
        val (shown, older) = historyWindow(old, false, latestOnly = true, hadOlder = true) {
            remote.takeLast(101)
        }
        assertTrue(older)
        assertSame(remote[470], shown[220])
        assertEquals(remote.drop(250).map { it.id }, shown.map { it.id })
    }

    @Test
    fun noOverlapRepairsTheGapAndExplicitRefreshStillRemovesDeletedHistory() = runBlocking {
        val remote = rows(501)
        suspend fun load(before: String?) =
            remote.takeWhile { before == null || it.id < before }.takeLast(101)
        val (shown, _) = historyWindow(remote.take(250), false, latestOnly = true, page = ::load)
        assertEquals(remote, shown)
        val updated = remote.filterNot { it.id == "000003" }
        val (repaired, _) = historyWindow(shown, false) { cursor ->
            updated.takeWhile { cursor == null || it.id < cursor }.takeLast(101)
        }
        assertEquals(updated, repaired)
    }

    @Test
    fun unrelatedProfileFieldsAreNeverSentBack() {
        val current = json("username" to "new", "display_name" to "New", "gender" to "male")
        val changes = profileChanges(current, null, null, "other")
        assertEquals(setOf("gender"), changes.keys().asSequence().toSet())
        assertEquals(0, profileChanges(current, "new", "New", null).length())
        assertEquals(setOf("display_name"), profileChanges(current, null, "Edited", null).keys().asSequence().toSet())
    }

    @Test
    fun cacheLimitSpansAccountsAndExcludesDraftsAndActiveNotificationPictures() {
        val root = createTempDirectory("seika-cache").toFile()
        try {
            fun file(name: String, time: Long) = File(root, name).apply {
                parentFile!!.mkdirs()
                writeBytes(ByteArray(4))
                assertTrue(setLastModified(time))
            }
            val oldest = file("one/old", 10000)
            val newest = file("two/new", 30000)
            val active = file("notify/account_item.jpg", 1000)
            val expired = file("notify/inactive.png", 1000)
            val draft = file("drafts/unsent", 1000)
            trimMediaCache(listOf(File(root, "one"), File(root, "two")), File(root, "notify"),
                setOf("account_item"), 5000, 8)
            assertTrue(newest.exists() && active.exists() && draft.exists())
            assertFalse(oldest.exists() || expired.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun pictureRequestsAreNotSatisfiedByAFaviconOrEmptyResponse() {
        val iconOnly = LinkMedia(icon = byteArrayOf(1))
        assertTrue(iconOnly.complete(false))
        assertFalse(iconOnly.complete(true))
        assertFalse(LinkMedia().complete(false))
        assertTrue(LinkMedia(image = byteArrayOf(2)).complete(true))
    }

    @Test
    fun privateRoutesUseTheConsentCheckAndPublicRoutesStayAvailable() {
        assertTrue(localServer("https://192.168.10.2"))
        assertTrue(localServer("https://[fd00::7]"))
        assertTrue(localAddress(InetAddress.getByName("169.254.1.1")))
        assertFalse(localServer("https://203.0.113.11"))
        val local = InetAddress.getByName("192.168.10.2")
        val public = InetAddress.getByName("203.0.113.11")
        val routes = listOf(local, public)
        assertSame(routes, allowedRoutes(routes, missing = false))
        assertEquals(listOf(public), allowedRoutes(routes, missing = true))
        assertThrows(LocalAccessRequired::class.java) { allowedRoutes(listOf(local), missing = true) }
    }
}
