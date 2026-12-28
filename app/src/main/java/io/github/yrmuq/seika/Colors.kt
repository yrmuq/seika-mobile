@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.yrmuq.seika

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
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
internal fun AppearanceSettings(s: Settings) {
    val scheme = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    PalettePreview(s)
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = scheme.outlineVariant)
        Text(t("Theme"), Modifier.padding(vertical = 8.dp), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        ThemePicker(s)
        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = scheme.outlineVariant)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            val vertical = maxWidth < 296.dp * scale
            val label: @Composable (Modifier) -> Unit = {
                Text(t("Preview lines"), it, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            if (vertical) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    label(Modifier)
                    PreviewLines(s, Modifier.fillMaxWidth())
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    label(Modifier.weight(1f))
                    PreviewLines(s, Modifier.width(148.dp * scale))
                }
            }
        }
        HorizontalDivider(color = scheme.outlineVariant)
        if (!s.appearance.fixed) {
            val material = s.flag("material")
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .toggleable(value = material, role = Role.Switch) { s["material"] = it.toString() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Icon(LineIcons.Palette, null, Modifier.size(19.dp), tint = scheme.onSoftAccent)
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(t("Material You"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(t("Android system colors"), fontSize = 12.sp, color = scheme.onSurfaceVariant)
                }
                Switch(material, onCheckedChange = null, modifier = Modifier.scale(.85f))
            }
            HorizontalDivider(color = scheme.outlineVariant)
            if (!material) ThemeColors(s)
        }
    }
}

@Composable
private fun PreviewLines(s: Settings, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val lines = s.number("preview_lines", 1).coerceIn(1, 4)
    Row(
        modifier.border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.small)
            .padding(4.dp).selectableGroup(),
    ) {
        for (number in 1..4) {
            val active = lines == number
            Text(
                number.toString(),
                Modifier.weight(1f).heightIn(min = 40.dp).clip(MaterialTheme.shapes.extraSmall)
                    .background(if (active) scheme.softAccent else Color.Transparent)
                    .selectable(active, role = Role.RadioButton) { s["preview_lines"] = number.toString() }
                    .wrapContentHeight(Alignment.CenterVertically),
                textAlign = TextAlign.Center,
                color = if (active) scheme.onSoftAccent else scheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
            )
        }
    }
}

