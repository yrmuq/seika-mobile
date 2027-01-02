@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.yrmuq.seika

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*

fun Color.ink() = if (luminance() > .179f) Color.Black else Color.White

internal fun Settings.bubbleColor(mine: Boolean, scheme: ColorScheme): Color {
    if (appearance.fixed) return scheme.defaultBubble(mine)
    if (flag("material")) return if (mine) scheme.primary else scheme.surfaceContainerHigh
    val manual = this[if (mine) "outgoing" else "incoming"].toIntOrNull()
    if (manual != null) return Color(manual)
    if (mine && this["accent"].toIntOrNull() != null) return scheme.secondary
    return scheme.defaultBubble(mine)
}

internal val LocalAttachmentBackground = compositionLocalOf { Color.Unspecified }

internal val attachmentBackground: Color
    @Composable get() {
        val color = LocalAttachmentBackground.current
        return if (color == Color.Unspecified) MaterialTheme.colorScheme.tertiaryContainer else color
    }

internal fun ColorScheme.messageAttachment(mine: Boolean, bubble: Color, manual: Boolean): Color {
    if (mine || manual) return tertiaryContainer
    // Tint the reply itself so the card keeps its hue in both light and dark palettes.
    return onTertiaryContainer.copy(alpha = .15f).compositeOver(bubble)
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
internal fun AppearanceSettings(s: Settings) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Theme")
        ThemePicker(s)
    }
    Panel {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(t("Preview lines"), fontWeight = FontWeight.Medium, fontSize = 15.sp)
            val lines = s.number("preview_lines", 1).coerceIn(1, 4)
            Row(Modifier.fillMaxWidth().clip(CircleShape).background(scheme.surfaceContainer).selectableGroup()) {
                for (number in 1..4) {
                    val active = lines == number
                    Box(Modifier.weight(1f).heightIn(min = 48.dp)
                        .selectable(active, role = Role.RadioButton) { s["preview_lines"] = number.toString() }
                        .padding(horizontal = 2.dp, vertical = 4.dp)
                        .background(if (active) scheme.secondary else Color.Transparent, CircleShape)
                        .padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                        Text(number.toString(), color = if (active) scheme.onSecondary else scheme.onSurface,
                            fontWeight = FontWeight.Medium, fontSize = 15.sp)
                    }
                }
            }
        }
    }
    if (s.appearance.fixed) {
        Text(t("Rose uses a fixed palette. Your colors are saved for the other themes."),
            Modifier.padding(horizontal = 6.dp), color = scheme.onSurfaceVariant, fontSize = 13.sp)
    } else {
        val material = s.flag("material")
        Panel {
            SwitchRow("Material You", material, "Android system colors", LineIcons.Palette) {
                s["material"] = it.toString()
            }
        }
        if (!material) Panel { ThemeColors(s) }
    }
}

@Composable
private fun ThemePicker(s: Settings) {
    val selected = s.appearance
    val scheme = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    val choices = listOf(Appearance.Light, Appearance.Dark, Appearance.System,
        Appearance.RoseWhite, Appearance.RoseBlack)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val rows = when {
            maxWidth >= 500.dp * scale -> listOf(choices)
            maxWidth >= 276.dp * scale -> listOf(choices.take(3), choices.drop(3))
            else -> choices.chunked(2)
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in rows) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in row) {
                    val chosen = selected == choice
                    val sample = choice.palette(false)
                    val shape = RoundedCornerShape(17.dp)
                    val (first, second) = when (choice) {
                        Appearance.System -> Color(0xfff4f7fb) to Color(0xff242528)
                        Appearance.Dark -> Color(0xff28292d) to sample.secondary
                        Appearance.RoseWhite -> Color(0xffffe9e8) to Color(0xffe68a86)
                        Appearance.RoseBlack -> Color(0xff472628) to sample.primary
                        else -> sample.surface to sample.secondary
                    }
                    val split = Brush.linearGradient(.52f to first, .53f to second)
                    Box(Modifier.weight(1f).heightIn(min = 92.dp).clip(shape)
                        .background(if (chosen) lerp(scheme.surface, scheme.onSoftAccent, .08f) else scheme.surface)
                        .border(if (chosen) 2.dp else 1.dp, if (chosen) scheme.onSoftAccent else scheme.outlineVariant, shape)
                        .selectable(chosen, role = Role.RadioButton) { s["theme"] = choice.key },
                        contentAlignment = Alignment.Center) {
                        Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.size(44.dp).background(split, CircleShape)
                                .border(1.dp, scheme.onSurface.copy(.14f), CircleShape))
                            Text(t(choice.label), fontSize = 13.sp, lineHeight = 1.25.em,
                                fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                                color = if (chosen) scheme.onSoftAccent else scheme.onSurface)
                        }
                        if (chosen) Icon(LineIcons.Check, null,
                            Modifier.align(Alignment.TopEnd).padding(7.dp).size(18.dp)
                                .background(scheme.onSoftAccent, CircleShape).padding(3.dp), tint = scheme.softAccent)
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeColors(s: Settings) {
    val theme = MaterialTheme.colorScheme
    val fields = listOf(
        Triple("accent", "Accent", theme.secondary),
        Triple("outgoing", "Messages", s.bubbleColor(true, theme)),
        Triple("incoming", "Replies", s.bubbleColor(false, theme)),
        Triple("attachment", "Attachments", theme.tertiaryContainer),
    )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val columns = if (maxWidth >= 280.dp * LocalDensity.current.fontScale) 2 else 1
        Column {
            for (row in fields.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((key, label, value) in row) {
                        var open by remember(key) { mutableStateOf(false) }
                        Row(
                            Modifier.weight(1f).heightIn(min = 50.dp).clip(MaterialTheme.shapes.small)
                                .clickable { open = true }.padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(24.dp).background(value, CircleShape)
                                    .border(1.dp, theme.onSurface.copy(.18f), CircleShape),
                            )
                            Text(t(label), fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        }
                        if (open)
                            ColorEditor(t(label), value, { open = false }) {
                                s[key] = it.toArgb().toString()
                                open = false
                            }
                    }
                }
            }
        }
    }
    TextButton(
        onClick = { fields.forEach { s[it.first] = "" } },
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = theme.onSoftAccent),
    ) {
        Icon(LineIcons.RotateCcw, null, Modifier.size(16.dp))
        Spacer(Modifier.width(12.dp))
        Text(t("Reset colors"), fontSize = 15.sp)
    }
}

