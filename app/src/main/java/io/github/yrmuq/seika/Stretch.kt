package io.github.yrmuq.seika

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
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
import kotlinx.coroutines.*

internal fun elasticDistance(pull: Float, limit: Float) = limit * pull / (limit + abs(pull))

internal fun flingPull(velocity: Float, limit: Float): Float {
    if (abs(velocity) < limit * 3f) return 0f
    return (velocity * .026f).coerceIn(-limit * .82f, limit * .82f)
}

private class EdgePull(
    private val scope: CoroutineScope,
    val limit: Float,
    val onPull: (Float) -> Unit,
) : NestedScrollConnection {
    var pull by mutableFloatStateOf(0f)
        private set

    private var rebound: Job? = null

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y == 0f || pull == 0f)
            return Offset.Zero
        rebound?.cancel()
        // Unwind first. Any distance past zero belongs to the list again.
        if (pull * available.y >= 0f) return Offset.Zero
        val used = if (abs(available.y) < abs(pull)) available.y else -pull
        pull += used
        return Offset(0f, used)
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
        rebound?.cancel()
        pull += available.y
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (pull == 0f) return Velocity.Zero
        onPull(pull)
        release(pull)
        return Velocity(0f, available.y)
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val kick = flingPull(available.y, limit)
        if (kick == 0f || pull != 0f) return Velocity.Zero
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
internal fun Modifier.elasticScroll() =
    stretchChatList().verticalScroll(rememberScrollState(), overscrollEffect = null)

@Composable
internal fun Modifier.stretchChatList(
    state: LazyListState? = null,
    searchOpen: Boolean = false,
    reverseLayout: Boolean = false,
    onTopPull: (() -> Unit)? = null,
): Modifier {
    val scope = rememberCoroutineScope()
    val limit = with(LocalDensity.current) { 140.dp.toPx() }
    val callback by rememberUpdatedState(onTopPull)
    val threshold by rememberUpdatedState(limit * if (searchOpen) .23f else .68f)
    val edge =
        remember(scope, state, limit) {
            EdgePull(scope, limit) { amount -> if (amount >= threshold) callback?.invoke() }
        }
    return clipToBounds().nestedScroll(edge).graphicsLayer {
        val fraction = elasticDistance(edge.pull, limit) / limit
        // A short list ends at its last row, not at the far edge of the viewport.
        val pivot =
            if (reverseLayout) {
                if (fraction > 0f && size.height > 0f)
                    state?.layoutInfo?.visibleItemsInfo?.lastOrNull()?.let {
                        (1f - (it.offset + it.size) / size.height).coerceIn(0f, 1f)
                    } ?: 0f
                else 1f
            } else {
                if (fraction < 0f && size.height > 0f)
                    state?.layoutInfo?.visibleItemsInfo?.lastOrNull()?.let {
                        ((it.offset + it.size) / size.height).coerceIn(0f, 1f)
                    } ?: 1f
                else 0f
            }
        transformOrigin = TransformOrigin(.5f, pivot)
        scaleY = 1f + .16f * abs(fraction)
        translationY = fraction * limit * .18f
    }
}
