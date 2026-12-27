package io.github.yrmuq.seika

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance

internal fun Color.readableOn(surface: Color, fallback: Color): Color {
    val fg = compositeOver(surface).luminance() + .05f
    val bg = surface.luminance() + .05f
    return if (maxOf(fg, bg) >= 4.5f * minOf(fg, bg)) this else fallback
}

internal fun Modifier.conversationBackdrop(scheme: ColorScheme) = drawWithCache {
    val scale = maxOf(size.width / 640f, size.height / 410f, .01f)
    fun x(v: Float) = size.width / 2 + (v - 320) * scale
    fun y(v: Float) = size.height / 2 + (v - 205) * scale
    val lines = Path().apply {
        repeat(25) { i ->
            moveTo(x(-60f), y(85f + 9 * i))
            cubicTo(x(90f), y(60f + 7 * i), x(125f), y(170f + 7 * i), x(235f), y(106f + 7 * i))
            cubicTo(x(345f), y(42f + 7 * i), x(232f + 4 * i), y(-5f), x(368f + 9 * i), y(-38f))
        }
    }
    val tint = scheme.onSoftAccent
    val fade = Brush.horizontalGradient(
        listOf(tint.copy(alpha = .09f), tint.copy(alpha = 0f), tint.copy(alpha = .09f))
    )
    val stroke = Stroke(width = .65f * scale)
    val radius = maxOf(size.width, size.height, 1f) * .8f
    val blue = scheme.background.luminance() > .5f && scheme.primary == Color(0xff2864ee)
    val warm = if (blue) Color(0xffcbccff) else scheme.primary
    val cool = if (blue) Color(0xffb1e2f5) else scheme.primary
    val top = Brush.radialGradient(
        listOf(warm.copy(alpha = if (blue) .14f else .05f), warm.copy(alpha = 0f)),
        Offset(0f, size.height * .12f), radius,
    )
    val bottom = Brush.radialGradient(
        listOf(cool.copy(alpha = if (blue) .16f else .05f), cool.copy(alpha = 0f)),
        Offset(size.width, size.height), radius,
    )
    onDrawBehind {
        drawRect(scheme.background)
        drawRect(top)
        drawRect(bottom)
        clipRect {
            drawPath(lines, fade, style = stroke)
            rotate(180f) { drawPath(lines, fade, style = stroke) }
        }
    }
}
