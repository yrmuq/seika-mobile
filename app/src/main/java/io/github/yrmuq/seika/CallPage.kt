package io.github.yrmuq.seika

import android.Manifest.permission.*
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.track.*
import java.time.*
import kotlinx.coroutines.*
import livekit.org.webrtc.RendererCommon.ScalingType

val Green = Color(0xff179b54)
val Red = Color(0xffdf3344)

@Composable
fun LiveVideo(r: Room, track: VideoTrack) {
    key(r, track) {
        AndroidView(
            factory = { ctx ->
                TextureViewRenderer(ctx).apply {
                    r.initVideoRenderer(this)
                    setScalingType(ScalingType.SCALE_ASPECT_FIT)
                    track.addRenderer(this)
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = {
                track.removeRenderer(it)
                it.release()
            },
        )
    }
}

@Composable
private fun StreamVolume(calls: Calls, uid: String, tint: Color = LocalContentColor.current) {
    val value = calls.streamVolumes[uid] ?: 1f
    var open by remember(calls.call, uid) { mutableStateOf(false) }
    val title = t("Stream volume")
    Box {
        IconButton({ open = true }) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Default.DesktopWindows, title, Modifier.size(28.dp), tint)
                Icon(
                    if (value == 0f) Icons.AutoMirrored.Filled.VolumeOff
                    else Icons.AutoMirrored.Filled.VolumeUp,
                    null,
                    Modifier.offset(y = (-2).dp).size(14.dp),
                    tint,
                )
            }
        }
        DropdownMenu(open, { open = false }) {
            Column(Modifier.width(232.dp).padding(horizontal = 16.dp)) {
                Text(title + " · " + (value * 100).toInt() + "%")
                Slider(value, { calls.streamVolume(uid, it) }, valueRange = 0f..2f)
            }
        }
    }
}

