package io.github.yrmuq.seika

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import java.time.LocalDate
import java.time.ZoneOffset
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TimelineTest {
    @Test
    fun automaticAppearanceFollowsSystemAndFixedModesRoundTrip() {
        assertEquals(Appearance.Light, Appearance.read("").resolve(false))
        assertEquals(Appearance.Dark, Appearance.read("unknown").resolve(true))
        assertFalse(Appearance.read("dark").fixed)
        assertFalse(Appearance.read("light").fixed)
        for (choice in Appearance.entries) {
            assertEquals(choice, Appearance.read(choice.key))
            if (choice != Appearance.System) {
                assertEquals(choice, choice.resolve(true))
                assertEquals(choice, choice.resolve(false))
            }
        }
        assertTrue(Appearance.read("rose-white").fixed)
        assertTrue(Appearance.read("rose-black").fixed)
    }

    @Test
    fun statusIconsContrastWithEveryTopSurface() {
        for (systemDark in listOf(false, true)) {
            for (choice in Appearance.entries) {
                val scheme = choice.palette(systemDark)
                val icons = scheme.surface.ink()
                assertEquals("$choice list", scheme.surfaceContainerLow.ink(), icons)
                assertEquals("$choice lock and minimized call", scheme.background.ink(), icons)
            }
        }
    }

    @Test
    fun fixedThemesKeepTheirOwnColorsInBothSystemModes() {
        for (dark in listOf(false, true)) {
            val white = Appearance.RoseWhite.palette(dark)
            val black = Appearance.RoseBlack.palette(dark)
            assertEquals(Color(0xfffff8f7), white.background)
            assertEquals(Color(0xfff3a4a1), white.secondary)
            assertEquals(Color(0xfff5dddb), white.surfaceContainerHigh)
            assertEquals(Color(0xff130c0c), black.background)
            assertEquals(Color(0xff764543), black.secondary)
            assertEquals(Color(0xff302222), black.surfaceContainerHigh)
            val light = Appearance.Light.palette(dark)
            assertEquals(Color(0xfffafafa), light.background)
            assertEquals(light.background, light.surface)
            assertEquals(light.surface, Appearance.System.palette(false).surface)
            val graphite = Appearance.Dark.palette(dark)
            assertEquals(Color(0xff18191b), graphite.background)
            assertEquals(Color(0xff202124), graphite.surfaceContainerLow)
            assertEquals(Color(0xff242528), graphite.surface)
            assertEquals(Color(0xff333943), graphite.softAccent)
        }
    }

    @Test
    fun manualPaletteAcceptsOnlyOpaqueRgbAndPreservesLeadingZeros() {
        assertEquals(0xff0055aa.toInt(), parseHexColor("#0055aA"))
        assertEquals(0xff764543.toInt(), parseHexColor("764543"))
        for (invalid in listOf("", "#fff", "#00000000", "#12345g", "-00001", " #abc123", "##112233"))
            assertNull(parseHexColor(invalid))
    }

    @Test
    fun fixedThemesKeepBubbleAndPhoneColorsIndependentOfTheSystem() {
        for (choice in listOf(Appearance.Light, Appearance.Dark, Appearance.RoseWhite, Appearance.RoseBlack)) {
            val scheme = choice.palette(false)
            assertNotEquals(scheme.background, scheme.defaultBubble(false))
            assertNotEquals(scheme.defaultBubble(true), scheme.defaultBubble(false))
            assertEquals(Color(0xff09a466), scheme.callButton)
            if (choice.fixed) {
                assertEquals(scheme.surfaceContainerHigh, scheme.defaultBubble(false))
                assertEquals(scheme.secondary, scheme.defaultBubble(true))
            }
        }
    }

    @Test
    fun attachmentsSeparateFromRepliesAndKeepSentAndManualColors() {
        fun contrast(a: Color, b: Color): Float {
            val x = a.luminance() + .05f
            val y = b.luminance() + .05f
            return maxOf(x, y) / minOf(x, y)
        }

        for (dark in listOf(false, true)) for (choice in Appearance.entries) {
            val scheme = choice.palette(dark)
            val reply = scheme.defaultBubble(false)
            val card = scheme.messageAttachment(false, reply, manual = false)
            assertTrue("$choice reply", contrast(card, reply) >= 1.25f)
            assertEquals("$choice direction", reply.ink() == Color.Black, card.luminance() < reply.luminance())
            assertTrue("$choice text", contrast(card, scheme.onTertiaryContainer) >= 4.5f)
            val sent = scheme.defaultBubble(true)
            assertEquals(scheme.tertiaryContainer, scheme.messageAttachment(true, sent, manual = false))
            assertEquals(scheme.tertiaryContainer, scheme.messageAttachment(false, reply, manual = true))
        }
    }

    @Test
    fun headersUseLocalCalendarAndOnlyMarkDayBoundaries() {
        val today = LocalDate.of(2026, 1, 1)
        val zone = ZoneOffset.ofHours(3)
        val yesterday = "2025-12-31T20:59:59Z"
        val midnight = "2025-12-31T21:00:00Z"
        assertEquals("Today", dateHeading(midnight, yesterday, today, zone))
        assertEquals("", dateHeading("2026-01-01T04:20:00Z", midnight, today, zone))
        assertEquals("Yesterday", dateHeading(yesterday, null, today, zone))
        assertEquals("30.12.2025", dateHeading("2025-12-30T00:00:00Z", null, today, zone))
        assertEquals("", dateHeading("invalid", null, today, zone))
    }

    @Test
    fun botDeletionIsLimitedToTheOwnersConversationWithThatSender() {
        val bot = json("bot_id" to "bot", "owner_id" to "owner")
        val chat = json("id" to "dm", "kind" to "direct", "is_bot_dm" to true,
            "bots" to JSONArray().put(bot))
        val message = json("chat_id" to "dm", "sender_bot_id" to "bot")
        val authors = MessageAuthors(chat)
        assertTrue(authors.canDeleteBotMessage(message, "owner"))
        assertFalse(authors.canDeleteBotMessage(message, "subscriber"))
        assertFalse(authors.canDeleteBotMessage(json("chat_id" to "dm", "sender_bot_id" to "other"), "owner"))
        assertFalse(authors.canDeleteBotMessage(json("chat_id" to "dm", "sender_user_id" to "bot"), "owner"))
        assertFalse(authors.canDeleteBotMessage(json("chat_id" to "other", "sender_bot_id" to "bot"), "owner"))
        assertFalse(MessageAuthors(null).canDeleteBotMessage(message, "owner"))
        chat.put("kind", "group")
        assertFalse(authors.canDeleteBotMessage(message, "owner"))
        chat.put("kind", "direct").put("is_bot_dm", false)
        assertFalse(authors.canDeleteBotMessage(message, "owner"))
    }

    @Test
    fun aBotAndMemberWithTheSameIdUseTheirOwnNamesAndAvatars() {
        val member = json("user_id" to "a", "display_name" to "Ada")
        val bot = json("bot_id" to "a", "name" to "Weather")
        val authors = MessageAuthors(json(
            "members" to JSONArray().put(member).put(json("display_name" to "No ID")),
            "bots" to JSONArray().put(bot),
        ))
        val human = json("sender_user_id" to "a")
        val automated = json("sender_bot_id" to "a")
        assertSame(member, authors.sender(human))
        assertSame(bot, authors.sender(automated))
        assertEquals("Ada", authors.name(human, member))
        assertEquals("Weather", authors.name(automated, bot))
        val former = json("sender_name" to "Former member")
        assertNull(authors.sender(former))
        assertEquals("Former member", authors.name(former, null))
    }
}
