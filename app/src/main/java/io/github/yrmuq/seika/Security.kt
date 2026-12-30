package io.github.yrmuq.seika

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.*

val pinSizes = listOf(4, 6, 8)
val delays =
    linkedMapOf(
        "0" to "Immediately",
        "30" to "30 seconds",
        "60" to "1 minute",
        "300" to "5 minutes",
        "900" to "15 minutes",
    )

fun lockDue(seconds: Int, awayMs: Long) = seconds == 0 || awayMs >= seconds.toLong() * 1000

// Keep the first departure time across screen recreation, including an ongoing call in PiP.
internal class LockTimer {
    private var awaySince: Long? = null

    fun leave(now: Long) {
        if (awaySince == null) awaySince = now
    }

    fun due(seconds: Int, now: Long): Boolean {
        val since = awaySince ?: return false
        return since > now || lockDue(seconds, now - since)
    }

    fun returned() {
        awaySince = null
    }
}

private const val STRONG = BiometricManager.Authenticators.BIOMETRIC_STRONG

@Composable
private fun fingerprint(h: Hub, setup: Boolean, success: () -> Unit): () -> Unit {
    val owner = LocalActivity.current as androidx.fragment.app.FragmentActivity
    val current by rememberUpdatedState(success)
    val prompt =
        remember(owner) {
            BiometricPrompt(
                owner,
                owner.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult
                    ) {
                        if (
                            owner.lifecycle.currentState.isAtLeast(
                                androidx.lifecycle.Lifecycle.State.STARTED
                            ) && h.config.hasPin()
                        )
                            current()
                    }
                },
            )
        }
    DisposableEffect(prompt) { onDispose { prompt.cancelAuthentication() } }
    fun show() {
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(t("Fingerprint"))
                .setAllowedAuthenticators(STRONG)
                .setNegativeButtonText(t("Cancel"))
                .build()
        )
    }
    val enrollment =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (
                BiometricManager.from(owner).canAuthenticate(STRONG) ==
                    BiometricManager.BIOMETRIC_SUCCESS
            )
                show()
        }
    return {
        when (BiometricManager.from(owner).canAuthenticate(STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> show()
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                if (setup) {
                    runCatching {
                        enrollment.launch(
                            Intent(AndroidSettings.ACTION_BIOMETRIC_ENROLL)
                                .putExtra(
                                    AndroidSettings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                                    STRONG,
                                )
                        )
                    }
                        .onFailure { h.error = "[SEIKA-MOB-1406] " + t("Biometrics unavailable") }
                } else h.error = "[SEIKA-MOB-1406] " + t("Biometrics unavailable")
            else -> h.error = "[SEIKA-MOB-1406] " + t("Biometrics unavailable")
        }
    }
}

