package io.github.yrmuq.seika

import java.time.Instant
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class AlertDeliveryTest {
    @Test
    fun busyGroupKeepsTheOriginalDeadline() {
        var deadline = notificationDeadline(100, null, false)
        for (now in 101L..1499L step 50) {
            deadline = notificationDeadline(now, deadline, false)
            assertEquals(1500L, deadline)
        }
        assertEquals(1200L, notificationDeadline(1200, deadline, true))
        assertEquals(2900L, notificationDeadline(1500, deadline, false))
    }

    @Test
    fun missedMessagesRespectReadBoundariesAndSilentSenders() {
        val since = Instant.parse("2026-01-01T10:00:00.123400Z")
        fun row(user: String) = json("sender_user_id" to user, "created_at" to since.plusNanos(1000).toString())
        val received = row("other")
        val bot = row("").put("sender_bot_id", "bot").put("priority", "normal")
        val data = listOf(
            row("other").put("created_at", since.toString()),
            row("self"),
            row("other").put("call_history", Obj()),
            row("").put("sender_bot_id", "bot").put("priority", "silent"),
            row("").put("sender_bot_id", "bot"),
            received, bot,
        )
        assertEquals(listOf(received, bot), missedMessages(data, since, "self"))
    }

    @Test
    fun recoveryRetainsDistinctDirectMessagesAndHonorsBotMutePolicy() {
        val since = Instant.parse("2026-01-01T10:00:00Z")
        fun row(id: Int) = json("id" to id.toString(), "created_at" to since.plusSeconds(id.toLong()).toString())
        fun bot(id: Int, canBypass: Boolean) = row(id).put("sender_bot_id", "bot")
            .put("priority", "critical").put("bypass_mute", canBypass).put("collapse", "status")
        val first = row(1).put("sender_user_id", "other")
        val next = row(2).put("sender_user_id", "other")
        val critical = bot(4, true)
        val ordinary = bot(5, false)
        val rows = listOf(first, next, bot(3, true), critical, ordinary)
        for (mode in NotificationGrouping.entries) {
            assertEquals(listOf(ordinary, next, first), recoveredAlerts(rows, since, "self", false, false, mode))
            assertEquals(listOf(critical), recoveredAlerts(rows, since, "self", true, true, mode))
        }
        assertEquals(listOf(ordinary, next),
            recoveredAlerts(rows, since, "self", true, false, NotificationGrouping.APPLICATION))
        assertEquals(listOf(ordinary, next, first),
            recoveredAlerts(rows, since, "self", true, false, NotificationGrouping.SENDER))
    }

    @Test
    fun senderStacksAreStableAcrossChatsButIsolateIdenticalNamesAndAccounts() {
        assertEquals(NotificationGrouping.SENDER, NotificationGrouping.from(""))
        assertEquals(NotificationGrouping.SENDER, NotificationGrouping.from("unknown"))
        assertEquals(NotificationGrouping.APPLICATION, NotificationGrouping.from("application"))
        val user = json("sender_user_id" to "1", "sender_name" to "Alex")
        val other = json("sender_user_id" to "2", "sender_name" to "Alex")
        val bot = json("sender_bot_id" to "1", "sender_name" to "Alex")
        val group = senderGroup("a", "direct", user)
        assertNotEquals(group, senderGroup("a", "direct", other))
        assertNotEquals(group, senderGroup("a", "direct", bot))
        assertNotEquals(group, senderGroup("b", "direct", user))
        assertEquals(group, senderGroup("a", "shared", user.put("sender_name", "Sam")))
        assertNotEquals(senderGroup("a", "one", Obj()), senderGroup("a", "two", Obj()))
    }

    @Test
    fun groupingKeepsSeparateCardsAndRespectsExplicitBotReplacements() {
        fun card(item: String, key: String?, collapse: String = "", chat: String = "chat") =
            messageTag("account", chat, item, collapse, true, key)
        assertNotEquals(card("1", "user"), card("2", "user"))
        assertEquals(card("1", null), card("2", null))
        assertEquals("accountchat", card("1", null))
        assertEquals("account:msg:1", messageTag("account", "chat", "1", "", false, null))
        assertEquals("account:chat:job", card("1", null, "job"))
        assertEquals(card("1", "a", "job"), card("2", "a", "job"))
        assertNotEquals(card("1", "a", "job"), card("2", "b", "job"))
        assertNotEquals(card("1", "a", "job"), card("2", "a", "job", "other"))
    }

    @Test
    fun recoveryKeepsDifferentGroupAuthorsAndDistinctBotsWithMatchingCollapseKeys() {
        val since = Instant.parse("2026-01-01T10:00:00Z")
        fun row(id: Int) = json("id" to id.toString(), "created_at" to since.plusSeconds(id.toLong()).toString())
        fun bot(id: Int, author: String) = row(id).put("sender_bot_id", author)
            .put("priority", "normal").put("collapse", "job")
        val a = row(1).put("sender_user_id", "first")
        val b = row(2).put("sender_user_id", "second")
        val c = bot(4, "one")
        val d = bot(5, "two")
        val rows = listOf(a, b, bot(3, "one"), c, d)
        assertEquals(listOf(d, c, b, a),
            recoveredAlerts(rows, since, "me", true, false, NotificationGrouping.SENDER))
        assertEquals(listOf(d, b),
            recoveredAlerts(rows, since, "me", true, false, NotificationGrouping.APPLICATION))
    }

    @Test
    fun delayedRegistrationCannotChangeAnExplicitNewerChoice() {
        val choice = DeliveryChoice("unifiedpush")
        val old = choice.version
        choice.moveTo("firebase")
        val firebase = choice.version
        choice.moveTo("websocket")
        assertFalse(choice.accepts("unifiedpush", old))
        assertFalse(choice.accepts("firebase", firebase))
        assertTrue(choice.accepts("websocket", choice.version))
        choice.moveTo("firebase")
        assertFalse(choice.accepts("firebase", firebase))
        assertTrue(choice.accepts("firebase", choice.version))
    }

    @Test
    fun onlyTheLatestEndpointCanBeRetriedUntilConfirmed() {
        val choice = DeliveryChoice("unifiedpush")
        val old = checkNotNull(choice.offerEndpoint("first"))
        val current = checkNotNull(choice.offerEndpoint("second"))
        choice.confirmed(old)
        assertFalse(choice.accepts("unifiedpush", old))
        assertNull(choice.pendingEndpoint(old))
        assertEquals("second", choice.pendingEndpoint(current))
        choice.confirmed(current)
        assertNull(choice.pendingEndpoint(current))
        assertEquals("unifiedpush", choice.mode)
    }

    @Test
    fun changingDeliveryDiscardsEndpointRetriesAndLateCallbacks() {
        for (next in listOf("firebase", "websocket")) {
            val choice = DeliveryChoice("unifiedpush")
            val queued = checkNotNull(choice.offerEndpoint("pending"))
            choice.moveTo(next)
            val selected = choice.version
            assertNull(choice.pendingEndpoint(queued))
            assertNull(choice.offerEndpoint("arrived too late"))
            assertTrue(choice.accepts(next, selected))
            choice.moveTo("unifiedpush")
            assertNull(choice.pendingEndpoint(queued))
        }
    }

    @Test
    fun pushWorkIsSeparatedByAccountAndNeverPersistsPreviewText() {
        val data = json("installation" to uuid(), "chat_id" to uuid(), "message_id" to uuid(),
            "event" to "message.created", "priority" to "critical", "bypass_mute" to "true",
            "body" to "sample text", "title" to "sample title")
        val event = checkNotNull(AlertEvent.fromPush(data))
        assertTrue(event.bypassMute)
        assertFalse(event.toString().contains("sample"))
        assertEquals(event.key(), AlertEvent.fromPush(data)?.key())
        assertNotEquals(event.key(), event.copy(account = uuid()).key())
        assertNotEquals(event.key(), event.copy(item = uuid()).key())
        assertTrue(event.expired(event.queued + 86_400_000))
        assertFalse(event.expired(event.queued + 60_000))
        assertNull(AlertEvent.fromPush(data.put("chat_id", "malformed")))
    }

    @Test
    fun onlyAStillRingingCallCanBeRestored() {
        assertEquals(0L, ringRemaining(-1, 1000))
        assertEquals(0L, ringRemaining(2000, 1000))
        assertEquals(1L, ringRemaining(2000, 46999))
        assertEquals(0L, ringRemaining(2000, 47000))
        val ringing = AlertEvent(uuid(), uuid(), uuid(), "call.ringing")
        val host = json("user_id" to "host", "display_name" to "Host")
        val state = json("call_id" to ringing.item, "started_by" to "host",
            "participants" to JSONArray(listOf(host)))
        assertEquals("Host", incomingCaller(state, ringing.item, "guest"))
        assertNull(incomingCaller(state, ringing.item, "host"))
        assertNull(incomingCaller(state, uuid(), "guest"))
        assertNull(incomingCaller(Obj(), ringing.item, "guest"))
        state.getJSONArray("participants").put(json("user_id" to "guest"))
        assertNull(incomingCaller(state, ringing.item, "guest"))
        assertFalse(ringing.expired(ringing.queued + 29_999))
        assertTrue(ringing.expired(ringing.queued + 30_000))
    }

    @Test
    fun anotherParticipantCanRingTheDepartedHostOrAGuest() {
        val call = uuid()
        val member = json("user_id" to "member", "display_name" to "Member")
        val state = json("call_id" to call, "started_by" to "host", "active" to true,
            "participants" to JSONArray(listOf(member)))
        for (recipient in listOf("host", "guest")) {
            assertEquals("", incomingCaller(state, call, recipient))
            assertNull(incomingCaller(state, call, recipient, recovering = true))
        }
        assertNull(incomingCaller(state, call, "member"))
        assertNull(incomingCaller(state.put("active", false), call, "guest"))
        state.put("active", true).put("participants", JSONArray())
        assertNull(incomingCaller(state, call, "guest"))
        state.getJSONArray("participants").put(json("user_id" to "host", "display_name" to "Host"))
        assertEquals("Host", incomingCaller(state, call, "guest", recovering = true))
    }
}
