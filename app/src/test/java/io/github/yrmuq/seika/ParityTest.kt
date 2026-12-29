package io.github.yrmuq.seika

import java.net.InetAddress
import java.nio.ByteBuffer
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ParityTest {
    @Test
    fun partialReadsKeepLaterAlertsEvenWithinTheSameMillisecond() {
        val reads = NotificationReads()
        val first = Instant.parse("2026-03-08T10:00:00.001001Z")
        val messages = listOf(first, first.plusNanos(1000), first.plusNanos(2000))
        fun remaining() = messages.filterNot { reads.covers("phone", "chat", it) }
        assertTrue(reads.advance("phone", "chat", first.toString()))
        assertEquals(messages.drop(1), remaining())
        assertFalse(reads.covers("other", "chat", first))
        assertFalse(reads.covers("phone", "other", first))
        assertFalse(reads.covers("phone", "chat", null))
        assertFalse(reads.advance("phone", "chat", "invalid"))
        assertFalse(reads.advance("phone", "chat", first.minusSeconds(1).toString()))
        assertTrue(reads.advance("phone", "chat", messages.last().toString()))
        assertTrue(remaining().isEmpty())
        reads.clear("phone")
        assertEquals(messages, remaining())
    }

    @Test
    fun deletedAccountTitleRequiresTheServerFlag() {
        val chat = json("name" to "Margo")
        assertEquals("Margo", chat.title("user"))
        chat.put("peer_deleted", true)
        assertEquals("Deleted account", chat.title("user"))
    }

    @Test
    fun mobileIconsParseOnTheSharedArtboard() {
        // Initializing this object parses every path, including the menu and attachment icons.
        assertEquals(24f, LineIcons.SquarePen.viewportWidth)
        assertTrue(LineIcons.SendHorizontal.root.size > 0)
        assertTrue(LineIcons.Phone.root.size > 0)
    }

    @Test
    fun shareableGroupsRespectPrivacyAndGovernance() {
        val ownPriv =
            json("id" to "1", "kind" to "group", "governance_mode" to "owner", "owner_id" to "me", "is_private" to true)
        val otherPriv =
            json("id" to "2", "kind" to "group", "governance_mode" to "owner", "owner_id" to "other", "is_private" to true)
        val commPriv =
            json("id" to "3", "kind" to "group", "governance_mode" to "communist", "is_private" to true)
        val otherPub =
            json("id" to "4", "kind" to "group", "governance_mode" to "owner", "owner_id" to "other", "is_private" to false)
        val ids = shareableGroups(listOf(ownPriv, otherPriv, commPriv, otherPub), "me").map { it.id }
        assertEquals(listOf("1", "3", "4"), ids)
    }

    @Test
    fun manualUnreadKeepsRealCountsAndMuteExpires() {
        val chat = json("manual_unread" to true, "muted_until" to 700)
        assertEquals(1, chat.unreadBadge())
        assertEquals(listOf("People"), chatSections(listOf(chat), "All").keys.toList())
        assertTrue(chat.muted(699))
        assertFalse(chat.muted(700))
        chat.put("unread_count", 4).put("muted_until", -1)
        assertEquals(4, chat.unreadBadge())
        assertTrue(chat.muted(9000))
        chat.put("muted_until", 0)
        assertFalse(chat.muted(9000))
    }

    @Test
    fun flingOnlyBouncesAtSpeedAndInTravelDirection() {
        assertEquals(0f, flingPull(50f, 140f))
        val up = flingPull(-1300f, 140f)
        assertTrue(up < 0f)
        assertEquals(-up, flingPull(1300f, 140f))
        assertTrue(flingPull(100000f, 140f) < 140f)
    }

    @Test
    fun smoothScrollToBottomNeverStallsBeforeItemZeroAndEasesToExactBottom() {
        assertEquals(0f, scrollToBottomStep(0, 0, 80f, 1000f, 0.016f))
        val farStep = scrollToBottomStep(6, 0, 40f, 1000f, 0.016f)
        assertTrue(farStep >= 1000f * 2.4f * 0.016f - 0.1f)
        assertTrue(farStep <= 1000f * 5.5f * 0.016f + 0.1f)
        val nearStep = scrollToBottomStep(0, 120, 80f, 1000f, 0.016f)
        assertTrue(nearStep > 2f && nearStep < 120f)
        assertEquals(1f, scrollToBottomStep(0, 1, 80f, 1000f, 0.016f))
    }

    @Test
    fun edgeResistance() {
        assertEquals(0f, elasticDistance(0f, 140f))
        val first = elasticDistance(50f, 140f)
        val second = elasticDistance(100f, 140f)
        assertTrue(first > 0 && second > first && second - first < first)
        assertEquals(-second, elasticDistance(-100f, 140f))
        assertTrue(elasticDistance(100000f, 140f) < 140f)
    }

    @Test
    fun categories() {
        val dm = json("kind" to "direct")
        val bot = json("kind" to "direct", "is_bot_dm" to true)
        val group = json("kind" to "group", "unread_count" to 4)
        assertEquals(listOf("All"), chatTabs(emptyList()))
        assertEquals(listOf("All"), chatTabs(listOf(bot)))
        assertEquals(listOf("All", "People", "Bots"), chatTabs(listOf(bot, dm)))
        val chats = listOf(dm, bot, group)
        assertEquals(listOf("All", "Groups", "People", "Bots"), chatTabs(chats))
        assertEquals(
            listOf("Groups", "People", "Bots"),
            chatSections(chats, "All").keys.toList(),
        )
        assertEquals(listOf(bot), chatSections(chats, "Bots").values.flatten())
        val readNew =
            json(
                "id" to "r",
                "kind" to "direct",
                "is_bot_dm" to true,
                "last_message_at" to "2026-01-03T00:00:00Z",
            )
        val unreadOld =
            json(
                "id" to "u1",
                "kind" to "direct",
                "is_bot_dm" to true,
                "unread_count" to 1,
                "last_message_at" to "2026-01-01T00:00:00Z",
            )
        val unreadNew =
            json(
                "id" to "u2",
                "kind" to "direct",
                "is_bot_dm" to true,
                "unread_count" to 2,
                "last_message_at" to "2026-01-02T00:00:00Z",
            )
        assertEquals(
            listOf("u2", "u1", "r"),
            chatSections(listOf(readNew, unreadOld, unreadNew), "All")["Bots"]?.map { it.id },
        )
    }

    @Test
    fun mutedChatsStayLastInEveryCategoryUntilUnmuted() {
        for (category in listOf("People", "Groups", "Bots")) {
            fun entry(day: Int, mute: Long = 0, unread: Boolean = false) =
                json(
                    "id" to day.toString(),
                    "kind" to if (category == "Groups") "group" else "direct",
                    "is_bot_dm" to (category == "Bots"),
                    "manual_unread" to unread,
                    "muted_until" to mute,
                    "last_message_at" to "2026-02-0${day}T08:30:00Z",
                )
            val chats = listOf(entry(2), entry(3, 700, true), entry(4, -1), entry(1, unread = true))
            for (tab in listOf("All", category)) {
                fun order(now: Long) = chatSections(chats, tab, now).getValue(category).map { it.id }
                assertEquals(listOf("1", "2", "4", "3"), order(699))
                assertEquals(listOf("3", "1", "2", "4"), order(700))
            }
        }
    }

    @Test
    fun previewCheckmarksOnlyCountRecipientsAtSendTime() {
        val sent = "2026-01-03T08:30:00Z"
        val recipient = json("user_id" to "peer")
        val members = org.json.JSONArray().put(json("user_id" to "me")).put(recipient)
            .put(json("user_id" to "later", "joined_at" to "2026-01-03T09:00:00Z"))
        val chat = json("last_message_at" to sent, "members" to members)
        assertNull(previewReceipt(chat, "me"))
        chat.put("last_message_is_mine", true)
        assertEquals(false, previewReceipt(chat, "me"))
        recipient.put("last_read_at", sent)
        assertEquals(true, previewReceipt(chat, "me"))
        assertNull(previewReceipt(chat.put("is_bot_dm", true), "me"))
        assertNull(previewReceipt(chat.put("is_bot_dm", false).put("last_call_history", json()), "me"))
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

    @Test
    fun localCalendar() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        val today = java.time.LocalDate.of(2026, 1, 1)
        assertEquals("today at 00:01", relativeStamp("2025-12-31T23:01:00Z", today, zone))
        assertEquals("yesterday at 23:59", relativeStamp("2025-12-31T22:59:00Z", today, zone))
        assertEquals("30.12.2025 at 23:59", relativeStamp("2025-12-30T22:59:00Z", today, zone))
        assertEquals("00:01", chatStamp("2025-12-31T23:01:00Z", today, zone))
        assertEquals("yesterday", chatStamp("2025-12-31T22:59:00Z", today, zone))
        assertEquals("30.12.25", chatStamp("2025-12-30T22:59:00Z", today, zone))
        assertEquals("", chatStamp("invalid", today, zone))
        assertEquals("", relativeStamp("invalid", today, zone))
    }

    @Test
    fun presenceDoesNotMutateOtherConversations() {
        val members = org.json.JSONArray().put(json("user_id" to "a", "online" to false))
        val chat = json("kind" to "direct", "members" to members)
        val group = json("kind" to "group", "members" to members)
        val event = json("user_id" to "a", "online" to true, "last_seen_form" to "plural")
        val next = applyPresence(listOf(chat, group), event)
        assertSame(group, next[1])
        assertFalse(chat.items("members").first().optBoolean("online"))
        val peer = next.first().items("members").first()
        assertTrue(peer.optBoolean("online"))
        assertEquals("plural", peer.str("last_seen_form"))
    }

    @Test
    fun sizes() {
        defaults.forEach { (key, value) -> assertTrue(key, value in metricRange(key)) }
        assertTrue(0 in metricRange("message_footer_gap"))
        assertTrue(58 in metricRange("chat_row_height"))
        assertEquals(48, defaults["tabs_height"])
        assertEquals(69, defaults["chat_header_height"])
    }

    @Test
    fun boxHideAndCodePreviews() {
        assertEquals(
            "192.168.1.10\nСкрыто",
            plainPreview("[box]192.168.1.10[/box]\n[box]sk-secret[/hide]", "Спойлер", "Скрыто"),
        )
        assertEquals(
            "a   b",
            plainPreview("[box]\na\n  b\n[/box]", "Спойлер", "Скрыто"),
        )
        assertEquals(
            "fn main() {}",
            plainPreview("```rust\nfn main() {}\n```", "Спойлер", "Скрыто"),
        )
        assertEquals("••••••••", maskBoxText("a\n\nb"))
    }

    @Test
    fun notificationFormattingPreservesMultilineAndDetectsMime() {
        assertEquals(
            "Build #42" to "Line 1\nLine 2",
            formatNotificationText("Build #42", "Line 1\nLine 2", "Line 1 Line 2", "Attachment"),
        )
        assertEquals(
            "" to "Deploy OK",
            formatNotificationText("Deploy OK", "", "", "Attachment"),
        )
        assertEquals(
            "" to "Line 1\nLine 2",
            formatNotificationText("", "", "Line 1\nLine 2", "Attachment"),
        )
        assertEquals(
            "" to "Attachment",
            formatNotificationText("", "", "", "Attachment"),
        )
        assertEquals(
            "image/png",
            detectImageMime(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
        )
        assertEquals(
            "image/jpeg",
            detectImageMime(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())),
        )
        assertEquals("Line 1 Line 2 Line 3", collapseNotificationLine("Line 1\n\n  Line 2 \nLine 3"))
        assertTrue(isImageAttachment(json("filename" to "photo.webp")))
        assertTrue(isImageAttachment(json("filename" to "blob", "content_type" to "image/png")))
        assertFalse(isImageAttachment(json("filename" to "report.pdf", "content_type" to "application/pdf")))
    }

    @Test
    fun cacheKeyHashIsDeterministicAndDistinct() {
        val a = cacheKeyHash("/api/v1/bots/1/avatar")
        val b = cacheKeyHash("/api/v1/bots/1/avatar")
        val c = cacheKeyHash("/api/v1/bots/2/avatar")
        assertEquals(64, a.length)
        assertEquals(a, b)
        assertNotEquals(a, c)
    }

    @Test
    fun emojiCatalogLoadsSearchesAndFiltersFelines() {
        val all = EmojiCatalog.load()
        assertTrue(all.size > 1000)
        assertTrue(all.none { it.emoji in setOf("🐱", "😺", "🦁", "🐯", "🐆") })
        assertTrue(EmojiCatalog.search(all, "огонь").any { it.emoji == "🔥" })
        assertTrue(EmojiCatalog.search(all, "елка").any { it.emoji == "🎄" })
        assertTrue(EmojiCatalog.search(all, "rocket").any { it.emoji == "🚀" })
    }
}
