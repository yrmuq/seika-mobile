package io.github.yrmuq.seika

import android.os.Bundle
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.*
import org.json.JSONArray

/** Offline fixtures for the emulator. Only the debug manifest registers this activity. */
class SampleActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val screen = intent.getStringExtra("screen").orEmpty()
        val reference = screen.startsWith("reference-")
        val h = Hub(application)
        val a =
            Account(
                json(
                    "server" to "https://seika.invalid",
                    "installation" to if (reference) "reference" else "sample",
                    "user" to if (reference)
                        json("id" to "me", "display_name" to "Алексей Волков", "username" to "alex")
                    else json("id" to "me", "display_name" to "Alex"),
                ),
                h.vault,
            )
        val time = java.time.Instant.now().minusSeconds(10).toString()
        val missed =
            json("name" to "Ada", "initiator" to "ada", "started_at" to time, "wait_seconds" to 23)
        h.chats =
            listOf(
                json(
                    "id" to "1",
                    "kind" to "direct",
                    "members" to
                        JSONArray()
                            .put(
                                json(
                                    "user_id" to "ada",
                                    "display_name" to "Ada",
                                    "last_seen_form" to "feminine",
                                    "last_seen_at" to time,
                                )
                            ),
                    "name" to "Ada",
                    "last_call_history" to missed,
                    "last_message_at" to time,
                ),
                json(
                    "id" to "2",
                    "name" to "Studio",
                    "kind" to "group",
                    "last_message_preview" to "Design",
                    "unread_count" to 2,
                ),
                json(
                    "id" to "3",
                    "name" to "Weather",
                    "is_bot_dm" to true,
                    "last_message_preview" to "Sunny",
                ),
            )
        val draft = Draft(h, a, "1")
        val m = MobileModel()
        if (screen == "header") h.selected = "1"
        setContent {
            if (reference) {
                if (!application.hub.ready) return@setContent
                var prepared by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    prepareReference(h, a, intent.getStringExtra("theme").orEmpty(), screen)
                    if (screen == "reference-notifications" && intent.getBooleanExtra("checkStacks", false)) {
                        checkNotificationStacks(h, a)
                    }
                    if (screen == "reference-list") {
                        h.accounts = listOf(a)
                        h.active = a
                    }
                    if (screen == "reference-call" || screen == "reference-stream") {
                        // Only the isolated debug hub is populated. No room, permissions or network.
                        h.active = a
                        h.calls.owner = a
                        h.calls.chat = "1"
                        h.calls.retainChat()
                        if (screen == "reference-stream") {
                            // A stream must keep its own peer while the active list is unavailable.
                            h.chats = emptyList()
                            h.calls.shares = CallShares(listOf(ShareId("1", "reference")))
                        }
                        h.calls.started = java.time.Instant.now().minusSeconds(83)
                    }
                    prepared = true
                }
                if (!prepared) return@setContent
            } else if (screen == "header") {
                if (!application.hub.ready) return@setContent
                LaunchedEffect(Unit) { language(application, "ru") }
            }
            SeikaTheme(h.config) {
                val background = MaterialTheme.colorScheme.background
                window.SystemBars(MaterialTheme.colorScheme.surface, background)
                Surface(
                    Modifier.fillMaxSize().background(background).pageInsets(),
                    color = background,
                ) {
                    when (screen) {
                        "reference-login" -> Login(h, m)
                        "reference-list" -> AppPages(h, a, m)
                        "reference-directory" -> Home(h, a, m) { mode, _ ->
                            listOf(when (mode) {
                                0 -> json("id" to "1", "display_name" to "Лиза Миронова", "username" to "liza")
                                1 -> json("id" to "2", "name" to "Студия 12", "member_count" to 3)
                                else -> json("id" to "3", "name" to "Погода", "username" to "weather")
                            })
                        }
                        "reference-call", "reference-stream" -> CallPage(h)
                        "reference-chat", "header" -> Column { Conversation(h, a, "1") }
                        "reference-profile" -> Profile(h, a, h.chats.first { it.id == "1" }) { finish() }
                        "reference-appearance" -> Preferences(h, a, "Appearance") { finish() }
                        "reference-notifications" -> Preferences(h, a, "Notifications") { finish() }
                        "dev" ->
                            Column(
                                Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Developer(h)
                            }
                        "reference-settings", "settings" -> Preferences(h, a) { finish() }
                        "titles" -> Box {
                            val density = Density(LocalDensity.current.density, fontScale = 1.3f)
                            CompositionLocalProvider(LocalDensity provides density) {
                                Column(Modifier.width(310.dp).padding(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    fun post(title: String) = json("title" to title, "sender_user_id" to "ada", "created_at" to time)
                                    val button = json("sign" to "Открыть", "url" to "https://example.invalid")
                                    Bubble(h, a, post("Загрузка длинного файла завершена").put("buttons", JSONArray().put(button)), draft)
                                    Bubble(h, a, post("A long title without any buttons underneath"), draft)
                                }
                            }
                        }
                        "messages" ->
                            Column(
                                Modifier.safeDrawingPadding().padding(12.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                fun sample(text: String = "", mine: Boolean = false) =
                                    json(
                                        "body" to text,
                                        "sender_user_id" to if (mine) "me" else "ada",
                                        "created_at" to time,
                                    )
                                Bubble(h, a, sample().put("call_history", missed), draft)
                                Bubble(
                                    h,
                                    a,
                                    sample("See http://www.Example.invalid/page today", true),
                                    draft,
                                )
                                Bubble(h, a, sample("http://www.Example.invalid"), draft)
                                Bubble(
                                    h,
                                    a,
                                    sample("**Agenda** · [Notes](https://example.org)").put(
                                        "buttons",
                                        JSONArray().put(json("sign" to "Open notes", "url" to "https://example.org")),
                                    ),
                                    draft,
                                )
                                val files =
                                    JSONArray()
                                        .put(
                                            json(
                                                "filename" to "Meeting notes.pdf",
                                                "size_bytes" to 343040,
                                            )
                                        )
                                Bubble(h, a, sample("", true).put("attachments", files), draft)
                                val report =
                                    json(
                                        "filename" to
                                            "Very long quarterly financial report for December 2026.xlsx",
                                        "size_bytes" to 75534,
                                    )
                                Bubble(
                                    h,
                                    a,
                                    sample().put("attachments", JSONArray().put(report)),
                                    draft,
                                )
                            }
                        else -> Column { Home(h, a, m) }
                    }
                }
            }
        }
    }
}
