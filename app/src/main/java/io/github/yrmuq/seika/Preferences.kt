package io.github.yrmuq.seika

import android.Manifest.permission.*
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.io.File
import java.time.*
import kotlin.math.roundToInt
import kotlinx.coroutines.*

@Composable
fun Toggle(s: Settings, k: String, label: String, default: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(t(label), Modifier.weight(1f))
        Switch(s.flag(k, default), { s[k] = it.toString() })
    }
}

@Composable
fun Choice(label: String, v: String, options: Map<String, String>, change: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(t(label), Modifier.weight(1f))
        Box {
            TextButton({ menu = true }) {
                Text(t(options[v] ?: options.values.first()))
                Icon(Icons.Default.ArrowDropDown, null)
            }
            DropdownMenu(menu, { menu = false }) {
                for ((id, name) in options) DropdownMenuItem(
                    text = { Text(t(name)) },
                    onClick = {
                        menu = false
                        change(id)
                    },
                )
            }
        }
    }
}

@Composable
fun Range(
    s: Settings,
    k: String,
    label: String,
    init: Int,
    max: Int,
    suffix: String = "%",
    update: () -> Unit = {},
) {
    val v = s.number(k, init)
    Row {
        Text(t(label), Modifier.weight(1f))
        Text("$v$suffix")
    }
    Slider(
        v.toFloat(),
        {
            s[k] = it.roundToInt().toString()
            update()
        },
        valueRange = 0f..max.toFloat(),
    )
}

@Composable
fun Preferences(h: Hub, a: Account, close: () -> Unit) {
    val s = h.config
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf("General") }
    val tabs =
        listOf(
            "General",
            "Theme",
            "Sound",
            "Camera",
            "Notifications",
            "Privacy",
            "Storage",
            "About",
        ) + if (s.flag("dev")) listOf("Dev") else emptyList()
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Tool(Icons.Default.Close, "Close", action = close)
            Heading(t("Settings"))
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (name in tabs) FilterChip(tab == name, { tab = name }, label = { Text(t(name)) })
        }
        key(tab) {
            Column(
                Modifier.widthIn(max = s.metric("settings_width").dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (tab) {
                    "General" -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Avatar(
                                a,
                                a.user,
                                a.user.str("display_name"),
                                s.metric("profile_avatar"),
                            )
                            Column {
                                Heading(a.user.str("display_name"))
                                Text("@" + a.user.str("username"))
                            }
                        }
                        var name by remember { mutableStateOf(a.user.str("display_name")) }
                        Form(name, "Name") { name = it }
                        if (name != a.user.str("display_name"))
                            Button({
                                h.task {
                                    val user =
                                        Obj(
                                            a.request(
                                                "users/me",
                                                "PATCH",
                                                json("display_name" to name),
                                            )
                                        )
                                    a.data.put("user", user)
                                    a.persist()
                                    h.reload()
                                    close()
                                }
                            }) {
                                Text(t("Save"))
                            }
                        Choice(
                            "Language",
                            s["language"],
                            mapOf("" to "System", "en" to "English", "ru" to "Русский"),
                        ) {
                            s["language"] = it
                        }
                        Toggle(s, "pip", "Auto PiP", true)
                        Toggle(s, "external", "External images", true)
                        Toggle(s, "screenAudio", "Share device audio")
                        Toggle(s, "next", "Play next voice message", true)
                        var confirm by remember { mutableStateOf(false) }
                        TextButton({ confirm = true }) { Text(t("Sign out"), color = Red) }
                        if (confirm)
                            Confirm(t("Sign out"), { confirm = false }) {
                                close()
                                h.logout(a)
                            }
                    }
                    "Theme" -> {
                        Choice(
                            "Theme",
                            s["theme"],
                            mapOf("" to "System", "dark" to "Dark", "light" to "Light"),
                        ) {
                            s["theme"] = it
                        }
                        Toggle(s, "material", "Material You")
                    }
                    "Sound" -> {
                        Range(s, "mic", "Microphone", 100, 200) { h.calls.audio() }
                        Range(s, "noise", "Noise suppression", 25, 100) { h.calls.audio() }
                        Range(s, "clicks", "Click suppression", 40, 100) { h.calls.audio() }
                        val permission = permission(RECORD_AUDIO)
                        var testing by remember { mutableStateOf(false) }
                        LaunchedEffect(testing, h.visible) {
                            if (testing && h.visible)
                                try {
                                    testMic(s)
                                } catch (e: Exception) {
                                    if (isActive) h.error = t("Test failed")
                                    testing = false
                                }
                        }
                        Button(
                            { if (testing) testing = false else permission { testing = true } },
                            enabled = h.calls.owner == null,
                        ) {
                            Text(if (testing) t("Stop") else t("Test"))
                        }
                        Range(s, "delay", "Delay", 300, 3000, " ms")
                    }
                    "Camera" -> {
                        val camera = permission(CAMERA)
                        val manager = ctx.getSystemService(CameraManager::class.java)
                        val options = remember {
                            mapOf("" to "System") +
                                manager.cameraIdList.associateWith { id ->
                                    val info = manager.getCameraCharacteristics(id)
                                    val position =
                                        when (info[CameraCharacteristics.LENS_FACING]) {
                                            CameraCharacteristics.LENS_FACING_FRONT -> t("Front")
                                            CameraCharacteristics.LENS_FACING_BACK -> t("Rear")
                                            else -> t("External")
                                        }
                                    "$position · $id"
                                }
                        }
                        Choice("Camera", s["camera"], options) { s["camera"] = it }
                        var testing by remember { mutableStateOf(false) }
                        Button(
                            { if (testing) testing = false else camera { testing = true } },
                            enabled = h.calls.owner == null,
                        ) {
                            Text(if (testing) t("Stop") else t("Test"))
                        }
                        if (testing && h.visible) CameraPreview(s)
                    }
                    "Notifications" -> {
                        val modes =
                            linkedMapOf("websocket" to "WebSocket", "unifiedpush" to "UnifiedPush")
                        if (BuildConfig.FLAVOR == "full") modes["firebase"] = "Firebase"
                        Choice("Delivery", s.mode(a), modes) { h.alerts.enable(a, it) }
                        Choice(
                            "Preview",
                            s[a.key + ".privacy"],
                            mapOf("0" to "Full text", "1" to "Sender", "2" to "Hidden"),
                        ) {
                            s[a.key + ".privacy"] = it
                        }
                        TextButton({
                            ctx.startActivity(
                                Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName)
                            )
                        }) {
                            Text(t("System notifications"))
                        }
                        TextButton({
                            ctx.startActivity(
                                Intent(
                                    AndroidSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.parse("package:" + ctx.packageName),
                                )
                            )
                        }) {
                            Text(t("Incoming call"))
                        }
                    }
                    "Privacy" -> {
                        var pin by remember { mutableStateOf("") }
                        var old by remember { mutableStateOf("") }
                        if (s.hasPin()) Form(old, "Current PIN", true) { old = it }
                        Form(pin, "New PIN", true) { pin = it.filter(Char::isDigit).take(12) }
                        Button(
                            {
                                if (!s.hasPin() || s.verify(old)) {
                                    s.setPin(pin)
                                    pin = ""
                                    old = ""
                                } else h.error = t("Wrong PIN")
                            },
                            enabled = pin.length >= 4 || s.hasPin() && pin.isEmpty(),
                        ) {
                            Text(if (s.hasPin() && pin.isEmpty()) t("Remove PIN") else t("Save"))
                        }
                        if (s.hasPin()) Toggle(s, "biometric", "Biometrics")
                    }
                    "Storage" -> {
                        Range(s, "days", "Keep files", 30, 365, " " + t("days"))
                        Range(s, "gb", "Cache limit", 5, 64, " GB")
                        Button({
                            h.task {
                                withContext(Dispatchers.IO) {
                                    File(ctx.cacheDir, a.key).deleteRecursively()
                                }
                            }
                        }) {
                            Text(t("Clear cache"))
                        }
                        Button({ h.task { h.flush(a, retry = true) } }) { Text(t("Retry sending")) }
                    }
                    "About" -> {
                        var count by remember { mutableIntStateOf(0) }
                        var last by remember { mutableLongStateOf(0) }
                        Image(
                            androidx.compose.ui.res.painterResource(R.drawable.seika),
                            "Seika",
                            Modifier.size(112.dp).clickable {
                                val now = android.os.SystemClock.elapsedRealtime()
                                count = if (now - last < 800) count + 1 else 1
                                last = now
                                if (count == 5) {
                                    s["dev"] = (!s.flag("dev")).toString()
                                    count = 0
                                    if (s.flag("dev")) tab = "Dev"
                                }
                            },
                        )
                        Heading("Seika " + BuildConfig.VERSION_NAME + " · " + BuildConfig.FLAVOR)
                        Text(a.server)
                    }
                    else -> Developer(h)
                }
            }
        }
    }
}

