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

// A publication survives temporary track detachment, but a new broadcast gets its own sid.
internal data class ShareId(val sender: String, val sid: String)

internal fun Participant.shareId(): ShareId? {
    val sender = identity?.value ?: return null
    val publication = getTrackPublication(Track.Source.SCREEN_SHARE) ?: return null
    return ShareId(sender, publication.sid)
}

internal data class CallShares(
    private val available: List<ShareId> = emptyList(),
    val hidden: Set<ShareId> = emptySet(),
    private val selected: ShareId? = null,
) {
    val visible = available.filterNot { it in hidden }
    val current = selected?.takeIf { it in visible } ?: visible.firstOrNull()

    fun receiving(id: ShareId?) = id != null && id == current

    fun update(shares: List<ShareId>) =
        if (shares == available) this else CallShares(shares, hidden.intersect(shares.toSet()), current)

    fun next(): CallShares {
        if (visible.size < 2) return this
        return copy(selected = visible[(visible.indexOf(current) + 1) % visible.size])
    }

    fun hide(id: ShareId) = if (id == current) copy(hidden = hidden + id) else this

    fun resume() = copy(hidden = emptySet(), selected = current)
}

internal suspend fun confirmCaptureStop(
    disable: suspend () -> Boolean,
    inactive: () -> Boolean,
    release: () -> Unit,
): Boolean {
    try {
        if (withTimeoutOrNull(3000) { disable() } == true && inactive()) return true
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
    }
    return runCatching {
        release()
        inactive()
    }.getOrDefault(false)
}

@SuppressLint("MissingPermission")
class Calls(val hub: Hub) {
    private val app = hub.app
    private val guard = Mutex()
    private var connection = ""
    private var joining: Job? = null
    var owner by mutableStateOf<Account?>(null)
    var chat by mutableStateOf("")
    private var retainedChat by mutableStateOf<Obj?>(null)
    val chatInfo: Obj?
        get() = if (owner === hub.active) hub.chats.firstOrNull { it.id == chat } ?: retainedChat
                else retainedChat

    fun retainChat() {
        if (owner != null && owner === hub.active) retainedChat = chatInfo
    }

    var call by mutableStateOf("")
    var room by mutableStateOf<Room?>(null)
    var participants by mutableStateOf(listOf<Participant>())
    var revision by mutableIntStateOf(0)
    private val micLock = Mutex()
    private var micState by mutableStateOf(MicState())
    private var micReady = false
    val muted get() = micState.muted
    var camera by mutableStateOf(false)
    var sharing by mutableStateOf(false)
    var stoppingCamera by mutableStateOf(false)
        private set
    var stoppingShare by mutableStateOf(false)
        private set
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
    private val players = mutableMapOf<ShareId, StreamPlayer>()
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

    private fun streamVisible(id: ShareId?) =
        receiveVideo(foreground, pip, blocked) && shares.receiving(id)

