package io.github.yrmuq.seika

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl

internal fun localAddress(ip: InetAddress): Boolean =
    ip.isSiteLocalAddress || ip.isLinkLocalAddress ||
        (ip.address.size == 16 && (ip.address[0].toInt() and 0xfe) == 0xfc)

internal class LocalAccessRequired : UnknownHostException()

internal fun localAccessError() =
    "[SEIKA-MOB-1009] " + t("Local servers are unavailable. Allow local network access in Settings → General. Public servers still work.")

internal fun allowedRoutes(addresses: List<InetAddress>, missing: Boolean): List<InetAddress> {
    if (!missing) return addresses
    return addresses.filterNot(::localAddress).ifEmpty { throw LocalAccessRequired() }
}

// Check the addresses used by the actual connection. The prompt's earlier lookup is only a hint.
internal class ServerDns(private val context: Context, private val host: String) : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        allowedRoutes(Dns.SYSTEM.lookup(hostname), hostname == host && needsLocalAccess(context))
}

internal fun localServer(server: String): Boolean =
    runCatching { InetAddress.getAllByName(server.toHttpUrl().host).any(::localAddress) }.getOrDefault(false)

internal fun needsLocalAccess(ctx: Context) =
    Build.VERSION.SDK_INT >= 37 &&
        ctx.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
            PackageManager.PERMISSION_GRANTED

@Composable
internal fun LocalAccessPrompt(h: Hub) {
    if (Build.VERSION.SDK_INT < 37) return
    fun dismiss() {
        h.offerLocalAccess = false
        h.config["lan.dismissed"] = "true"
    }
    val request = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        h.config["lan.denied"] = if (granted) "" else "true"
        if (granted) h.networkChanged()
        else h.error = localAccessError()
    }
    if (!h.offerLocalAccess || !h.visible || !needsLocalAccess(h.app)) return
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(t("Allow local network access")) },
        text = { Text(t("Your server uses a local address. Allow access here or later in Settings → General.")) },
        confirmButton = {
            TextButton({
                dismiss()
                request.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }) { Text(t("Allow local network access")) }
        },
        dismissButton = { TextButton(::dismiss) { Text(t("Not now")) } },
    )
}

@Composable
internal fun LocalNetworkAccess(h: Hub, enabled: Boolean = true, preference: Boolean = false) {
    if (Build.VERSION.SDK_INT < 37) return
    val ctx = LocalContext.current
    var needed by remember { mutableStateOf(needsLocalAccess(ctx)) }
    var denied by rememberSaveable { mutableStateOf(h.config.flag("lan.denied")) }

    fun refresh() {
        val missing = needsLocalAccess(ctx)
        if (!missing) denied = false
        if (needed && !missing) h.networkChanged()
        needed = missing
    }

    val request = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        denied = !granted
        if (!granted) h.error = localAccessError()
        h.config["lan.denied"] = if (granted) "" else "true"
        h.config["lan.dismissed"] = if (granted) "" else "true"
        refresh()
    }
    LaunchedEffect(h.visible) { if (h.visible) refresh() }

    fun manage() {
        if (needed && !denied) request.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        else ctx.startActivity(Intent(ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", ctx.packageName, null)))
    }
    if (preference) {
        Rule()
        val label = when {
            !needed -> "Local network access allowed"
            denied -> "Manage app permissions"
            else -> "Allow local network access"
        }
        ActionRow(label, Icons.Outlined.Wifi, click = ::manage)
        return
    }
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(scheme.softAccent, MaterialTheme.shapes.medium)
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Wifi, null, Modifier.size(20.dp), tint = scheme.onSoftAccent)
            Text(
                t(if (needed) "Allow access if your domain points to a server on your home network."
                  else "Local network access allowed"),
                color = scheme.onSurface,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        TextButton(
            onClick = ::manage,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.textButtonColors(contentColor = scheme.onSoftAccent),
        ) {
            Text(t(if (needed && !denied) "Allow local network access" else "Manage app permissions"))
        }
    }
}
