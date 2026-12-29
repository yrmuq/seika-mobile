package io.github.yrmuq.seika

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.room.*
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Url

typealias Obj = JSONObject

fun json(vararg fields: Pair<String, Any?>) =
    Obj().apply { fields.forEach { put(it.first, it.second) } }

fun Obj.str(name: String) = if (isNull(name)) "" else optString(name)

val Obj.id
    get() = str("id")

fun JSONArray.objects() = List(length()) { getJSONObject(it) }

fun Obj.items(name: String) = optJSONArray(name)?.objects().orEmpty()

fun Obj.peer(user: String) = items("members").firstOrNull { it.str("user_id") != user }

fun Obj.title(user: String) =
    if (optBoolean("peer_deleted")) t("Deleted account")
    else str("name").ifBlank {
        peer(user)?.str("display_name") ?: items("bots").firstOrNull()?.str("name").orEmpty()
    }

fun uuid() = UUID.randomUUID().toString()

@Entity(primaryKeys = ["account", "slot"])
data class Local(val account: String, val slot: String, val value: String)

@Dao
interface Cache {
    @androidx.room.Query("SELECT value FROM Local WHERE account=:account AND slot=:slot")
    suspend fun get(account: String, slot: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: Local)

    @androidx.room.Query("DELETE FROM Local WHERE account=:account AND slot=:slot")
    suspend fun delete(account: String, slot: String)

    @androidx.room.Query("DELETE FROM Local WHERE account=:account")
    suspend fun purge(account: String)

    @androidx.room.Query(
        "SELECT * FROM Local WHERE account=:account AND slot LIKE 'out/%' ORDER BY slot"
    )
    suspend fun queue(account: String): List<Local>

    @androidx.room.Query(
        "SELECT * FROM Local WHERE account=:account AND slot LIKE 'out/%' ORDER BY slot"
    )
    fun pending(account: String): kotlinx.coroutines.flow.Flow<List<Local>>

    @androidx.room.Query("SELECT * FROM Local WHERE account=:account AND slot LIKE 'read/%'")
    suspend fun pendingReads(account: String): List<Local>

    @androidx.room.Transaction
    suspend fun recordRead(row: Local) {
        if (row.value > get(row.account, row.slot).orEmpty()) put(row)
    }

    @androidx.room.Query("DELETE FROM Local WHERE account=:account AND slot=:slot AND value=:value")
    suspend fun deleteUnchanged(account: String, slot: String, value: String): Int

    @androidx.room.Query(
        "SELECT * FROM Local WHERE account=:account AND (slot LIKE 'draft/%' OR slot LIKE 'out/%')"
    )
    suspend fun staged(account: String): List<Local>

    @androidx.room.Transaction
    suspend fun recover(row: Local, draft: Local): Boolean {
        require(row.account == draft.account && row.slot.startsWith("out/"))
        require(draft.slot == "draft/" + Obj(row.value).getString("chat"))
        if (get(draft.account, draft.slot)?.let { Obj(it).hasDraftContent() } == true) return false
        if (deleteUnchanged(row.account, row.slot, row.value) != 1) return false
        put(draft)
        return true
    }

    @androidx.room.Transaction
    suspend fun removeOutgoing(account: String, chats: List<String>): List<Local> {
        val removed = queue(account).filter { Obj(it.value).str("chat") in chats }
        removed.forEach { delete(account, it.slot) }
        return removed
    }

    @androidx.room.Transaction
    suspend fun stage(row: Local, chat: String, restore: String?) {
        put(row)
        if (restore == null) delete(row.account, "draft/$chat")
        else put(Local(row.account, "draft/$chat", restore))
    }
}

@Database(entities = [Local::class], version = 1, exportSchema = false)
abstract class Store : RoomDatabase() {
    abstract fun cache(): Cache
}

class Vault(internal val context: Context) {
    private val files = context.getSharedPreferences("sessions", Context.MODE_PRIVATE)
    private val key by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey("sessions", null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore")
                .apply {
                    init(
                        KeyGenParameterSpec.Builder(
                                "sessions",
                                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                            )
                            .setBlockModes("GCM")
                            .setEncryptionPaddings("NoPadding")
                            .build()
                    )
                }
                .generateKey()
    }

    fun write(id: String, item: Obj?) {
        if (item == null) {
            files.edit().remove(id).commit()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(id.toByteArray())
        val data = cipher.iv + cipher.doFinal(item.toString().toByteArray())
        check(files.edit().putString(id, Base64.encodeToString(data, Base64.NO_WRAP)).commit())
    }

    fun all() =
        files.all.mapNotNull { (id, v) ->
            runCatching {
                val bytes = Base64.decode(v as String, Base64.DEFAULT)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
                cipher.updateAAD(id.toByteArray())
                Obj(String(cipher.doFinal(bytes, 12, bytes.size - 12)))
            }
                .getOrNull()
        }
}

interface Endpoints {
    @GET suspend fun read(@Url url: String): ResponseBody

