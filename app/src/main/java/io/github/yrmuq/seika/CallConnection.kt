package io.github.yrmuq.seika

import java.io.IOException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.URI
import javax.net.ssl.SSLException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException

internal data class MicState(val local: Boolean = false, val system: Boolean = false) {
    val muted get() = local || system
}

internal suspend fun callTimeout(milliseconds: Long, action: suspend () -> Unit) {
    // LiveKit returns null on success. Use a separate completion marker.
    withTimeoutOrNull(milliseconds) {
        action()
        true
    } ?: throw SocketTimeoutException()
}

internal fun liveKitBaseUrl(raw: String): String {
    val url = URI(raw.trim())
    require(url.scheme?.lowercase() in setOf("wss", "ws", "https", "http") &&
        url.host != null && url.rawUserInfo == null &&
        url.rawQuery == null && url.rawFragment == null)
    // The Android SDK appends /rtc and its own query to the supplied base.
    val prefix = url.rawPath.trimEnd('/').removeSuffix("/rtc").trimEnd('/')
    return url.scheme.lowercase() + "://" + url.rawAuthority + prefix
}

internal fun retryConfirmation(error: Exception) = when (error) {
    is HttpException -> error.code() in listOf(408, 500, 502, 503, 504)
    is ProtocolException, is SSLException -> false
    is IOException -> true
    else -> false
}

// Only the attendance confirmation can safely be repeated with the same connection ID.
internal suspend fun confirmCall(send: suspend () -> Unit) {
    repeat(2) { attempt ->
        try {
            callTimeout(8000, send)
            return
        } catch (e: Exception) {
            if (attempt != 0 || !retryConfirmation(e)) throw e
            delay(300)
        }
    }
}
