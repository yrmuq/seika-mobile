package io.github.yrmuq.seika

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class ClientTest {
    @Test
    fun streamChoiceSurvivesReorderingAndOtherPeopleLeaving() {
        val a = ShareId("a", "1")
        val b = ShareId("b", "2")
        val c = ShareId("c", "3")
        val selected = CallShares(listOf(a, b, c)).next()
        assertEquals(b, selected.current)
        assertEquals(b, selected.update(listOf(c, a, b)).current)
        val remaining = selected.update(listOf(b, c))
        assertEquals(b, remaining.current)
        assertEquals(c, remaining.next().current)
        assertEquals(b, remaining.next().next().current)
        assertEquals(c, remaining.update(listOf(c)).current)
        assertNull(remaining.update(emptyList()).current)
    }

    @Test
    fun hideOnlyAppliesToOnePublicationEvenIfTheSenderRestartsImmediately() {
        val old = ShareId("a", "first")
        val fresh = ShareId("a", "second")
        val hidden = CallShares(listOf(old)).hide(old)
        assertNull(hidden.update(listOf(old)).current)
        assertEquals(old, hidden.resume().current)
        val restarted = hidden.update(listOf(fresh))
        assertEquals(fresh, restarted.current)
        assertTrue(restarted.hidden.isEmpty())
        assertEquals(restarted, restarted.hide(old))
        assertTrue(hidden.update(emptyList()).hidden.isEmpty())
    }

    @Test
    fun resumingOtherSharesKeepsTheCurrentSpeakerSelected() {
        val a = ShareId("a", "1")
        val b = ShareId("b", "2")
        val hidden = CallShares(listOf(a, b)).hide(a)
        assertEquals(listOf(b), hidden.visible)
        assertEquals(b, hidden.current)
        assertEquals(b, hidden.resume().current)
        assertEquals(a, hidden.resume().next().current)
        assertEquals(hidden, hidden.hide(a))
    }

    @Test
    fun voiceAndScreenVolumesAreIndependent() {
        for (voice in listOf(0f, 1f, 2f)) {
            for (stream in listOf(0f, 1f, 2f)) {
                assertEquals(voice, playbackLevel(false, voice, 1f, stream))
                assertEquals(stream, playbackLevel(true, voice, 0f, stream))
            }
        }
        assertEquals(2f, playbackLevel(false, 2f, 2f, 0f))
        assertEquals(0.5f, playbackLevel(false, 1f, 0.5f, 2f))
    }

    @Test
    fun retriesKeepTheSameReceipt() {
        val slot = "out/1798378410000/" + uuid()
        val key = receiptId(slot)
        assertEquals(7, java.util.UUID.fromString(key).version())
        assertEquals(key, receiptId(slot))
        assertNotEquals(key, receiptId("out/1798378410000/" + uuid()))
    }

    @Test
    fun historyRepairsOfflineGapAndDropsStaleRows() = kotlinx.coroutines.runBlocking {
        fun message(i: Int) = json("id" to i.toString().padStart(4, '0'), "body" to "new")
        val remote = (1..321).filter { it != 7 }.map(::message)
        val old = (1..100).map { message(it).put("body", "old") }
        val (fresh, more) = historyWindow(old, false) { cursor ->
            remote.filter { cursor == null || it.id < cursor }.takeLast(101)
        }
        assertEquals(remote.map { it.id }, fresh.map { it.id })
        assertEquals("new", fresh.first().str("body"))
        assertFalse(more)
        val (end, older) = historyWindow(remote.takeLast(100), true) { emptyList() }
        assertEquals(100, end.size)
        assertFalse(older)
    }

    @Test
    fun fullLastPageHasNoLoadMoreButton() = kotlinx.coroutines.runBlocking {
        for (total in listOf(0, 99, 100, 101, 200, 201)) {
            val rows = (1..total).map { json("id" to it.toString().padStart(4, '0')) }
            var shown = emptyList<Obj>()
            do {
                val (loaded, more) = historyWindow(shown, shown.isNotEmpty()) { before ->
                    rows.filter { before == null || it.id < before }.takeLast(101)
                }
                assertEquals(minOf(total, shown.size + 100), loaded.size)
                assertEquals(loaded.size < total, more)
                shown = loaded
            } while (more)
            assertEquals(rows.map { it.id }, shown.map { it.id })
        }
    }

    @Test
    fun queuedFailureClassification() {
        fun http(code: Int) =
            retrofit2.HttpException(retrofit2.Response.error<Any>(code, "".toResponseBody()))
        assertEquals("413", permanentFailure(http(413)))
        assertEquals("file", permanentFailure(java.io.FileNotFoundException()))
        assertNull(permanentFailure(http(429)))
        assertNull(permanentFailure(http(502)))
        assertNull(permanentFailure(java.net.SocketTimeoutException()))
    }

    @Test
    fun stagingCheckResolvesSymlinks() {
        val root = java.nio.file.Files.createTempDirectory("seika-stage-test")
        try {
            val real = java.nio.file.Files.createDirectories(root.resolve("real"))
            val link = root.resolve("link")
            java.nio.file.Files.createSymbolicLink(link, real)
            val nested = java.nio.file.Files.createDirectories(real.resolve("sub"))
            val inside = java.nio.file.Files.createFile(nested.resolve("note.txt")).toFile()
            val outside = java.nio.file.Files.createFile(root.resolve("other.txt")).toFile()
            assertTrue(isInsideStaging(inside, link.toFile()))
            assertFalse(isInsideStaging(outside, link.toFile()))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun backgroundSubscription() {
        for (active in listOf(false, true)) for (pip in listOf(false, true)) {
            assertFalse(receiveVideo(active, pip, true))
            assertEquals(active || pip, receiveVideo(active, pip, false))
        }
    }

    @Test
    fun secureOrigin() {
        assertEquals("https://chat.example:444", origin("chat.example:444/"))
        listOf(
                "http://server",
                "https://user:pass@server",
                "https://site/a",
                "https://site/?token=x",
                "https://site/#x",
            )
            .forEach {
                assertTrue(runCatching { origin(it) }.isFailure)
            }
    }

    @Test
    fun voiceContract() {
        assertTrue(voice(json("filename" to "voice-123.ogg")))
        assertFalse(voice(json("filename" to "archive.ogg")))
        assertFalse(voice(json("filename" to "voice-123.ogg.pdf")))
    }

    @Test
    fun safeLinks() {
        val video = "zYx_54-0aAb"
        val expected = "https://i.ytimg.com/vi/$video/mqdefault.jpg"
        assertEquals(expected, preview("https://youtu.be/$video?t=600"))
        assertEquals(expected, preview("https://YouTube.com/watch?v=$video"))
        assertEquals(expected, preview("https://www.youtube.com/shorts/$video"))
        assertNull(preview("https://youtu.be.fake/$video"))
        assertFalse(web("javascript:alert(1)"))
        assertFalse(web("https://user@site/path"))
    }

    @Test
    fun sound() {
        val pcm = ByteBuffer.allocateDirect(6).order(ByteOrder.nativeOrder())
        pcm.putShort(0, 20000)
        pcm.putShort(2, -20000)
        pcm.putShort(4, 100)
        Processor().apply { gain = 2f }.process(pcm, 4)
        assertEquals(32767, pcm.getShort(0).toInt())
        assertEquals(-32768, pcm.getShort(2).toInt())
        assertEquals(100, pcm.getShort(4).toInt())
    }

    @Test
    fun translationKeepsTheInstalledApplicationName() {
        val text = "Sign in to {app}"
        assertEquals("Вход в Seika dev", localizedValue(text, "Вход в {app}").replace("{app}", "Seika dev"))
        for (invalid in listOf("", "Вход", "Вход в {name}", "Вход в {app} {app}")) {
            assertEquals(text, localizedValue(text, invalid))
        }
        assertEquals("%1\$s", localizedValue("%1\$s", "%1\$d"))
    }

    @Test
    fun catalogs() {
        fun read(name: String) =
            File("../languages/$name.ini")
                .readLines()
                .filter { it.firstOrNull()?.isDigit() == true }
                .map {
                    val row = it.split(" = ")
                    assertEquals(3, row.size)
                    assertTrue(row.last().isNotBlank())
                    row.take(2)
                }
        val en = read("English")
        assertTrue(en.size > 120)
        assertEquals(en.size, en.distinctBy { it.first() }.size)
        assertEquals(en.size, en.distinctBy { it.last() }.size)
        assertEquals(en, read("Russian"))
    }
}
