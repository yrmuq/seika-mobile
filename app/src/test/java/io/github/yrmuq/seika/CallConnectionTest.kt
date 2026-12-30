package io.github.yrmuq.seika

import java.net.ProtocolException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class CallConnectionTest {
    @Test
    fun nullableConnectResultIsSuccessAndARealTimeoutIsReported() {
        suspend fun connect(): Nothing? = null
        runBlocking { callTimeout(1000) { connect() } }
        assertThrows(SocketTimeoutException::class.java) {
            runBlocking { callTimeout(1) { kotlinx.coroutines.awaitCancellation() } }
        }
    }

    @Test
    fun systemAndLocalMuteDoNotOverrideEachOther() {
        val local = MicState(local = true)
        assertTrue(local.copy(system = true).copy(system = false).muted)
        assertTrue(local.copy(system = true).copy(local = false).muted)
        assertFalse(MicState().muted)
    }

    @Test
    fun sdkAppendsJustOneRtcPath() {
        for (suffix in listOf("", "/", "/rtc", "/rtc/", "/rtc//")) {
            for (base in listOf("wss://rtc", "https://example.org:8443/proxy", "ws://[::1]:7880"))
                assertEquals(base, liveKitBaseUrl(base + suffix))
        }
        assertEquals("wss://example.org/rtc/live", liveKitBaseUrl("wss://example.org/rtc/live/"))
        assertEquals("wss://example.org/a%20b", liveKitBaseUrl("wss://example.org/a%20b/rtc"))
        for (bad in listOf("file:///rtc", "wss://x/rtc?token=1", "wss://x/#rtc", "wss://user@x/rtc"))
            assertThrows(IllegalArgumentException::class.java) { liveKitBaseUrl(bad) }
    }

    @Test
    fun onlyTransientConfirmationsAreRetried() {
        fun http(code: Int) = HttpException(Response.error<Any>(code, "".toResponseBody()))
        for (code in listOf(408, 500, 502, 503, 504)) assertTrue(retryConfirmation(http(code)))
        for (code in listOf(400, 401, 403, 404, 409, 429)) assertFalse(retryConfirmation(http(code)))
        assertFalse(retryConfirmation(SSLHandshakeException("bad certificate")))
        assertFalse(retryConfirmation(ProtocolException()))
        assertFalse(retryConfirmation(CancellationException()))
        var attempts = 0
        runBlocking { confirmCall { if (++attempts == 1) throw SocketTimeoutException() } }
        assertEquals(2, attempts)
        attempts = 0
        assertThrows(HttpException::class.java) {
            runBlocking { confirmCall { attempts++; throw http(503) } }
        }
        assertEquals(2, attempts)
    }

    @Test
    fun partialAudioWritesResumeFromTheRightSample() {
        val offsets = mutableListOf<Int>()
        writeSamples(7) { offset, left ->
            offsets.add(offset)
            minOf(left, 3)
        }
        assertEquals(listOf(0, 3, 6), offsets)
        for (bad in listOf(-1, 0, 8))
            assertThrows(IllegalStateException::class.java) { writeSamples(7) { _, _ -> bad } }
    }

    @Test
    fun temporaryAudioFailureCanRecoverButCancellationStopsImmediately() {
        var attempts = 0
        runBlocking { recoverStreamAudio { if (++attempts == 1) error("device changed") } }
        assertEquals(2, attempts)
        attempts = 0
        assertThrows(CancellationException::class.java) {
            runBlocking { recoverStreamAudio { attempts++; throw CancellationException() } }
        }
        assertEquals(1, attempts)
    }
}