@Composable
fun CallPage(h: Hub) {
    val c = h.calls
    val a = c.owner ?: return
    val r = c.room
    val s = h.config
    val chat = h.chats.firstOrNull { it.id == c.chat }
    val group = chat?.str("kind") == "group"
    val ctx = LocalContext.current
    val camera = permission(CAMERA)
    val bt = permission(BLUETOOTH_CONNECT)
    val capture =
        rememberLauncherForActivityResult(StartActivityForResult()) {
            if (it.resultCode == -1 && c.room === r) c.share(it.data)
        }
    var route by remember { mutableStateOf(false) }
    var volume by remember { mutableStateOf("") }
    var index by remember { mutableIntStateOf(0) }
    var absent by remember { mutableStateOf(false) }
    fun elapsed() = Duration.between(c.started, Instant.now()).seconds.coerceAtLeast(0).toInt()
    var seconds by remember(c.started) { mutableIntStateOf(elapsed()) }
    val last = c.lastRing
    val list = c.participants
    c.revision
    val streams = list.filter {
        it.identity?.value != a.uid && it.getTrackPublication(Track.Source.SCREEN_SHARE) != null
    }
    val screens = streams.filter { it.identity?.value !in c.hidden }
    val focus = screens.getOrNull(index) ?: screens.firstOrNull()
    val screen = focus?.getTrackPublication(Track.Source.SCREEN_SHARE)?.track as? VideoTrack
    val missing =
        chat?.items("members").orEmpty().filter {
            it.str("user_id") != a.uid && list.none { p -> p.identity?.value == it.str("user_id") }
        }
    fun redial(uid: String) {
        if (seconds - (last[uid] ?: -20) < 10) return
        last[uid] = seconds
        h.task { a.post("chats/" + c.chat + "/call/ring/" + uid + "?call=" + c.call) }
    }
    LaunchedEffect(c.call) {
        while (isActive) {
            delay(1000)
            seconds = elapsed()
        }
    }
    LaunchedEffect(missing.size) { if (missing.isEmpty()) absent = false }
    BackHandler { c.minimized = true }
    if (c.pip) {
        val track =
            screen
                ?: list.firstNotNullOfOrNull {
                    it.getTrackPublication(Track.Source.CAMERA)?.track as? VideoTrack
                }
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            if (r != null && track != null) LiveVideo(r, track)
            else Text(chat?.title(a.uid) ?: "Seika", color = Color.White)
        }
        return
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Tool(Icons.Default.KeyboardArrowDown, "Minimize") { c.minimized = true }
            Text(duration(seconds), Modifier.weight(1f), fontSize = s.metric("call_status").sp)
            if (group && missing.isNotEmpty())
                Tool(
                    Icons.Default.Person,
                    "Absent",
                    if (absent) Green else LocalContentColor.current,
                ) {
                    absent = !absent
                }
            if (group && c.hidden.isNotEmpty())
                Tool(Icons.Default.Visibility, "Show screen") {
                    c.hidden.clear()
                    c.subscribe()
                }
            Box {
                Tool(
                    if (c.output == 0f) Icons.AutoMirrored.Filled.VolumeOff
                    else Icons.AutoMirrored.Filled.VolumeUp,
                    "Voice volume",
                ) {
                    route = true
                    bt { route = true }
                }
                DropdownMenu(route, { route = false }) {
                    Column(Modifier.width(214.dp).padding(horizontal = 16.dp)) {
                        Text(t("Voice volume") + " · " + (c.output * 100).toInt() + "%")
                        Slider(c.output, c::volume, valueRange = 0f..2f)
                    }
                    c.endpoints.forEach { e ->
                        DropdownMenuItem(
                            text = { Text(e.name.toString()) },
                            onClick = {
                                route = false
                                c.select(e)
                            },
                        )
                    }
                }
            }
        }
        if (screen != null && r != null && !absent)
            Box(Modifier.fillMaxWidth().weight(2f).background(Color.Black)) {
                LiveVideo(r, screen)
                Row(Modifier.align(Alignment.BottomEnd).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(24.dp))) {
                    if (group) {
                        focus.identity?.value?.let { StreamVolume(c, it, Color.White) }
                        Tool(Icons.Default.VisibilityOff, "Hide", Color.White) {
                            focus.identity?.value?.let { c.stopRemote(it, false) }
                        }
                    }
                    if (screens.size > 1)
                        Tool(Icons.Default.SwapHoriz, "Switch", Color.White) {
                            index = (index + 1) % screens.size
                        }
                }
            }
        val grid = rememberLazyGridState()
        LazyVerticalGrid(
            GridCells.Adaptive(s.metric("card_width").dp),
            Modifier.weight(1f).fillMaxWidth().stretchChatList(grid).padding(10.dp),
            state = grid,
            overscrollEffect = null,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!absent)
                items(list.size) { i ->
                    val p = list[i]
                    val id = p.identity?.value.orEmpty()
                    val person = chat?.items("members")?.find { it.str("user_id") == id }
                    val title = person?.str("display_name") ?: p.name.orEmpty()
                    val track =
                        p.getTrackPublication(Track.Source.CAMERA)?.takeUnless { it.muted }?.track
                            as? VideoTrack
                    Box(
                        Modifier.heightIn(min = s.metric("card_height").dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .border(
                                2.dp,
                                if (p.isSpeaking) Green else Color.Transparent,
                                RoundedCornerShape(18.dp),
                            )
                            .clickable(enabled = id != a.uid) { volume = id },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(8.dp),
                        ) {
                            if (track != null && r != null)
                                Box(Modifier.height(s.metric("card_height").dp)) {
                                    LiveVideo(r, track)
                                }
                            else Avatar(a, person, title, s.metric("call_avatar"))
                            Text(title, fontSize = s.metric("participant").sp)
                            Row {
                                if (
                                    (id == a.uid && c.muted) ||
                                        c.indicators[id]?.first == true ||
                                        p.getTrackPublication(Track.Source.MICROPHONE)?.muted ==
                                            true
                                )
                                    Icon(Icons.Default.MicOff, t("Mute"), tint = Red)
                                if (
                                    if (id == a.uid) c.output == 0f
                                    else c.indicators[id]?.second == true
                                )
                                    Icon(Icons.Default.VolumeOff, t("Mute"), tint = Red)
                            }
                        }
                    }
                }
            if (group && (absent || seconds < 300))
                items(missing.size) { i ->
                    val m = missing[i]
                    val id = m.str("user_id")
                    Column(
                        Modifier.heightIn(min = s.metric("card_height").dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceDim,
                                RoundedCornerShape(18.dp),
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Avatar(a, m, m.str("display_name"), s.metric("call_avatar"))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Tool(
                                Icons.Default.Call,
                                "Ring again",
                                if (seconds - (last[id] ?: -20) >= 10) Green else Color.Gray,
                            ) {
                                redial(id)
                            }
                            Text(m.str("display_name"), fontSize = s.metric("ring").sp)
                        }
                    }
                }
        }
        if (volume.isNotEmpty())
            AlertDialog(
                onDismissRequest = { volume = "" },
                title = { Text(t("Voice volume")) },
                text = {
                    Column {
                        val v = c.volumes[volume] ?: 1f
                        Text((v * 100).toInt().toString() + "%")
                        Slider(
                            v,
                            {
                                c.volumes[volume] = it
                                c.subscribe()
                            },
                            valueRange = 0f..2f,
                        )
                    }
                },
                confirmButton = { TextButton({ volume = "" }) { Text(t("Close")) } },
            )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tool(
                if (c.muted) Icons.Default.MicOff else Icons.Default.Mic,
                "Microphone",
                if (c.muted) Red else LocalContentColor.current,
            ) {
                c.mic(c.muted)
            }
            if (ctx.packageManager.hasSystemFeature("android.hardware.camera.any")) {
                Tool(
                    if (c.camera) Icons.Default.Videocam else Icons.Default.VideocamOff,
                    "Camera",
                ) {
                    camera { c.cam(!c.camera) }
                }
                if (c.camera) Tool(Icons.Default.FlipCameraAndroid, "Switch") { c.flip() }
            }
            Tool(
                if (c.sharing) Icons.Default.StopScreenShare else Icons.Default.ScreenShare,
                "Screen share",
            ) {
                if (c.sharing) c.share(null)
                else
                    capture.launch(
                        ctx.getSystemService(MediaProjectionManager::class.java)
                            .createScreenCaptureIntent()
                    )
            }
            val remote = focus?.identity?.value
            if (!group && remote != null) {
                StreamVolume(c, remote)
                var progress by remember { mutableFloatStateOf(0f) }
                Box(
                    Modifier.size(54.dp).pointerInput(remote) {
                        detectTapGestures(
                            onPress = {
                                val start = System.nanoTime()
                                val up =
                                    withTimeoutOrNull(1500) {
                                        coroutineScope {
                                            val ring = launch {
                                                while (isActive) {
                                                    progress = (System.nanoTime() - start) / 1.5e9f
                                                    delay(16)
                                                }
                                            }
                                            try {
                                                tryAwaitRelease()
                                            } finally {
                                                ring.cancel()
                                            }
                                        }
                                    }
                                progress = 0f
                                if (up == null) h.task { c.end() }
                                else if (up) c.stopRemote(remote, true)
                            }
                        )
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(44.dp).background(Red, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.StopScreenShare, t("Stop screen"), tint = Color.White)
                    }
                    CircularProgressIndicator({ progress }, Modifier.fillMaxSize(), color = Red)
                }
            } else
                FilledIconButton(
                    { h.task { c.end() } },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Red),
                ) {
                    Icon(Icons.Default.CallEnd, t("Hang up"), tint = Color.White)
                }
            if (!group && missing.isNotEmpty() && c.call.isNotEmpty())
                Tool(Icons.Default.Call, "Ring again", Green) {
                    redial(missing.first().str("user_id"))
                }
        }
    }
}

@Composable
fun CameraPreview(s: Settings) {
    val ctx = LocalContext.current
    val id = s["camera"]
    var video by remember { mutableStateOf<Pair<Room, LocalVideoTrack>?>(null) }
    DisposableEffect(id) {
        val r = io.livekit.android.LiveKit.create(ctx.applicationContext)
        val track = runCatching {
            r.localParticipant
                .createVideoTrack(
                    videoProcessor = CameraFilter(s),
                    options = LocalVideoTrackOptions(deviceId = id.ifBlank { null }),
                )
                .also {
                    it.start()
                    it.startCapture()
                }
        }
            .getOrNull()
        if (track == null) ctx.hub.error = t("Test failed") else video = r to track
        onDispose {
            video = null
            track?.stopCapture()
            track?.dispose()
            r.release()
        }
    }
    video?.let {
        Box(Modifier.fillMaxWidth().aspectRatio(4 / 3f)) { LiveVideo(it.first, it.second) }
    }
}
