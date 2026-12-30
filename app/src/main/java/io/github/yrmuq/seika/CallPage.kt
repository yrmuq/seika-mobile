package io.github.yrmuq.seika

import android.Manifest.permission.*
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.StopScreenShare
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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

val Red = Color(0xffcf3e50)

internal val ColorScheme.callGreen get() = tertiary

internal val ColorScheme.callRed: Color
    get() = error

@Composable
private fun CallAction(
    icon: ImageVector,
    title: String,
    selected: Boolean = false,
    action: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    IconButton(action, Modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(
        containerColor = if (selected) scheme.secondary else Color.Transparent,
        contentColor = if (selected) scheme.onSecondary else scheme.onSurface,
    )) { Icon(icon, t(title), Modifier.size(23.dp)) }
}

@Composable
internal fun callDuration(c: Calls): String {
    val seconds by produceState(0, c.started) {
        while (isActive) {
            value = Duration.between(c.started, Instant.now()).seconds.coerceAtLeast(0).toInt()
            delay(1000)
        }
    }
    return duration(seconds)
}

@Composable
internal fun ReturnToCall(h: Hub, a: Account?) {
    val c = h.calls
    val scheme = MaterialTheme.colorScheme
    val chat = if (a === c.owner) h.chats.firstOrNull { it.id == c.chat } else null
    val name = if (a != null && chat != null) chat.title(a.uid) else t("Call in progress")
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 7.dp)
        .clip(CircleShape).background(scheme.softAccent).clickable(onClickLabel = t("Back to call")) {
            c.minimized = false
        }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (a != null && chat != null) Avatar(a, if (chat.str("kind") == "group") chat else chat.peer(a.uid), name, 32)
        Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = scheme.onSoftAccent)
        Text(callDuration(c), fontSize = 13.sp, color = scheme.onSoftAccent)
        Icon(LineIcons.Phone, null, Modifier.size(18.dp), tint = scheme.onSoftAccent)
    }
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

private sealed interface Level {
    data object Voice : Level
    data class Stream(val id: ShareId) : Level
}

