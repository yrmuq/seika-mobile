package io.github.yrmuq.seika

import android.media.*
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.io.File
import java.nio.ByteOrder
import kotlin.math.*
import kotlinx.coroutines.*

data class Wave(val bars: List<Float>, val seconds: Int)

internal enum class WaveGesture {
    Tap,
    Seek,
    Scroll,
}

internal fun waveGesture(dx: Float, dy: Float, slop: Float) =
    when {
        max(abs(dx), abs(dy)) < slop -> WaveGesture.Tap
        abs(dx) > abs(dy) -> WaveGesture.Seek
        else -> WaveGesture.Scroll
    }

fun bars(peaks: List<Int>): List<Float> {
    if (peaks.isEmpty()) return List(40) { 0f }
    val max = peaks.max().coerceAtLeast(1)
    return List(40) { i ->
        val first = i * peaks.size / 40
        val end = maxOf(first + 1, (i + 1) * peaks.size / 40)
        sqrt(peaks.subList(first, end).max().toFloat() / max)
    }
}

private val waves by lazy { android.util.LruCache<String, Wave>(128) }
private val workers = Dispatchers.IO.limitedParallelism(2)

private suspend fun waveform(file: File): Wave {
    val key = file.path + ":" + file.length()
    waves.get(key)?.let {
        return it
    }
    require(file.length() in 1..16777216L)
    val source = MediaExtractor()
    var decoder: MediaCodec? = null
    try {
        source.setDataSource(file.path)
        val fmt = source.getTrackFormat(0)
        require(
            fmt.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_OPUS &&
                fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1
        )
        source.selectTrack(0)
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        decoder = codec
        codec.configure(fmt, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        val peaks = ArrayList<Int>()
        var eof = false
        var peak = 0
        var count = 0
        while (peaks.size < 180000) {
            currentCoroutineContext().ensureActive()
            if (!eof) {
                val idx = codec.dequeueInputBuffer(5000)
                if (idx >= 0) {
                    val n = source.readSampleData(codec.getInputBuffer(idx)!!, 0)
                    eof = n < 0
                    codec.queueInputBuffer(
                        idx,
                        0,
                        n.coerceAtLeast(0),
                        source.sampleTime.coerceAtLeast(0L),
                        if (eof) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                    )
                    if (!eof) source.advance()
                }
            }
            val slot = codec.dequeueOutputBuffer(info, 5000)
            if (slot >= 0) {
                if (info.size > 0) {
                    val bytes = codec.getOutputBuffer(slot)!!
                    bytes.position(info.offset)
                    bytes.limit(info.offset + info.size)
                    val pcm = bytes.order(ByteOrder.nativeOrder()).asShortBuffer()
                    while (pcm.hasRemaining()) {
                        peak = maxOf(peak, abs(pcm.get().toInt()))
                        if (++count == 480) {
                            peaks.add(peak)
                            peak = 0
                            count = 0
                        }
                    }
                }
                codec.releaseOutputBuffer(slot, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        if (count > 0) peaks.add(peak)
        return Wave(bars(peaks), (peaks.size + 99) / 100).also { waves.put(key, it) }
    } finally {
        decoder?.release()
        source.release()
    }
}

@Composable
fun VoicePlayer(h: Hub, a: Account, f: Obj, local: Boolean, save: () -> Unit) {
    val id = f.id.ifEmpty { f.str("local") }
    val s = h.config
    val wave by
        produceState<Wave?>(null, a, id) {
            if (f.optLong("size_bytes") <= 16777216L)
                value =
                    withContext(workers) {
                        runCatching {
                            withTimeout(30000) {
                                waveform(if (f.id.isEmpty()) File(id) else a.file(h.app, id))
                            }
                        }
                            .getOrNull()
                    }
        }
    val p = h.listening
    val active = p.playing == id
    fun begin(at: Float = 0f) {
        val rest =
            if (local) emptyList()
            else
                h.messages
                    .flatMap { it.items("attachments") }
                    .filter(::voice)
                    .dropWhile { it.id != f.id }
                    .drop(1)
        p.play(a, f, rest, at)
    }
    val content: @Composable () -> Unit = {
        val scheme = MaterialTheme.colorScheme
        val color = LocalContentColor.current
        val accent = scheme.onSoftAccent.readableOn(
            if (local) scheme.surface else scheme.tertiaryContainer, color,
        )
        Row(
            Modifier.width((s.metric("wave_width") + if (local) 74 else 106).dp)
                .padding(
                    start = 6.dp, end = if (local) 24.dp else 0.dp,
                    top = 6.dp, bottom = 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledIconButton(
                onClick = { begin() },
                modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = scheme.secondary,
                    contentColor = scheme.onSecondary,
                ),
            ) {
                Icon(
                    if (active && !p.paused) Icons.Default.Pause else Icons.Default.PlayArrow,
                    t(if (active && !p.paused) "Pause" else "Play"),
                    Modifier.size(25.dp),
                )
            }
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                val height = s.metric("wave_height")
                Canvas(
                    Modifier.fillMaxWidth().height(height.dp).pointerInput(id) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            fun move(x: Float) {
                                val v = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                if (p.playing == id) p.seek(v) else begin(v)
                            }
                            var seeking = false
                            while (true) {
                                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                                if (change.id != down.id || change.isConsumed) break
                                if (!seeking) {
                                    val delta = change.position - down.position
                                    when (waveGesture(delta.x, delta.y, viewConfiguration.touchSlop)) {
                                        WaveGesture.Scroll -> break
                                        WaveGesture.Seek -> seeking = true
                                        WaveGesture.Tap -> if (change.pressed) continue
                                    }
                                }
                                change.consume()
                                move(change.position.x)
                                if (!change.pressed) break
                            }
                        }
                    }
                ) {
                    val step = size.width / 40
                    val progress = if (active) p.progress else 0f
                    repeat(40) { i ->
                        val x = (i + .5f) * step
                        val half = max(1.dp.toPx(), (wave?.bars?.get(i) ?: 0f) * size.height * .45f)
                        drawLine(
                            if (i < progress * 40) accent else color.copy(alpha = .4f),
                            Offset(x, center.y - half),
                            Offset(x, center.y + half),
                            step * .62f,
                            StrokeCap.Round,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        duration(if (active) p.seconds else wave?.seconds ?: 0),
                        fontSize = s.metric("time").sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                        overflow = TextOverflow.Ellipsis,
                    )
                    val speed = s.number("speed", 10)
                    Text(
                        when (speed) {
                            10 -> "1×"
                            15 -> "1.5×"
                            else -> "2×"
                        },
                        Modifier.clip(CircleShape)
                            .background(scheme.softAccent)
                            .clickable {
                                s["speed"] =
                                    when (speed) {
                                        10 -> "15"
                                        15 -> "20"
                                        else -> "10"
                                    }
                                p.speed()
                            }
                            .padding(9.dp, 5.dp),
                        fontSize = s.metric("bytes").sp,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSoftAccent,
                        lineHeight = 1.3.em,
                        maxLines = 1,
                    )
                }
            }
            if (!local) Tool(Icons.Default.FileDownload, "Save", accent, save)
        }
    }
    if (local) content()
    else
        Surface(
            Modifier.padding(vertical = 3.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ) {
            content()
        }
}
