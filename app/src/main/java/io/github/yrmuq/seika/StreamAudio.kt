package io.github.yrmuq.seika

import android.media.*
import io.livekit.android.audio.ScreenAudioCapturer
import io.livekit.android.room.Room
import io.livekit.android.room.track.DataPublishReliability
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

// One mono Opus frame per encrypted, lossy LiveKit packet. Never mix playback into the mic.
internal const val STREAM_AUDIO = "seika-screen-opus-v1"
private const val RATE = 48000
private const val PCM = AudioFormat.ENCODING_PCM_16BIT
private const val SAMPLES = RATE / 50
private const val BYTES = SAMPLES * 2

internal fun playbackLevel(stream: Boolean, voice: Float, person: Float, screen: Float): Float =
    (if (stream) screen else voice * person).coerceIn(0f, 2f)

internal inline fun writeSamples(size: Int, write: (Int, Int) -> Int) {
    var offset = 0
    while (offset < size) {
        val written = write(offset, size - offset)
        check(written in 1..(size - offset))
        offset += written
    }
}

internal suspend fun recoverStreamAudio(run: suspend () -> Unit) {
    repeat(3) { attempt ->
        currentCoroutineContext().ensureActive()
        try {
            run()
            return
        } catch (e: Exception) {
            if (e is CancellationException || e is SecurityException || attempt == 2) throw e
            delay(250L shl attempt)
        }
    }
}

private fun opus(encode: Boolean): MediaCodec {
    val mime = MediaFormat.MIMETYPE_AUDIO_OPUS
    val format = MediaFormat.createAudioFormat(mime, RATE, 1)
    if (encode) {
        format.setInteger(MediaFormat.KEY_BIT_RATE, 64000)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, BYTES)
    } else {
        // Android's Opus decoder requires OpusHead, codec delay and seek pre-roll in ns.
        val header = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        header.put("OpusHead".toByteArray()).put(1).put(1).putShort(0).putInt(RATE).putShort(0).put(0)
        header.flip()
        format.setByteBuffer("csd-0", header)
        format.setByteBuffer("csd-1", ByteBuffer.allocate(8))
        format.setByteBuffer("csd-2", ByteBuffer.allocate(8))
    }
    val codec = if (encode) MediaCodec.createEncoderByType(mime) else MediaCodec.createDecoderByType(mime)
    try {
        codec.configure(format, null, null, if (encode) MediaCodec.CONFIGURE_FLAG_ENCODE else 0)
        codec.start()
        return codec
    } catch (e: Exception) {
        codec.release()
        throw e
    }
}

private suspend fun MediaCodec.pump(
    input: suspend (ByteBuffer) -> Unit,
    output: suspend (ByteBuffer) -> Unit,
) {
    val info = MediaCodec.BufferInfo()
    var timeUs = 0L
    while (currentCoroutineContext().isActive) {
        val index = dequeueInputBuffer(10000)
        if (index >= 0) {
            val buffer = checkNotNull(getInputBuffer(index))
            buffer.clear()
            input(buffer)
            queueInputBuffer(index, 0, buffer.position(), timeUs, 0)
            timeUs += 20000
        }
        while (currentCoroutineContext().isActive) {
            val next = dequeueOutputBuffer(info, 0)
            if (next == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (next < 0) break
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
                    output(checkNotNull(getOutputBuffer(next)))
            } finally {
                releaseOutputBuffer(next, false)
            }
        }
    }
}

internal suspend fun sendStreamAudio(room: Room, capture: ScreenAudioCapturer) =
    withContext(Dispatchers.IO) {
        val codec = opus(true)
        try {
            val scratch = ByteBuffer.allocateDirect(BYTES / 2)
            var lost = 0
            codec.pump(
                input = { buffer ->
                    repeat(2) {
                        ensureActive()
                        var pcm = capture.onBufferRequest(scratch, PCM, 1, RATE, BYTES / 2, 0)?.byteBuffer
                        var misses = 0
                        while (pcm == null) {
                            // A short read has no usable samples. Skip it without replaying stale audio.
                            check(++misses <= 3)
                            delay(10)
                            pcm = capture.onBufferRequest(scratch, PCM, 1, RATE, BYTES / 2, 0)?.byteBuffer
                        }
                        pcm.rewind()
                        buffer.put(pcm)
                    }
                },
                output = { data ->
                    ensureActive()
                    check(room.e2eeManager?.isDataChannelEncryptionEnabled() == true)
                    val packet = ByteArray(data.remaining())
                    data.get(packet)
                    val sent = room.localParticipant.publishData(packet, DataPublishReliability.LOSSY, STREAM_AUDIO)
                    if (sent.isSuccess) lost = 0
                    else if (++lost >= 25 || sent.exceptionOrNull() is CancellationException) sent.getOrThrow()
                },
            )
        } finally {
            codec.release()
        }
    }

internal class StreamPlayer(hub: Hub, initial: Float) {
    private val frames = Channel<ByteArray>(5, BufferOverflow.DROP_OLDEST)
    @Volatile var gain = initial
    private val job = hub.task {
        withContext(Dispatchers.IO) {
            while (isActive) {
                try {
                    recoverStreamAudio { play() }
                    break
                } catch (e: Exception) {
                    if (e is CancellationException || e is SecurityException) throw e
                    // A route change may leave the output device unavailable for several seconds.
                    delay(5000)
                    while (frames.tryReceive().isSuccess) ensureActive()
                    frames.receive()
                }
            }
        }
    }

    private suspend fun play() {
        val codec = opus(false)
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(PCM).setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                )
                .setBufferSizeInBytes(maxOf(3 * BYTES, AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, PCM)))
                .build()
            try {
                track.play()
                val pcm = ShortArray(SAMPLES)
                codec.pump(
                    input = { it.put(frames.receive()) },
                    output = { data ->
                        val samples = data.order(ByteOrder.nativeOrder()).asShortBuffer()
                        val level = gain
                        while (samples.hasRemaining()) {
                            val n = minOf(pcm.size, samples.remaining())
                            for (i in 0 until n)
                                pcm[i] = (samples.get() * level).toInt().coerceIn(-32768, 32767).toShort()
                            writeSamples(n) { offset, count -> track.write(pcm, offset, count) }
                        }
                    },
                )
            } finally {
                track.release()
            }
        } finally {
            codec.release()
        }
    }

    fun offer(packet: ByteArray) {
        if (job.isActive) frames.trySend(packet)
    }

    fun stop() {
        job.cancel()
        frames.cancel()
    }
}
