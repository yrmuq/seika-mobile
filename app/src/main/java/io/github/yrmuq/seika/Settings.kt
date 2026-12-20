package io.github.yrmuq.seika

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.*
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

private val Context.settingsStore by preferencesDataStore("preferences")
private var strings by mutableStateOf(emptyMap<String, String>())

fun t(english: String) = strings[english] ?: english

fun language(context: Context, lang: String) {
    val ru = lang == "ru" || lang.isBlank() && Locale.getDefault().language == "ru"
    strings =
        runCatching {
                context.assets
                    .open(if (ru) "Russian.ini" else "English.ini")
                    .bufferedReader()
                    .useLines { lines ->
                        lines
                            .mapNotNull { line ->
                                val items = line.removePrefix("\uFEFF").split(" = ", limit = 3)
                                if (
                                    items.size != 3 ||
                                        items[0].toIntOrNull() == null ||
                                        items[2].isBlank()
                                )
                                    null
                                else items[1] to items[2]
                            }
                            .toMap()
                    }
            }
            .getOrDefault(emptyMap())
}

val defaults =
    linkedMapOf(
        "settings_width" to 560,
        "chat_avatar" to 46,
        "header_avatar" to 40,
        "call_avatar" to 64,
        "card_width" to 146,
        "card_height" to 155,
        "profile_avatar" to 80,
        "message" to 16,
        "time" to 11,
        "preview" to 14,
        "heading" to 20,
        "menu" to 15,
        "chat_name" to 16,
        "action" to 14,
    )

class Settings(val context: Context, val scope: CoroutineScope) {
    private val map = mutableStateMapOf<String, String>()
    var rev by mutableIntStateOf(0)

    suspend fun load() {
        context.settingsStore.data.first().asMap().forEach { (k, v) -> map[k.name] = v.toString() }
        language(context, get("language"))
        rev++
    }

    operator fun get(k: String) = map[k].orEmpty()

    fun flag(k: String, default: Boolean = false) = get(k).toBooleanStrictOrNull() ?: default

    fun number(k: String, default: Int) = get(k).toIntOrNull() ?: default

    fun mode(a: Account) = get("${a.key}.mode").ifEmpty { "websocket" }

    operator fun set(k: String, v: String) {
        if (v.isEmpty()) map.remove(k) else map[k] = v
        if (k == "language") {
            language(context, v)
            rev++
        }
        scope.launch {
            context.settingsStore.edit {
                if (v.isEmpty()) it.remove(stringPreferencesKey(k))
                else it[stringPreferencesKey(k)] = v
            }
        }
    }

    fun metric(k: String) = number("dev.$k", defaults.getValue(k))

    fun change(k: String, v: Int) {
        val d = defaults.getValue(k)
        this["dev.$k"] = if (v == d) "" else v.coerceIn(if (d < 32) 9 else d / 2, d * 2).toString()
    }

    fun export(): Obj =
        json(
            "version" to 1,
            "platform" to "android",
            "values" to
                Obj(
                    defaults
                        .filterKeys { this["dev.$it"].isNotBlank() }
                        .mapValues { metric(it.key) }
                ),
        )

    fun import(obj: Obj) {
        require(
            obj.getInt("version") == 1 && obj.getString("platform") in setOf("android", "desktop")
        )
        val values = obj.getJSONObject("values")
        val changes = defaults.mapValues { (k, d) -> if (values.has(k)) values.getInt(k) else d }
        changes.forEach { (k, v) -> change(k, v) }
    }

    fun hasPin() = get("pin").isNotEmpty()

    private fun mac(code: String): ByteArray {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key =
            ks.getKey("pin", null) as? SecretKey
                ?: KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore")
                    .apply {
                        init(KeyGenParameterSpec.Builder("pin", KeyProperties.PURPOSE_SIGN).build())
                    }
                    .generateKey()
        return Mac.getInstance("HmacSHA256").run {
            init(key)
            doFinal(code.toByteArray())
        }
    }

    fun setPin(code: String) {
        require(code.isEmpty() || code.length in 4..12 && code.all(Char::isDigit))
        this["pin"] = if (code.isEmpty()) "" else Base64.encodeToString(mac(code), Base64.NO_WRAP)
    }

    fun verify(code: String) =
        MessageDigest.isEqual(mac(code), Base64.decode(get("pin"), Base64.DEFAULT))
}
