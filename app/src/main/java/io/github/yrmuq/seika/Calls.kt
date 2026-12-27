package io.github.yrmuq.seika

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.telecom.DisconnectCause
import android.util.Base64
import androidx.compose.runtime.*
import androidx.core.telecom.*
import io.livekit.android.*
import io.livekit.android.audio.*
import io.livekit.android.e2ee.E2EEOptions
import io.livekit.android.events.*
import io.livekit.android.room.Room
import io.livekit.android.room.participant.*
import io.livekit.android.room.track.*
import io.livekit.android.room.track.screencapture.ScreenCaptureParams
import livekit.LivekitModels
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*

fun receiveVideo(foreground: Boolean, pip: Boolean, locked: Boolean) =
    !locked && (foreground || pip)

@SuppressLint("MissingPermission")
class Calls(val hub: Hub) {
    private val app = hub.app
    private val guard = Mutex()
    private var connection = ""
    var owner by mutableStateOf<Account?>(null)
    var chat by mutableStateOf("")
    var call by mutableStateOf("")
    var room by mutableStateOf<Room?>(null)
    var participants by mutableStateOf(listOf<Participant>())
    var revision by mutableIntStateOf(0)
    var muted by mutableStateOf(false)
    var camera by mutableStateOf(false)
    var sharing by mutableStateOf(false)
    var minimized by mutableStateOf(false)
    var pip by mutableStateOf(false)
    var foreground = false
    var blocked = false
    var restoreCamera = false
    var endpoints by mutableStateOf(listOf<CallEndpointCompat>())
    var route by mutableStateOf<CallEndpointCompat?>(null)
    private var control: CallControlScope? = null
    private var collecting: Job? = null
    private var phone: Job? = null
    private var heartbeat: Job? = null
    private var screenAudio: Job? = null
    private val players = mutableMapOf<String, StreamPlayer>()
    val streamVolumes = mutableStateMapOf<String, Float>()
    val dsp = Processor()
    var started by mutableStateOf(java.time.Instant.now())
    val lastRing = mutableStateMapOf<String, Int>()
    val indicators = mutableStateMapOf<String, Pair<Boolean, Boolean>>()
    var output by mutableFloatStateOf(1f)

    private fun announce() {
        val r = room ?: return
        if (r.e2eeManager?.isDataChannelEncryptionEnabled() != true) return
        val local = r.localParticipant
        val packet = byteArrayOf(if (muted) 1 else 0, if (output == 0f) 1 else 0)
        hub.scope.launch { runCatching { local.publishData(packet, topic = "seika-audio") } }
    }

    fun volume(level: Float) {
        val changed = (output == 0f) != (level == 0f)
        output = level
        subscribe()
        if (changed) announce()
    }

    private fun streamVisible(id: String) =
        receiveVideo(foreground, pip, blocked) && id !in hidden

    private fun receiveStream(event: RoomEvent.DataReceived) {
        val sender = event.participant ?: return
        val id = sender.identity?.value ?: return
        if (event.encryptionType != LivekitModels.Encryption.Type.GCM ||
            event.participantIdentity != id || event.data.size !in 1..1275 ||
            !streamVisible(id) || sender.getTrackPublication(Track.Source.SCREEN_SHARE) == null ||
            sender.getTrackPublication(Track.Source.SCREEN_SHARE_AUDIO) != null
        ) return
        players.getOrPut(id) { StreamPlayer(hub, streamVolumes[id] ?: 1f) }.offer(event.data)
    }

    private fun receive(event: RoomEvent.DataReceived) {
        val id = event.participant?.identity?.value ?: return
        when (event.topic) {
            "seika-audio" ->
                if (event.data.size == 2 && event.data.all { it.toInt() in 0..1 })
                    indicators[id] = (event.data[0].toInt() == 1) to (event.data[1].toInt() == 1)
            "seika-ctrl" ->
                if (
                    sharing &&
                        event.data.contentEquals("seika:stop_screen".toByteArray()) &&
                        hub.chats.any {
                            it.id == chat &&
                                it.str("kind") == "direct" &&
                                it.items("members").any { m -> m.str("user_id") == id }
                        }
                )
                    share(null)
        }
    }