    @POST suspend fun send(@Url url: String, @Body body: RequestBody): ResponseBody

    @PATCH suspend fun edit(@Url url: String, @Body body: RequestBody): ResponseBody

    @PUT suspend fun update(@Url url: String, @Body body: RequestBody): ResponseBody

    @DELETE suspend fun remove(@Url url: String): ResponseBody
}

private val type = "application/json".toMediaType()
private val transport =
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .eventListener(LocalRouteFailures)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

internal fun dropIdleConnections() = transport.connectionPool.evictAll()

fun origin(raw: String): String {
    val url = (if ("://" in raw) raw else "https://$raw").toHttpUrl()
    require(
        url.isHttps &&
            url.username.isEmpty() &&
            url.password.isEmpty() &&
            url.encodedPath == "/" &&
            url.query == null &&
            url.fragment == null
    )
    return url.toString().trimEnd('/')
}

class Account(val data: Obj, private val vault: Vault) {
    val server = origin(data.getString("server"))
    val key = data.getString("installation")
    val user
        get() = data.getJSONObject("user")

    var gender by
        androidx.compose.runtime.mutableStateOf(data.optJSONObject("user")?.str("gender").orEmpty())
    val uid
        get() = user.id

    @Volatile private var access = data.str("access_token")
    @Volatile private var expiresAt = data.optLong("access_expires_at")
    @Volatile var removed = false
    @Volatile var signingOut = false
    val sending = Mutex()
    val reading = Mutex()
    private val lock = Mutex()
    private val host = server.toHttpUrl().host
    private val client =
        transport
            .newBuilder()
            .dns(ServerDns(vault.context, host))
            .addInterceptor { chain ->
                // Numeric literals bypass the HTTP client's DNS lookup.
                if (needsLocalAccess(vault.context) && android.net.InetAddresses.isNumericAddress(host) &&
                    localAddress(android.net.InetAddresses.parseNumericAddress(host))) throw LocalAccessRequired()
                val r = chain.request()
                require(r.url.toString().startsWith("$server/api/v1/"))
                chain.proceed(
                    if (access.isBlank()) r
                    else r.newBuilder().header("Authorization", "Bearer $access").build()
                )
            }
            .build()
    private val api =
        Retrofit.Builder()
            .baseUrl("$server/api/v1/")
            .client(client)
            .build()
            .create(Endpoints::class.java)

    suspend fun prepareSocket() {
        val token = access
        if (refreshBeforeConnect(expiresAt)) refresh(token)
    }

    suspend fun refreshSocket(socket: WebSocket) {
        // A concurrent HTTP request may already have rotated this socket's token.
        refresh(socket.request().url.queryParameter("token") ?: return)
    }

    fun socket(listener: WebSocketListener): WebSocket {
        val url =
            "$server/api/v1/ws".toHttpUrl().newBuilder().addQueryParameter("token", access).build()
        return client.newWebSocket(Request.Builder().url(url).build(), listener)
    }

    suspend fun persist() =
        withContext(Dispatchers.IO) { lock.withLock { if (!removed) vault.write(key, data) } }

    suspend fun replaceWith(next: Account) {
        lock.withLock {
            check(!removed && !signingOut && next.key == key)
            next.persist()
            removed = true
        }
    }

