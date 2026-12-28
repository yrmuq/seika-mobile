@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.yrmuq.seika

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.lerp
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

fun Color.ink() = if (luminance() > .179f) Color.Black else Color.White

internal fun Settings.messageColor(mine: Boolean): Color? {
    if (appearance.fixed || flag("material")) return null
    return this[if (mine) "outgoing" else "incoming"].toIntOrNull()?.let { Color(it) }
}

internal fun customTheme(s: Settings, base: ColorScheme): ColorScheme {
    val accent = s["accent"].toIntOrNull()?.let { Color(it) }
    val attach = s["attachment"].toIntOrNull()?.let { Color(it) }
    if (accent == null && attach == null) return base
    val selected = accent?.let { lerp(base.surface, it, .16f) } ?: base.secondaryContainer
    val tint = accent?.readableOn(selected, base.onSurface) ?: base.onSecondaryContainer
    return base.copy(
        primary = accent ?: base.primary,
        onPrimary = accent?.ink() ?: base.onPrimary,
        secondary = accent ?: base.secondary,
        onSecondary = accent?.ink() ?: base.onSecondary,
        secondaryContainer = selected,
        onSecondaryContainer = tint,
        tertiaryContainer = attach ?: base.tertiaryContainer,
        onTertiaryContainer = attach?.ink() ?: base.onTertiaryContainer,
    )
}

@Composable
internal fun ThemePicker(s: Settings) {
    val selected = s.appearance
    val systemDark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    Text(t("Theme"), fontWeight = FontWeight.SemiBold)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val choices = listOf(Appearance.Light, Appearance.Dark, Appearance.System,
            Appearance.RoseWhite, Appearance.RoseBlack)
        val rows = when {
            maxWidth >= 500.dp * scale -> listOf(choices)
            maxWidth >= 260.dp * scale -> listOf(choices.take(3), choices.drop(3))
            else -> choices.chunked(2)
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in rows) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (choice in row) {
                    val chosen = selected == choice
                    val sample = choice.palette(systemDark)
                    val shape = RoundedCornerShape(14.dp)
                    Column(
                        Modifier.weight(1f)
                            .clip(shape)
                            .background(if (chosen) scheme.softAccent else scheme.surfaceContainer)
                            .border(if (chosen) 2.dp else 1.dp,
                                if (chosen) scheme.onSoftAccent else scheme.outlineVariant, shape)
                            .selectable(chosen, role = Role.RadioButton) { s["theme"] = choice.key }
                            .padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.fillMaxWidth().height(46.dp)
                            .background(sample.background, MaterialTheme.shapes.extraSmall).padding(6.dp)) {
                            if (choice == Appearance.System) {
                                Icon(Icons.Default.BrightnessAuto, null, Modifier.align(Alignment.Center),
                                    tint = sample.onBackground)
                            } else {
                                Box(Modifier.fillMaxWidth(.56f).height(14.dp)
                                    .background(sample.surfaceContainerHigh, CircleShape))
                                Box(Modifier.align(Alignment.BottomEnd).fillMaxWidth(.72f).height(14.dp)
                                    .background(sample.secondary, CircleShape))
                            }
                            if (chosen) Icon(LineIcons.Check, null,
                                Modifier.align(Alignment.TopEnd).size(18.dp)
                                    .background(scheme.onSoftAccent, CircleShape).padding(2.dp),
                                tint = scheme.softAccent)
                        }
                        Text(t(choice.label), fontSize = 12.sp, lineHeight = 1.25.em,
                            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            color = if (chosen) scheme.onSoftAccent else scheme.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PalettePreview(s: Settings) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().heightIn(min = 166.dp).background(scheme.surfaceContainer, shape)
            .border(1.dp, scheme.outlineVariant, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        for (mine in listOf(false, true)) {
            val color = s.messageColor(mine) ?: if (mine) scheme.softAccent else scheme.surface
            val ink = s.messageColor(mine)?.ink() ?: if (mine) scheme.onSoftAccent else scheme.onSurface
            Column(
                Modifier.align(if (mine) Alignment.End else Alignment.Start)
                    .background(color, MaterialTheme.shapes.large)
                    .padding(10.dp, 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!mine)
                    Row(
                        Modifier.background(scheme.tertiaryContainer, MaterialTheme.shapes.small).padding(8.dp, 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(LineIcons.File, null, Modifier.size(19.dp), tint = scheme.onTertiaryContainer)
                        Text(t("Route.pdf"), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            color = scheme.onTertiaryContainer)
                        Text(t("1.2 MB"), fontSize = 11.sp, color = scheme.onTertiaryContainer)
                    }
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(t(if (mine) "Great, I’ll grab my backpack!" else "Here is our route"),
                        Modifier.weight(1f, fill = false), color = ink, fontSize = 14.sp, lineHeight = 19.sp)
                    Text(if (mine) "16:33" else "16:32", color = ink.copy(alpha = .8f), fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
fun ThemeColors(s: Settings) {
    val theme = MaterialTheme.colorScheme
    for ((key, label, value) in
        listOf(
            Triple("accent", "Accent", theme.secondary),
            Triple("outgoing", "Messages", s.messageColor(true) ?: theme.background),
            Triple("incoming", "Replies", s.messageColor(false) ?: theme.background),
            Triple("attachment", "Attachments", theme.tertiaryContainer),
        )) {
        var open by remember { mutableStateOf(false) }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(MaterialTheme.shapes.small)
                .clickable { open = true }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(t(label), Modifier.weight(1f))
            Box(
                Modifier.size(32.dp)
                    .clip(CircleShape)
                    .background(value)
                    .border(1.dp, theme.outlineVariant, CircleShape)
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
