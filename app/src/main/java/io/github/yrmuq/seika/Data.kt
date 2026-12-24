package io.github.yrmuq.seika

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.room.*
import java.io.File
import java.security.KeyStore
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
    str("name").ifBlank {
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

    @androidx.room.Transaction
    suspend fun stage(row: Local, chat: String) {
        put(row)
        delete(row.account, "draft/$chat")
    }
}

@Database(entities = [Local::class], version = 1, exportSchema = false)
abstract class Store : RoomDatabase() {
    abstract fun cache(): Cache
}

class Vault(context: Context) {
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
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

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
    @Volatile var removed = false
    val sending = Mutex()
    private val lock = Mutex()
    private val client =
        transport
            .newBuilder()
            .addInterceptor { chain ->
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

    fun socket(listener: WebSocketListener): WebSocket {
        val url =
            "$server/api/v1/ws".toHttpUrl().newBuilder().addQueryParameter("token", access).build()
        return client.newWebSocket(Request.Builder().url(url).build(), listener)
    }

    suspend fun persist() =
        withContext(Dispatchers.IO) { lock.withLock { if (!removed) vault.write(key, data) } }

    suspend fun forget() =
        withContext(Dispatchers.IO) {
            lock.withLock {
                removed = true
                vault.write(key, null)
            }
        }

    suspend fun refresh(old: String = access) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (old == access && !removed) {
                    val updated =
                        Obj(
                            api.send(
                                    "auth/refresh",
                                    json("refresh_token" to data.getString("refresh_token"))
                                        .toString()
                                        .toRequestBody(type),
                                )
                                .string()
                        )
                    for (k in updated.keys()) data.put(k, updated.get(k))
                    gender = user.str("gender")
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
        Obj(request(route, "POST", body).ifBlank { "{}" })

    suspend fun list(route: String) = JSONArray(request(route)).objects()

    var avatarRevision by androidx.compose.runtime.mutableIntStateOf(0)

    suspend fun changeAvatar(route: String, bytes: ByteArray) {
        require(bytes.size in 1..5242880)
        val body =
            MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("avatar", "avatar", bytes.toRequestBody())
                .build()
        auth { api.send("$route/avatar", body).close() }
        avatarRevision++
    }

    suspend fun avatar(path: String): ByteArray =
        withContext(Dispatchers.IO) {
            require(path.matches(Regex("/api/v1/(users|bots|chats)/[a-fA-F0-9-]+/avatar")))
            auth { api.read(path.removePrefix("/api/v1/")).use { it.bytes() } }
        }

    suspend fun proxiedImage(url: String): ByteArray =
        withContext(Dispatchers.IO) {
            auth {
                api.read("bots/image-proxy?url=" + android.net.Uri.encode(url)).use { it.bytes() }
            }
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

    suspend fun file(context: Context, id: String): File =
        withContext(Dispatchers.IO) {
            UUID.fromString(id)
            val target = File(context.cacheDir, "$key/$id")
            if (target.isFile) {
                target.setLastModified(System.currentTimeMillis())
                return@withContext target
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
                        it.body!!.byteStream().use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out) }
                        }
                    }
                }
                check(tmp.renameTo(target))
                target
            } finally {
                tmp.delete()
            }
        }
}
