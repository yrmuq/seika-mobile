package io.github.yrmuq.seika

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*

internal enum class Appearance(val key: String, val label: String) {
    System("", "System"),
    Light("light", "Light"),
    Dark("dark", "Graphite"),
    RoseWhite("rose-white", "Rose White"),
    RoseBlack("rose-black", "Rose Black");

    val fixed get() = this == RoseWhite || this == RoseBlack

    fun resolve(systemDark: Boolean) =
        if (this != System) this else if (systemDark) Dark else Light

    companion object {
        fun read(key: String) = entries.firstOrNull { it.key == key } ?: System
    }
}

internal val Settings.appearance get() = Appearance.read(this["theme"])

// Primary is readable on a page. Secondary fills the selected tab, badges and Send.
private val light =
    lightColorScheme(
        primary = Color(0xff175bd5),
        onPrimary = Color.White,
        primaryContainer = Color(0xffe2edff),
        onPrimaryContainer = Color(0xff1853bc),
        secondary = Color(0xff2463ee),
        onSecondary = Color.White,
        secondaryContainer = Color(0xffe2edff),
        onSecondaryContainer = Color(0xff1853bc),
        tertiary = Color(0xff008458),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xffedf2f8),
        onTertiaryContainer = Color(0xff162439),
        background = Color(0xfffafafa),
        onBackground = Color(0xff162439),
        surface = Color(0xfffafafa),
        onSurface = Color(0xff162439),
        surfaceVariant = Color(0xffedf2f8),
        onSurfaceVariant = Color(0xff5e6f84),
        surfaceContainerLowest = Color(0xfffafafa),
        surfaceContainerLow = Color(0xfff4f7fb),
        surfaceContainer = Color(0xffedf2f8),
        surfaceContainerHigh = Color(0xffe3ebf6),
        surfaceContainerHighest = Color(0xffe3ebf6),
        surfaceDim = Color(0xffd9e3f2),
        surfaceBright = Color(0xfffafafa),
        outline = Color(0xff5e6f84),
        outlineVariant = Color(0xffdfe6ee),
        error = Color(0xffc5394b),
        inverseSurface = Color(0xff162439),
        inverseOnSurface = Color.White,
        inversePrimary = Color(0xff85b3ff),
    )

private val graphite =
    darkColorScheme(
        primary = Color(0xff85b3ff),
        onPrimary = Color(0xff102850),
        primaryContainer = Color(0xff333943),
        onPrimaryContainer = Color(0xffa6c8ff),
        secondary = Color(0xff85b3ff),
        onSecondary = Color(0xff102850),
        secondaryContainer = Color(0xff333943),
        onSecondaryContainer = Color(0xffa6c8ff),
        tertiary = Color(0xff25ce94),
        onTertiary = Color(0xff102c1c),
        tertiaryContainer = Color(0xff2c2d31),
        onTertiaryContainer = Color(0xfff2f2f3),
        background = Color(0xff18191b),
        onBackground = Color(0xfff2f2f3),
        surface = Color(0xff242528),
        onSurface = Color(0xfff2f2f3),
        surfaceVariant = Color(0xff2c2d31),
        onSurfaceVariant = Color(0xffb4b5bb),
        surfaceContainerLowest = Color(0xff18191b),
        surfaceContainerLow = Color(0xff202124),
        surfaceContainer = Color(0xff2c2d31),
        surfaceContainerHigh = Color(0xff2c2d31),
        surfaceContainerHighest = Color(0xff333943),
        surfaceDim = Color(0xff18191b),
        surfaceBright = Color(0xff333943),
        outline = Color(0xffb4b5bb),
        outlineVariant = Color(0xff3a3b40),
        error = Color(0xffff8793),
        inverseSurface = Color(0xfff2f2f3),
        inverseOnSurface = Color(0xff18191b),
        inversePrimary = Color(0xff175bd5),
    )

