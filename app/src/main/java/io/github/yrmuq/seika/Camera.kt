package io.github.yrmuq.seika

import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import livekit.org.webrtc.*

val adjustments =
    linkedMapOf(
        "brightness" to "Brightness",
        "contrast" to "Contrast",
        "saturation" to "Saturation",
        "temperature" to "White balance",
        "crop" to "Crop",
    )

@Composable
fun CameraControls(s: Settings) {
    for ((field, label) in adjustments) {
        val start = if (field == "crop") 0 else 100
        val v = s.number("camera.$field", start)
        Text(
            t(label) +
                " · " +
                (if (field in listOf("brightness", "temperature")) v - 100 else v) +
                "%"
        )
        Slider(
            v.toFloat(),
            { s["camera.$field"] = it.roundToInt().toString() },
            valueRange = 0f..if (field == "crop") 75f else 200f,
        )
    }
    Toggle(s, "camera.mirror", "Mirror")
    TextButton({ for (k in adjustments.keys + "mirror") s["camera.$k"] = "" }) { Text(t("Reset")) }
}

data class Adjustment(
    val brightness: Int = 100,
    val contrast: Int = 100,
    val saturation: Int = 100,
    val temperature: Int = 100,
    val crop: Int = 0,
    val mirror: Boolean = false,
) {
    fun table(plane: Int) =
        ByteArray(256) { x ->
            val y =
                when (plane) {
                    0 -> 128 + (x - 128) * contrast / 100 + brightness - 100
                    else ->
                        128 +
                            (x - 128) * saturation / 100 +
                            (temperature - 100) * (if (plane == 1) -1 else 1) / 3
                }
            y.coerceIn(0, 255).toByte()
        }
}

private fun Settings.adjustment() =
    Adjustment(
        number("camera.brightness", 100),
        number("camera.contrast", 100),
        number("camera.saturation", 100),
        number("camera.temperature", 100),
        number("camera.crop", 0).coerceIn(0, 75),
        flag("camera.mirror"),
    )

internal fun transformPlane(
    src: ByteBuffer,
    stride: Int,
    dst: ByteBuffer,
    outputStride: Int,
    w: Int,
    h: Int,
    table: ByteArray,
    horizontal: Boolean,
    vertical: Boolean,
) {
    val row = ByteArray(w)
    for (y in 0 until h) {
        src.position(y * stride)
        src.get(row)
        if (horizontal) {
            for (i in 0 until (w + 1) / 2) {
                val j = w - i - 1
                val tmp = row[i]
                row[i] = table[row[j].toInt() and 255]
                row[j] = table[tmp.toInt() and 255]
            }
        } else for (i in row.indices) row[i] = table[row[i].toInt() and 255]
        dst.position((if (vertical) h - 1 - y else y) * outputStride)
        dst.put(row)
    }
    dst.rewind()
}

class CameraFilter(private val settings: Settings) : VideoProcessor {
    @Volatile private var output: VideoSink? = null

    override fun setSink(videoSink: VideoSink?) {
        output = videoSink
    }

    override fun onCapturerStarted(success: Boolean) {}

    override fun onCapturerStopped() {}

    override fun onFrameCaptured(frame: VideoFrame) {
        val sink = output ?: return
        val params = settings.adjustment()
        if (params == Adjustment()) {
            sink.onFrame(frame)
            return
        }
        val buffer = frame.buffer
        fun dim(size: Int) = (size * (100 - params.crop) / 200 * 2).coerceAtLeast(2)
        val w = dim(buffer.width)
        val h = dim(buffer.height)
        val cropped =
            if (params.crop == 0) null
            else buffer.cropAndScale((buffer.width - w) / 2, (buffer.height - h) / 2, w, h, w, h)
        val src = cropped ?: buffer
        try {
            val result =
                if (params.copy(crop = 0) == Adjustment()) {
                    src.retain()
                    src
                } else color(src, params, frame.rotation) ?: return
            val picture = VideoFrame(result, frame.rotation, frame.timestampNs)
            try {
                sink.onFrame(picture)
            } finally {
                picture.release()
            }
        } finally {
            cropped?.release()
        }
    }

    private fun color(buffer: VideoFrame.Buffer, p: Adjustment, rotation: Int): VideoFrame.Buffer? {
        val raw = buffer.toI420() ?: return null
        try {
            val result = JavaI420Buffer.allocate(raw.width, raw.height)
            val rotated = rotation % 180 != 0
            fun plane(i: Int, src: ByteBuffer, s: Int, dst: ByteBuffer, d: Int) {
                val w = if (i == 0) raw.width else (raw.width + 1) / 2
                val h = if (i == 0) raw.height else (raw.height + 1) / 2
                transformPlane(
                    src.duplicate(),
                    s,
                    dst,
                    d,
                    w,
                    h,
                    p.table(i),
                    p.mirror && !rotated,
                    p.mirror && rotated,
                )
            }
            try {
                plane(0, raw.dataY, raw.strideY, result.dataY, result.strideY)
                plane(1, raw.dataU, raw.strideU, result.dataU, result.strideU)
                plane(2, raw.dataV, raw.strideV, result.dataV, result.strideV)
                return result
            } catch (e: Exception) {
                result.release()
                throw e
            }
        } finally {
            raw.release()
        }
    }
}
