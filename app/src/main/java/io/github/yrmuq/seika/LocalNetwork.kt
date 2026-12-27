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
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext

internal fun needsLocalAccess(ctx: Context) =
    Build.VERSION.SDK_INT >= 37 &&
        ctx.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
            PackageManager.PERMISSION_GRANTED

@Composable
internal fun LocalNetworkAccess(h: Hub, enabled: Boolean = true) {
    if (Build.VERSION.SDK_INT < 37) return
    val ctx = LocalContext.current
    var needed by remember { mutableStateOf(needsLocalAccess(ctx)) }
    var denied by rememberSaveable { mutableStateOf(false) }

    fun refresh() {
        val missing = needsLocalAccess(ctx)
        if (needed && !missing) h.networkChanged()
        needed = missing
    }

    val request = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        denied = !granted
        refresh()
    }
    LaunchedEffect(h.visible) { if (h.visible) refresh() }

    Column {
        Text(
            t(if (needed) "Allow access if your domain points to a server on your home network."
              else "Local network access allowed"),
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(
            onClick = {
                if (needed && !denied) request.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                else ctx.startActivity(
                    Intent(ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", ctx.packageName, null))
                )
            },
            enabled = enabled,
        ) {
            Text(t(if (needed && !denied) "Allow local network access" else "Manage app permissions"))
        }
    }
}