    suspend fun forget(): String? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (removed) return@withLock null
                // Read the final token after any in-flight rotation and prevent a later refresh.
                removed = true
                vault.write(key, null)
                data.str("refresh_token").ifBlank { null }
            }
        }

    private suspend fun refresh(old: String) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (old != access || removed) return@withLock
                // Once the server consumes the refresh token, persist its replacement even
                // if the screen was closed or the reconnecting socket was cancelled.
                withContext(NonCancellable) {
                    val updated =
                        Obj(
                            api.send(
                                    "auth/refresh",
                                    json("refresh_token" to data.getString("refresh_token"))
                                        .toString()
                                        .toRequestBody(type),
                                )
                                .string()
                        ).noteExpiry()
                    for (k in updated.keys()) data.put(k, updated.get(k))
                    gender = user.str("gender")
                    expiresAt = data.optLong("access_expires_at")
                    access = data.getString("access_token")
                    vault.write(key, data)
                }
            }
        }

    private suspend fun <T> auth(block: suspend () -> T): T {
        val token = access
        return try {
            block()
        } catch (e: retrofit2.HttpException) {
            if (e.code() != 401 || token.isEmpty()) throw e
            refresh(token)
            block()
        }
    }

    suspend fun request(route: String, method: String = "GET", body: Obj = Obj()): String =
        withContext(Dispatchers.IO) {
            val payload = body.toString().toRequestBody(type)
            auth {
                when (method) {
                    "GET" -> api.read(route)
                    "POST" -> api.send(route, payload)
                    "PATCH" -> api.edit(route, payload)
                    "PUT" -> api.update(route, payload)
                    "DELETE" -> api.remove(route)
                    else -> error("Invalid method")
                }.use { it.string() }
            }
        }

    suspend fun post(route: String, body: Obj = Obj()) =
        withContext(Dispatchers.IO) { Obj(request(route, "POST", body).ifBlank { "{}" }) }

    suspend fun list(route: String) =
        withContext(Dispatchers.IO) { JSONArray(request(route)).objects() }

    var avatarRevision by androidx.compose.runtime.mutableIntStateOf(0)

    suspend fun changeAvatar(route: String, bytes: ByteArray) {
        require(bytes.size in 1..5242880)
        val body =
            MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("avatar", "avatar", bytes.toRequestBody())
                .build()
        auth { api.send("$route/avatar", body).close() }
        AvatarCache.evictMemory(key)
        avatarRevision++
    }

    suspend fun avatar(path: String): ByteArray =
        withContext(Dispatchers.IO) {
            require(path.matches(Regex("/api/v1/(users|bots|chats)/[a-fA-F0-9-]+/avatar")))
            auth { api.read(path.removePrefix("/api/v1/")).use { it.bytes() } }
        }

    fun cachedFile(context: Context, id: String): File? {
        if (runCatching { UUID.fromString(id) }.isFailure) return null
        val target = File(mediaCacheDir(context), "$key/$id")
        if (target.isFile) return target
        val legacy = File(context.cacheDir, "$key/$id")
        return legacy.takeIf { it.isFile }
    }

    suspend fun upload(chat: String, file: File): Obj =
        withContext(Dispatchers.IO) {
            val multi =
                MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("chat_id", chat)
                    .addFormDataPart("file", file.name, file.asRequestBody())
                    .build()
            auth { Obj(api.send("files", multi).string()) }
        }

    suspend fun file(context: Context, id: String, maxBytes: Long? = null): File =
        withContext(Dispatchers.IO) {
            UUID.fromString(id)
            val target = File(mediaCacheDir(context), "$key/$id")
            if (target.isFile) {
                target.setLastModified(System.currentTimeMillis())
                return@withContext target
            }
            val legacy = File(context.cacheDir, "$key/$id")
            if (legacy.isFile) {
                target.parentFile!!.mkdirs()
                if (legacy.renameTo(target)) {
                    target.setLastModified(System.currentTimeMillis())
                    return@withContext target
                }
                legacy.setLastModified(System.currentTimeMillis())
                return@withContext legacy
            }
            target.parentFile!!.mkdirs()
            val tmp = File.createTempFile("download", null, target.parentFile)
            try {
                auth {
                    val r =
                        client
                            .newCall(Request.Builder().url("$server/api/v1/files/$id").build())
                            .execute()
                    r.use {
                        if (it.code == 401)
                            throw retrofit2.HttpException(
                                retrofit2.Response.error<Any>(401, it.body!!)
                            )
                        check(it.isSuccessful)
                        val body = it.body!!
                        if (maxBytes != null) {
                            require(body.contentLength() <= maxBytes && !body.source().request(maxBytes + 1))
                        }
                        body.byteStream().use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out) }
                        }
                    }
                }
                check(!removed && tmp.renameTo(target))
                target
            } finally {
                tmp.delete()
            }
        }
}

fun mediaCacheDir(context: Context): File = File(context.filesDir, "media_cache")