    val volumes = mutableStateMapOf<String, Float>()
    val hidden = mutableStateListOf<String>()
    private val telecom by lazy {
        CallsManager(app).apply { registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE) }
    }

    @OptIn(io.livekit.android.annotations.Beta::class)
    fun begin(a: Account, id: String, incoming: Incoming? = null) = hub.task {
        guard.withLock {
            if (owner != null) {
                if (incoming == null) return@withLock
                finishSession()
            }
            hub.listening.stop()
            hub.recorder.stop(true)
            incoming?.let { hub.alerts.cancelCall(a, it.call, false) }
            if (hub.active !== a) hub.choose(a)
            if (hub.selected != id) hub.open(id)
            started = java.time.Instant.now()
            owner = a
            if (incoming == null) hub.cue(Cue.Dial)
            chat = id
            connection = uuid()
            minimized = false
            hub.background()
            try {
                val request =
                    if (incoming == null) "start?connection=$connection"
                    else "join?connection=$connection&call=${incoming.call}"
                val details = a.post("chats/$id/call/$request")
                call = details.getString("call_id")
                started =
                    runCatching { java.time.Instant.parse(details.str("started_at")) }
                        .getOrDefault(started)
                hub.alerts.service()
                LiveKit.init(app)
                val encryption = E2EEOptions()
                val raw = Base64.decode(details.getString("e2ee_key_b64"), Base64.DEFAULT)
                check(raw.size == 32 && encryption.keyProvider.rtcKeyProvider.setSharedKey(0, raw))
                val publish = VideoTrackPublishDefaults(simulcast = false, videoCodec = "h264")
                val options =
                    RoomOptions(
                        e2eeOptions = encryption,
                        adaptiveStream = false,
                        dynacast = false,
                        videoTrackPublishDefaults = publish,
                        screenShareTrackPublishDefaults = publish,
                        audioTrackCaptureDefaults =
                            LocalAudioTrackOptions(noiseSuppression = false),
                        videoTrackCaptureDefaults =
                            LocalVideoTrackOptions(
                                deviceId = hub.config["camera"].ifEmpty { null }
                            ),
                    )
                val r =
                    LiveKit.create(
                        app,
                        options,
                        LiveKitOverrides(
                            audioOptions = AudioOptions(audioHandler = NoAudioHandler())
                        ),
                    )
                room = r
                collecting =
                    hub.scope.launch {
                        r.events.collect { event ->
                            if (r !== room) return@collect
                            if (event is RoomEvent.DataReceived && event.topic == STREAM_AUDIO) {
                                receiveStream(event)
                                return@collect
                            }
                            when (event) {
                                is RoomEvent.DataReceived -> receive(event)
                                is RoomEvent.ParticipantConnected,
                                is RoomEvent.Reconnected -> announce()
                                is RoomEvent.ParticipantDisconnected ->
                                    event.participant.identity?.value?.let { indicators.remove(it) }
                                else -> Unit
                            }
                            if (event is RoomEvent.Disconnected) hub.task { end() }
                            else {
                                update()
                                subscribe()
                            }
                        }
                    }
                r.connect(details.getString("livekit_url"), details.getString("livekit_token"))
                r.e2eeManager?.dataChannelEncryptionEnabled = true
                val name = incoming?.name ?: hub.chat?.title(a.uid) ?: "Seika"
                phone = hub.task {
                    val attr =
                        CallAttributesCompat(
                            name,
                            Uri.fromParts("seika", id, null),
                            if (incoming != null) CallAttributesCompat.DIRECTION_INCOMING
                            else CallAttributesCompat.DIRECTION_OUTGOING,
                            callCapabilities = 0,
                        )
                    telecom.addCall(
                        attr,
                        onAnswer = {},
                        onDisconnect = { hub.task { end() } },
                        onSetActive = {},
                        onSetInactive = {},
                    ) {
                        control = this
                        launch {
                            if (incoming != null) answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
                            else setActive()
                        }
                        launch { availableEndpoints.collect { endpoints = it } }
                        launch { currentCallEndpoint.collect { route = it } }
                        launch { isMuted.collect { if (room === r && it != muted) mic(!it) } }
                    }
                }
                check(r.localParticipant.setMicrophoneEnabled(true))
                audio()
                a.post("chats/$id/call/connected?connection=$connection")
                update()
                subscribe()
                announce()
                val connectedId = connection
                heartbeat =
                    hub.scope.launch {
                        while (isActive) {
                            delay(25000)
                            announce()
                            runCatching {
                                a.post("chats/$id/call/connected?connection=$connection")
                            }
                                .onFailure {
                                    if (it is retrofit2.HttpException && it.code() in listOf(401, 403, 404, 409)) {
                                        hub.task { if (owner === a && connection == connectedId) end() }
                                    }
                                }
                        }
                    }
            } catch (e: Exception) {
                finishSession()
                throw e
            }
        }
    }

    private fun update() {
        val r = room ?: return
        participants = r.remoteParticipants.values.toList() + r.localParticipant
        revision++
    }

    fun audio() {
        dsp.update(hub.config)
        val local = room?.localParticipant ?: return
        val mic = local.getTrackPublication(Track.Source.MICROPHONE)?.track as? LocalAudioTrack
        mic?.setAudioBufferCallback(dsp)
    }

    fun streamVolume(uid: String, level: Float) {
        streamVolumes[uid] = level.coerceIn(0f, 2f)
        subscribe()
    }

    fun select(endpoint: CallEndpointCompat) = hub.task { control?.requestEndpointChange(endpoint) }

    fun subscribe() {
        val visible = receiveVideo(foreground, pip, blocked)
        val participants = room?.remoteParticipants?.values.orEmpty()
        players.keys.toList().forEach { uid ->
            val sender = participants.find { it.identity?.value == uid }
            if (!streamVisible(uid) || sender?.getTrackPublication(Track.Source.SCREEN_SHARE) == null ||
                sender.getTrackPublication(Track.Source.SCREEN_SHARE_AUDIO) != null
            ) players.remove(uid)?.stop()
            else players[uid]?.gain = streamVolumes[uid] ?: 1f
        }
        participants.forEach { p ->
            val uid = p.identity?.value.orEmpty()
            p.trackPublications.values.filterIsInstance<RemoteTrackPublication>().forEach { pub ->
                val wanted =
                    when (pub.source) {
                        Track.Source.SCREEN_SHARE,
                        Track.Source.SCREEN_SHARE_AUDIO -> streamVisible(uid)
                        Track.Source.CAMERA -> visible
                        else -> true
                    }
                if (pub.isDesired != wanted) pub.setSubscribed(wanted)
                (pub.track as? RemoteAudioTrack)?.setVolume(
                    playbackLevel(
                        pub.source == Track.Source.SCREEN_SHARE_AUDIO,
                        output,
                        volumes[uid] ?: 1f,
                        streamVolumes[uid] ?: 1f,
                    ).toDouble()
                )
            }
        }
    }

    fun screenLocked(value: Boolean) {
        blocked = value
        if (value) {
            if (camera) {
                restoreCamera = true
                cam(false)
            }
            share(null)
        } else if (restoreCamera && foreground) {
            restoreCamera = false
            cam(true)
        }
        subscribe()
    }

    fun mic(enabled: Boolean) = hub.task {
        if (room?.localParticipant?.setMicrophoneEnabled(enabled) == true) {
            if (muted == enabled) hub.cue(if (enabled) Cue.Unmuted else Cue.Muted)
            muted = !enabled
            announce()
            audio()
        }
    }

    private val cameraLock = Mutex()

    private suspend fun setCamera(p: LocalParticipant, enabled: Boolean): Boolean {
        if (!enabled || p.getTrackPublication(Track.Source.CAMERA) != null)
            return p.setCameraEnabled(enabled)
        val track = p.createVideoTrack(videoProcessor = CameraFilter(hub.config))
        var ok = false
        try {
            track.start()
            track.startCapture()
            ok = p.publishVideoTrack(track)
            return ok
        } finally {
            if (!ok) {
                track.stopCapture()
                track.dispose()
            }
        }
    }

    fun cam(enabled: Boolean): Job = hub.task {
        cameraLock.withLock {
            val p = room?.localParticipant ?: return@task
            if (camera == enabled) return@task
            if (enabled && blocked) return@task
            camera = enabled
            hub.alerts.service()
            try {
                val ok = setCamera(p, enabled)
                if (room?.localParticipant !== p) return@task
                camera = ok && enabled
                if (ok) hub.cue(if (enabled) Cue.Camera else Cue.StopCamera)
                if (camera && blocked) cam(false)
                update()
            } catch (e: Exception) {
                camera = false
                throw e
            } finally {
                hub.alerts.service()
            }
        }
    }

    fun flip() {
        (room?.localParticipant?.getTrackPublication(Track.Source.CAMERA)?.track
                as? LocalVideoTrack)
            ?.switchCamera()
    }

    private val projection = Mutex()

    fun share(data: Intent?): Job = hub.task {
        projection.withLock {
            val r = room ?: return@withLock
            val p = r.localParticipant
            if (data != null && !blocked) {
                if (sharing) return@withLock
                val params =
                    ScreenCaptureParams(
                        data,
                        onStop = { hub.scope.launch { if (room === r && sharing) share(null) } },
                    )
                val enabled = p.setScreenShareEnabled(true, params)
                if (room !== r) return@withLock
                sharing = enabled
                if (sharing) hub.cue(Cue.Share)
                if (sharing && hub.config.flag("screenAudio")) {
                    screenAudio = hub.task {
                        val capture = checkNotNull(
                            ScreenAudioCapturer.createFromScreenShareTrack(
                                p.getTrackPublication(Track.Source.SCREEN_SHARE)?.track
                            )
                        )
                        try {
                            sendStreamAudio(r, capture)
                        } finally {
                            capture.releaseAudioResources()
                        }
                    }
                }
                if (blocked) share(null)
            } else if (sharing) {
                sharing = false
                screenAudio?.cancelAndJoin()
                screenAudio = null
                p.setScreenShareEnabled(false)
                hub.cue(Cue.StopShare)
            }
            update()
        }
    }

    fun stopRemote(uid: String, direct: Boolean) = hub.task {
        if (direct) owner?.post("chats/$chat/call/stop-screen/$uid?call=$call")
        else {
            if (!hidden.remove(uid)) hidden.add(uid)
            subscribe()
        }
    }

    suspend fun end() = guard.withLock { finishSession() }

    private suspend fun finishSession() {
        val a = owner ?: return
        heartbeat?.cancel()
        collecting?.cancel()
        screenAudio?.cancelAndJoin()
        screenAudio = null
        players.values.forEach { it.stop() }
        players.clear()
        room?.disconnect()
        room?.release()
        room = null
        runCatching { control?.disconnect(DisconnectCause(DisconnectCause.LOCAL)) }
        phone?.cancel()
        control = null
        endpoints = emptyList()
        route = null
        val path = "chats/$chat/call/leave?connection=$connection&call=$call"
        val joined = call.isNotEmpty()
        call = ""
        chat = ""
        owner = null
        participants = emptyList()
        if (joined) hub.cue(Cue.End)
        indicators.clear()
        lastRing.clear()
        output = 1f
        volumes.clear()
        streamVolumes.clear()
        hidden.clear()
        camera = false
        muted = false
        sharing = false
        restoreCamera = false
        hub.background()
        if (joined) runCatching { a.post(path) }
        hub.reload()
    }
}