@Composable
fun Developer(h: Hub) {
    val s = h.config
    val cr = h.app.contentResolver
    val save =
        rememberLauncherForActivityResult(CreateDocument("application/json")) { uri ->
            if (uri != null)
                h.task {
                    withContext(Dispatchers.IO) {
                        cr.openOutputStream(uri)!!.bufferedWriter().use {
                            it.write(s.export().toString(2))
                        }
                    }
                }
        }
    val load =
        rememberLauncherForActivityResult(OpenDocument()) { uri ->
            if (uri != null)
                h.task {
                    val obj =
                        withContext(Dispatchers.IO) {
                            Obj(cr.openInputStream(uri)!!.use { String(it.readNBytes(65536)) })
                        }
                    s.import(obj)
                }
        }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({ save.launch("Seika-Dev.json") }) { Text(t("Export")) }
        TextButton({ load.launch(arrayOf("application/json", "text/plain")) }) { Text(t("Import")) }
        TextButton({ defaults.forEach { (k, v) -> s.change(k, v) } }) { Text(t("Reset")) }
    }
    for ((k, d) in defaults) {
        val v = s.metric(k)
        if (k == "message") Heading(t("Fonts"))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                t(k.replace("_", " ").replaceFirstChar { it.uppercase() }),
                Modifier.weight(1f),
                fontSize = s.metric("menu").sp,
                color =
                    if (v != d) MaterialTheme.colorScheme.primary else LocalContentColor.current,
            )
            var draft by remember(v) { mutableStateOf(v.toString()) }
            androidx.compose.foundation.text.BasicTextField(
                draft,
                { input ->
                    draft = input.filter(Char::isDigit).take(4)
                    draft.toIntOrNull()?.let { if (it >= if (d < 32) 9 else d / 2) s.change(k, it) }
                },
                Modifier.width(50.dp),
                singleLine = true,
                textStyle =
                    TextStyle(
                        color = LocalContentColor.current,
                        fontSize = 18.sp,
                        textAlign = TextAlign.End,
                    ),
                keyboardOptions =
                    androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Number
                    ),
            )
            Tool(Icons.Default.Remove, "Decrease") { s.change(k, v - 1) }
            Tool(Icons.Default.Add, "Increase") { s.change(k, v + 1) }
        }
    }
}
