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
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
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
    SwitchRow(label, s.flag(k, default), if (k == "pip") "Show video in a small window" else null) {
        s[k] = it.toString()
    }
}

val genderOptions = linkedMapOf("male" to "Male", "female" to "Female", "other" to "Other")

@Composable
fun Choice(
    label: String,
    v: String,
    options: Map<String, String>,
    emptyLabel: String = options.values.first(),
    change: (String) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { menu = true }
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(t(label), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Text(t(options[v] ?: emptyLabel), Modifier.weight(1f), textAlign = TextAlign.End,
            color = scheme.onSoftAccent, fontSize = 14.sp)
        Icon(LineIcons.ChevronDown, null, Modifier.size(16.dp), tint = scheme.onSoftAccent)
    }
    if (menu) TouchSheet(t(label), { menu = false }) {
        for ((id, name) in options) {
            val selected = id == v
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(15.dp))
                .background(if (selected) scheme.softAccent else scheme.surface)
                .clickable { menu = false; change(id) }.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(t(name), Modifier.weight(1f), fontSize = 15.sp,
                    color = if (selected) scheme.onSoftAccent else scheme.onSurface)
                if (selected) Icon(LineIcons.Check, null, Modifier.size(20.dp), tint = scheme.onSoftAccent)
            }
        }
    }
}

@Composable
internal fun ProfileField(
    label: String, value: String, type: KeyboardType = KeyboardType.Text, change: (String) -> Unit,
) {
    val password = type == KeyboardType.Password
    var reveal by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    TextField(
        value, change, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(t(label)) },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = type),
        visualTransformation = if (password && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (!password) null else ({
            Tool(if (reveal) LineIcons.EyeOff else LineIcons.Eye,
                if (reveal) "Hide password" else "Show password", scheme.onSurfaceVariant) { reveal = !reveal }
        }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = scheme.surface, unfocusedContainerColor = scheme.surface,
            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
        ),
    )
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
    val display = if (k == "camera.brightness" || k == "camera.temperature") v - 100 else v
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(t(label), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text("$display$suffix", color = MaterialTheme.colorScheme.onSoftAccent, fontSize = 14.sp)
        }
        TouchSlider(v.toFloat(), max.toFloat(), t(label)) {
            s[k] = it.roundToInt().toString()
            update()
        }
    }
}

@Composable
private fun SettingsMenu(a: Account, s: Settings, select: (String) -> Unit) {
    val sections = listOf(
        listOf("General" to LineIcons.Settings, "Appearance" to LineIcons.Palette,
            "Sound" to LineIcons.AudioLines, "Camera" to LineIcons.Video),
        listOf("Notifications" to LineIcons.Bell, "Security" to LineIcons.ShieldCheck,
            "Storage" to LineIcons.HardDrive),
        buildList {
            add("About" to LineIcons.Info)
            if (s.flag("dev")) add("Dev" to Icons.Outlined.Build)
        },
    )
    Panel {
        AccountRow(a, (s.metric("profile_avatar") * .625f).roundToInt(), 16.dp) { select("General") }
    }
    for (group in sections) Panel {
        for ((index, item) in group.withIndex()) {
            if (index > 0) Rule(65.dp)
            ActionRow(item.first, item.second, textSize = s.metric("menu").sp) { select(item.first) }
        }
    }
}

internal fun profileChanges(profile: Obj, login: String?, name: String?, gender: String?): Obj =
    Obj().apply {
        if (login != null && login != profile.str("username")) put("username", login)
        if (name != null && name != profile.str("display_name")) put("display_name", name)
        if (gender != null && gender != profile.str("gender")) put("gender", gender)
    }

