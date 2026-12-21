package io.github.yrmuq.seika

import java.net.InetAddress
import java.nio.ByteBuffer
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ParityTest {
    @Test
    fun categories() {
        val dm = json("kind" to "direct")
        val bot = json("kind" to "direct", "is_bot_dm" to true)
        val group = json("kind" to "group", "unread_count" to 4)
        assertEquals(listOf("All"), chatTabs(emptyList()))
        assertEquals(listOf("All"), chatTabs(listOf(bot)))
        assertEquals(listOf("All", "People", "Bots"), chatTabs(listOf(bot, dm)))
        val chats = listOf(dm, bot, group)
        assertEquals(listOf("All", "People", "Groups", "Bots"), chatTabs(chats))
        assertEquals(
            listOf("Unread groups", "People", "Bots"),
            chatSections(chats, "All").keys.toList(),
        )
        assertEquals(listOf(bot), chatSections(chats, "Bots").values.flatten())
    }

    @Test
    fun durations() {
        val ts = Instant.parse("2026-03-08T10:00:00Z")
        val call =
            json(
                "measured_at" to ts.toString(),
                "initiator" to "a",
                "wait_seconds" to 5,
                "talk_seconds" to 10,
                "total_seconds" to 15,
            )
        val now = ts.plusSeconds(5)
        assertEquals("Missed call", historyLabel(call, "b", false))
        assertEquals("No answer", historyLabel(call, "a", false))
        assertEquals("", historyDuration(call, "a", false, now))
        assertEquals("Wait 00:00:05", historyDuration(call, "b", false, now))
        call.put("active", true)
        assertEquals("", historyDuration(call, "b", false, now))
        assertEquals("00:00:20", historyDuration(call, "a", true, now))
        call.put("answered", true)
        assertEquals("Conversation 00:00:10", historyDuration(call, "b", false, now))
        call.put("talking", true)
        assertEquals("Conversation 00:00:15", historyDuration(call, "a", false, now))
        call.put("active", false)
        assertEquals("Conversation 00:00:10", historyDuration(call, "b", false, now))
    }

    @Test
    fun lock() {
        assertEquals(listOf(4, 6, 8), pinSizes)
        assertTrue(lockDue(0, 0))
        assertFalse(lockDue(30, 29999))
        assertTrue(lockDue(30, 30000))
        assertTrue(lockDue(900, 900001))
    }

    @Test
    fun banners() {
        assertEquals("Example.ORG", domain("www.Example.ORG/a?id=5"))
        assertEquals("Example.ORG", domain("https://Example.ORG/?next=https://youtube.com"))
        assertEquals("YouTube", domain("m.youtube.com/watch?v=abc"))
        assertEquals("YouTube", domain("youtu.be/example"))
        assertEquals("youtube.com.example.org", domain("https://youtube.com.example.org"))
        assertEquals(
            "https://i.ytimg.com/vi/abcdefghijk/mqdefault.jpg",
            preview("youtube.com/embed/abcdefghijk?q=3"),
        )
        val meta =
            metadata(
                "https://example.org/news/",
                """<meta name="twitter:image" content="a.jpg"><meta property="og:image" content="../b.png"><link rel="shortcut icon" href="icon.png">""",
            )
        assertEquals("https://example.org/b.png", meta.image)
        assertEquals("https://example.org/news/icon.png", meta.icon)
        for (ip in
            listOf(
                "127.0.0.1",
                "169.254.169.254",
                "10.0.0.1",
                "::1",
                "fc00::1",
                "100.64.5.6",
                "::ffff:192.168.10.1",
            )) assertFalse(publicAddress(InetAddress.getByName(ip)))
        assertTrue(publicAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun sound() {
        val signal = bars(List(80) { if (it < 40) 0 else 32767 })
        assertEquals(List(20) { 0f } + List(20) { 1f }, signal)
        assertEquals(List(40) { 0f }, bars(listOf(0)))
        assertEquals(List(40) { 1f }, bars(listOf(3)))
        assertEquals(8, Cue.entries.map { it.samples().contentHashCode() }.distinct().size)
    }

    @Test
    fun frames() {
        val src = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 99, 4, 5, 6, 99))
        val dst = ByteBuffer.allocate(6)
        transformPlane(src, 4, dst, 3, 3, 2, Adjustment().table(0), true, false)
        assertArrayEquals(byteArrayOf(3, 2, 1, 6, 5, 4), dst.array())
        transformPlane(src, 4, dst, 3, 3, 2, Adjustment(brightness = 101).table(0), false, true)
        assertArrayEquals(byteArrayOf(5, 6, 7, 2, 3, 4), dst.array())
    }
}
