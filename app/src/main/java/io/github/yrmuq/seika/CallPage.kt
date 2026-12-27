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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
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
import io.livekit.android.room.participant.Participant
import io.livekit.android.room.track.*
import java.time.*
import kotlinx.coroutines.*
import livekit.org.webrtc.RendererCommon.ScalingType

val Green = Color(0xff108462)
val Red = Color(0xffcf3e50)

internal val ColorScheme.callGreen: Color
    get() = if (surface.luminance() > .5f) Green else Color(0xff48d6a1)

internal val ColorScheme.callRed: Color
    get() = error

@Composable
private fun CallAction(
    icon: ImageVector,
    title: String,
    selected: Boolean = false,
    muted: Boolean = false,
    action: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        muted -> scheme.callRed.copy(alpha = .14f)
        selected -> scheme.softAccent
        else -> scheme.surfaceContainer
    }
    val fg = when {
        muted -> scheme.callRed
        selected -> scheme.onSoftAccent
        else -> scheme.onSurface
    }
    FilledIconButton(
        action, Modifier.size(48.dp), shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = bg, contentColor = fg),
    ) { Icon(icon, t(title), Modifier.size(23.dp)) }
}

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
        IconButton({ open = true }, Modifier.size(48.dp)) {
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
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.width(254.dp).padding(horizontal = 18.dp, vertical = 6.dp)) {
                Text(title + " · " + (value * 100).toInt() + "%", fontWeight = FontWeight.SemiBold)
                Slider(value, { calls.streamVolume(uid, it) }, valueRange = 0f..2f)
            }
        }
    }
}

@Composable
private fun Indicators(c: Calls, p: Participant, self: Boolean, tint: Color) {
    c.revision
    val id = p.identity?.value.orEmpty()
    val micOff = (self && c.muted) || c.indicators[id]?.first == true ||
        p.getTrackPublication(Track.Source.MICROPHONE)?.muted == true
    val soundOff = if (self) c.output == 0f else c.indicators[id]?.second == true
    if (micOff || soundOff)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (micOff) Icon(Icons.Default.MicOff, t("Mute"), Modifier.size(19.dp), tint)
            if (soundOff) Icon(Icons.AutoMirrored.Filled.VolumeOff, t("Mute"), Modifier.size(19.dp), tint)
        }
}

