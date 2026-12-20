package io.github.yrmuq.seika

import android.Manifest.permission.*
import android.app.*
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.*
import kotlinx.coroutines.*

class Main : FragmentActivity() {
    private var pending by mutableStateOf<Intent?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pending = intent
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) pending = intent
        val h = hub
        setContent {
            val s = h.config
            val dark =
                when (s["theme"]) {
                    "light" -> false
                    "dark" -> true
                    else -> isSystemInDarkTheme()
                }
            val palette =
                if (s.flag("material")) {
                    if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
                } else if (dark)
                    darkColorScheme(
                        primary = Color(0xffa3c5ff),
                        surface = Color(0xff1c1c20),
                        background = Color(0xff232428),
                        primaryContainer = Color(0xff304977),
                    )
                else
                    lightColorScheme(
                        primary = Color(0xff345d9d),
                        primaryContainer = Color(0xffd5e4ff),
                    )
            val model: MobileModel = viewModel()
            val autoPip =
                h.calls.owner != null && !h.calls.minimized && !h.locked && s.flag("pip", true)
            val layout = androidx.compose.ui.platform.LocalConfiguration.current
            LaunchedEffect(autoPip, layout.screenWidthDp, layout.screenHeightDp) {
                if (
                    !packageManager.hasSystemFeature(
                        android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE
                    )
                )
                    return@LaunchedEffect
                val rect = android.graphics.Rect()
                window.decorView.getGlobalVisibleRect(rect)
                val params =
                    PictureInPictureParams.Builder()
                        .setAutoEnterEnabled(autoPip)
                        .setAspectRatio(android.util.Rational(16, 9))
                if (!rect.isEmpty) params.setSourceRectHint(rect)
                setPictureInPictureParams(params.build())
            }
            val mic = permission(RECORD_AUDIO)
            val notify = rememberLauncherForActivityResult(RequestPermission()) {}
            LaunchedEffect(h.ready, h.locked) {
                if (
                    h.ready &&
                        !h.locked &&
                        pending?.action == Intent.ACTION_MAIN &&
                        h.active != null &&
                        checkSelfPermission(POST_NOTIFICATIONS) !=
                            android.content.pm.PackageManager.PERMISSION_GRANTED
                )
                    notify.launch(POST_NOTIFICATIONS)
            }
            LaunchedEffect(h.ready, h.locked, pending) {
                if (!h.ready || h.locked) return@LaunchedEffect
                val i = pending
                pending = null
                val a = h.accounts.find { it.key == i?.getStringExtra("account") }
                if (i != null && a != null && i.getStringExtra("nonce") == h.nonce) {
                    val id = i.getStringExtra("chat").orEmpty()
                    if (a !== h.active) h.choose(a)
                    if (id.isNotEmpty()) h.open(id)
                    model.adding = false
                    model.settings = false
                    model.find = false
                    h.calls.minimized = false
                    if (i.action == "answer")
                        h.incoming
                            ?.takeIf { it.account === a && it.call == i.getStringExtra("call") }
                            ?.let { inc ->
                                mic { if (h.incoming === inc) h.calls.begin(a, id, inc) }
                            }
                }
            }
            MaterialTheme(
                colorScheme = palette,
                typography =
                    Typography(
                        bodyLarge = TextStyle(fontSize = s.metric("message").sp),
                        bodyMedium = TextStyle(fontSize = s.metric("menu").sp),
                        labelLarge = TextStyle(fontSize = s.metric("action").sp),
                    ),
            ) {
                Surface(Modifier.fillMaxSize(), color = palette.background) {
                    val c = h.calls
                    val a = h.active
                    val error = h.error
                    val safe = if (c.pip) Modifier else Modifier.safeDrawingPadding().imePadding()
                    Box(safe.fillMaxSize()) {
                        key(s.rev) {
                            when {
                                !h.ready ->
                                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                                h.locked -> Unlock(h, this@Main)
                                c.owner != null && (!c.minimized || c.pip) -> CallPage(h)
                                else ->
                                    Column(Modifier.fillMaxSize()) {
                                        if (c.owner != null)
                                            Button(
                                                { c.minimized = false },
                                                Modifier.fillMaxWidth(),
                                            ) {
                                                Text(t("Back to call"))
                                            }
                                        when {
                                            model.adding || a == null -> Login(h, model)
                                            model.settings ->
                                                Preferences(h, a) { model.settings = false }
                                            model.find -> Directory(h, a) { model.find = false }
                                            h.selected.isNotBlank() ->
                                                key(a.key, h.selected) {
                                                    Conversation(h, a, h.selected)
                                                }
                                            else -> Home(h, a, model)
                                        }
                                    }
                            }
                            if (!h.locked && !c.pip)
                                h.incoming?.let { inc ->
                                    AlertDialog(
                                        onDismissRequest = {},
                                        title = { Text(inc.name) },
                                        text = { Text(t("Incoming call")) },
                                        confirmButton = {
                                            Button({
                                                mic {
                                                    if (h.incoming === inc)
                                                        c.begin(inc.account, inc.chat, inc)
                                                }
                                            }) {
                                                Text(
                                                    if (c.owner == null) t("Answer")
                                                    else t("End and answer")
                                                )
                                            }
                                        },
                                        dismissButton = {
                                            TextButton({
                                                h.alerts.cancelCall(inc.account, inc.call, false)
                                            }) {
                                                Text(t("Decline"))
                                            }
                                        },
                                    )
                                }
                        }
                        if (error.isNotBlank() && !c.pip) {
                            LaunchedEffect(error) {
                                delay(4500)
                                if (h.error == error) h.error = ""
                            }
                            Snackbar(
                                Modifier.align(Alignment.BottomCenter).clickable { h.error = "" }
                            ) {
                                Text(error)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hub.visible = true
        hub.calls.foreground = true
        hub.calls.screenLocked(getSystemService(KeyguardManager::class.java).isKeyguardLocked)
        hub.background()
    }

    override fun onPause() {
        hub.visible = false
        super.onPause()
    }

    override fun onStop() {
        hub.calls.foreground = false
        hub.calls.subscribe()
        if (!isChangingConfigurations && !isInPictureInPictureMode) {
            if (hub.config.hasPin()) hub.locked = true
            hub.recorder.stop()
        }
        hub.background()
        super.onStop()
    }

    override fun onPictureInPictureModeChanged(value: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(value, config)
        if (!value && !hub.visible && hub.config.hasPin()) hub.locked = true
        hub.calls.pip = value
        hub.calls.foreground = !value && hub.visible
        hub.calls.subscribe()
    }
}

@Composable
fun permission(name: String): ((() -> Unit) -> Unit) {
    val ctx = LocalContext.current
    var callback by remember { mutableStateOf<(() -> Unit)?>(null) }
    val request =
        rememberLauncherForActivityResult(RequestPermission()) { ok ->
            if (ok) callback?.invoke() else ctx.hub.error = t("Permission denied")
            callback = null
        }
    return { action ->
        if (ctx.checkSelfPermission(name) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            action()
        else {
            callback = action
            request.launch(name)
        }
    }
}

@Composable
fun Tool(
    image: ImageVector,
    label: String,
    color: Color = LocalContentColor.current,
    action: () -> Unit,
) {
    IconButton(action) { Icon(image, t(label), tint = color) }
}

@Composable
fun Heading(text: String) {
    Text(
        text,
        fontSize = LocalContext.current.hub.config.metric("heading").sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Form(value: String, label: String, secret: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(
        value,
        change,
        Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(t(label)) },
        visualTransformation =
            if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    )
}

@Composable
fun Page(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Tool(Icons.Default.Close, "Close", action = back)
            Heading(title)
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
fun Unlock(h: Hub, activity: Main) {
    var pin by remember { mutableStateOf("") }
    val prompt = remember {
        BiometricPrompt(
            activity,
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    h.locked = false
                }
            },
        )
    }
    Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.Center) {
        Heading("Seika")
        Form(pin, "PIN", true) { pin = it }
        Button({
            if (h.config.verify(pin)) h.locked = false
            else {
                pin = ""
                h.error = t("Wrong PIN")
            }
        }) {
            Text(t("Unlock"))
        }
        if (h.config.flag("biometric"))
            TextButton({
                prompt.authenticate(
                    BiometricPrompt.PromptInfo.Builder()
                        .setTitle("Seika")
                        .setNegativeButtonText(t("Cancel"))
                        .build()
                )
            }) {
                Text(t("Biometrics"))
            }
    }
}

@Composable
fun Login(h: Hub, m: MobileModel) {
    var host by remember { mutableStateOf(h.active?.server ?: "https://") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var register by remember { mutableStateOf(false) }
    var challenge by remember { mutableStateOf<Obj?>(null) }
    var busy by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(RequestPermission()) {}
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp, Alignment.CenterVertically),
    ) {
        Image(androidx.compose.ui.res.painterResource(R.drawable.seika), null, Modifier.size(76.dp))
        Heading("Seika")
        val step = challenge
        if (step == null) {
            Form(host, "Server") { host = it }
            Form(user, "Username") { user = it }
            Form(password, "Password", true) { password = it }
            if (register) Form(invite, "Invite code") { invite = it }
            TextButton({ register = !register }) {
                Text(if (register) t("Sign in") else t("Register"))
            }
        } else {
            if (step.str("totp_secret").isNotEmpty())
                SelectionContainer { Text(step.str("totp_secret")) }
            Form(code, "Authenticator code") { code = it }
        }
        Button(
            {
                busy = true
                h.task {
                    try {
                        val a =
                            Account(
                                json("server" to origin(host.trim()), "installation" to uuid()),
                                h.vault,
                            )
                        if (step == null) {
                            challenge =
                                a.post(
                                    if (register) "auth/register" else "auth/login",
                                    json(
                                        "username" to user.trim(),
                                        "password" to password,
                                        "invite_code" to invite.ifBlank { null },
                                    ),
                                )
                            password = ""
                        } else {
                            val session =
                                a.post(
                                    "auth/totp/verify",
                                    json(
                                        "challenge_token" to step.str("challenge_token"),
                                        "code" to code.trim(),
                                    ),
                                )
                            h.login(a.server, session)
                            m.adding = false
                            request.launch(POST_NOTIFICATIONS)
                        }
                    } finally {
                        busy = false
                    }
                }
            },
            enabled = !busy,
        ) {
            Text(if (register && step == null) t("Register") else t("Sign in"))
        }
        if (step != null || h.active != null)
            TextButton({ if (step != null) challenge = null else m.adding = false }) {
                Text(t("Back"))
            }
    }
}
