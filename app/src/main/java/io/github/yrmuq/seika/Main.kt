package io.github.yrmuq.seika

import android.Manifest.permission.*
import android.app.*
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.Window
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.*
import kotlinx.coroutines.*

@Composable
internal fun Window.SystemBars(top: Color, bottom: Color = top) {
    SideEffect {
        val bars = WindowCompat.getInsetsController(this, decorView)
        bars.isAppearanceLightStatusBars = top.ink() == Color.Black
        bars.isAppearanceLightNavigationBars = bottom.ink() == Color.Black
    }
}

@Composable
internal fun DialogSystemBars(color: Color) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    window.SystemBars(color)
}

// Each page paints behind the status bar before applying the remaining top inset to its controls.
@Composable
internal fun Modifier.pageInsets() =
    windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))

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
        checkDelay()
        h.calls.pip = isInPictureInPictureMode
        setContent {
            val s = h.config
            val model: MobileModel = viewModel()
            LaunchedEffect(s.hasPin()) {
                setRecentsScreenshotEnabled(!s.hasPin())
            }
            val ring = h.incoming != null
            val showOnLock = h.ready && (ring || h.calls.owner != null && !h.calls.minimized)
            SideEffect {
                setTurnScreenOn(ring)
                setShowWhenLocked(showOnLock)
            }
            val autoPip = h.calls.owner != null && !h.calls.minimized && s.flag("pip", true)
            val layout = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
            LaunchedEffect(autoPip, layout) {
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
                if (!h.ready || h.locked && pending?.action !in listOf("ring", "answer"))
                    return@LaunchedEffect
                val i = pending
                val a = h.accounts.find { it.key == i?.getStringExtra("account") }
                if (i != null && a != null && i.getStringExtra("nonce") == h.nonce &&
                    (i.action == "answer" || i.action == "ring")
                ) {
                    val inc = h.alerts.selectIncoming(a, i.getStringExtra("chat").orEmpty(),
                        i.getStringExtra("call").orEmpty(), i.getLongExtra("offered_at", -1L))
                    if (pending !== i) return@LaunchedEffect
                    pending = null
                    if (inc != null && i.action == "answer") {
                        mic {
                            if (h.alerts.isRinging(inc)) {
                                model.adding = false
                                model.settings = false
                                model.find = false
                                h.calls.begin(a, inc.chat, inc)
                            }
                        }
                    }
                    return@LaunchedEffect
                }
                pending = null
                if (i != null && a != null && i.getStringExtra("nonce") == h.nonce) {
                    val id = i.getStringExtra("chat").orEmpty()
                    h.alerts.groups.changed()
                    if (a !== h.active) h.choose(a)
                    if (id.isNotEmpty()) h.open(id)
                    model.adding = false
                    model.settings = false
                    model.find = false
                    h.calls.minimized = false
                }
            }
            SeikaTheme(s) {
                val scheme = MaterialTheme.colorScheme
                window.SystemBars(scheme.surface, scheme.background)
                Surface(Modifier.fillMaxSize(), color = scheme.background) {
                    val c = h.calls
                    val a = h.active
                    val error = h.error
                    val safe = if (c.pip) Modifier else Modifier.pageInsets().imePadding()
                    Box(safe.fillMaxSize()) {
                        key(s.rev) {
                            when {
                                !h.ready ->
                                    CircularProgressIndicator(Modifier.align(Alignment.Center).safeDrawingPadding())
                                c.owner != null && (!c.minimized || c.pip) -> CallPage(h)
                                c.pip -> Text(t("Call ended"), Modifier.align(Alignment.Center))
                                h.incoming != null -> Spacer(Modifier.fillMaxSize())
                                h.locked -> Unlock(h)
                                else -> {
                                    val inCallChat = a === c.owner && c.chat == h.selected && h.chat != null &&
                                        !model.adding && !model.settings && !model.find
                                    val showReturn = c.owner != null && !inCallChat
                                    val pages = Modifier.fillMaxSize()
                                    Column(if (showReturn) pages.safeDrawingPadding() else pages) {
                                        if (showReturn) ReturnToCall(h, a)
                                        if (a == null) Login(h, model)
                                        else key(a.key) {
                                            if (!model.adding && !model.settings) LocalAccessPrompt(h)
                                            AppPages(h, a, model)
                                        }
                                    }
                                }
                            }
                            if (!c.pip)
                                h.incoming?.let { inc ->
                                    AlertDialog(
                                        onDismissRequest = {},
                                        title = { Text(h.alerts.callerTitle(inc)) },
                                        text = { Text(t("Incoming call")) },
                                        confirmButton = {
                                            Button({
                                                mic {
                                                    if (h.alerts.isRinging(inc))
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

    private fun checkDelay() {
        if (
            hub.config.hasPin() &&
                hub.lockTimer.due(
                    hub.config.number("lockAfter", 0),
                    android.os.SystemClock.elapsedRealtime(),
                )
        )
            hub.locked = true
    }

    override fun onStart() {
        checkDelay()
        super.onStart()
    }

    override fun onResume() {
        super.onResume()
        checkDelay()
        hub.lockTimer.returned()
        hub.visible = true
        if (hub.ready) hub.resumeLocalAccess()
        hub.calls.foreground = true
        hub.calls.screenLocked(getSystemService(KeyguardManager::class.java).isKeyguardLocked)
        hub.background()
    }

    override fun onPause() {
        if (isInPictureInPictureMode || hub.calls.owner != null)
            hub.lockTimer.leave(android.os.SystemClock.elapsedRealtime())
        hub.visible = false
        super.onPause()
    }

    override fun onStop() {
        hub.calls.foreground = false
        hub.calls.subscribe()
        if (!isChangingConfigurations) {
            hub.lockTimer.leave(android.os.SystemClock.elapsedRealtime())
            checkDelay()
            hub.recorder.stop()
        }
        hub.background()
        super.onStop()
    }

    override fun onPictureInPictureModeChanged(value: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(value, config)
        if (!value && !hub.visible) checkDelay()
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
            if (ok) callback?.invoke() else ctx.hub.error = "[SEIKA-MOB-1407] " + t("Permission denied")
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
    IconButton(action, Modifier.size(48.dp)) {
        Icon(image, t(label), Modifier.size(23.dp), tint = color)
    }
}

@Composable
fun Heading(text: String) {
    Text(
        text,
        fontSize = LocalContext.current.hub.config.metric("heading").sp,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-.5).sp,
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
        shape = MaterialTheme.shapes.medium,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
        ),
        visualTransformation =
            if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    )
}

@Composable
internal fun RoundTool(icon: ImageVector, label: String, diameter: Int, action: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    IconButton(action, Modifier.size(48.dp)) {
        Box(
            Modifier.size(diameter.dp).background(scheme.surfaceContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, t(label), Modifier.size(21.dp), tint = scheme.onSurface)
        }
    }
}

@Composable
internal fun PageHeader(title: String, back: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .background(scheme.surface)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        RoundTool(LineIcons.ArrowLeft, "Back", 42, back)
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
    HorizontalDivider(color = scheme.outlineVariant)
}

@Composable
fun Page(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize()) {
        PageHeader(title, back)
        Column(
            Modifier.elasticScroll().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
private fun LoginField(
    value: String,
    label: String,
    icon: ImageVector,
    type: KeyboardType = KeyboardType.Text,
    change: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val secret = type == KeyboardType.Password
    var reveal by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(t(label), fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = scheme.onSurfaceVariant)
        BasicTextField(
            value,
            change,
            Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = type),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface, fontWeight = FontWeight.Medium),
            cursorBrush = SolidColor(scheme.primary),
            visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
            decorationBox = { input ->
                Row(
                    Modifier.heightIn(min = 49.dp)
                        .background(scheme.surfaceContainer, MaterialTheme.shapes.small)
                        .border(1.dp, if (focused) scheme.primary else scheme.outlineVariant, MaterialTheme.shapes.small)
                        .padding(start = 14.dp, end = if (secret) 0.dp else 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(icon, t(label), Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
                    Box(Modifier.weight(1f)) { input() }
                    if (secret)
                        Tool(
                            if (reveal) LineIcons.EyeOff else LineIcons.Eye,
                            if (reveal) "Hide password" else "Show password",
                            scheme.onSurfaceVariant,
                        ) { reveal = !reveal }
                }
            },
        )
    }
}

@Composable
fun Login(h: Hub, m: MobileModel) {
    var host by remember { mutableStateOf(h.active?.server ?: "https://") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var gender by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var register by remember { mutableStateOf(false) }
    var challenge by remember { mutableStateOf<Obj?>(null) }
    var busy by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(RequestPermission()) {}
    val step = challenge
    val adding = h.active != null
    val scheme = MaterialTheme.colorScheme
    fun back() {
        when {
            step != null -> { challenge = null; code = "" }
            register -> { register = false; gender = "" }
            else -> m.adding = false
        }
    }
    BackHandler(enabled = adding || step != null || register) { back() }
    Column(
        Modifier.fillMaxSize().background(if (adding) scheme.surfaceContainerLow else scheme.surface)
            .safeDrawingPadding().elasticScroll().padding(if (adding) 14.dp else 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = if (adding) Arrangement.Top else Arrangement.Center,
    ) {
        if (adding) Row(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tool(LineIcons.ArrowLeft, "Back", action = ::back)
            Text(t("Add account"), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(15.dp),
            horizontalAlignment = if (adding) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            Image(
                androidx.compose.ui.res.painterResource(R.drawable.seika),
                h.app.seikaLabel,
                Modifier.size(if (adding) 94.dp else 50.dp),
            )
            Text(
                t(when {
                    step != null -> "Two-factor authentication"
                    register -> if (adding) "Create account" else "Registration"
                    else -> "Sign in to {app}"
                }).replace("{app}", h.app.seikaLabel),
                fontSize = 25.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Start,
            )
            if (adding && step == null) {
                Panel {
                    ProfileField("Server", host, KeyboardType.Uri) { host = it }
                    Rule()
                    ProfileField("User name", user) { user = it }
                    Rule()
                    ProfileField("Password", password, KeyboardType.Password) { password = it }
                    if (register) {
                        Rule()
                        Choice("Gender", gender, genderOptions, "Select gender") { gender = it }
                        Rule()
                        ProfileField("Invite code", invite) { invite = it }
                    }
                }
                LocalNetworkAccess(h, enabled = !busy)
            } else if (step == null) {
                LoginField(host, "Server", LineIcons.Server, KeyboardType.Uri) { host = it }
                LocalNetworkAccess(h, enabled = !busy)
                LoginField(user, "User name", LineIcons.UserRound) { user = it }
                LoginField(password, "Password", LineIcons.LockKeyhole, KeyboardType.Password) { password = it }
                if (register) {
                    Choice("Gender", gender, genderOptions, "Select gender") { gender = it }
                    LoginField(invite, "Invite code", LineIcons.Mail) { invite = it }
                }
            } else {
                if (step.str("totp_secret").isNotEmpty())
                    SelectionContainer { Text(step.str("totp_secret")) }
                LoginField(code, "Code from your 2FA app", LineIcons.ShieldCheck, KeyboardType.NumberPassword) { code = it }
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
                                            "gender" to gender.takeIf { register },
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
                modifier = Modifier.fillMaxWidth().heightIn(min = 49.dp),
                shape = if (adding) CircleShape else MaterialTheme.shapes.small,
                enabled = !busy && (step != null || !register || gender in genderOptions),
            ) {
                val action = when {
                    step != null -> "Confirm"
                    register -> "Register"
                    else -> "Sign in"
                }
                Text(t(action), fontSize = 15.sp)
            }
            if (step == null)
                TextButton(
                    {
                        register = !register
                        gender = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                ) {
                    Text(if (register) t("Sign in") else t("Create account"), fontSize = 15.sp)
                }
            if (step != null && !adding)
                TextButton(::back) {
                    Text(t("Back"))
                }
        }
    }
}

@Composable
fun SlidingPages(route: String, content: @Composable (String) -> Unit) {
    AnimatedContent(
        route,
        Modifier.fillMaxSize(),
        transitionSpec = {
            val returning = targetState.isEmpty()
            val enter =
                slideInHorizontally(tween(205)) { if (returning) -it / 4 else it }
            val exit =
                slideOutHorizontally(tween(205)) { if (returning) it else -it / 4 }
            (enter togetherWith exit).apply { targetContentZIndex = if (returning) -1f else 1f }
        },
        label = "page",
    ) { page ->
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            content(page)
        }
    }
}

@Composable
fun AppPages(h: Hub, a: Account, m: MobileModel) {
    val holder = rememberSaveableStateHolder()
    val destination =
        when {
            m.adding -> "add"
            m.settings -> "preferences"
            else -> h.selected
        }
    SlidingPages(destination) { page ->
        Column(Modifier.fillMaxSize()) {
            when (page) {
                "add" -> Login(h, m)
                "preferences" -> Preferences(h, a) { m.settings = false }
                "" -> holder.SaveableStateProvider("home") { Home(h, a, m) }
                else -> CalendarDay { Conversation(h, a, page) }
            }
        }
    }
}
