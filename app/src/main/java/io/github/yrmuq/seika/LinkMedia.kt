package io.github.yrmuq.seika

import android.content.Context
import java.io.File
import java.net.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

fun publicAddress(ip: InetAddress): Boolean {
    if (
        ip.isAnyLocalAddress ||
            ip.isLoopbackAddress ||
            ip.isSiteLocalAddress ||
            ip.isLinkLocalAddress ||
            ip.isMulticastAddress
    )
        return false
    val (a, b, c, d) = ip.address.map { it.toInt() and 255 }
    if (ip is Inet6Address)
        return a in 32..63 && !(a == 32 && (b == 2 || b == 1 && (c < 2 || c == 13 && d == 184)))
    return a in 1..223 &&
        !(a == 100 && b in 64..127 ||
            a == 198 && (b in 18..19 || b == 51 && c == 100) ||
            a == 192 && b == 0 ||
            a == 203 && b == 0 && c == 113)
}

// The preview client must stay independent of the authenticated account transport.
private val anonymous by lazy {
    OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val addresses = Dns.SYSTEM.lookup(hostname)
                    if (addresses.isEmpty() || addresses.any { !publicAddress(it) })
                        throw UnknownHostException()
                    return addresses
                }
            }
        )
        .followRedirects(false)
        .callTimeout(7, TimeUnit.SECONDS)
        .build()
}

private data class Download(val url: HttpUrl, val data: ByteArray, val image: Boolean)

private fun fetch(raw: String, allowPage: Boolean): Download? {
    var url = raw.toHttpUrlOrNull() ?: return null
    if (!url.isHttps && url.port == 80) url = url.newBuilder().scheme("https").port(443).build()
    repeat(5) {
        if (
            !url.isHttps ||
                url.port != 443 ||
                url.username.isNotEmpty() ||
                url.password.isNotEmpty()
        )
            return null
        // OkHttp can skip its DNS callback for literal addresses.
        if (
            (':' in url.host || url.host.all { it.isDigit() || it == '.' }) &&
                !publicAddress(InetAddress.getByName(url.host))
        )
            return null
        anonymous.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (r.isRedirect) {
                url = url.resolve(r.header("Location") ?: return null) ?: return null
            } else {
                if (!r.isSuccessful) return null
                val body = r.body ?: return null
                val image = body.contentType()?.type == "image"
                if (!image && (!allowPage || body.contentType()?.subtype != "html")) return null
                val limit = if (image) 4194304L else 262144L
                val source = body.source()
                if (source.request(limit + 1) && image) return null
                return Download(url, source.readByteArray(minOf(limit, source.buffer.size)), image)
            }
        }
    }
    return null
}

data class Metadata(val image: String?, val icon: String?)

fun metadata(base: String, html: String): Metadata {
    val doc = Jsoup.parse(html)
    val origin = base.toHttpUrlOrNull()
    fun resolve(value: String) =
        value
            .trim()
            .takeIf { it.isNotBlank() }
            ?.let { origin?.resolve(it) }
            ?.takeIf { it.isHttps && it != origin }
            ?.toString()
    val tags = doc.select("meta[content]")
    fun find(keys: Set<String>) = tags.firstNotNullOfOrNull {
        if (it.attr("property").ifEmpty { it.attr("name") }.lowercase() in keys)
            resolve(it.attr("content"))
        else null
    }
    return Metadata(
        find(setOf("og:image", "og:image:url", "og:image:secure_url"))
            ?: find(setOf("twitter:image", "twitter:image:src")),
        doc.select("link[rel~=\\bicon\\b]").firstNotNullOfOrNull { resolve(it.attr("href")) },
    )
}

data class LinkMedia(val image: ByteArray? = null, val icon: ByteArray? = null) {
    fun complete(picture: Boolean) = if (picture) image != null else icon != null
}

@Volatile private var externalMediaDir: File? = null

fun initLinkMediaCache(context: Context) {
    externalMediaDir = File(mediaCacheDir(context), "external_media")
}

private val cache by lazy {
    object : android.util.LruCache<String, LinkMedia>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: LinkMedia) =
            1024 + (value.image?.size ?: 0) + (value.icon?.size ?: 0)
    }
}
private val loading = Dispatchers.IO.limitedParallelism(3)

fun cachedLinkMedia(url: String, picture: Boolean, inlineImage: Boolean = false): LinkMedia? =
    cache.get("$url/$picture/$inlineImage")

fun clearLinkMediaCache(context: Context) {
    cache.evictAll()
    File(mediaCacheDir(context), "external_media").deleteRecursively()
}

private fun writeMediaAtomically(target: File, bytes: ByteArray) {
    runCatching {
        target.parentFile?.mkdirs()
        val tmp = File.createTempFile("ext", null, target.parentFile)
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) target.writeBytes(bytes)
        } finally {
            tmp.delete()
        }
    }
}

suspend fun linkMedia(url: String, picture: Boolean, inlineImage: Boolean = false) =
    withContext(loading) {
        val key = "$url/$picture/$inlineImage"
        cache.get(key)?.let {
            return@withContext it
        }
        val dir = externalMediaDir
        val hash = if (dir != null) cacheKeyHash(key) else null
        if (dir != null && hash != null) {
            val imgFile = File(dir, "$hash.img")
            val icoFile = File(dir, "$hash.ico")
            val diskImg =
                if (picture && imgFile.isFile && imgFile.length() > 0) {
                    runCatching { imgFile.readBytes() }.getOrNull()?.also {
                        runCatching { imgFile.setLastModified(System.currentTimeMillis()) }
                    }
                } else null
            val diskIco =
                if (!inlineImage && icoFile.isFile && icoFile.length() > 0) {
                    runCatching { icoFile.readBytes() }.getOrNull()?.also {
                        runCatching { icoFile.setLastModified(System.currentTimeMillis()) }
                    }
                } else null
            if (LinkMedia(diskImg, diskIco).complete(picture)) {
                return@withContext LinkMedia(diskImg, diskIco).also { cache.put(key, it) }
            }
        }
        fun image(src: String?) = src?.let { runCatching { fetch(it, false)?.data }.getOrNull() }
        val video = preview(url)
        val page =
            if (picture && !inlineImage && video == null)
                runCatching { fetch(url, true) }.getOrNull()
            else null
        ensureActive()
        val meta =
            page
                ?.takeUnless { it.image }
                ?.let { metadata(it.url.toString(), it.data.decodeToString()) }
        val data =
            when {
                !picture -> null
                inlineImage -> image(url)
                video != null -> image(video)
                page?.image == true -> page.data
                else -> image(meta?.image)
            }
        ensureActive()
        val icon =
            if (inlineImage) null
            else
                image(
                    meta?.icon
                        ?: if (video != null) "https://www.youtube.com/favicon.ico"
                        else
                            (page?.url ?: url.toHttpUrlOrNull())
                                ?.resolve("/favicon.ico")
                                ?.toString()
                )
        if (dir != null && hash != null) {
            if (data != null && data.isNotEmpty()) writeMediaAtomically(File(dir, "$hash.img"), data)
            if (icon != null && icon.isNotEmpty()) writeMediaAtomically(File(dir, "$hash.ico"), icon)
        }
        LinkMedia(data, icon).also { if (it.complete(picture)) cache.put(key, it) }
    }
