package io.github.yrmuq.seika

import android.annotation.SuppressLint
import android.hardware.*
import android.media.*
import android.media.audiofx.*
import android.os.PowerManager
import androidx.compose.runtime.*
import io.livekit.android.audio.AudioBufferCallback
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*
import kotlinx.coroutines.*

class Processor : AudioBufferCallback {
    @Volatile var gain = 1f
    @Volatile var noise = 0f
    @Volatile var clicks = 0f
    private var baseline = 800f
    private var previous = 0f

    fun update(c: Settings) {
        gain = c.number("mic", 100) / 100f
        noise = c.number("noise", 25) / 100f
        clicks = c.number("clicks", 40) / 100f
    }

    fun process(samples: ByteBuffer, n: Int) {
        val data = samples.duplicate().order(ByteOrder.nativeOrder()).apply { clear() }
        val g = gain
        val ns = noise
        val impulse = clicks
        for (i in 0 until n - 1 step 2) {
            val x = data.getShort(i).toFloat()
            val delta = x - previous
            val v = if (abs(delta) > max(1800f, baseline * 8)) x - delta * impulse * .85f else x
            baseline += .003f * (abs(delta) - baseline)
            previous = v
            val gate = 1f - ns * (1f - min(1f, abs(v) / 500f))
            data.putShort(i, (v * g * gate).toInt().coerceIn(-32768, 32767).toShort())
        }
    }

    override fun onBuffer(
        buffer: ByteBuffer,
        audioFormat: Int,
        channelCount: Int,
        sampleRate: Int,
        bytesRead: Int,
        captureTimeNs: Long,
    ): Long {
        if (audioFormat == AudioFormat.ENCODING_PCM_16BIT) process(buffer, bytesRead)
        return captureTimeNs
    }
}

@SuppressLint("MissingPermission")
private fun input(): AudioRecord =
    AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setSampleRate(48000)
                .build()
        )
        .setBufferSizeInBytes(48000)
        .build()

class Voice(private val h: Hub) {
    var recording by mutableStateOf(false)
    var fixed by mutableStateOf(false)
    var elapsed by mutableIntStateOf(0)
    var level by mutableFloatStateOf(0f)
    val processor = Processor()
    private val finish = AtomicBoolean(false)
    private var discard = false

    fun start(a: Account, attach: (Obj) -> Unit) {
        if (recording) return
        recording = true
        fixed = false
        discard = false
        finish.set(false)
        elapsed = 0
        val file = File(h.staging(a), "voice-${uuid()}.ogg")
        h.task {
            try {
                processor.update(h.config)
                withContext(Dispatchers.IO) { record(file) }
                if (!discard && file.length() > 0) attach(h.localAttachment(file))
                else file.delete()
            } catch (e: Exception) {
                file.delete()
                throw e
            } finally {
                recording = false
                fixed = false
            }
        }
    }

    fun stop(cancel: Boolean = false) {
        discard = discard || cancel
        finish.set(true)
    }

    private fun record(file: File) {
        val mic = input()
        var encoder: MediaCodec? = null
        var mux: MediaMuxer? = null
        var track = -1
        var frames = 0L
        try {
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            encoder = codec
            codec.configure(
                MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48000, 1).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, 48000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1920)
                },
                null,
                null,
                MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            codec.start()
            val out = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            mux = out
            val info = MediaCodec.BufferInfo()
            mic.startRecording()
            var eos = false
            while (true) {
                val index = if (!eos) codec.dequeueInputBuffer(10000) else -1
                if (index >= 0) {
                    val buffer = codec.getInputBuffer(index)!!
                    buffer.clear()
                    eos = (finish.get() && frames >= 960) || frames >= 48000L * 1800
                    val n = if (eos) 0 else mic.read(buffer, min(1920, buffer.capacity()))
                    check(eos || n > 0)
                    if (n > 0) {
                        processor.process(buffer, n)
                        level =
                            (0 until n - 1 step 32).maxOfOrNull {
                                abs(buffer.order(ByteOrder.nativeOrder()).getShort(it).toInt()) /
                                    32768f
                            } ?: 0f
                    }
                    codec.queueInputBuffer(
                        index,
                        0,
                        n,
                        frames * 1000000 / 48000,
                        if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                    )
                    frames += n / 2
                    elapsed = (frames / 48000).toInt()
                }
                val next = codec.dequeueOutputBuffer(info, if (eos) 10000 else 0)
                if (next == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = out.addTrack(codec.outputFormat)
                    out.start()
                }
                if (next >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
                        out.writeSampleData(track, codec.getOutputBuffer(next)!!, info)
                    codec.releaseOutputBuffer(next, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            mic.release()
            encoder?.release()
            if (track >= 0) runCatching { mux?.stop() }
            mux?.release()
        }
    }
}

class Listening(val h: Hub) : SensorEventListener {
    private val audio = h.app.getSystemService(AudioManager::class.java)
    private val sensors = h.app.getSystemService(SensorManager::class.java)
    private val power = h.app.getSystemService(PowerManager::class.java)
    private var lock: PowerManager.WakeLock? = null
    private var player: MediaPlayer? = null
    private var timer: Job? = null
    var playing by mutableStateOf("")
    var paused by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)
    var seconds by mutableIntStateOf(0)

