package io.github.yrmuq.seika

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import java.io.FileNotFoundException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.FileSystemException
import java.util.Collections
import java.util.WeakHashMap
import javax.net.ssl.SSLException
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Protocol

// One callback per application. The old network can disappear after its replacement is available.
internal fun observeNetwork(context: Context, changed: () -> Unit) {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
    manager.registerDefaultNetworkCallback(
        object : ConnectivityManager.NetworkCallback() {
            private var current = manager.activeNetwork

            override fun onAvailable(network: Network) {
                if (current == network) return
                current = network
                changed()
            }

            override fun onLost(network: Network) {
                if (current == network) current = null
            }
        },
        Handler(Looper.getMainLooper()),
    )
}

// Keep only a weak reference to the failure, never an address, URL or credential.
internal object LocalRouteFailures : EventListener() {
    private val failures = Collections.synchronizedMap(WeakHashMap<IOException, Boolean>())

    override fun connectFailed(
        call: Call,
        inetSocketAddress: InetSocketAddress,
        proxy: Proxy,
        protocol: Protocol?,
        ioe: IOException,
    ) {
        val ip = inetSocketAddress.address ?: return
        val uniqueLocal = ip.address.size == 16 && (ip.address[0].toInt() and 0xfe) == 0xfc
        if (proxy.type() == Proxy.Type.DIRECT && (ip.isSiteLocalAddress || ip.isLinkLocalAddress || uniqueLocal))
            failures[ioe] = true
    }

    fun contains(error: IOException) = failures.containsKey(error)
}

internal class LocalFileFailure(cause: IOException) : IOException(cause)

internal fun ioError(error: IOException, localAccessMissing: Boolean): String {
    val message = when (error) {
        is FileNotFoundException, is FileSystemException, is LocalFileFailure ->
            return "[SEIKA-MOB-1005] " + t("File operation failed")
        is UnknownHostException -> return "[SEIKA-MOB-1006] " + t("Server address not found")
        is SSLException -> return "[SEIKA-MOB-1007] " + t("Secure connection failed")
        is SocketTimeoutException -> "[SEIKA-MOB-1008] " + t("Connection timed out")
        else -> "[SEIKA-MOB-1002] " + t("Connection failed")
    }
    return if (localAccessMissing && LocalRouteFailures.contains(error))
        message + ". " + t("Check local network access in Settings")
    else message
}

internal fun Obj.noteExpiry(now: Long = System.currentTimeMillis() / 1000): Obj {
    val ttl = optLong("expires_in")
    return put("access_expires_at", if (ttl > 0) now + ttl else 0L)
}

internal fun refreshBeforeConnect(expires: Long, now: Long = System.currentTimeMillis() / 1000) =
    expires > 0 && expires <= now + 30
