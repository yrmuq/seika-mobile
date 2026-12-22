@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.yrmuq.seika

import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.*

fun Color.ink() = if (luminance() > .179f) Color.Black else Color.White

fun Settings.paint(key: String, fallback: Color) =
    if (flag("material")) fallback else this[key].toIntOrNull()?.let { Color(it) } ?: fallback

fun customTheme(s: Settings, base: ColorScheme): ColorScheme {
    val defaultAttach = base.surfaceContainer
    if (s.flag("material"))
        return base.copy(
            tertiaryContainer = defaultAttach,
            onTertiaryContainer = defaultAttach.ink(),
        )
    val accent = s.paint("accent", base.primary)
    val mine = s.paint("outgoing", base.primaryContainer)
    val other = s.paint("incoming", base.surfaceContainerHigh)
    val attach = s.paint("attachment", defaultAttach)
    return base.copy(
        primary = accent,
        onPrimary = accent.ink(),
        primaryContainer = mine,
        onPrimaryContainer = mine.ink(),
        secondaryContainer = other,
        onSecondaryContainer = other.ink(),
        tertiaryContainer = attach,
        onTertiaryContainer = attach.ink(),
    )
}

@Composable
fun ThemeColors(s: Settings) {
    val theme = MaterialTheme.colorScheme
    for ((key, label, value) in
        listOf(
            Triple("accent", "Accent", theme.primary),
            Triple("outgoing", "Messages", theme.primaryContainer),
            Triple("incoming", "Replies", theme.secondaryContainer),
            Triple("attachment", "Attachments", theme.tertiaryContainer),
        )) {
        var open by remember { mutableStateOf(false) }
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(t(label), Modifier.weight(1f))
            Box(
                Modifier.size(32.dp)
                    .clip(CircleShape)
                    .background(value)
                    .border(1.dp, theme.outline, CircleShape)
            )
        }
        if (open)
            ColorEditor(value, { open = false }) {
                s[key] = it.toArgb().toString()
                open = false
            }
    }
    TextButton({ listOf("accent", "outgoing", "incoming", "attachment").forEach { s[it] = "" } }) {
        Text(t("Reset"))
    }
}

@Composable
private fun ColorEditor(initial: Color, close: () -> Unit, save: (Color) -> Unit) {
    val hsv = remember {
        FloatArray(3).also { android.graphics.Color.colorToHSV(initial.toArgb(), it) }
    }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var sat by remember { mutableFloatStateOf(hsv[1]) }
    var light by remember { mutableFloatStateOf(hsv[2]) }
    val sample = Color.hsv(hue, sat, light)
    Dialog(close) {
        Surface(shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(20.dp)) {
                Box(
                    Modifier.fillMaxWidth()
                        .height(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(sample),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("#%06X".format(sample.toArgb() and 0xffffff), color = sample.ink())
                }
                Spacer(Modifier.height(12.dp))
                Canvas(
                    Modifier.fillMaxWidth()
                        .aspectRatio(1.45f)
                        .clip(RoundedCornerShape(10.dp))
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val start = awaitFirstDown()
                                var p = start
                                do {
                                    sat = (p.position.x / size.width).coerceIn(0f, 1f)
                                    light = 1f - (p.position.y / size.height).coerceIn(0f, 1f)
                                    p.consume()
                                    p =
                                        awaitPointerEvent().changes.firstOrNull {
                                            it.id == start.id
                                        } ?: break
                                } while (p.pressed)
                            }
                        }
                ) {
                    drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hue, 1f, 1f))))
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                    drawCircle(
                        sample.ink(),
                        8.dp.toPx(),
                        androidx.compose.ui.geometry.Offset(
                            size.width * sat,
                            size.height * (1f - light),
                        ),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()),
                    )
                }
                Slider(
                    hue,
                    { hue = it },
                    valueRange = 0f..360f,
                    track = {
                        Box(
                            Modifier.fillMaxWidth()
                                .height(8.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(
                                        (0..6).map { Color.hsv(60f * it, 1f, 1f) }
                                    )
                                )
                        )
                    },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(close) { Text(t("Cancel")) }
                    Button({ save(sample) }) { Text(t("Save")) }
                }
            }
        }
    }
}
