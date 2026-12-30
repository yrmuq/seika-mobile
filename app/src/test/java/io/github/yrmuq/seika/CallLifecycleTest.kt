package io.github.yrmuq.seika

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CallLifecycleTest {
    @Test
    fun repeatedStopsCannotExtendThePinDelay() {
        val timer = LockTimer()
        assertFalse(timer.due(0, 100))
        timer.leave(200)
        assertTrue(timer.due(0, 200))
        timer.leave(30000)
        assertFalse(timer.due(30, 30199))
        assertTrue(timer.due(30, 30200))
        assertTrue(timer.due(30, 199))
        timer.returned()
        assertFalse(timer.due(30, 60200))
        timer.leave(61000)
        assertFalse(timer.due(30, 61001))
    }

    @Test
    fun onlyTheSelectedPublicationReceivesStreamMedia() {
        val a = ShareId("first", "a")
        val b = ShareId("second", "b")
        val streams = CallShares(listOf(a, b))
        assertTrue(streams.receiving(a))
        assertFalse(streams.receiving(b))
        val next = streams.next()
        assertFalse(next.receiving(a))
        assertTrue(next.receiving(b))
        val hidden = next.hide(b)
        assertFalse(hidden.receiving(b))
        assertTrue(hidden.receiving(a))
        assertFalse(hidden.hide(a).receiving(null))
        assertFalse(hidden.hide(a).receiving(a))
        assertFalse(hidden.resume().receiving(b))
    }

    @Test
    fun shutdownChecksThePublicationAndFallsBackOnRefusalOrException() = runBlocking {
        var releases = 0
        assertTrue(confirmCaptureStop({ true }, { true }, { releases++ }))
        assertEquals(0, releases)
        assertTrue(confirmCaptureStop({ false }, { releases > 0 }, { releases++ }))
        assertEquals(1, releases)
        assertTrue(confirmCaptureStop({ error("capture failed") }, { true }, { releases++ }))
        assertEquals(2, releases)
        assertFalse(confirmCaptureStop({ true }, { false }, { releases++ }))
        assertEquals(3, releases)
        assertFalse(confirmCaptureStop({ false }, { true }, { error("cannot release") }))
    }
}