    private fun receiveStream(event: RoomEvent.DataReceived) {
        val sender = event.participant ?: return
        val id = sender.shareId() ?: return
        if (event.encryptionType != LivekitModels.Encryption.Type.GCM ||
            event.participantIdentity != id.sender || event.data.size !in 1..1275 ||
            !streamVisible(id) || sender.getTrackPublication(Track.Source.SCREEN_SHARE_AUDIO) != null
        ) return
        players.getOrPut(id) { StreamPlayer(hub, streamVolumes[id.sender] ?: 1f) }.offer(event.data)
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
                        chatInfo?.let {
                            it.str("kind") == "direct" && it.items("members").any { m -> m.str("user_id") == id }
                        } == true
                )
                    share(null)
        }
    }

    val volumes = mutableStateMapOf<String, Float>()
    internal var shares by mutableStateOf(CallShares())
    private val telecom by lazy {
        CallsManager(app).apply { registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE) }
    }

    @OptIn(io.livekit.android.annotations.Beta::class)
    fun begin(a: Account, id: String, incoming: Incoming? = null) = hub.task {
        guard.withLock {
            if (a.removed || a.signingOut) return@withLock
            if (owner != null) {
                if (incoming == null || (owner === a && call == incoming.call)) return@withLock
                finishSession()
                if (a.removed || a.signingOut) return@withLock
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
            retainChat()
            val connectedId = uuid()
            connection = connectedId
            if (retainedChat == null) hub.scope.launch {
                val info = runCatching { Obj(a.request("chats/$id")) }.getOrNull()
                if (connection == connectedId && info?.id == id && retainedChat == null) retainedChat = info
            }
            joining = currentCoroutineContext().job
            minimized = false
            try {
                hub.background()
                val request =
                    if (incoming == null) "start?connection=$connection"
                    else "join?connection=$connection&call=${incoming.call}"
                val details = a.post("chats/$id/call/$request")
                call = details.getString("call_id")
                check(details.getString("chat_id") == id && (incoming == null || call == incoming.call))
                val url = liveKitBaseUrl(details.getString("livekit_url"))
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
                            if (event is RoomEvent.Disconnected) {
                                if (joining == null) hub.task { end(expectedConnection = connectedId) }
                            } else {
                                update()
                                subscribe()
                            }
                        }
                    }
                callTimeout(40000) { r.connect(url, details.getString("livekit_token")) }
                checkNotNull(r.e2eeManager).dataChannelEncryptionEnabled = true
                val name = incoming?.name ?: chatInfo?.title(a.uid) ?: hub.app.seikaLabel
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
                        onDisconnect = { hub.task { end(expectedConnection = connectedId) } },
                        onSetActive = {},
                        onSetInactive = {},
                    ) {
                        if (room !== r) {
                            launch { disconnect(DisconnectCause(DisconnectCause.LOCAL)) }
                            return@addCall
                        }
                        control = this
                        launch {
                            if (incoming != null) answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
                            else setActive()
                        }
                        launch { availableEndpoints.collect { if (room === r) endpoints = it } }
                        launch { currentCallEndpoint.collect { if (room === r) route = it } }
                        launch {
                            isMuted.collect { system ->
                                if (room === r) hub.task { applyMic(connectedId, system = system) }
                            }
                        }
                    }
                }
                callTimeout(15000) { applyMic(connectedId, initial = true) }
                val confirm = "chats/$id/call/connected?connection=$connectedId"
                confirmCall { a.post(confirm) }
                check(r.state != Room.State.DISCONNECTED)
                update()
                subscribe()
                announce()
                heartbeat =
                    hub.scope.launch {
                        while (isActive) {
                            delay(25000)
                            if (room !== r) break
                            announce()
                            runCatching { confirmCall { a.post(confirm) } }
                                .onFailure {
                                    if (it is retrofit2.HttpException && it.code() in listOf(401, 403, 404, 409)) {
                                        hub.task { end(expectedConnection = connectedId) }
                                    }
                                }
                        }
                    }
            } catch (e: Exception) {
                withContext(NonCancellable) { finishSession() }
                when {
                    e is CancellationException || e is java.io.IOException -> throw e
                    e is retrofit2.HttpException && e.code() == 409 ->
                        hub.error = "[SEIKA-MOB-1201] " + t("This call has ended")
                    e is retrofit2.HttpException -> throw e
                    else -> hub.error = "[SEIKA-MOB-1202] " + t("Could not join the call")
                }
            } finally {
                joining = null
            }
        }
    }

    private fun update() {
        val r = room ?: return
        val remote = r.remoteParticipants.values.toList()
        participants = remote + r.localParticipant
        shares = shares.update(remote.mapNotNull { it.shareId() })
        revision++
    }

    fun audio() {
        dsp.update(hub.config)
        val local = room?.localParticipant ?: return
        val mic = local.getTrackPublication(Track.Source.MICROPHONE)?.track as? LocalAudioTrack
        mic?.setAudioBufferCallback(dsp)
    }

    internal fun streamVolume(id: ShareId, level: Float) {
        if (id != shares.current) return
        streamVolumes[id.sender] = level.coerceIn(0f, 2f)
        subscribe()
    }

    fun select(endpoint: CallEndpointCompat) = hub.task { control?.requestEndpointChange(endpoint) }

    fun subscribe() {
        val visible = receiveVideo(foreground, pip, blocked)
        val participants = room?.remoteParticipants?.values.orEmpty()
        players.keys.toList().forEach { id ->
            val sender = participants.find { it.identity?.value == id.sender }
            if (!streamVisible(id) || sender?.shareId() != id ||
                sender.getTrackPublication(Track.Source.SCREEN_SHARE_AUDIO) != null
            ) players.remove(id)?.stop()
            else players[id]?.gain = streamVolumes[id.sender] ?: 1f
        }
        participants.forEach { p ->
            val uid = p.identity?.value.orEmpty()
            p.trackPublications.values.filterIsInstance<RemoteTrackPublication>().forEach { pub ->
                val wanted =
                    when (pub.source) {
                        Track.Source.SCREEN_SHARE,
                        Track.Source.SCREEN_SHARE_AUDIO -> streamVisible(p.shareId())
                        Track.Source.CAMERA -> visible
                        else -> true
                    }
                if (pub.isDesired != wanted) pub.setSubscribed(wanted)
                (pub.track as? RemoteAudioTrack)?.setVolume(
                    if (!wanted) 0.0 else playbackLevel(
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
            if (camera && !stoppingCamera) {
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

    fun mic(enabled: Boolean) = hub.task { applyMic(connection, local = !enabled) }

    private suspend fun applyMic(
        id: String,
        local: Boolean? = null,
        system: Boolean? = null,
        initial: Boolean = false,
    ) = micLock.withLock {
        if (connection != id || owner == null) return@withLock
        val next = MicState(local ?: micState.local, system ?: micState.system)
        val changed = muted != next.muted
        if (initial || (micReady && changed)) {
            val r = room ?: return@withLock
            val ok = r.localParticipant.setMicrophoneEnabled(!next.muted)
            if (room !== r) return@withLock
            check(ok)
            micReady = true
            audio()
        }
        micState = next
        if (changed) {
            hub.cue(if (muted) Cue.Muted else Cue.Unmuted)
            announce()
        }
    }

    private val cameraLock = Mutex()

    private suspend fun startCamera(p: LocalParticipant): Boolean {
        if (p.getTrackPublication(Track.Source.CAMERA) != null) return p.setCameraEnabled(true)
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

    private suspend fun stopCapture(r: Room, source: Track.Source) {
        val screen = source == Track.Source.SCREEN_SHARE
        val p = r.localParticipant
        val previous = p.getTrackPublication(source)?.track as? LocalVideoTrack
        val expected = connection
        if (screen) {
            stoppingShare = true
            screenAudio?.cancel()
        } else stoppingCamera = true
        try {
            val ok = confirmCaptureStop(
                disable = { if (screen) p.setScreenShareEnabled(false) else p.setCameraEnabled(false) },
                inactive = {
                    val publication = p.getTrackPublication(source)
                    publication?.track == null || (!screen && publication.muted)
                },
                release = {
                    if (room === r && previous != null) {
                        try {
                            previous.stopCapture()
                            p.unpublishTrack(previous, false)
                        } finally {
                            previous.dispose()
                        }
                    }
                },
            )
            if (room !== r) return
            if (!ok) {
                end(expectedConnection = expected)
                hub.error = if (screen)
                    "[SEIKA-MOB-1204] " + t("Could not stop sharing. Call ended")
                else "[SEIKA-MOB-1203] " + t("Could not stop the camera. Call ended")
                return
            }
            if (screen) {
                screenAudio = null
                sharing = false
            } else camera = false
            hub.cue(if (screen) Cue.StopShare else Cue.StopCamera)
            update()
        } finally {
            if (room === r) {
                if (screen) stoppingShare = false else stoppingCamera = false
                hub.alerts.service()
            }
        }
    }

    fun cam(enabled: Boolean): Job = hub.task {
        val r = room ?: return@task
        cameraLock.withLock {
            if (room !== r || camera == enabled) return@task
            if (!enabled) return@task stopCapture(r, Track.Source.CAMERA)
            if (blocked) return@task
            camera = true
            hub.alerts.service()
            try {
                val ok = startCamera(r.localParticipant)
                if (room !== r) return@task
                camera = ok
                if (ok) hub.cue(Cue.Camera)
                if (camera && blocked) cam(false)
                update()
            } catch (e: Exception) {
                if (room === r) camera = false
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
        val r = room ?: return@task
        projection.withLock {
            if (room !== r) return@withLock
            val p = r.localParticipant
            if (data != null && !blocked) {
                if (sharing) return@withLock
                val params =
                    ScreenCaptureParams(
                        data,
                        onStop = { hub.scope.launch { if (room === r && sharing && !stoppingShare) share(null) } },
                    )
                val enabled = p.setScreenShareEnabled(true, params)
                if (room !== r) return@withLock
                sharing = enabled
                if (sharing) hub.cue(Cue.Share)
                if (sharing && hub.config.flag("screenAudio")) {
                    screenAudio = hub.task {
                        recoverStreamAudio {
                            if (room !== r || blocked || !sharing) return@recoverStreamAudio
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
                }
                if (blocked) share(null)
            } else if (sharing) {
                return@task stopCapture(r, Track.Source.SCREEN_SHARE)
            }
            update()
        }
    }

    internal fun hideShare(id: ShareId) {
        shares = shares.hide(id)
        subscribe()
    }

    internal fun nextShare() {
        shares = shares.next()
        subscribe()
    }

    fun resumeShares() {
        shares = shares.resume()
        subscribe()
    }

    internal fun stopRemote(id: ShareId) {
        val account = owner ?: return
        if (chatInfo?.str("kind") != "direct") return
        val expected = connection
        val path = "chats/$chat/call/stop-screen/${id.sender}?call=$call"
        hub.task {
            if (connection == expected && shares.current == id) account.post(path)
        }
    }

    suspend fun endForAccount(account: Account) {
        if (owner?.key == account.key) end()
    }

    suspend fun end(expectedCall: String? = null, expectedConnection: String = connection) {
        fun matches() = expectedConnection == connection && (expectedCall == null || call == expectedCall)
        if (!matches()) return
        joining?.cancel()
        guard.withLock {
            if (matches()) withContext(NonCancellable) { finishSession() }
        }
    }

    private suspend fun finishSession() {
        val a = owner ?: return
        val previous = room
        room = null
        heartbeat?.cancel()
        heartbeat = null
        collecting?.cancel()
        collecting = null
        screenAudio?.cancelAndJoin()
        screenAudio = null
        players.values.forEach { it.stop() }
        players.clear()
        runCatching { previous?.disconnect() }
        runCatching { previous?.release() }
        runCatching {
            withTimeoutOrNull(2000) { control?.disconnect(DisconnectCause(DisconnectCause.LOCAL)) }
        }
        phone?.cancel()
        phone = null
        control = null
        endpoints = emptyList()
        route = null
        val joined = call.isNotEmpty()
        val path = "chats/$chat/call/leave?connection=$connection" + if (joined) "&call=$call" else ""
        connection = ""
        call = ""
        chat = ""
        retainedChat = null
        owner = null
        participants = emptyList()
        if (joined) hub.cue(Cue.End)
        indicators.clear()
        lastRing.clear()
        output = 1f
        volumes.clear()
        streamVolumes.clear()
        shares = CallShares()
        camera = false
        micReady = false
        micState = MicState()
        sharing = false
        stoppingCamera = false
        stoppingShare = false
        restoreCamera = false
        hub.background()
        // The server might have accepted a join before its response was lost.
        runCatching { withTimeoutOrNull(4000) { a.post(path) } }
        hub.reload()
    }
}
