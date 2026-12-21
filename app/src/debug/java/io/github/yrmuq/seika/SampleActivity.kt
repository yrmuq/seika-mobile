package io.github.yrmuq.seika

import android.os.Bundle
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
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
        val h = Hub(application)
        val a =
            Account(
                json(
                    "server" to "https://seika.invalid",
                    "installation" to "sample",
                    "user" to json("id" to "me", "display_name" to "Alex"),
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
        val screen = intent.getStringExtra("screen")
        if (screen == "header") h.selected = "1"
        setContent {
            if (screen == "header") {
                if (!application.hub.ready) return@setContent
                LaunchedEffect(Unit) { language(application, "ru") }
            }
            MaterialTheme(
                colorScheme =
                    if (screen == "dev") dynamicLightColorScheme(application)
                    else
                        customTheme(
                            h.config,
                            if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(),
                        )
            ) {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                    when (screen) {
                        "header" -> Column { Conversation(h, a, "1") }
                        "dev" ->
                            Column(
                                Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Developer(h)
                            }
                        "settings" -> Preferences(h, a) { finish() }
                        "messages" ->
                            Column(
                                Modifier.padding(12.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                fun sample(text: String = "", mine: Boolean = false) =
                                    json(
                                        "content" to text,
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
                                    sample("**Agenda** · [Notes](https://example.org)"),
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
