package dev.player.tv.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Moves a [GlideRow] along, the way [Glider] moves a page: the cards are laid out once and only
 * their drawing slides, so a frame of the glide is one layer move (a scrolling list measures and
 * places every card, rounded to whole pixels, each frame, which a TV shows as judder).
 *
 * As in the TV app, focus moving along the row leaves it still while the card is wholly on
 * screen; past the edge, the row glides to line that card up with the left margin.
 */
@Stable
class RowGlider internal constructor(private val scope: CoroutineScope, private var pending: Int?) {
    /** How far along the row has glided, in pixels, fractions included. */
    var offset by mutableFloatStateOf(0f)
        private set

    /** Where the row is heading (where it is, when still). */
    internal var target by mutableFloatStateOf(0f)
        private set

    internal var viewport by mutableIntStateOf(0)
    internal var count = 0
    internal var width = 0f
    internal var pitch = 1f
    internal var start = 0f
    internal var endPadding = 0f

    private var chased = 0f
    private var velocity = 0f
    private var job: Job? = null

    /** The furthest the row goes: its last card, and the margin after it, at the right edge. */
    private val end: Float
        get() = if (count == 0) 0f else (start + (count - 1) * pitch + width + endPadding - viewport).coerceAtLeast(0f)

    private fun left(index: Int) = start + index * pitch

    /** The offset that puts the card at [index] on the left margin (or as near as the ends allow). */
    private fun aligned(index: Int) = (left(index) - start).coerceIn(0f, end)

    /** Puts the card at [index] on the left margin at once. */
    fun scrollTo(index: Int) {
        if (viewport == 0 || count == 0) {
            pending = index
            return
        }
        job?.cancel()
        target = aligned(index)
        offset = target
        chased = target
        velocity = 0f
    }

    /** Glides the card at [index] to the left margin. */
    fun glideTo(index: Int) = go(aligned(index))

    /**
     * The card at [index] has focus: glide only if it isn't wholly within the margins, and then
     * only as far as it takes, so stepping past the last card on screen moves the row by one card.
     */
    internal fun reveal(index: Int) {
        val l = left(index)
        when {
            l < target + start -> go(aligned(index))
            l + width > target + viewport - endPadding -> go((l + width + endPadding - viewport).coerceIn(0f, end))
        }
    }

    /** Laid out (or re-laid out): a jump asked for before the row had a size can happen now. */
    internal fun laidOut() {
        val p = pending ?: return
        if (viewport == 0 || count == 0) return
        pending = null
        scrollTo(p)
    }

    private fun go(to: Float) {
        target = to
        if (job?.isActive == true) return // already moving: just bend toward the new spot
        if (abs(target - offset) < 0.5f) return
        chased = offset
        velocity = 0f
        job = scope.launch {
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                var dt = ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
                val goal = target.coerceIn(0f, end)
                var position = offset
                while (dt > 0f) {
                    val h = min(dt, 1f / 240f)
                    dt -= h
                    chased += (goal - chased) * (1f - exp(-Ease * h))
                    velocity += (Spring * Spring * (chased - position) - 2f * Spring * velocity) * h
                    position += velocity * h
                }
                if (abs(goal - position) < 0.3f && abs(velocity) < 3f) {
                    offset = goal
                    velocity = 0f
                    break
                }
                offset = position
            }
        }
    }
}

@Composable
fun rememberRowGlider(initialIndex: Int = 0): RowGlider {
    val scope = rememberCoroutineScope()
    return remember { RowGlider(scope, initialIndex.takeIf { it > 0 }) }
}

/**
 * A row of same-width cards that [state] glides along. Only the cards on screen, and a screen's
 * worth either side, are built; that range moves when focus does, not while the row glides.
 */
@Composable
fun <T> GlideRow(
    items: List<T>,
    key: (T) -> Any,
    itemWidth: Dp,
    spacing: Dp,
    padding: PaddingValues,
    modifier: Modifier = Modifier,
    state: RowGlider = rememberRowGlider(),
    item: @Composable (T) -> Unit,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val widthPx = with(density) { itemWidth.toPx() }
    val pitch = widthPx + with(density) { spacing.toPx() }
    val startPx = with(density) { padding.calculateLeftPadding(direction).toPx() }
    val endPx = with(density) { padding.calculateRightPadding(direction).toPx() }
    val topPx = with(density) { padding.calculateTopPadding().roundToPx() }
    val bottomPx = with(density) { padding.calculateBottomPadding().roundToPx() }
    val count = items.size

    SideEffect {
        state.count = count
        state.width = widthPx
        state.pitch = pitch
        state.start = startPx
        state.endPadding = endPx
        state.laidOut()
    }

    val window by remember(count, pitch, startPx) {
        derivedStateOf {
            val screen = state.viewport.toFloat().takeIf { it > 0f } ?: (pitch * 8)
            val from = ((state.target - screen - startPx) / pitch).toInt().coerceAtLeast(0)
            val to = ((state.target + 2 * screen - startPx) / pitch).toInt().coerceAtMost(count - 1)
            from..to
        }
    }

    val shown = window
    Layout(
        content = {
            for (i in shown) {
                val it = items[i]
                key(key(it)) {
                    Box(Modifier.onFocusChanged { f -> if (f.hasFocus) state.reveal(i) }) { item(it) }
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .keepsSidewaysFocus()
            .onSizeChanged { state.viewport = it.width; state.laidOut() }
            .graphicsLayer { translationX = -state.offset },
    ) { measurables, constraints ->
        val w = widthPx.roundToInt()
        val cardConstraints = Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = constraints.maxHeight)
        val placeables = measurables.map { it.measure(cardConstraints) }
        val height = (placeables.maxOfOrNull { it.height } ?: 0) + topPx + bottomPx
        val first = shown.first
        layout(constraints.maxWidth, height) {
            placeables.forEachIndexed { j, p -> p.place((startPx + (first + j) * pitch).roundToInt(), topPx) }
        }
    }
}

/**
 * Left and Right stay in this row: at its ends they do nothing, as on the Apple TV, instead of
 * jumping to whatever card of the next row lies that way.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.keepsSidewaysFocus(): Modifier = focusProperties {
    exit = { dir -> if (dir == FocusDirection.Left || dir == FocusDirection.Right) FocusRequester.Cancel else FocusRequester.Default }
}.focusGroup()
