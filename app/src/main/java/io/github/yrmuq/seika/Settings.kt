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

internal val Context.seikaLabel get() = applicationInfo.loadLabel(packageManager).toString()

private val placeholder = Regex("""\{[a-zA-Z0-9_]+\}|%(?:[0-9]+[$])?[a-zA-Z]""")

internal fun localizedValue(original: String, translation: String): String {
    fun markers(text: String) = placeholder.findAll(text).map { it.value }.sorted().toList()
    return if (translation.isNotBlank() && markers(original) == markers(translation)) translation else original
}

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
                                else items[1] to localizedValue(items[1], items[2])
                            }
                            .toMap()
                    }
            }
            .getOrDefault(emptyMap())
}

val defaults =
    linkedMapOf(
        "settings_width" to 560,
        "tabs_height" to 48,
        "chat_header_height" to 69,
        "chat_row_height" to 67,
        "message_footer_gap" to 4,
        "link_height" to 34,
        "site_icon" to 18,
        "chat_avatar" to 46,
        "header_avatar" to 39,
        "call_avatar" to 64,
        "card_width" to 146,
        "card_height" to 155,
        "profile_avatar" to 96,
        "message_avatar" to 35,
        "people_avatar" to 44,
        "bot_avatar" to 72,
        "read_avatar" to 24,
        "wave_width" to 204,
        "wave_height" to 30,
        "card_padding" to 14,
        "message" to 16,
        "time" to 12,
        "preview" to 14,
        "heading" to 22,
        "menu" to 15,
        "chat_name" to 15,
        "action" to 14,
        "tab" to 14,
        "section" to 13,
        "badge" to 12,
        "pin_digit" to 26,
        "author" to 15,
        "filename" to 14,
        "bytes" to 12,
        "participant" to 15,
        "status" to 13,
        "code" to 14,
        "ring" to 15,
        "call_status" to 12,
        "link" to 14,
        "composer" to 16,
        "bot_button" to 14,
    )

fun metricRange(k: String): IntRange =
    when (k) {
        "tabs_height" -> 32..88
        "chat_header_height" -> 48..144
        "chat_row_height" -> 46..180
        "message_footer_gap" -> 0..40
        "link_height" -> 26..100
        "site_icon" -> 12..60
        "badge" -> 9..28
        "chat_avatar" -> 23..100
        "message_avatar" -> 9..70
        "profile_avatar" -> 40..192
        "card_padding" -> 9..28
        "chat_name" -> 9..32
        else -> defaults.getValue(k).let { (if (it < 32) 9 else it / 2)..it * 2 }
    }

class Settings(val context: Context, val scope: CoroutineScope) {
    private val map = mutableStateMapOf<String, String>()
    var rev by mutableIntStateOf(0)

    suspend fun load() {
        loadValues(context.settingsStore.data.first().asMap().entries.associate { (k, v) -> k.name to v.toString() })
    }

    internal fun loadValues(values: Map<String, String>) {
        map.putAll(values)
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

    fun metric(k: String) = number("dev.$k", defaults.getValue(k)).coerceIn(metricRange(k))

    fun change(k: String, v: Int) {
        val d = defaults.getValue(k)
        val next = v.coerceIn(metricRange(k))
        this["dev.$k"] = if (next == d) "" else next.toString()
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
        require(code.isEmpty() || code.length in pinSizes && code.all(Char::isDigit))
        val values =
            mutableMapOf(
                "pin" to
                    if (code.isEmpty()) "" else Base64.encodeToString(mac(code), Base64.NO_WRAP),
                "digits" to if (code.isEmpty()) "" else code.length.toString(),
            )
        if (code.isEmpty()) values["biometric"] = ""
        map.putAll(values)
        scope.launch {
            context.settingsStore.edit { p ->
                values.forEach { (k, v) ->
                    if (v.isEmpty()) p.remove(stringPreferencesKey(k))
                    else p[stringPreferencesKey(k)] = v
                }
            }
        }
    }

    var until by mutableLongStateOf(0L)
    private var attempts = 0

    fun blocked() = android.os.SystemClock.elapsedRealtime() < until

    fun checkPin(code: String): Boolean {
        if (blocked()) return false
        if (verify(code)) {
            attempts = 0
            if (number("digits", 0) == 0) this["digits"] = code.length.toString()
            return true
        }
        if (++attempts >= 5) {
            until = android.os.SystemClock.elapsedRealtime() + 30000
            attempts = 0
        }
        return false
    }

    private fun verify(code: String) =
        MessageDigest.isEqual(mac(code), Base64.decode(get("pin"), Base64.DEFAULT))
}
