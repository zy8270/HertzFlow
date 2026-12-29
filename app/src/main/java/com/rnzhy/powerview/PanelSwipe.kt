package com.rnzhy.powerview

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

private class SwipeGuard {
    var excluded: PointerId? = null
}

private val LocalSwipeGuard = staticCompositionLocalOf<SwipeGuard?> { null }

// 只标记起点，不消费事件。子控件滚到尽头也不会把手势交给面板。
@Composable
internal fun Modifier.excludePanelSwipe(): Modifier {
    val guard = LocalSwipeGuard.current ?: return this
    return pointerInput(guard) {
        awaitEachGesture {
            guard.excluded = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).id
        }
    }
}

internal fun List<HomePanel>.swipeTarget(current: HomePanel, dx: Float, dy: Float, threshold: Float): HomePanel? {
    if (abs(dx) < threshold || abs(dx) < abs(dy) * 1.5f) return null
    val index = indexOfFirst { it.id == current.id }
    if (index < 0) return null
    return getOrNull(index + if (dx < 0) 1 else -1)
}

@Composable
internal fun PanelSwipeColumn(
    modifier: Modifier, enabled: Boolean, panels: List<HomePanel>, selected: HomePanel,
    onPick: (HomePanel) -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    val guard = remember { SwipeGuard() }
    val pick = rememberUpdatedState(onPick)
    CompositionLocalProvider(LocalSwipeGuard provides guard) {
        Column(modifier.pointerInput(enabled, panels, selected.id) {
            if (!enabled) return@pointerInput
            val threshold = 48.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val excluded = guard.excluded == down.id
                guard.excluded = null
                if (excluded) return@awaitEachGesture
                var horizontal = false
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: return@awaitEachGesture
                    if (change.id != down.id || change.isConsumed) return@awaitEachGesture
                    val delta = change.position - down.position
                    if (!change.pressed) {
                        if (horizontal) panels.swipeTarget(selected, delta.x, delta.y, threshold)?.let(pick.value)
                        break
                    }
                    if (!horizontal) {
                        if (delta.getDistance() < viewConfiguration.touchSlop) continue
                        if (abs(delta.x) < abs(delta.y) * 1.5f) return@awaitEachGesture
                        horizontal = true
                    }
                    change.consume()
                }
            }
        }, content = content)
    }
}
