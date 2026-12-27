package io.github.yrmuq.seika

import org.junit.Assert.*
import org.junit.Test

class ScrollTest {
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