    private var pending = 0f

    fun play(a: Account, f: Obj, rest: List<Obj> = emptyList(), from: Float = 0f) {
        val id = f.id.ifEmpty { f.str("local") }
        if (playing == id) {
            paused = !paused
            if (paused) player?.pause() else startPlayback()
            return
        }
        stop()
        playing = id
        pending = from
        timer = h.task {
            try {
                val file = if (f.id.isBlank()) File(id) else a.file(h.app, id)
                val p = MediaPlayer()
                try {
                    withContext(Dispatchers.IO) {
                        p.setDataSource(file.path)
                        p.prepare()
                    }
                } catch (e: Exception) {
                    p.release()
                    throw e
                }
                player = p
                if (pending > 0f) seek(pending)
                p.setOnCompletionListener {
                    if (player !== p) return@setOnCompletionListener
                    stop()
                    if (rest.isNotEmpty() && h.config.flag("next", true))
                        play(a, rest.first(), rest.drop(1))
                }
                startPlayback()
                sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let {
                    sensors.registerListener(this@Listening, it, SensorManager.SENSOR_DELAY_NORMAL)
                }
                while (currentCoroutineContext().isActive) {
                    progress = p.currentPosition.toFloat() / p.duration.coerceAtLeast(1)
                    seconds = p.currentPosition / 1000
                    delay(150)
                }
            } catch (e: Exception) {
                if (e !is CancellationException && playing == id) stop()
                throw e
            }
        }
    }

    fun seek(v: Float) {
        pending = v.coerceIn(0f, 1f)
        progress = pending
        player?.let { it.seekTo((pending * it.duration).toLong(), MediaPlayer.SEEK_CLOSEST) }
    }

    private fun startPlayback() {
        if (paused) return
        player?.start()
        speed()
    }

    fun speed() {
        // Applying a non-zero speed can itself start a prepared or paused MediaPlayer.
        if (paused) return
        player?.let { it.playbackParams = it.playbackParams.setSpeed(h.config.number("speed", 10) / 10f) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        if (event.values[0] < event.sensor.maximumRange && h.calls.owner == null) {
            val device =
                audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                } ?: return
            if (
                lock == null &&
                    power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)
            ) {
                if (player?.routedDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return
                player?.preferredDevice = device
                lock =
                    power
                        .newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "Seika:voice")
                        .apply { acquire(1800000) }
            }
        } else release()
    }

    private fun release() {
        player?.preferredDevice = null
        lock?.let { if (it.isHeld) it.release() }
        lock = null
    }

    fun stop() {
        timer?.cancel()
        timer = null
        sensors.unregisterListener(this)
        release()
        player?.release()
        player = null
        playing = ""
        seconds = 0
        progress = 0f
        paused = false
    }
}

suspend fun testMic(config: Settings) =
    withContext(Dispatchers.IO) {
        val mic = input()
        val out =
            AudioTrack.Builder()
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(48000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(48000)
                .build()
        val buffer = ByteBuffer.allocateDirect(960)
        val processor = Processor()
        val queue = ArrayDeque<ByteArray>()
        try {
            mic.startRecording()
            out.play()
            while (isActive) {
                buffer.clear()
                val n = mic.read(buffer, 960)
                if (n <= 0) break
                processor.update(config)
                processor.process(buffer, n)
                queue.add(
                    ByteArray(n).also {
                        buffer.rewind()
                        buffer.get(it)
                    }
                )
                while (queue.size > config.number("delay", 300) / 10) {
                    val data = queue.removeFirst()
                    out.write(data, 0, data.size)
                }
            }
        } finally {
            mic.release()
            out.release()
        }
    }
