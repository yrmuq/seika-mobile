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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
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
    val enabled = s.flag(k, default)
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(MaterialTheme.shapes.small)
            .toggleable(value = enabled, role = Role.Switch) { s[k] = it.toString() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(t(label), Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Switch(enabled, onCheckedChange = null)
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
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(t(label), Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Box(Modifier.widthIn(max = 168.dp)) {
            TextButton(
                { menu = true },
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.textButtonColors(
                    containerColor = scheme.surfaceContainer,
                    contentColor = scheme.onSurface,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    t(options[v] ?: emptyLabel),
                    Modifier.weight(1f, fill = false),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Default.ExpandMore, null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
            }
            DropdownMenu(menu, { menu = false }) {
                for ((id, name) in options) DropdownMenuItem(
                    text = {
                        Text(
                            t(name),
                            fontWeight = if (id == v) FontWeight.Bold else FontWeight.Medium,
                            color = if (id == v) scheme.onSoftAccent else scheme.onSurface,
                        )
                    },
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
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t(label), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Text("$v$suffix", color = MaterialTheme.colorScheme.onSoftAccent, fontWeight = FontWeight.Bold)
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
    var tab by remember { mutableStateOf("") }
    val scheme = MaterialTheme.colorScheme
    val sections =
        linkedMapOf(
            "General" to Icons.Outlined.Settings,
            "Appearance" to Icons.Outlined.Palette,
            "Sound" to Icons.Outlined.VolumeUp,
            "Camera" to Icons.Outlined.Videocam,
            "Notifications" to Icons.Outlined.Notifications,
            "Security" to Icons.Outlined.Lock,
            "Storage" to Icons.Outlined.Storage,
            "About" to Icons.Outlined.Info,
        )
    if (s.flag("dev")) sections["Dev"] = Icons.Outlined.Build
    fun back() {
        if (tab == "") close() else tab = ""
    }
    BackHandler { back() }
    SlidingPages(tab) { section ->
        Column(
            Modifier.fillMaxSize().background(if (section.isEmpty()) scheme.surface else scheme.background),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PageHeader(t(section.ifBlank { "Settings" }), ::back)
            val page = Modifier.widthIn(max = s.metric("settings_width").dp).fillMaxWidth().elasticScroll()
            if (section.isEmpty()) {
                Column(page.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                            .clickable { tab = "General" }.padding(12.dp, 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        val name = a.user.str("display_name")
                        val login = a.user.str("username")
                        Avatar(a, a.user, name, (s.metric("profile_avatar") * .8f).roundToInt())
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                name,
                                style = MaterialTheme.typography.titleMedium,
                                fontSize = (s.metric("menu") + 3).sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (login.isNotBlank())
                                Text("@$login", color = scheme.onSurfaceVariant, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = scheme.outlineVariant)
                    for ((title, icon) in sections) {
                        if (title == "Notifications" || title == "About")
                            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = scheme.outlineVariant)
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 58.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable { tab = title }.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Icon(
                                icon,
                                null,
                                Modifier.size(38.dp)
                                    .background(scheme.softAccent, MaterialTheme.shapes.small)
                                    .padding(8.dp),
                                tint = scheme.onSoftAccent,
                            )
                            Text(t(title), fontSize = s.metric("menu").sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else
                Column(
                    page.padding(14.dp)
                        .background(scheme.surface, MaterialTheme.shapes.large)
                        .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.large)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (section) {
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
                            AvatarPicker(h, a, "users/me")
                            var login by remember { mutableStateOf(a.user.str("username")) }
                            Form(login, "Username") { login = it }
                            var name by remember { mutableStateOf(a.user.str("display_name")) }
                            Form(name, "Name") { name = it }
                            var gender by remember(a) { mutableStateOf<String?>(null) }
                            LaunchedEffect(a) {
                                val original = a.gender
                                val profile = runCatching { Obj(a.request("users/me")) }.getOrNull()
                                if (profile != null && a.gender == original)
                                    a.gender = profile.str("gender")
                            }
                            Choice("Gender", gender ?: a.gender, genderOptions, "Select gender") {
                                gender = it
                            }
                            if (
                                (gender != null && gender != a.gender ||
                                    name != a.user.str("display_name") ||
                                    login != a.user.str("username")) &&
                                    name.isNotBlank() &&
                                    login.isNotBlank()
                            )
                                Button({
                                    h.task {
                                        val user =
                                            Obj(
                                                a.request(
                                                    "users/me",
                                                    "PATCH",
                                                    json(
                                                        "display_name" to name,
                                                        "username" to login,
                                                        "gender" to gender,
                                                    ),
                                                )
                                            )
                                        a.data.put("user", user)
                                        a.gender = user.str("gender")
                                        a.persist()
                                        h.reload()
                                        close()
                                    }
                                }) {
                                    Text(t("Save"))
                                }
                            HorizontalDivider(color = scheme.outlineVariant)
                            Choice(
                                "Language",
                                s["language"],
                                mapOf("" to "System", "en" to "English", "ru" to "Русский"),
                            ) {
                                s["language"] = it
                            }
                            LocalNetworkAccess(h)
                            Toggle(s, "pip", "Auto PiP", true)
                            Toggle(s, "external", "External images", true)
                            Toggle(s, "screenAudio", "Share device audio")
                            Toggle(s, "next", "Play next voice message", true)
                            var confirm by remember { mutableStateOf(false) }
                            TextButton({ confirm = true }) { Text(t("Sign out"), color = scheme.error) }
                            if (confirm)
                                Confirm(t("Sign out"), { confirm = false }) {
                                    close()
                                    h.logout(a)
                                }
                        }
                        "Appearance" -> {
                            PalettePreview()
                            Choice(
                                "Theme",
                                s["theme"],
                                mapOf("" to "System", "dark" to "Dark", "light" to "Light"),
                            ) {
                                s["theme"] = it
                            }
                            Text(t("Preview lines"), fontWeight = FontWeight.SemiBold)
                            SegmentedPill(
                                listOf("1", "2", "3", "4"),
                                s.number("preview_lines", 1).coerceIn(1, 4) - 1,
                            ) { s["preview_lines"] = (it + 1).toString() }
                            Toggle(s, "material", "Material You")
                            if (!s.flag("material")) {
                                HorizontalDivider(color = scheme.outlineVariant)
                                ThemeColors(s)
                            }
                        }
                        "Sound" -> {
                            Toggle(s, "cues", "Call sounds", true)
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
                                                CameraCharacteristics.LENS_FACING_FRONT ->
                                                    t("Front")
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
                            if (testing && h.visible && h.calls.owner == null) {
                                CameraPreview(s)
                                CameraControls(s)
                            }
                        }
                        "Notifications" -> {
                            val modes =
                                linkedMapOf(
                                    "websocket" to "WebSocket",
                                    "unifiedpush" to "UnifiedPush",
                                )
                            if (BuildConfig.FLAVOR == "full") modes["firebase"] = "Firebase"
                            Choice("Delivery", s.mode(a), modes) { h.alerts.enable(a, it) }
                            Choice(
                                "Preview",
                                s[a.key + ".privacy"],
                                mapOf("0" to "Full text", "1" to "Sender", "2" to "Hidden"),
                            ) {
                                s[a.key + ".privacy"] = it
                            }
                            Choice(
                                "Notification style",
                                s["notification_style"].ifBlank { "a" },
                                linkedMapOf("a" to "Style A", "b" to "Style B"),
                            ) {
                                s["notification_style"] = it
                            }
                            TextButton({
                                ctx.startActivity(
                                    Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(
                                            AndroidSettings.EXTRA_APP_PACKAGE,
                                            ctx.packageName,
                                        )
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
                        "Security" -> Security(h)
                        "Storage" -> {
                            Range(s, "days", "Keep files", 30, 365, " " + t("days"))
                            Range(s, "gb", "Cache limit", 5, 64, " GB")
                            Button({
                                h.task {
                                    withContext(Dispatchers.IO) {
                                        AvatarCache.evictAccount(ctx, a.key)
                                        clearLinkMediaCache(ctx)
                                        File(mediaCacheDir(ctx), a.key).deleteRecursively()
                                        File(ctx.cacheDir, a.key).deleteRecursively()
                                    }
                                }
                            }) {
                                Text(t("Clear cache"))
                            }
                            Button({ h.task { h.flush(a, retry = true) } }) {
                                Text(t("Retry sending"))
                            }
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
                            Heading(
                                ctx.applicationInfo.loadLabel(ctx.packageManager).toString() + " " + BuildConfig.VERSION_NAME + " · " + BuildConfig.FLAVOR
                            )
                            Text(a.server)
                            HorizontalDivider()
                            ListItem(
                                headlineContent = { Text(t("License")) },
                                trailingContent = { Text("GPL-3.0") },
                            )
                            val handler = androidx.compose.ui.platform.LocalUriHandler.current
                            ListItem(
                                headlineContent = { Text(t("Repository")) },
                                trailingContent = {
                                    Text("GitHub", color = MaterialTheme.colorScheme.primary)
                                },
                                modifier =
                                    Modifier.clickable {
                                        handler.openUri("https://github.com/yrmuq/seika-mobile")
                                    },
                            )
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
        val changed = v != d
        val highlight =
            if (changed) MaterialTheme.colorScheme.primary.copy(alpha = .21f)
            else androidx.compose.ui.graphics.Color.Transparent
        Row(
            Modifier.fillMaxWidth()
                .background(highlight, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                .padding(start = 10.dp, end = 2.dp),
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
            var draft by remember(v) { mutableStateOf(v.toString()) }
            androidx.compose.foundation.text.BasicTextField(
                draft,
                { input ->
                    draft = input.filter(Char::isDigit).take(4)
                    draft.toIntOrNull()?.let { if (it >= metricRange(k).first) s.change(k, it) }
                },
                Modifier.width(50.dp),
                singleLine = true,
                textStyle =
                    LocalTextStyle.current.copy(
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
