package io.github.yrmuq.seika

import java.io.FileNotFoundException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class NetworkTest {
    @Test
    fun lostEditResponseDoesNotOverwriteLaterChanges() {
        val draft = json("edit" to "a", "edit_version" to "t1", "attempted" to true)
        val body = json("body" to "new", "attachments" to org.json.JSONArray())
        val remote = json("id" to "a", "body" to "old", "edited_at" to "t1")
        assertEquals(EditRetry.Send, editRetry(draft, body, remote))
        remote.put("edited_at", "t2").put("body", "new")
        assertEquals(EditRetry.Delivered, editRetry(draft, body, remote))
        remote.put("body", "later")
        assertEquals(EditRetry.Review, editRetry(draft, body, remote))
        assertEquals(EditRetry.Review, editRetry(draft, body, null))
        assertEquals(EditRetry.Review, editRetry(draft.put("attempted", false), body, remote))
    }

    @Test
    fun socketRefreshUsesTheLatestSessionLifetime() {
        val session = json("expires_in" to 3600).noteExpiry(1000)
        val expiry = session.getLong("access_expires_at")
        assertEquals(4600L, expiry)
        assertFalse(refreshBeforeConnect(expiry, 4569))
        assertTrue(refreshBeforeConnect(expiry, 4570))
        assertTrue(refreshBeforeConnect(expiry, 9000))
        assertFalse(refreshBeforeConnect(session.noteExpiry(9000).getLong("access_expires_at"), 9000))
        assertFalse(refreshBeforeConnect(json().noteExpiry(1000).getLong("access_expires_at"), 9000))
    }

    @Test
    fun transientFailuresKeepQueuedWorkAndReadReceipts() {
        fun http(code: Int) =
            retrofit2.HttpException(retrofit2.Response.error<Any>(code, "".toResponseBody()))
        for (code in listOf(408, 429, 500, 503)) assertTrue(isRetryable(http(code)))
        for (code in listOf(400, 403, 404, 413)) assertFalse(isRetryable(http(code)))
        assertTrue(isRetryable(SocketTimeoutException()))
        assertFalse(isRetryable(FileNotFoundException()))
        assertFalse(isRetryable(kotlinx.coroutines.CancellationException("cancelled")))
    }

    @Test
    fun errorsDistinguishFilesAndNetworkFailuresWithoutShowingPrivateData() {
        val failures = mapOf(
            IOException("private") to 1002,
            LocalAccessRequired() to 1009,
            FileNotFoundException("private") to 1005,
            LocalFileFailure(IOException("private")) to 1005,
            UnknownHostException("private") to 1006,
            SSLHandshakeException("private") to 1007,
            SocketTimeoutException("private") to 1008,
        )
        for ((failure, code) in failures) {
            val message = ioError(failure, true)
            assertTrue(message.startsWith("[SEIKA-MOB-$code]"))
            assertFalse(message.contains("private"))
        }
    }

    @Test
    fun localHintRequiresAConfirmedDirectLanRouteAndMissingPermission() {
        val call = OkHttpClient().newCall(Request.Builder().url("https://example.invalid/").build())
        val hint = t("Check local network access in Settings")
        fun failure(address: String, proxy: Proxy = Proxy.NO_PROXY): IOException {
            val error = SocketTimeoutException()
            val target = InetSocketAddress(InetAddress.getByName(address), 443)
            LocalRouteFailures.connectFailed(call, target, proxy, null, error)
            return error
        }
        for (ip in listOf("192.168.1.2", "10.0.0.2", "172.16.0.3", "fd00::1", "fe80::1")) {
            val error = failure(ip)
            assertTrue(ioError(error, true).contains(hint))
            assertFalse(ioError(error, false).contains(hint))
        }
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("10.0.0.1", 8080))
        assertFalse(ioError(failure("10.0.0.1", proxy), true).contains(hint))
        assertFalse(ioError(failure("203.0.113.1"), true).contains(hint))
        assertFalse(ioError(SocketTimeoutException(), true).contains(hint))
    }
}
