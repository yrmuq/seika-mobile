package io.github.yrmuq.seika

import android.media.*
import kotlin.math.*
import kotlinx.coroutines.*

enum class Cue(val first: Int, val last: Int) {
    Dial(440, 660),
    End(494, 330),
    Muted(620, 415),
    Unmuted(415, 620),
    Share(523, 784),
    StopShare(784, 523),
    Camera(660, 880),
    StopCamera(880, 660),
}

fun Cue.samples(): ShortArray =
    ShortArray(8640) { i ->
        val t = i / 48000.0
        fun note(f: Int, x: Double) =
            if (x < 0) 0.0 else sin(2 * PI * f * x) * min(x * 180, 1.0) * exp(-33 * x)
        ((note(first, t) + note(last, t - .064)) * 4000 * min(1.0, (.18 - t) * 120))
            .toInt()
            .toShort()
    }

fun Hub.cue(effect: Cue) {
    if (!config.flag("cues", true)) return
    scope.launch(Dispatchers.IO) {
        runCatching {
            val sound = effect.samples()
            val out =
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(48000)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(sound.size * 2)
                    .build()
            try {
                out.write(sound, 0, sound.size)
                out.play()
                delay(300)
            } finally {
                out.release()
            }
        }
    }
}