@Composable
fun Preferences(h: Hub, a: Account, initialTab: String = "", close: () -> Unit) {
    val s = h.config
    val ctx = LocalContext.current
    var tab by remember(initialTab) { mutableStateOf(initialTab) }
    val scheme = MaterialTheme.colorScheme
    fun back() {
        if (tab.isEmpty() || tab == initialTab) close() else tab = ""
    }
    BackHandler { back() }
    SlidingPages(tab) { section ->
        val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp <= 362
        var base by remember(a) { mutableStateOf(a.user) }
        var login by remember(a) { mutableStateOf<String?>(null) }
        var name by remember(a) { mutableStateOf<String?>(null) }
        var gender by remember(a) { mutableStateOf<String?>(null) }
        var saving by remember(a) { mutableStateOf(false) }
        val fields = profileChanges(base, login, name, gender)
        val changed = fields.length() > 0 && name?.isBlank() != true && login?.isBlank() != true
        Column(Modifier.fillMaxSize().background(scheme.surfaceContainerLow),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().background(scheme.surface).safeDrawingPadding()
                .heightIn(min = if (compact) 56.dp else 63.dp)
                .padding(start = 6.dp, end = 13.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                IconButton(::back) { Icon(LineIcons.ArrowLeft, t("Back"), Modifier.size(21.dp)) }
                Text(t(section.ifBlank { "Settings" }), Modifier.weight(1f),
                    fontSize = if (compact) 19.sp else 20.sp,
                    letterSpacing = (-.55).sp, fontWeight = FontWeight.Bold)
                if (section == "General" && changed) TextButton({
                    if (!saving) {
                        saving = true
                        h.task {
                            try {
                                val user = Obj(a.request("users/me", "PATCH", fields))
                                a.data.put("user", user)
                                a.gender = user.str("gender")
                                a.persist()
                                if (h.active === a) {
                                    h.reload()
                                    close()
                                }
                            } finally {
                                saving = false
                            }
                        }
                    }
                }, enabled = !saving) { Text(t("Save"), color = scheme.onSoftAccent) }
            }
            HorizontalDivider(color = scheme.outlineVariant)
            val pad = if (compact) 10.dp else 14.dp
            Column(
                Modifier.widthIn(max = s.metric("settings_width").dp).fillMaxWidth().elasticScroll()
                    .padding(start = pad, end = pad, top = pad + 2.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 14.dp),
            ) {
                when (section) {
                    "" -> SettingsMenu(a, s) { tab = it }
                    "General" -> {
                        LaunchedEffect(a) {
                            val original = a.user
                            val profile = runCatching { Obj(a.request("users/me")) }.getOrNull()
                            if (profile != null && isActive && !saving && a.user === original && !a.removed) {
                                base = profile
                                a.data.put("user", profile)
                                a.gender = profile.str("gender")
                                a.persist()
                            }
                        }
                        AvatarPicker(h, a, "users/me")
                        Panel {
                            ProfileField("Username", login ?: base.str("username")) { login = it }
                            Rule()
                            ProfileField("Name", name ?: base.str("display_name")) { name = it }
                            Rule()
                            Choice("Gender", gender ?: a.gender, genderOptions, "Select gender") { gender = it }
                        }
                        Panel {
                            Choice("Language", s["language"],
                                mapOf("" to "System", "en" to "English", "ru" to "Русский")) {
                                s["language"] = it
                            }
                            LocalNetworkAccess(h, preference = true)
                        }
                        Panel {
                            Toggle(s, "pip", "Auto PiP", true)
                            Rule()
                            Toggle(s, "external", "External images", true)
                            Rule()
                            Toggle(s, "screenAudio", "Share device audio")
                            Rule()
                            Toggle(s, "next", "Play next voice message", true)
                        }
                        var confirm by remember { mutableStateOf(false) }
                        Panel {
                            ActionRow("Sign out", LineIcons.LogOut, danger = true) { confirm = true }
                        }
                        if (confirm) Confirm(t("Sign out"), { confirm = false }) {
                            close()
                            h.logout(a)
                        }
                    }
                    "Appearance" -> AppearanceSettings(s)
                    "Sound" -> {
                        Panel { Toggle(s, "cues", "Call sounds", true) }
                        Panel {
                            Range(s, "mic", "Microphone", 100, 200) { h.calls.audio() }
                            Rule()
                            Range(s, "noise", "Noise suppression", 25, 100) { h.calls.audio() }
                            Rule()
                            Range(s, "clicks", "Click suppression", 40, 100) { h.calls.audio() }
                        }
                        Panel { Range(s, "delay", "Delay", 300, 3000, " " + t("ms")) }
                        val permission = permission(RECORD_AUDIO)
                        var testing by remember { mutableStateOf(false) }
                        LaunchedEffect(testing, h.visible) {
                            if (testing && h.visible)
                                try {
                                    testMic(s)
                                } catch (e: Exception) {
                                    if (isActive) h.error = "[SEIKA-MOB-1404] " + t("Test failed")
                                    testing = false
                                }
                        }
                        TestButton(testing, "Test microphone", LineIcons.Mic, h.calls.owner == null) {
                            if (testing) testing = false else permission { testing = true }
                        }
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
                                            CameraCharacteristics.LENS_FACING_FRONT ->
                                                t("Front")
                                            CameraCharacteristics.LENS_FACING_BACK -> t("Rear")
                                            else -> t("External")
                                        }
                                    "$position · $id"
                                }
                        }
                        Panel { Choice("Camera", s["camera"], options) { s["camera"] = it } }
                        var testing by remember { mutableStateOf(false) }
                        val active = testing && h.visible && h.calls.owner == null
                        if (active) CameraPreview(s)
                        TestButton(testing, "Test camera", LineIcons.Video, h.calls.owner == null) {
                            if (testing) testing = false else camera { testing = true }
                        }
                        if (active) Panel { CameraControls(s) }
                    }
                    "Notifications" -> {
                        val modes =
                            linkedMapOf(
                                "websocket" to "WebSocket",
                                "unifiedpush" to "UnifiedPush",
                            )
                        if (BuildConfig.FLAVOR == "full") modes["firebase"] = "Firebase"
                        val privacy = a.key + ".privacy"
                        Panel {
                            Choice("Delivery", s.mode(a), modes) { h.alerts.enable(a, it) }
                            Rule()
                            Choice("Grouping", s.grouping.key,
                                NotificationGrouping.entries.associate { it.key to it.label },
                                change = h.alerts.groups::select)
                            Rule()
                            Choice("Preview", s[privacy], mapOf(
                                "0" to "Full text", "1" to "Sender", "2" to "Hidden",
                            )) {
                                s[privacy] = it
                                h.alerts.groups.changed()
                            }
                            Rule()
                            Choice("Notification style", s["notification_style"].ifBlank { "a" },
                                linkedMapOf("a" to "Style A", "b" to "Style B")) {
                                s["notification_style"] = it
                            }
                        }
                        SectionTitle("Notification example")
                        Panel {
                            val level = s.number(privacy, 0)
                            val sender = if (level == 2) ctx.seikaLabel else t("Sender")
                            val left = s["notification_style"] == "b"
                            @Composable fun SenderIcon() {
                                if (level == 2) Image(androidx.compose.ui.res.painterResource(R.drawable.seika),
                                    null, Modifier.size(44.dp))
                                else Avatar(a, null, sender, 44)
                            }
                            Row(Modifier.fillMaxWidth().padding(16.dp, 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (left) SenderIcon()
                                Column(Modifier.weight(1f)) {
                                    Text(sender, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text(t(if (level == 0) "Your usual cappuccino?" else "New message"),
                                        color = scheme.onSurfaceVariant, fontSize = 13.sp)
                                }
                                if (!left) SenderIcon()
                            }
                        }
                        Panel {
                            ActionRow("System notifications", LineIcons.Bell) {
                                ctx.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName))
                            }
                            Rule(65.dp)
                            ActionRow("Incoming call", LineIcons.Phone) {
                                ctx.startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.parse("package:" + ctx.packageName)))
                            }
                        }
                    }
                    "Security" -> Security(h)
                    "Storage" -> {
                        Panel {
                            Range(s, "days", "Keep files", 30, 365, " " + t("days"))
                            Rule()
                            Range(s, "gb", "Cache limit for all accounts", 5, 64, " " + t("GB"))
                        }
                        Panel {
                            ActionRow("Clear account cache and shared previews", LineIcons.Trash2, danger = true) {
                                h.task {
                                    withContext(Dispatchers.IO) {
                                        AvatarCache.evictAccount(ctx, a.key)
                                        clearLinkMediaCache(ctx)
                                        File(mediaCacheDir(ctx), a.key).deleteRecursively()
                                        File(ctx.cacheDir, a.key).deleteRecursively()
                                        clearNotificationMedia(ctx, a.key)
                                    }
                                }
                            }
                            Rule(65.dp)
                            ActionRow("Retry sending", LineIcons.RotateCcw, link = true) {
                                h.task { h.flush(a, retry = true) }
                            }
                        }
                    }
                    "About" -> {
                        var count by remember { mutableIntStateOf(0) }
                        var last by remember { mutableLongStateOf(0) }
                        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val app = ctx.seikaLabel
                            Image(androidx.compose.ui.res.painterResource(R.drawable.seika), app,
                                Modifier.size(94.dp).clip(CircleShape).clickable {
                                    val now = android.os.SystemClock.elapsedRealtime()
                                    count = if (now - last < 800) count + 1 else 1
                                    last = now
                                    if (count == 5) {
                                        s["dev"] = (!s.flag("dev")).toString()
                                        count = 0
                                        if (s.flag("dev")) tab = "Dev"
                                    }
                                })
                            Heading(app)
                            Text(t("Version") + " " + BuildConfig.VERSION_NAME + " · " +
                                BuildConfig.FLAVOR.replaceFirstChar { it.uppercase() },
                                color = scheme.onSurfaceVariant, fontSize = 14.sp)
                            Text(a.server, color = scheme.onSurfaceVariant, fontSize = 14.sp)
                        }
                        val handler = androidx.compose.ui.platform.LocalUriHandler.current
                        Panel {
                            ListItem(headlineContent = { Text(t("License")) },
                                leadingContent = { Icon(LineIcons.ShieldCheck, null, tint = scheme.onSoftAccent) },
                                trailingContent = { Text("GPL-3.0") })
                            Rule()
                            ListItem(headlineContent = { Text(t("Repository")) },
                                leadingContent = { Icon(Icons.Outlined.Code, null, tint = scheme.onSoftAccent) },
                                trailingContent = { Text("GitHub ↗", color = scheme.onSoftAccent) },
                                modifier = Modifier.clickable {
                                    handler.openUri("https://github.com/yrmuq/seika-mobile")
                                })
                        }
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledTonalButton({ save.launch("Seika-Dev.json") }, Modifier.weight(1f).heightIn(min = 50.dp)) {
            Text(t("Export"))
        }
        FilledTonalButton({ load.launch(arrayOf("application/json", "text/plain")) },
            Modifier.weight(1f).heightIn(min = 50.dp)) { Text(t("Import")) }
    }
    ActionRow("Reset", LineIcons.RotateCcw, link = true) { defaults.forEach { (k, v) -> s.change(k, v) } }
    for ((k, d) in defaults) {
        val v = s.metric(k)
        if (k == "message") SectionTitle("Fonts")
        val changed = v != d
        val scheme = MaterialTheme.colorScheme
        val shape = RoundedCornerShape(19.dp)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 58.dp)
                .background(if (changed) scheme.softAccent else scheme.surface, shape)
                .border(1.dp, if (changed) scheme.onSoftAccent else scheme.outlineVariant, shape)
                .padding(start = 16.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                t(k.replace("_", " ").replaceFirstChar { it.uppercase() }),
                Modifier.weight(1f),
                fontSize = s.metric("menu").sp,
                color =
                    if (changed) MaterialTheme.colorScheme.onSurface else LocalContentColor.current,
                fontWeight =
                    if (changed) androidx.compose.ui.text.font.FontWeight.SemiBold else null,
            )
            Tool(Icons.Default.Remove, "Decrease") { s.change(k, v - 1) }
            var draft by remember(v) { mutableStateOf(v.toString()) }
            androidx.compose.foundation.text.BasicTextField(
                draft,
                { input ->
                    draft = input.filter(Char::isDigit).take(4)
                    draft.toIntOrNull()?.let { if (it >= metricRange(k).first) s.change(k, it) }
                },
                Modifier.width(48.dp).heightIn(min = 48.dp).wrapContentHeight(),
                singleLine = true,
                textStyle =
                    LocalTextStyle.current.copy(
                        color = LocalContentColor.current,
                        fontSize = 18.sp,
                        textAlign = TextAlign.Center,
                    ),
                keyboardOptions =
                    androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Number
                    ),
            )
            Tool(Icons.Default.Add, "Increase") { s.change(k, v + 1) }
        }
    }
}
