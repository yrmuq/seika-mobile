package io.github.yrmuq.seika

import org.junit.Assert.*
import org.junit.Test

class ScrollTest {
    @Test
    fun onlyAnIntentionalPullFromTheTopOpensChatSearch() {
        assertFalse(searchPullReached(100f, open = false, startedAtTop = true))
        assertFalse(searchPullReached(180f, open = false, startedAtTop = false))
        assertFalse(searchPullReached(-180f, open = false, startedAtTop = true))
        assertTrue(searchPullReached(150f, open = false, startedAtTop = true))
        assertFalse(searchPullReached(30f, open = true, startedAtTop = true))
        assertTrue(searchPullReached(35f, open = true, startedAtTop = true))
    }

    @Test
    fun listStretchIsGentleAtBothEdgesAndBoundedOnTallScreens() {
        for (height in listOf(360f, 740f, 1200f)) {
            val maximum = elasticDistance(180f, 180f) / 180f
            val stretch = chatStretch(maximum, height, 180f)
            assertEquals(0f, chatStretch(0f, height, 180f))
            assertTrue(stretch > 0 && stretch <= .02f)
            assertTrue(stretch * height <= 14.41f)
            assertEquals(stretch, chatStretch(-maximum, height, 180f))
        }
    }

    @Test
    fun reopeningCanRestoreBeyondTheCacheEvenIfTheExactMessageWasDeleted() =
        kotlinx.coroutines.runBlocking {
            val rows = (1..1000).filter { it != 680 }.map { json("id" to it.toString().padStart(4, '0')) }
            val (shown, older) = historyWindow(rows.takeLast(250), false, "0680") { before ->
                rows.filter { before == null || it.id < before }.takeLast(101)
            }
            assertTrue(older)
            assertTrue(shown.any { it.id == "0679" })
            assertEquals("1000", shown.last().id)
        }

    @Test
    fun newMessagesDoNotLoadAnExtraPageOnEveryRefresh() = kotlinx.coroutines.runBlocking {
        val rows = (1..1005).map { json("id" to it.toString().padStart(4, '0')) }
        var shown = rows.take(1000).takeLast(100)
        for (total in 1001..1005) {
            var requests = 0
            val (updated, more) = historyWindow(shown, false) { before ->
                requests++
                rows.take(total).filter { before == null || it.id < before }.takeLast(101)
            }
            assertEquals(2, requests)
            assertEquals("0901", updated.first().id)
            assertEquals(total - 900, updated.size)
            assertTrue(more)
            shown = updated
        }
    }

    @Test
    fun fractionalRemaindersInsideAListAreNotOverscroll() {
        for (reversed in listOf(false, true)) {
            assertFalse(atScrollEdge(.25f, reversed, true, true))
            assertFalse(atScrollEdge(-.25f, reversed, true, true))
            assertFalse(atScrollEdge(0f, reversed, false, false))
            assertTrue(atScrollEdge(-2f, reversed, false, false))
            assertTrue(atScrollEdge(2f, reversed, false, false))
        }
    }

    @Test
    fun aReversedConversationHasItsNewestMessageAtTheBottom() {
        assertTrue(atScrollEdge(2f, false, true, false))
        assertFalse(atScrollEdge(-2f, false, true, false))
        assertTrue(atScrollEdge(-2f, true, true, false))
        assertFalse(atScrollEdge(2f, true, true, false))
        assertTrue(atScrollEdge(2f, true, false, true))
    }

    @Test
    fun aFlingBackIntoTheListKeepsItsVelocity() {
        assertFalse(releaseAtEdge(10f, -2500f, true))
        assertFalse(releaseAtEdge(-10f, 2500f, true))
        assertFalse(releaseAtEdge(10f, 2500f, false))
        assertTrue(releaseAtEdge(10f, 0f, true))
        assertTrue(releaseAtEdge(-10f, -2500f, true))
    }

    @Test
    fun scrollingAcrossVoiceMessagesDoesNotSeek() {
        assertEquals(WaveGesture.Tap, waveGesture(2f, -3f, 10f))
        assertEquals(WaveGesture.Scroll, waveGesture(-22f, 35f, 10f))
        assertEquals(WaveGesture.Scroll, waveGesture(20f, -20f, 10f))
        assertEquals(WaveGesture.Seek, waveGesture(-30f, -11f, 10f))
    }

    @Test
    fun earlierMessagesAreRequestedOnlyOncePerBoundary() {
        assertFalse(shouldLoadEarlier(null, null, 0, -1))
        assertFalse(shouldLoadEarlier("a", null, 100, -1))
        assertFalse(shouldLoadEarlier("a", null, 100, 89))
        assertTrue(shouldLoadEarlier("a", null, 100, 90))
        assertFalse(shouldLoadEarlier("a", "a", 100, 100))
        assertFalse(shouldLoadEarlier("b", "a", 200, 100))
        assertTrue(shouldLoadEarlier("b", "a", 200, 198))
    }

    @Test
    fun positionKeepsAnOffsetEvenInsideOneVeryTallMessage() {
        assertEquals("", historyPosition("newest", 0, 0))
        assertEquals("newest:1200", historyPosition("newest", 0, 1200))
        assertEquals("earlier", historyPosition("earlier", 5, 0))
        assertEquals("earlier:42", historyPosition("earlier", 5, 42))
    }
}