@Composable
fun Security(h: Hub) {
    val s = h.config
    var operation by remember { mutableStateOf("") }
    val enable = fingerprint(h, true) { s["biometric"] = "true" }
    Panel {
        SwitchRow("PIN", s.hasPin(), "App lock") { operation = if (it) "create" else "remove" }
        if (s.hasPin()) {
            Rule()
            ActionRow("Change PIN", LineIcons.LockKeyhole) { operation = "change" }
        }
        Rule()
        SwitchRow("Fingerprint", s.hasPin() && s.flag("biometric")) { value ->
            if (!value) s["biometric"] = ""
            else if (s.hasPin()) enable() else operation = "fingerprint"
        }
    }
    if (s.hasPin()) Panel {
        Choice("Lock after", s["lockAfter"].ifEmpty { "0" }, delays) { s["lockAfter"] = it }
    }
    if (operation.isNotEmpty()) {
        val action = operation
        Dialog(
            { operation = "" },
            properties =
                DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                    securePolicy = SecureFlagPolicy.SecureOn,
                ),
        ) {
            DialogSystemBars(MaterialTheme.colorScheme.surface)
            Surface(Modifier.fillMaxSize()) {
                var phase by remember { mutableStateOf(if (s.hasPin()) "verify" else "create") }
                var first by remember { mutableStateOf("") }
                var digits by remember { mutableIntStateOf(6) }
                var error by remember { mutableStateOf("") }
                Column(Modifier.safeDrawingPadding()) {
                    Tool(Icons.Default.Close, "Close") { operation = "" }
                    key(phase, digits) {
                        Keypad(
                            h,
                            when (phase) {
                                "verify" -> t("Current PIN")
                                "create" -> t("Create PIN")
                                else -> t("Repeat PIN")
                            },
                            if (phase == "verify") s.number("digits", 0) else digits,
                            error,
                            sizes =
                                if (phase == "create") {
                                    { digits = it }
                                } else null,
                        ) { code ->
                            error = ""
                            when (phase) {
                                "verify" ->
                                    if (!s.checkPin(code)) error = t("Wrong PIN")
                                    else if (action == "remove") {
                                        s.setPin("")
                                        operation = ""
                                    } else phase = "create"
                                "create" -> {
                                    first = code
                                    phase = "confirm"
                                }
                                else ->
                                    if (first != code) {
                                        error = t("PINs do not match")
                                        phase = "create"
                                        first = ""
                                    } else {
                                        s.setPin(code)
                                        operation = ""
                                        if (action == "fingerprint") enable()
                                    }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Unlock(h: Hub) {
    var error by remember { mutableStateOf("") }
    val scan = fingerprint(h, false) { h.locked = false }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        if (h.calls.owner != null)
            TextButton({ h.calls.minimized = false }) { Text(t("Back to call")) }
        Keypad(
            h,
            t("Enter PIN"),
            h.config.number("digits", 0),
            error,
            scan = scan.takeIf { h.config.flag("biometric") },
        ) { code ->
            if (h.config.checkPin(code)) h.locked = false else error = t("Wrong PIN")
        }
    }
}

@Composable
private fun Keypad(
    h: Hub,
    title: String,
    digits: Int,
    error: String,
    sizes: ((Int) -> Unit)? = null,
    scan: (() -> Unit)? = null,
    submit: (String) -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    var locked by remember { mutableStateOf(h.config.blocked()) }
    LaunchedEffect(h.config.until) {
        locked = h.config.blocked()
        while (locked) {
            delay(500)
            locked = h.config.blocked()
        }
    }
    fun done() {
        val code = pin
        pin = ""
        submit(code)
    }
    val gap = 12.dp
    Column(
        Modifier.fillMaxSize().elasticScroll().padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
    ) {
        Heading(title)
        if (sizes != null)
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (n in pinSizes) FilterChip(
                    n == digits,
                    { sizes(n) },
                    label = { Text(n.toString()) },
                )
            }
        Row(Modifier.height(20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(if (digits == 0) pin.length else digits) { i ->
                Box(
                    Modifier.size(13.dp)
                        .clip(CircleShape)
                        .background(
                            if (pin.length > i) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                )
            }
        }
        Text(if (locked) t("Try again later") else error, color = MaterialTheme.colorScheme.error)
        for (row in 0..3) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            for (col in 0..2) {
                val n = if (row == 3) col - 1 else row * 3 + col + 1
                val side = Modifier.size(70.dp)
                when {
                    n == -1 && scan != null ->
                        IconButton(scan, side) {
                            Icon(Icons.Default.Fingerprint, t("Fingerprint"), Modifier.size(36.dp))
                        }
                    n == -1 -> Spacer(side)
                    row == 3 && col == 2 ->
                        IconButton({ pin = pin.dropLast(1) }, side) {
                            Icon(Icons.AutoMirrored.Filled.Backspace, t("Delete"))
                        }
                    else ->
                        FilledTonalButton(
                            {
                                if (pin.length < 12) pin += n.toString()
                                if (pin.length == digits) done()
                            },
                            side,
                            enabled = !locked,
                            shape = CircleShape,
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(n.toString(), fontSize = h.config.metric("pin_digit").sp)
                        }
                }
            }
        }
        if (digits == 0)
            Button({ done() }, enabled = !locked && pin.length >= 4) { Text(t("Confirm")) }
    }
}