@Composable
private fun VolumePanel(label: String, value: Float, change: (Float) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(scheme.surfaceContainer, RoundedCornerShape(18.dp))
        .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text("${(value * 100).roundToInt()}%", color = scheme.onSoftAccent, fontSize = 14.sp)
        }
        TouchSlider(value, 2f, label, change)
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
            if (soundOff) Icon(LineIcons.VolumeX, t("Mute"), Modifier.size(19.dp), tint)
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
    val glow = scheme.callGreen
    BoxWithConstraints(
        modifier.clip(RoundedCornerShape(20.dp)).background(scheme.surface)
            .clickable(enabled = id.isNotEmpty()) { volume(id) },
        contentAlignment = Alignment.Center,
    ) {
        val short = maxHeight < 250.dp
        val avatar = (s.metric("call_avatar") * if (short) 1.06f else 1.69f).roundToInt()
        if (video != null && r != null) {
            Box(Modifier.fillMaxSize().background(Color.Black)) { LiveVideo(r, video) }
        } else {
            Column(
                Modifier.padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.border(if (other?.isSpeaking == true) 4.dp else 2.dp, glow, CircleShape)
                        .padding(7.dp),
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
        if (local != null && (preview != null || video != null)) {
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
    val chat = c.chatInfo
    val group = chat?.str("kind") == "group"
    val direct = chat?.str("kind") == "direct"
    val ctx = LocalContext.current
    val camera = permission(CAMERA)
    val bt = permission(BLUETOOTH_CONNECT)
    val capture =
        rememberLauncherForActivityResult(StartActivityForResult()) {
            if (it.resultCode == -1 && c.room === r) c.share(it.data)
        }
    var route by remember { mutableStateOf(false) }
    val share = c.shares.current
    var more by remember(c.call, share) { mutableStateOf(false) }
    var level by remember(c.call) { mutableStateOf<Level?>(null) }
    var volume by remember { mutableStateOf("") }
    var absent by remember { mutableStateOf(false) }
    fun elapsed() = Duration.between(c.started, Instant.now()).seconds.coerceAtLeast(0).toInt()
    var seconds by remember(c.started) { mutableIntStateOf(elapsed()) }
    val last = c.lastRing
    val list = c.participants
    c.revision
    val focus = share?.let { id -> list.firstOrNull { it.shareId() == id } }
    val screen = focus?.getTrackPublication(Track.Source.SCREEN_SHARE)?.track as? VideoTrack
    val hasHidden = c.shares.hidden.isNotEmpty()
    val target = level as? Level.Stream
    if (target != null && target.id != share) SideEffect { level = null }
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
    BackHandler {
        if (level != null) level = null else c.minimized = true
    }
    if (c.pip) {
        val track =
            screen
                ?: list.firstNotNullOfOrNull {
                    it.getTrackPublication(Track.Source.CAMERA)?.track as? VideoTrack
                }
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            if (r != null && track != null) LiveVideo(r, track)
            else Text(chat?.title(a.uid) ?: h.app.seikaLabel, color = Color.White)
        }
        return
    }
    Column(
        Modifier.fillMaxSize().background(scheme.surface).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val compact = LocalConfiguration.current.screenHeightDp <= 480
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = if (compact) 0.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            CallAction(LineIcons.ChevronDown, "Minimize") { c.minimized = true }
            val connected = r?.state == Room.State.CONNECTED
            val label = when {
                c.stoppingCamera || c.stoppingShare -> t("Stopping…")
                group -> chat.title(a.uid)
                connected -> t("Connected")
                else -> t("Connecting…")
            }
            Text(label, Modifier.weight(1f), textAlign = TextAlign.Center, fontSize = 14.sp,
                color = if (connected) scheme.callGreen else scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (group && missing.isNotEmpty())
                CallAction(Icons.Default.Person, "Absent", selected = absent) { absent = !absent }
            Text(duration(seconds), Modifier.widthIn(min = 49.dp), fontSize = (s.metric("call_status") + 2).sp,
                textAlign = TextAlign.Center, color = scheme.onSurface, maxLines = 1)
        }
        if (share != null && r != null && !absent)
            Box(
                Modifier.fillMaxWidth().weight(2f).padding(horizontal = 10.dp)
                    .clip(RoundedCornerShape(18.dp)).background(Color.Black)
            ) {
                if (screen != null) LiveVideo(r, screen)
                else CircularProgressIndicator(Modifier.align(Alignment.Center))
                Row(
                    Modifier.align(Alignment.TopEnd).padding(9.dp)
                        .background(Color.Black.copy(alpha = .62f), RoundedCornerShape(24.dp))
                ) {
                    if (c.shares.visible.size > 1)
                        Tool(Icons.Default.SwapHoriz, "Switch", Color.White) {
                            c.nextShare()
                        }
                }
            }
        val grid = rememberLazyGridState()
        if (direct && (share == null || r == null) && list.size <= 2 && !absent) {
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
        if (volume.isNotEmpty()) {
            val person = list.firstOrNull { it.identity?.value == volume }
            TouchSheet(person?.name?.ifBlank { null } ?: t("Voice volume"), { volume = "" }) {
                VolumePanel(t("Voice volume"), c.volumes[volume] ?: 1f) {
                    c.volumes[volume] = it
                    c.subscribe()
                }
            }
        }
        if (route) TouchSheet(t("Select speaker"), { route = false }) {
            c.endpoints.forEach { endpoint ->
                DropdownMenuItem(text = { Text(endpoint.name.toString()) },
                    trailingIcon = { if (c.route == endpoint) Icon(LineIcons.Check, null) },
                    onClick = { route = false; c.select(endpoint) })
            }
            if (c.endpoints.isEmpty()) Text(t("System"), Modifier.padding(14.dp))
        }
        if (more) TouchSheet(t("In call"), { more = false }) {
            val screenLabel = when {
                c.stoppingShare -> "Stopping…"
                c.sharing -> "Stop screen"
                else -> "Share my screen"
            }
            ActionRow(screenLabel, LineIcons.Monitor, sheet = true) {
                more = false
                if (c.stoppingShare) return@ActionRow
                if (c.sharing) c.share(null)
                else capture.launch(ctx.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
            }
            ActionRow("Select speaker", LineIcons.Volume2, sheet = true) {
                more = false
                route = true
                bt { route = true }
            }
            if (c.camera && !c.stoppingCamera) ActionRow("Switch camera", Icons.Default.FlipCameraAndroid, sheet = true) {
                more = false
                c.flip()
            }
            if (direct && missing.isNotEmpty() && c.call.isNotEmpty())
                ActionRow("Ring again", LineIcons.Phone, sheet = true) {
                    more = false
                    redial(missing.first().str("user_id"))
                }
            if (hasHidden) ActionRow("Resume viewing", LineIcons.Eye, sheet = true) {
                more = false
                c.resumeShares()
            }
            if (share != null && compact) ActionRow("Hide", LineIcons.EyeOff, sheet = true) {
                more = false
                c.hideShare(share)
            }
            if (direct && share != null) ActionRow("Stop remote stream", Icons.AutoMirrored.Filled.StopScreenShare,
                sheet = true, danger = true) {
                more = false
                c.stopRemote(share)
            }
        }
        Column(Modifier.widthIn(max = 412.dp).fillMaxWidth()
            .padding(horizontal = 10.dp).padding(bottom = if (compact) 4.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 12.dp)) {
            if (share != null && !compact) {
                Row(Modifier.fillMaxWidth().background(scheme.surfaceContainer, RoundedCornerShape(22.dp))
                    .padding(horizontal = 15.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Icon(LineIcons.Monitor, null, Modifier.size(22.dp), tint = scheme.onSoftAccent)
                    Column(Modifier.weight(1f)) {
                        Text(t("Stream"), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        val sender = chat?.items("members")?.firstOrNull { it.str("user_id") == share.sender }
                        Text(sender?.str("display_name") ?: focus?.name.orEmpty(), color = scheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                    }
                    TextButton({ c.hideShare(share) }) {
                        Text(t("Hide"), color = scheme.onSoftAccent)
                    }
                }
            } else if (hasHidden && !compact) {
                TextButton(c::resumeShares) { Text(t("Resume viewing")) }
            }
            val panel: @Composable () -> Unit = {
                if (target != null && target.id == share) key(target.id) {
                    VolumePanel(t("Stream volume"), c.streamVolumes[target.id.sender] ?: 1f) {
                        c.streamVolume(target.id, it)
                    }
                } else if (level == Level.Voice) VolumePanel(t("Voice volume"), c.output, c::volume)
            }
            if (compact && level != null) TouchSheet(t("Volume"), { level = null }) { panel() }
            else panel()
            CallDock(h, share, level, camera, { level = if (it == level) null else it }, { more = true })
        }
    }
}

@Composable
private fun CallDock(
    h: Hub, share: ShareId?, level: Level?, camera: (() -> Unit) -> Unit,
    select: (Level) -> Unit, more: () -> Unit,
) {
    val c = h.calls
    val scheme = MaterialTheme.colorScheme
    val cameraAvailable = LocalContext.current.packageManager.hasSystemFeature("android.hardware.camera.any")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val count = 4 + (if (cameraAvailable) 1 else 0) + (if (share != null) 1 else 0)
        val width = (maxWidth - 10.dp - 48.dp * (count - 1)).coerceIn(48.dp, 60.dp)
        val shape = if (maxWidth >= 48.dp * count + 10.dp) CircleShape else RoundedCornerShape(26.dp)
        FlowRow(Modifier.fillMaxWidth().background(scheme.surfaceContainer, shape)
            .border(1.dp, scheme.outlineVariant, shape).padding(5.dp),
            horizontalArrangement = Arrangement.SpaceBetween) {
            CallAction(if (c.muted) Icons.Default.MicOff else LineIcons.Mic,
                if (c.muted) "Unmute microphone" else "Mute microphone", selected = c.muted) {
                c.mic(c.muted)
            }
            if (cameraAvailable)
                CallAction(if (c.camera) LineIcons.Video else Icons.Default.VideocamOff,
                    if (c.stoppingCamera) "Stopping…" else "Camera", selected = c.camera) {
                    if (c.camera) {
                        if (!c.stoppingCamera) c.cam(false)
                    } else camera { c.cam(true) }
                }
            CallAction(if (c.output == 0f) LineIcons.VolumeX else LineIcons.Volume2, "Voice volume",
                selected = level == Level.Voice) { select(Level.Voice) }
            if (share != null) {
                val selected = level == Level.Stream(share)
                IconButton({ select(Level.Stream(share)) }, Modifier.size(48.dp),
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = if (selected) scheme.secondary else Color.Transparent,
                        contentColor = if (selected) scheme.onSecondary else scheme.onSurface,
                    )) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(LineIcons.Monitor, t("Stream volume"), Modifier.size(26.dp))
                        Icon(if (c.streamVolumes[share.sender] == 0f) LineIcons.VolumeX else LineIcons.Volume2,
                            null, Modifier.offset(y = (-2).dp).size(12.dp))
                    }
                }
            }
            CallAction(Icons.Default.MoreHoriz, "More actions", action = more)
            Button({ h.task { c.end() } }, modifier = Modifier.width(width).height(48.dp),
                contentPadding = PaddingValues(0.dp), shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xffd7374d), contentColor = Color.White)) {
                Icon(Icons.Default.CallEnd, t("Hang up"))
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
        if (track == null) ctx.hub.error = "[SEIKA-MOB-1405] " + t("Test failed") else video = r to track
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
