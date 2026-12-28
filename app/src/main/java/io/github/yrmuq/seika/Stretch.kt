package io.github.yrmuq.seika

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.exp
import kotlinx.coroutines.*

private const val BOTTOM_JUMP_WINDOW = 18

internal fun scrollToBottomStep(
    firstIndex: Int,
    firstOffset: Int,
    avgItemPx: Float,
    viewportPx: Float,
    dt: Float,
): Float {
    if (firstIndex <= 0 && firstOffset <= 0) return 0f
    val clampedDt = dt.coerceIn(0.001f, 0.05f)
    val viewport = viewportPx.coerceAtLeast(1f)
    if (firstIndex == 0) {
        val rem = firstOffset.toFloat()
        val ease = rem * (1f - exp(-16f * clampedDt))
        return ease.coerceAtLeast(minOf(rem, 2f)).coerceAtMost(rem)
    }
    val est = firstIndex * avgItemPx.coerceAtLeast(viewport * 0.08f) + firstOffset
    val speed = (est * 7f).coerceIn(viewport * 2.4f, viewport * 5.5f)
    return speed * clampedDt
}

internal suspend fun LazyListState.smoothScrollToBottom() {
    if (firstVisibleItemIndex > BOTTOM_JUMP_WINDOW) scrollToItem(BOTTOM_JUMP_WINDOW)
    scroll {
        var lastNanos = withFrameNanos { it }
        while (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0) {
            val now = withFrameNanos { it }
            val dt = (now - lastNanos) / 1_000_000_000f
            lastNanos = now
            val info = layoutInfo
            val items = info.visibleItemsInfo
            val avg =
                if (items.isNotEmpty()) {
                    items.sumOf { it.size }.toFloat() / items.size + info.mainAxisItemSpacing
                } else {
                    0f
                }
            val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
            val step =
                scrollToBottomStep(
                    firstVisibleItemIndex,
                    firstVisibleItemScrollOffset,
                    avg,
                    viewport,
                    dt,
                )
            if (step <= 0f) break
            val consumed = scrollBy(-step)
            if (abs(consumed) < 0.01f) break
        }
    }
}

internal fun elasticDistance(pull: Float, limit: Float) = limit * pull / (limit + abs(pull))

internal fun flingPull(velocity: Float, limit: Float): Float {
    if (abs(velocity) < limit * 3f) return 0f
    return (velocity * .026f).coerceIn(-limit * .82f, limit * .82f)
}

internal fun atScrollEdge(
    delta: Float,
    reversed: Boolean,
    canScrollForward: Boolean,
    canScrollBackward: Boolean,
) = delta != 0f && (if ((delta > 0f) == reversed) !canScrollForward else !canScrollBackward)

internal fun releaseAtEdge(pull: Float, velocity: Float, atEdge: Boolean) =
    atEdge && pull != 0f && pull * velocity >= 0f

private class EdgePull(
    private val scope: CoroutineScope,
    val limit: Float,
    val atEdge: (Float) -> Boolean,
    val onDrag: (Float) -> Unit,
    val onPull: (Float) -> Unit,
) : NestedScrollConnection {
    var pull by mutableFloatStateOf(0f)
        private set

    private var rebound: Job? = null

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
        if (pull == 0f && rebound?.isActive != true) return Offset.Zero
        // A new gesture must not pay back a previous gesture's bounce.
        if (rebound?.isActive == true || !atEdge(pull)) {
            rebound?.cancel()
            pull = 0f
            onDrag(0f)
            return Offset.Zero
        }
        // Unwind first. Any distance past zero belongs to the list again.
        if (pull * available.y >= 0f) return Offset.Zero
        val used = if (abs(available.y) < abs(pull)) available.y else -pull
        pull += used
        onDrag(pull)
        return Offset(0f, used)
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source != NestedScrollSource.UserInput || !atEdge(available.y)) return Offset.Zero
        rebound?.cancel()
        pull = (pull + available.y).coerceIn(-limit, limit)
        onDrag(pull)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        onDrag(0f)
        if (pull == 0f || rebound?.isActive == true) return Velocity.Zero
        val outward = releaseAtEdge(pull, available.y, atEdge(pull))
        if (outward) onPull(pull)
        release(pull)
        return if (outward) Velocity(0f, available.y) else Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val kick = flingPull(available.y, limit)
        if (kick == 0f || pull != 0f || !atEdge(available.y)) return Velocity.Zero
        release(kick, true)
        return Velocity(0f, available.y)
    }

    private fun release(start: Float, kick: Boolean = false) {
        rebound?.cancel()
        rebound = scope.launch {
            if (kick) animate(0f, start, animationSpec = tween(74)) { value, _ -> pull = value }
            animate(start, 0f, animationSpec = spring(dampingRatio = .77f, stiffness = 305f)) {
                value,
                _ ->
                pull = value
            }
            pull = 0f
        }
    }
}

@Composable
internal fun Modifier.elasticScroll(): Modifier {
    val scroll = rememberScrollState()
    return stretchChatList(scroll).verticalScroll(scroll, overscrollEffect = null)
}

@Composable
internal fun Modifier.stretchChatList(
    state: ScrollableState? = null,
    searchOpen: Boolean = false,
    reverseLayout: Boolean = false,
    onTopProgress: ((Float) -> Unit)? = null,
    onTopPull: (() -> Unit)? = null,
): Modifier {
    val scope = rememberCoroutineScope()
    val limit = with(LocalDensity.current) { 140.dp.toPx() }
    val callback by rememberUpdatedState(onTopPull)
    val progress by rememberUpdatedState(onTopProgress)
    val threshold by rememberUpdatedState(limit * if (searchOpen) .23f else .68f)
    val edge =
        remember(scope, state, limit, reverseLayout) {
            EdgePull(
                scope,
                limit,
                onDrag = { amount -> progress?.invoke((amount / threshold).coerceIn(0f, 1f)) },
                atEdge = { delta ->
                    atScrollEdge(
                        delta,
                        reverseLayout,
                        state?.canScrollForward == true,
                        state?.canScrollBackward == true,
                    )
                },
            ) { amount -> if (amount >= threshold) callback?.invoke() }
        }
    val list = state as? LazyListState
    return clipToBounds().nestedScroll(edge).graphicsLayer {
        val fraction = elasticDistance(edge.pull, limit) / limit
        // A short list ends at its last row, not at the far edge of the viewport.
        val pivot =
            if (reverseLayout) {
                if (fraction > 0f && size.height > 0f)
                    list?.layoutInfo?.visibleItemsInfo?.lastOrNull()?.let {
                        (1f - (it.offset + it.size) / size.height).coerceIn(0f, 1f)
                    } ?: 0f
                else 1f
            } else {
                if (fraction < 0f && size.height > 0f)
                    list?.layoutInfo?.visibleItemsInfo?.lastOrNull()?.let {
                        ((it.offset + it.size) / size.height).coerceIn(0f, 1f)
                    } ?: 1f
                else 0f
            }
        transformOrigin = TransformOrigin(.5f, pivot)
        scaleY = 1f + .16f * abs(fraction)
        translationY = fraction * limit * .18f
    }
}