@Composable
private fun ThemePicker(s: Settings) {
    val selected = s.appearance
    val systemDark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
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
                            .background(if (chosen) scheme.softAccent else lerp(scheme.surface, scheme.onSurface, .05f))
                            .border(2.dp, if (chosen) scheme.onSoftAccent else Color.Transparent, shape)
                            .selectable(chosen, role = Role.RadioButton) { s["theme"] = choice.key }
                            .padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val split = Brush.linearGradient(
                            .49f to Appearance.Light.palette(false).surfaceContainer,
                            .51f to Appearance.Dark.palette(true).surfaceContainer,
                        )
                        Box(Modifier.fillMaxWidth().height(45.dp)
                            .clip(MaterialTheme.shapes.extraSmall)
                            .then(if (choice == Appearance.System) Modifier.background(split)
                                else Modifier.background(if (choice.fixed) sample.background else sample.primaryContainer))
                            .padding(5.dp)) {
                            if (choice == Appearance.System) {
                                Icon(LineIcons.Monitor, null, Modifier.align(Alignment.Center), tint = scheme.primary)
                            } else {
                                Box(Modifier.fillMaxWidth(.56f).height(14.dp)
                                    .background(if (choice.fixed) sample.surface else sample.background, CircleShape))
                                Box(Modifier.align(Alignment.BottomEnd).fillMaxWidth(.72f).height(14.dp)
                                    .background(sample.secondary, CircleShape))
                            }
                            if (chosen) Icon(LineIcons.Check, null,
                                Modifier.align(Alignment.TopEnd).size(20.dp)
                                    .background(scheme.onSoftAccent, CircleShape)
                                    .border(2.dp, scheme.surface, CircleShape).padding(4.dp),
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

// The landscape from the appearance screen is drawn at its original 760 × 220 scale.
// Draw it behind the real configured colors so the preview works in every palette.
internal fun Modifier.landscape(scheme: ColorScheme) = drawWithCache {
    val paths = listOf(
        "M0 164 93 71l23 18 42-46 134 107 57-46 57 21 54-41 22 17 70-18 25 7 72-77 21 32 23-19 67 57V220H0Z",
        "m0 53 33 11 76 41 45-17 72 45 63-4 40 31 54-19 44 14 112-48 38 14 70-47 34 19 79-46V220H0Z",
        "M0 116q62 6 115 30 33 22 213 25 235 12 432-77v126H0Z",
        "M0 157H760V220H0Z",
        "M-5 106q78 9 132 46t121 35L0 202ZM760 127q-60 2-128 36l128 9Z",
        "M236 193h78m-49 8h125m-26-21h40m-129-7h34m258-3h54M145 211h154M343 166h27",
        "M391 57q8-2 15 5 5-9 13-9m4-15q5-1 9 4 4-6 10-6m-68 1q5-1 9 4 4-6 10-6",
    ).map { PathParser().parsePathString(it).toPath() }
    val ratio = maxOf(size.width / 760f, size.height / 220f)
    val x = (size.width - 760 * ratio) / 2
    val y = (size.height - 220 * ratio) / 2
    val panel = scheme.surface
    val accent = scheme.onSoftAccent
    onDrawBehind {
        withTransform({
            translate(x, y)
            scale(ratio, ratio, Offset.Zero)
        }) {
            drawCircle(panel, 44f, Offset(553f, 68f), alpha = .8f)
            drawPath(paths[0], accent, alpha = .15f)
            drawPath(paths[1], accent, alpha = .22f)
            drawPath(paths[2], accent, alpha = .23f)
            drawPath(paths[3], panel, alpha = .6f)
            drawPath(paths[4], accent, alpha = .45f)
            drawPath(paths[5], panel, alpha = .6f, style = Stroke(width = 2f))
            drawPath(paths[6], accent, style = Stroke(width = 2f))
        }
    }
}

@Composable
private fun PalettePreview(s: Settings) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Column(
        Modifier.fillMaxWidth().heightIn(min = 166.dp).clip(shape)
            .background(Brush.verticalGradient(listOf(scheme.softAccent, scheme.surface)))
            .border(1.dp, scheme.outlineVariant, shape).landscape(scheme).padding(21.dp, 15.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        for (mine in listOf(false, true)) {
            val color = s.messageColor(mine) ?: if (mine) scheme.secondary else scheme.background
            val ink = s.messageColor(mine)?.ink() ?: if (mine) scheme.onSecondary else scheme.onBackground
            Column(
                Modifier.align(if (mine) Alignment.End else Alignment.Start)
                    .background(color, RoundedCornerShape(
                        topStart = 12.dp, topEnd = 12.dp,
                        bottomStart = if (mine) 12.dp else 5.dp, bottomEnd = if (mine) 5.dp else 12.dp,
                    )).padding(10.dp, 9.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (!mine)
                    Row(
                        Modifier.widthIn(min = 150.dp).background(scheme.tertiaryContainer, MaterialTheme.shapes.small)
                            .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.small).padding(8.dp, 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(LineIcons.File, null, Modifier.size(19.dp), tint = scheme.onTertiaryContainer)
                        Column {
                            Text(t("Route.pdf"), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                color = scheme.onTertiaryContainer)
                            Text(t("1.2 MB"), fontSize = 11.sp, color = scheme.onTertiaryContainer)
                        }
                    }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Text(t(if (mine) "Great, I’ll grab my backpack!" else "Here is our route"),
                        Modifier.weight(1f, fill = false), color = ink, fontSize = 14.sp,
                        fontWeight = FontWeight.Medium, lineHeight = 19.sp)
                    Text(if (mine) "16:33" else "16:32", color = ink.copy(alpha = .8f), fontSize = 11.sp)
                    if (mine) Icon(LineIcons.CheckCheck, null, Modifier.size(15.dp), tint = ink.copy(alpha = .8f))
                }
            }
        }
    }
}

@Composable
private fun ThemeColors(s: Settings) {
    val theme = MaterialTheme.colorScheme
    val fields = listOf(
        Triple("accent", "Accent", theme.primary),
        Triple("outgoing", "Messages", s.messageColor(true) ?: theme.secondary),
        Triple("incoming", "Replies", s.messageColor(false) ?: theme.background),
        Triple("attachment", "Attachments", theme.tertiaryContainer),
    )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        val columns = if (maxWidth >= 280.dp * LocalDensity.current.fontScale) 2 else 1
        Column {
            HorizontalDivider(color = theme.outlineVariant)
            for (row in fields.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((key, label, value) in row) {
                        var open by remember(key) { mutableStateOf(false) }
                        Row(
                            Modifier.weight(1f).heightIn(min = 56.dp).clip(MaterialTheme.shapes.small)
                                .clickable { open = true }.padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(32.dp)
                                    .border(1.dp, theme.outlineVariant, CircleShape)
                                    .padding(4.dp).background(value, CircleShape)
                                    .border(1.dp, theme.outlineVariant, CircleShape),
                            )
                            Column {
                                Text(t(label), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text("#%06X".format(value.toArgb() and 0xffffff),
                                    fontSize = 12.sp, color = theme.onSurfaceVariant)
                            }
                        }
                        if (open)
                            ColorEditor(value, { open = false }) {
                                s[key] = it.toArgb().toString()
                                open = false
                            }
                    }
                }
                HorizontalDivider(color = theme.outlineVariant)
            }
        }
    }
    TextButton(
        onClick = { fields.forEach { s[it.first] = "" } },
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        Icon(LineIcons.RotateCcw, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(t("Reset colors"))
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