internal fun cacheKeyHash(value: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

object AvatarCache {
    private const val REVALIDATE_MS = 5 * 60 * 1000L

    private val bytesCache =
        object : LruCache<String, ByteArray>(16 * 1024 * 1024) {
            override fun sizeOf(key: String, value: ByteArray) = value.size.coerceAtLeast(1)
        }

    private val bitmapCache =
        object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
            override fun sizeOf(key: String, value: ImageBitmap) =
                (value.width * value.height * 4).coerceAtLeast(1024)
        }

    private val checking = Collections.synchronizedSet(HashSet<String>())

    private fun bytesKey(accountKey: String, path: String) = "$accountKey|$path"

    private fun bitmapKey(accountKey: String, path: String, revision: Int, px: Int) =
        "$accountKey|$path|$revision|$px"

    private fun diskFile(context: Context, accountKey: String, path: String): File =
        File(File(File(mediaCacheDir(context), accountKey), "avatars"), "${cacheKeyHash(path)}.img")

    fun peekBitmap(accountKey: String, path: String, revision: Int, px: Int): ImageBitmap? =
        bitmapCache.get(bitmapKey(accountKey, path, revision, px))

    fun putBitmap(
        accountKey: String,
        path: String,
        revision: Int,
        px: Int,
        bitmap: ImageBitmap,
    ) {
        bitmapCache.put(bitmapKey(accountKey, path, revision, px), bitmap)
    }

    fun evictMemory(accountKey: String) {
        val prefix = "$accountKey|"
        bytesCache.snapshot().keys.filter { it.startsWith(prefix) }.forEach {
            bytesCache.remove(it)
        }
        bitmapCache.snapshot().keys.filter { it.startsWith(prefix) }.forEach {
            bitmapCache.remove(it)
        }
        synchronized(checking) { checking.removeAll { it.startsWith(prefix) } }
    }

    fun evictAccount(context: Context, accountKey: String) {
        evictMemory(accountKey)
        File(File(mediaCacheDir(context), accountKey), "avatars").deleteRecursively()
    }

    private fun writeDisk(target: File, bytes: ByteArray) {
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File.createTempFile("avatar", null, target.parentFile)
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) target.writeBytes(bytes)
            } finally {
                tmp.delete()
            }
        }
    }

    suspend fun loadBytes(context: Context, account: Account, path: String): ByteArray? {
        val key = bytesKey(account.key, path)
        bytesCache.get(key)?.let {
            return it
        }
        return withContext(Dispatchers.IO) {
            val file = diskFile(context, account.key, path)
            if (file.isFile && file.length() > 0) {
                val diskBytes = runCatching { file.readBytes() }.getOrNull()
                if (diskBytes != null && diskBytes.isNotEmpty()) {
                    // File time records the last validation, not the last cache hit.
                    bytesCache.put(key, diskBytes)
                    return@withContext diskBytes
                }
            }
            val fresh = runCatching { account.avatar(path) }.getOrNull() ?: return@withContext null
            if (fresh.isEmpty()) return@withContext null
            writeDisk(file, fresh)
            bytesCache.put(key, fresh)
            fresh
        }
    }

    suspend fun revalidateIfNeeded(context: Context, account: Account, path: String): ByteArray? {
        val key = bytesKey(account.key, path)
        return withContext(Dispatchers.IO) {
            if (!checking.add(key)) return@withContext null
            try {
                val file = diskFile(context, account.key, path)
                if (file.isFile && System.currentTimeMillis() - file.lastModified() in 0 until REVALIDATE_MS)
                    return@withContext null
                val fresh = runCatching { account.avatar(path) }.getOrNull() ?: return@withContext null
                if (fresh.isEmpty() || account.removed || account.signingOut) return@withContext null
                val previous = bytesCache.get(key)
                if (file.isFile && previous != null && previous.contentEquals(fresh)) {
                    file.setLastModified(System.currentTimeMillis())
                    return@withContext null
                }
                writeDisk(file, fresh)
                bytesCache.put(key, fresh)
                val prefix = "${account.key}|$path|"
                bitmapCache.snapshot().keys.filter { it.startsWith(prefix) }.forEach { bitmapCache.remove(it) }
                fresh
            } finally {
                checking.remove(key)
            }
        }
    }

    fun decodeSquareBitmap(bytes: ByteArray, px: Int): ImageBitmap? =
        runCatching {
                val target = px.coerceAtLeast(32)
                val decoded =
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) {
                        decoder,
                        info,
                        _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val srcW = info.size.width.coerceAtLeast(1)
                        val srcH = info.size.height.coerceAtLeast(1)
                        val minSide = minOf(srcW, srcH)
                        if (minSide > target) {
                            val scale = target.toFloat() / minSide
                            decoder.setTargetSize(
                                (srcW * scale).toInt().coerceAtLeast(target),
                                (srcH * scale).toInt().coerceAtLeast(target),
                            )
                        }
                    }
                val side = minOf(decoded.width, decoded.height)
                val cropped =
                    if (decoded.width != decoded.height) {
                        Bitmap.createBitmap(
                            decoded,
                            (decoded.width - side) / 2,
                            (decoded.height - side) / 2,
                            side,
                            side,
                        )
                    } else decoded
                val scaled =
                    if (cropped.width > target || cropped.height > target) {
                        Bitmap.createScaledBitmap(cropped, target, target, true)
                    } else cropped
                if (cropped !== decoded && scaled !== cropped) cropped.recycle()
                if (scaled !== decoded) decoded.recycle()
                scaled.asImageBitmap()
            }
            .getOrNull()

    suspend fun loadBitmap(
        context: Context,
        account: Account,
        path: String,
        revision: Int,
        px: Int,
    ): ImageBitmap? {
        peekBitmap(account.key, path, revision, px)?.let {
            return it
        }
        val bytes = loadBytes(context, account, path) ?: return null
        val decoded = withContext(Dispatchers.Default) { decodeSquareBitmap(bytes, px) }
            ?: return null
        putBitmap(account.key, path, revision, px, decoded)
        return decoded
    }
}
