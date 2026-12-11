package dev.player.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * Moves a page between its sections the way the Apple TV app does: the motion starts softly,
 * settles slowly, and a new press mid-glide bends it toward the new spot without stopping first.
 *
 * The page is laid out once, whole, and only its drawing is shifted ([GlidePage]), so a frame of
 * the glide is a single layer move: nothing is measured, composed or rounded to whole pixels
 * along the way (a scrolling list does all three, and on a TV that shows as stutter, worst in the
 * slow settle where the list steps a pixel every few frames).
 *
 * The position follows the target through two stages: a smoothed copy of the target (which gives
 * the soft start) pulls on a critically damped spring (which gives the long, overshoot-free
 * settle). Changing the target only moves what is being chased, so speed carries over.
 */
@Stable
class Glider internal constructor(private val saved: MutableFloatState, private val scope: CoroutineScope) {
    /** How far the page is scrolled, in pixels, fractions included. */
    var offset: Float
        get() = saved.floatValue
        private set(value) { saved.floatValue = value }

    internal var viewport by mutableIntStateOf(0)
    internal var content by mutableIntStateOf(0)
    private val tops = HashMap<Any, Float>()

    /** The furthest the page goes: its foot at the bottom edge. */
    val end: Float get() = (content - viewport).coerceAtLeast(0).toFloat()

    private var target = 0f
    private var hasTarget = false
    private var chased = 0f
    private var velocity = 0f
    private var job: Job? = null

    /** Glides the section marked [key] (see [section]) to [topPx] below the top of the screen. */
    fun glideTo(key: Any, topPx: Float = 0f) {
        val top = tops[key] ?: return
        go(top - topPx)
    }

    /** Glides to the foot of the page. */
    fun glideToEnd() = go(Float.MAX_VALUE)

    /** Where a section sits on the page, so [glideTo] can find it. */
    fun section(key: Any): Modifier = Modifier.onPlaced { tops[key] = it.positionInParent().y }

    /**
     * The page grew or shrank (rows that fill in late, like a film's Information and Languages):
     * glide again toward the last place asked for, which may now be further down than the old foot
     * allowed, so what arrived late isn't left half off the screen.
     */
    internal fun contentChanged(height: Int) {
        content = height
        if (hasTarget) go(target)
    }

    private fun go(to: Float) {
        target = to
        hasTarget = true
        if (job?.isActive == true) return // already moving: just bend toward the new spot
        // Already there (the last row, when the page is at its end): nothing to do, not a nudge.
        if (abs(target.coerceIn(0f, end) - offset) < 0.5f) return
        chased = offset
        velocity = 0f
        job = scope.launch {
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                var dt = ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
                // The end is clamped every frame: the page may grow or shrink mid-glide.
                val goal = target.coerceIn(0f, end)
                var position = offset
                // Small fixed steps keep the spring exact whatever the frame rate (or a dropped frame).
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
                offset = position.coerceIn(0f, end)
            }
        }
    }

}

/** How quickly the chased point catches the target (per second): lower starts softer. */
internal const val Ease = 18f
/** The spring's natural frequency (rad/s): lower settles longer. */
internal const val Spring = 14f

@Composable
fun rememberGlider(): Glider {
    val scope = rememberCoroutineScope()
    // Kept across tabs, so coming back to a page finds it where it was left.
    val saved = rememberSaveable(saver = FloatStateSaver) { mutableFloatStateOf(0f) }
    return remember(saved) { Glider(saved, scope) }
}

private val FloatStateSaver = androidx.compose.runtime.saveable.Saver<MutableFloatState, Float>(
    save = { it.floatValue },
    restore = { mutableFloatStateOf(it) },
)

/**
 * A page that [glider] moves: every section is laid out up front (pages that glide have only a
 * handful) and the whole column is shifted by the glider's offset, clipped to the screen.
 */
@Composable
fun GlidePage(
    glider: Glider,
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier.clipToBounds().onSizeChanged { glider.viewport = it.height }) {
        Column(
            Modifier
                .fillMaxWidth()
                .wrapContentHeight(Alignment.Top, unbounded = true)
                .onSizeChanged { glider.contentChanged(it.height) }
                .graphicsLayer { translationY = -glider.offset.coerceIn(0f, glider.end) },
            verticalArrangement = verticalArrangement,
            content = content,
        )
    }
}
