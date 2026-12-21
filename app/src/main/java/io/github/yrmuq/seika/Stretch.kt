package io.github.yrmuq.seika

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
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

private class EdgePull(private val scope: CoroutineScope) : NestedScrollConnection {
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
        rebound?.cancel()
        rebound = scope.launch {
            animate(pull, 0f, animationSpec = spring(dampingRatio = .86f, stiffness = 290f)) {
                value,
                _ ->
                pull = value
            }
            pull = 0f
        }
        return Velocity(0f, available.y)
    }
}

@Composable
internal fun Modifier.stretchChatList(state: LazyListState): Modifier {
    val scope = rememberCoroutineScope()
    val edge = remember(scope, state) { EdgePull(scope) }
    val limit = with(LocalDensity.current) { 140.dp.toPx() }
    return clipToBounds().nestedScroll(edge).graphicsLayer {
        val fraction = elasticDistance(edge.pull, limit) / limit
        // A short list ends at its last row, not at the bottom of the viewport.
        val end =
            if (fraction < 0f && size.height > 0f)
                state.layoutInfo.visibleItemsInfo.lastOrNull()?.let {
                    ((it.offset + it.size) / size.height).coerceIn(0f, 1f)
                } ?: 1f
            else 0f
        transformOrigin = TransformOrigin(.5f, end)
        scaleY = 1f + .16f * abs(fraction)
        translationY = fraction * limit * .18f
    }
}