@Composable
private fun DirectStage(
    h: Hub, a: Account, peer: Obj?, r: Room?, modifier: Modifier, volume: (String) -> Unit,
) {
    val c = h.calls
    c.revision
    val scheme = MaterialTheme.colorScheme
    val s = h.config
    val other = c.participants.firstOrNull { it !== r?.localParticipant && it.identity?.value != a.uid }
    val id = other?.identity?.value.orEmpty()
    val title = peer?.str("display_name")?.ifBlank { null } ?: other?.name.orEmpty()
    val video = other?.getTrackPublication(Track.Source.CAMERA)?.takeUnless { it.muted }?.track as? VideoTrack
    val local = r?.localParticipant
    val preview = local?.getTrackPublication(Track.Source.CAMERA)?.takeUnless { it.muted }?.track as? VideoTrack
    val glow = if (other?.isSpeaking == true) scheme.callGreen else scheme.primary
    val field = remember(scheme) { Brush.radialGradient(listOf(scheme.softAccent, scheme.surfaceContainer)) }
    BoxWithConstraints(
        modifier.clip(RoundedCornerShape(20.dp)).background(field)
            .clickable(enabled = id.isNotEmpty()) { volume(id) },
        contentAlignment = Alignment.Center,
    ) {
        val short = maxHeight < 250.dp
        val avatar = s.metric("call_avatar")
        if (video != null && r != null) {
            Box(Modifier.fillMaxSize().background(Color.Black)) { LiveVideo(r, video) }
        } else {
            Column(
                Modifier.padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.background(glow.copy(alpha = .08f), CircleShape).padding(10.dp)
                        .background(glow.copy(alpha = .17f), CircleShape).padding(7.dp),
                ) {
                    Avatar(a, peer, title, avatar)
                }
                if (!short && title.isNotBlank())
                    Text(
                        title, fontWeight = FontWeight.Bold,
                        fontSize = (s.metric("participant") * 1.4f).sp,
                        textAlign = TextAlign.Center, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, color = scheme.onSurface,
                    )
            }
        }
        if (other != null)
            Box(Modifier.align(Alignment.TopStart).padding(12.dp)) {
                Indicators(c, other, false, if (video == null) scheme.callRed else Color.White)
            }
        if (local != null && r != null) {
            val corner = RoundedCornerShape(16.dp)
            Box(
                Modifier.align(Alignment.BottomEnd).padding(10.dp)
                    .width(if (short) 68.dp else 98.dp).aspectRatio(1.15f)
                    .clip(corner)
                    .background(if (preview == null) scheme.surface else Color.Black)
                    .border(2.dp, if (local.isSpeaking) scheme.callGreen else scheme.surface, corner),
                contentAlignment = Alignment.Center,
            ) {
                if (preview != null) LiveVideo(r, preview)
                else Avatar(a, a.user, a.user.str("display_name"), minOf(avatar, if (short) 40 else 56))
                Box(Modifier.align(Alignment.BottomStart).padding(5.dp)) {
                    Indicators(c, local, true, if (preview == null) scheme.callRed else Color.White)
                }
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
    val scheme = MaterialTheme.colorScheme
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
    Column(
        Modifier.fillMaxSize().background(scheme.surface),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CallAction(Icons.Default.KeyboardArrowDown, "Minimize") { c.minimized = true }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    chat?.title(a.uid)?.ifBlank { null } ?: t("Call in progress"),
                    color = scheme.onSurface, fontSize = s.metric("chat_name").sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(7.dp).background(scheme.callGreen, CircleShape))
                    Text(
                        duration(seconds), fontSize = s.metric("call_status").sp,
                        color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (group && missing.isNotEmpty())
                CallAction(
                    Icons.Default.Person,
                    "Absent",
                    selected = absent,
                ) {
                    absent = !absent
                }
            if (group && c.hidden.isNotEmpty())
                CallAction(Icons.Default.Visibility, "Show screen") {
                    c.hidden.clear()
                    c.subscribe()
                }
            Box {
                CallAction(
                    if (c.output == 0f) Icons.AutoMirrored.Filled.VolumeOff
                    else Icons.AutoMirrored.Filled.VolumeUp,
                    "Voice volume",
                    selected = route,
                ) {
                    route = true
                    bt { route = true }
                }
                DropdownMenu(route, { route = false }, shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.width(254.dp).padding(horizontal = 18.dp, vertical = 6.dp)) {
                        Text(
                            t("Voice volume") + " · " + (c.output * 100).toInt() + "%",
                            fontWeight = FontWeight.SemiBold,
                        )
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
            Box(
                Modifier.fillMaxWidth().weight(2f).padding(horizontal = 10.dp)
                    .clip(RoundedCornerShape(18.dp)).background(Color.Black)
            ) {
                LiveVideo(r, screen)
                Row(
                    Modifier.align(Alignment.TopEnd).padding(9.dp)
                        .background(Color.Black.copy(alpha = .62f), RoundedCornerShape(24.dp))
                ) {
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
        if (chat?.str("kind") == "direct" && screen == null && list.size <= 2 && !absent) {
            DirectStage(
                h, a, chat.peer(a.uid), r,
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp),
            ) { volume = it }
        } else LazyVerticalGrid(
            GridCells.Adaptive(s.metric("card_width").dp),
            Modifier.weight(1f).fillMaxWidth().stretchChatList(grid).padding(10.dp),
            state = grid,
            overscrollEffect = null,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!absent)
                items(list.size) { i ->
                    c.revision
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
                            .background(if (p.isSpeaking) scheme.softAccent else scheme.surfaceContainer)
                            .border(
                                2.dp,
                                if (p.isSpeaking) scheme.callGreen else Color.Transparent,
                                RoundedCornerShape(18.dp),
                            )
                            .clickable(enabled = id != a.uid) { volume = id },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (track != null && r != null)
                                Box(
                                    Modifier.height(s.metric("card_height").dp)
                                        .clip(RoundedCornerShape(13.dp)).background(Color.Black)
                                ) {
                                    LiveVideo(r, track)
                                }
                            else Avatar(a, person, title, s.metric("call_avatar"))
                            Text(
                                title, fontSize = s.metric("participant").sp,
                                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                                color = scheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            Indicators(c, p, id == a.uid, scheme.callRed)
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
                                scheme.surfaceContainerLow,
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
                                if (seconds - (last[id] ?: -20) >= 10) scheme.callGreen else scheme.onSurfaceVariant,
                            ) {
                                redial(id)
                            }
                            Text(
                                m.str("display_name"), fontSize = s.metric("ring").sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, color = scheme.onSurfaceVariant,
                            )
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
        val endColor = scheme.callRed.ink()
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 15.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CallAction(
                if (c.muted) Icons.Default.MicOff else Icons.Default.Mic,
                "Microphone",
                muted = c.muted,
            ) {
                c.mic(c.muted)
            }
            if (ctx.packageManager.hasSystemFeature("android.hardware.camera.any")) {
                CallAction(
                    if (c.camera) Icons.Default.Videocam else Icons.Default.VideocamOff,
                    "Camera",
                    selected = c.camera,
                ) {
                    camera { c.cam(!c.camera) }
                }
                if (c.camera) CallAction(Icons.Default.FlipCameraAndroid, "Switch") { c.flip() }
            }
            CallAction(
                if (c.sharing) Icons.Default.StopScreenShare else Icons.Default.ScreenShare,
                "Screen share",
                selected = c.sharing,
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
                Box(Modifier.background(scheme.surfaceContainer, CircleShape)) {
                    StreamVolume(c, remote, scheme.onSurface)
                }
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
                        Modifier.size(44.dp).background(scheme.callRed, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.StopScreenShare, t("Stop screen"), tint = endColor)
                    }
                    CircularProgressIndicator({ progress }, Modifier.fillMaxSize(), color = scheme.callRed)
                }
            } else
                Button(
                    { h.task { c.end() } },
                    modifier = Modifier.width(72.dp).height(48.dp),
                    shape = CircleShape,
                    contentPadding = PaddingValues(0.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = scheme.callRed, contentColor = endColor),
                ) {
                    Icon(Icons.Default.CallEnd, t("Hang up"))
                }
            if (!group && missing.isNotEmpty() && c.call.isNotEmpty())
                Box(Modifier.background(scheme.callGreen.copy(alpha = .12f), CircleShape)) {
                    Tool(Icons.Default.Call, "Ring again", scheme.callGreen) {
                        redial(missing.first().str("user_id"))
                    }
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
