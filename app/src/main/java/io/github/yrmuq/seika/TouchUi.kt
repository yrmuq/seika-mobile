@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.yrmuq.seika

import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.launch

@Composable
internal fun TouchSheet(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = state,
        containerColor = scheme.surface,
        scrimColor = Color(0xff05070b).copy(alpha = .54f),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        dragHandle = null,
    ) {
        Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = 4.dp)
            .size(38.dp, 4.dp).background(scheme.outlineVariant, CircleShape))
        Row(
            Modifier.fillMaxWidth().padding(start = 23.dp, end = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), fontSize = 19.sp, letterSpacing = (-.4).sp,
                fontWeight = FontWeight.Bold)
            IconButton({ scope.launch { state.hide(); if (!state.isVisible) close() } }) {
                Icon(LineIcons.X, t("Close"), Modifier.size(21.dp), tint = scheme.onSurfaceVariant)
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 18.dp), content = content)
    }
}

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(19.dp),
        color = scheme.surface, border = BorderStroke(1.dp, scheme.outlineVariant)) {
        Column(Modifier.padding(vertical = 3.dp), content = content)
    }
}

@Composable
internal fun Rule(inset: Dp = 16.dp, gap: Dp = 0.dp) {
    HorizontalDivider(Modifier.padding(start = inset, end = 16.dp, top = gap, bottom = gap),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .72f))
}

@Composable
internal fun SectionTitle(key: String) {
    Text(t(key), Modifier.padding(horizontal = 6.dp), fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ActionRow(
    label: String,
    icon: ImageVector,
    sheet: Boolean = false,
    danger: Boolean = false,
    link: Boolean = false,
    textSize: TextUnit = 15.sp,
    click: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val ink = if (danger) scheme.error else scheme.onSoftAccent
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .then(if (sheet) Modifier.clip(RoundedCornerShape(15.dp)) else Modifier)
        .clickable(role = Role.Button, onClick = click)
        .padding(horizontal = if (sheet) 10.dp else 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (sheet) 12.dp else 14.dp),
    ) {
        Box(Modifier.size(if (sheet) 34.dp else 35.dp).background(
            if (danger) scheme.error.copy(.12f) else scheme.softAccent,
            if (sheet) CircleShape else RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = ink)
        }
        Text(t(label), fontWeight = FontWeight.Medium, fontSize = textSize,
            color = if (danger || link) ink else scheme.onSurface)
    }
}

@Composable
internal fun SwitchRow(
    label: String,
    checked: Boolean,
    hint: String? = null,
    icon: ImageVector? = null,
    change: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val track by animateColorAsState(if (checked) scheme.primary else scheme.onSurface.copy(.16f))
    val offset by animateDpAsState(if (checked) 23.dp else 4.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .toggleable(checked, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = scheme.onSoftAccent)
        Column(Modifier.weight(1f)) {
            Text(t(label), fontWeight = FontWeight.Medium, fontSize = 15.sp)
            if (hint != null) Text(t(hint), fontSize = 13.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant)
        }
        Box(Modifier.size(45.dp, 26.dp).background(track, CircleShape)
            .border(1.dp, scheme.onSurface.copy(.2f), CircleShape), contentAlignment = Alignment.CenterStart) {
            Box(Modifier.offset { IntOffset(offset.roundToPx(), 0) }.size(18.dp)
                .background(if (checked) scheme.onPrimary else scheme.onSurfaceVariant, CircleShape))
        }
    }
}

@Composable
internal fun TouchSlider(value: Float, max: Float, label: String, change: (Float) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Slider(value.coerceIn(0f, max), change, Modifier.semantics { contentDescription = label }, valueRange = 0f..max,
        thumb = { Box(Modifier.size(20.dp).background(scheme.primary, CircleShape)) },
        track = { state ->
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(scheme.outlineVariant)) {
                Box(Modifier.fillMaxWidth(state.value / max).fillMaxHeight().background(scheme.primary))
            }
        })
}

@Composable
internal fun TestButton(testing: Boolean, label: String, icon: ImageVector, enabled: Boolean, click: () -> Unit) {
    Button(click, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), enabled = enabled) {
        Icon(if (testing) LineIcons.Pause else icon, null, Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(t(if (testing) "Stop" else label), fontSize = 15.sp)
    }
}

/** Keep the menu at the press or the attachment button, including near the keyboard. */
@Composable
internal fun TouchMenu(open: Boolean, dismiss: () -> Unit, items: @Composable ColumnScope.() -> Unit) {
    val transition = remember { MutableTransitionState(false) }
    transition.targetState = open
    if (!open && !transition.currentState && transition.isIdle) return
    val scheme = MaterialTheme.colorScheme
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    val position = remember(gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
            ): IntOffset {
                val maxX = (windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap)
                val maxY = (windowSize.height - popupContentSize.height - gap).coerceAtLeast(gap)
                val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.left
                    else anchorBounds.right - popupContentSize.width
                val y = if (anchorBounds.bottom + gap <= maxY) anchorBounds.bottom + gap
                    else anchorBounds.top - gap - popupContentSize.height
                return IntOffset(x.coerceIn(gap, maxX), y.coerceIn(gap, maxY))
            }
        }
    }
    Popup(position, onDismissRequest = dismiss, properties = PopupProperties(focusable = true)) {
        AnimatedVisibility(
            visibleState = transition,
            enter = fadeIn(tween(145)) + slideInVertically(tween(145)) { gap },
            exit = fadeOut(tween(105)) + slideOutVertically(tween(105)) { gap },
        ) {
            Surface(Modifier.width(224.dp), shape = RoundedCornerShape(18.dp), color = scheme.surface,
                shadowElevation = 12.dp, border = BorderStroke(1.dp, scheme.outlineVariant)) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(6.dp), content = items)
            }
        }
    }
}
