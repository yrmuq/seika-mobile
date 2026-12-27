package io.github.yrmuq.seika

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*

private val airLight =
    lightColorScheme(
        primary = Color(0xff2864ee),
        onPrimary = Color.White,
        primaryContainer = Color(0xff2864ee),
        onPrimaryContainer = Color.White,
        secondary = Color(0xff1756d6),
        onSecondary = Color.White,
        secondaryContainer = Color.White,
        onSecondaryContainer = Color(0xff152238),
        tertiary = Color(0xff108462),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xfff1f4f8),
        onTertiaryContainer = Color(0xff152238),
        background = Color(0xffedf2f9),
        onBackground = Color(0xff152238),
        surface = Color.White,
        onSurface = Color(0xff152238),
        surfaceVariant = Color(0xfff1f4f8),
        onSurfaceVariant = Color(0xff667489),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xfff8faff),
        surfaceContainer = Color(0xfff1f4f8),
        surfaceContainerHigh = Color(0xffeaf0f9),
        surfaceContainerHighest = Color(0xffe2eaf5),
        surfaceDim = Color(0xffd9e3f2),
        surfaceBright = Color.White,
        outline = Color(0xff667489),
        outlineVariant = Color(0xffe4e9f1),
        error = Color(0xffcf3e50),
        inverseSurface = Color(0xff152238),
        inverseOnSurface = Color.White,
        inversePrimary = Color(0xff82afff),
    )

private val airDark =
    darkColorScheme(
        primary = Color(0xff82afff),
        onPrimary = Color(0xff0a1c37),
        primaryContainer = Color(0xff295ecb),
        onPrimaryContainer = Color.White,
        secondary = Color(0xff9fbfff),
        onSecondary = Color(0xff0a1c37),
        secondaryContainer = Color(0xff212e43),
        onSecondaryContainer = Color(0xffeff5ff),
        tertiary = Color(0xff48d6a1),
        onTertiary = Color(0xff0a1c37),
        tertiaryContainer = Color(0xff212e40),
        onTertiaryContainer = Color(0xffeff5ff),
        background = Color(0xff0e1725),
        onBackground = Color(0xffeff5ff),
        surface = Color(0xff182131),
        onSurface = Color(0xffeff5ff),
        surfaceVariant = Color(0xff212e40),
        onSurfaceVariant = Color(0xffa1b1c8),
        surfaceContainerLowest = Color(0xff0e1725),
        surfaceContainerLow = Color(0xff182131),
        surfaceContainer = Color(0xff212e40),
        surfaceContainerHigh = Color(0xff263449),
        surfaceContainerHighest = Color(0xff2e3e55),
        surfaceDim = Color(0xff111c2c),
        surfaceBright = Color(0xff32435b),
        outline = Color(0xffa1b1c8),
        outlineVariant = Color(0xff2d3b50),
        error = Color(0xffff7f8e),
        inverseSurface = Color(0xffeff5ff),
        inverseOnSurface = Color(0xff0a1c37),
        inversePrimary = Color(0xff2864ee),
    )

// Selection colors stay independent of user-defined message bubbles.
internal val ColorScheme.softAccent: Color
    get() = when (primary) {
        airLight.primary -> Color(0xffe6efff)
        airDark.primary -> Color(0xff243c65)
        else -> lerp(surface, primary, .15f)
    }

internal val ColorScheme.onSoftAccent: Color
    get() = when (primary) {
        airLight.primary -> Color(0xff1756d6)
        airDark.primary -> Color(0xff9fbfff)
        else -> lerp(primary, onSurface, .42f).readableOn(softAccent, onSurface)
    }

@OptIn(ExperimentalTextApi::class)
private val manrope =
    FontFamily(
        *(400..800 step 100).map { weight ->
            Font(
                R.font.manrope,
                weight = FontWeight(weight),
                variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
            )
        }.toTypedArray()
    )

private fun airTypography(message: Int, menu: Int, action: Int): Typography {
    fun TextStyle.air(size: Int, weight: FontWeight) = copy(
        fontFamily = manrope,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = 1.36.em,
        letterSpacing = 0.sp,
    )
    return with(Typography()) {
        Typography(
            displayLarge = displayLarge.air(57, FontWeight.Bold),
            displayMedium = displayMedium.air(45, FontWeight.Bold),
            displaySmall = displaySmall.air(36, FontWeight.Bold),
            headlineLarge = headlineLarge.air(32, FontWeight.ExtraBold),
            headlineMedium = headlineMedium.air(28, FontWeight.ExtraBold),
            headlineSmall = headlineSmall.air(24, FontWeight.ExtraBold),
            titleLarge = titleLarge.air(22, FontWeight.Bold),
            titleMedium = titleMedium.air(16, FontWeight.Bold),
            titleSmall = titleSmall.air(14, FontWeight.SemiBold),
            bodyLarge = bodyLarge.air(message, FontWeight.Normal),
            bodyMedium = bodyMedium.air(menu, FontWeight.Medium),
            bodySmall = bodySmall.air(13, FontWeight.Medium),
            labelLarge = labelLarge.air(action, FontWeight.SemiBold),
            labelMedium = labelMedium.air(12, FontWeight.SemiBold),
            labelSmall = labelSmall.air(11, FontWeight.SemiBold),
        )
    }
}

private val airShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

@Composable
internal fun SeikaTheme(s: Settings, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = when (s["theme"]) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val palette = when {
        !s.flag("material") -> if (dark) airDark else airLight
        dark -> dynamicDarkColorScheme(context)
        else -> dynamicLightColorScheme(context)
    }
    val message = s.metric("message")
    val menu = s.metric("menu")
    val action = s.metric("action")
    MaterialTheme(
        colorScheme = customTheme(s, palette),
        typography = remember(message, menu, action) { airTypography(message, menu, action) },
        shapes = airShapes,
        content = content,
    )
}