private fun rose(dark: Boolean): ColorScheme {
    fun tone(white: Long, black: Long) = Color(if (dark) black else white)
    val page = tone(0xfffff8f7, 0xff130c0c)
    val panel = tone(0xfffee9e8, 0xff211716)
    val side = tone(0xfffff0ef, 0xff1a1111)
    val field = tone(0xfff9e3e2, 0xff281d1c)
    val tabs = tone(0xfff5dddb, 0xff302222)
    val buttons = tone(0xffffdad8, 0xff503433)
    val ink = tone(0xff3e2f2e, 0xfff8e0de)
    val muted = tone(0xff6d5b5a, 0xffbca6a5)
    val link = tone(0xff8c4d4b, 0xfff8b6b3)
    return (if (dark) graphite else light).copy(
        primary = link,
        onPrimary = page,
        primaryContainer = buttons,
        onPrimaryContainer = link,
        secondary = tone(0xfff3a4a1, 0xff764543),
        onSecondary = if (dark) Color.White else ink,
        secondaryContainer = buttons,
        onSecondaryContainer = link,
        tertiary = tone(0xff15803d, 0xff4ade80),
        tertiaryContainer = field,
        onTertiaryContainer = ink,
        background = page,
        onBackground = ink,
        surface = panel,
        onSurface = ink,
        surfaceVariant = field,
        onSurfaceVariant = muted,
        surfaceContainerLowest = page,
        surfaceContainerLow = side,
        surfaceContainer = field,
        surfaceContainerHigh = tabs,
        surfaceContainerHighest = buttons,
        surfaceDim = if (dark) page else tabs,
        surfaceBright = if (dark) buttons else page,
        surfaceTint = link,
        outline = muted,
        outlineVariant = tone(0xffe4cbc9, 0xff544443),
        error = tone(0xffb3261e, 0xfff2b8b5),
        inverseSurface = ink,
        inverseOnSurface = page,
        inversePrimary = tone(0xfff8b6b3, 0xff8c4d4b),
    )
}

private val roseWhite = rose(false)
private val roseBlack = rose(true)

internal fun Appearance.palette(systemDark: Boolean): ColorScheme = when (resolve(systemDark)) {
    Appearance.RoseWhite -> roseWhite
    Appearance.RoseBlack -> roseBlack
    Appearance.Dark -> graphite
    else -> light
}

internal val ColorScheme.softAccent get() = secondaryContainer
internal fun ColorScheme.defaultBubble(mine: Boolean) = when (background) {
    light.background -> if (mine) secondary else Color(0xffe7effb)
    graphite.background -> if (mine) Color(0xff295ecb) else surfaceContainer
    else -> if (mine) secondary else surfaceContainerHigh
}

internal val ColorScheme.callButton
    get() = Color(0xff09a466)
internal val ColorScheme.onSoftAccent get() = onSecondaryContainer

@OptIn(ExperimentalTextApi::class)
internal val manrope =
    FontFamily(
        *(400..800 step 100).map { weight ->
            Font(
                R.font.manrope,
                weight = FontWeight(weight),
                variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
            )
        }.toTypedArray()
    )

private val inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

private fun seikaTypography(message: Int, menu: Int, action: Int): Typography {
    fun TextStyle.seika(size: Int, weight: FontWeight) = copy(
        fontFamily = inter,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = 1.36.em,
        letterSpacing = 0.sp,
    )
    return with(Typography()) {
        Typography(
            displayLarge = displayLarge.seika(57, FontWeight.Bold),
            displayMedium = displayMedium.seika(45, FontWeight.Bold),
            displaySmall = displaySmall.seika(36, FontWeight.Bold),
            headlineLarge = headlineLarge.seika(32, FontWeight.ExtraBold),
            headlineMedium = headlineMedium.seika(28, FontWeight.ExtraBold),
            // Material uses this style for alert and confirmation titles.
            headlineSmall = headlineSmall.seika(17, FontWeight.SemiBold),
            titleLarge = titleLarge.seika(22, FontWeight.Bold),
            titleMedium = titleMedium.seika(16, FontWeight.Bold),
            titleSmall = titleSmall.seika(14, FontWeight.SemiBold),
            bodyLarge = bodyLarge.seika(message, FontWeight.Normal),
            bodyMedium = bodyMedium.seika(menu, FontWeight.Medium),
            bodySmall = bodySmall.seika(13, FontWeight.Medium),
            labelLarge = labelLarge.seika(action, FontWeight.SemiBold),
            labelMedium = labelMedium.seika(12, FontWeight.SemiBold),
            labelSmall = labelSmall.seika(11, FontWeight.SemiBold),
        )
    }
}

private val seikaShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(9.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

@Composable
internal fun SeikaTheme(s: Settings, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val appearance = s.appearance
    val systemDark = isSystemInDarkTheme()
    val palette = when {
        appearance.fixed -> appearance.palette(systemDark)
        !s.flag("material") -> customTheme(s, appearance.palette(systemDark))
        else -> {
            val base = if (appearance.resolve(systemDark) == Appearance.Dark)
                dynamicDarkColorScheme(context)
            else dynamicLightColorScheme(context)
            val fixed = appearance.palette(systemDark)
            base.copy(
                secondary = base.primary,
                onSecondary = base.onPrimary,
                tertiary = fixed.tertiary,
                onTertiary = fixed.onTertiary,
                tertiaryContainer = base.surfaceContainer,
                onTertiaryContainer = base.onSurface,
            )
        }
    }
    val message = s.metric("message")
    val menu = s.metric("menu")
    val action = s.metric("action")
    MaterialTheme(
        colorScheme = palette,
        typography = remember(message, menu, action) { seikaTypography(message, menu, action) },
        shapes = seikaShapes,
        content = content,
    )
}