internal fun parseHexColor(input: String): Int? {
    val digits = input.removePrefix("#")
    if (digits.length != 6 || !digits.all { it in "0123456789abcdefABCDEF" }) return null
    return digits.toInt(16) or 0xff000000.toInt()
}

private val palette = listOf(0xff85b3ff, 0xff295ecb, 0xff8861d8, 0xff764543, 0xfff3a4a1,
    0xff2c2d31, 0xffe7effb, 0xff186e68, 0xff57b89c, 0xffef8b45).map { Color(it) }

@Composable
private fun ColorEditor(label: String, initial: Color, close: () -> Unit, save: (Color) -> Unit) {
    val hsv = remember {
        FloatArray(3).also { android.graphics.Color.colorToHSV(initial.toArgb(), it) }
    }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var sat by remember { mutableFloatStateOf(hsv[1]) }
    var light by remember { mutableFloatStateOf(hsv[2]) }
    val sample = Color.hsv(hue, sat, light)
    fun hex(color: Color) = "#%06X".format(color.toArgb() and 0xffffff)
    var code by remember { mutableStateOf(hex(initial)) }
    var expanded by remember { mutableStateOf(false) }
    fun setColor(text: String) {
        code = text
        val rgb = parseHexColor(text) ?: return
        android.graphics.Color.colorToHSV(rgb, hsv)
        hue = hsv[0]
        sat = hsv[1]
        light = hsv[2]
    }
    TouchSheet(label, close) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(code, { if (it.length <= 7) setColor(it) }, Modifier.weight(1f),
                    isError = parseHexColor(code) == null, singleLine = true,
                    shape = RoundedCornerShape(15.dp), label = { Text(t("Color code")) })
                IconButton({ expanded = !expanded }, Modifier.size(52.dp).background(sample, RoundedCornerShape(14.dp))) {
                    Icon(LineIcons.Palette, t("Palette"), tint = sample.ink())
                }
            }
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 5, horizontalArrangement = Arrangement.SpaceEvenly) {
                for (color in palette) IconButton({ setColor(hex(color)) }, Modifier.size(48.dp)) {
                    Box(Modifier.size(34.dp).background(color, CircleShape)
                        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(.2f), CircleShape)
                        .semantics { contentDescription = hex(color) }, contentAlignment = Alignment.Center) {
                        if (parseHexColor(code) == color.toArgb()) Icon(LineIcons.Check, null, tint = color.ink())
                    }
                }
            }
            if (expanded) {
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
                                    code = hex(Color.hsv(hue, sat, light))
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
                    { hue = it; code = hex(Color.hsv(hue, sat, light)) },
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
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(close, Modifier.weight(1f).heightIn(min = 50.dp)) { Text(t("Cancel")) }
                val rgb = parseHexColor(code)
                Button({ if (rgb != null) save(Color(rgb)) }, Modifier.weight(1f).heightIn(min = 50.dp),
                    enabled = rgb != null) { Text(t("Save")) }
            }
        }
    }
}
