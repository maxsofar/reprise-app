package dev.player.tv.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp

/**
 * Moves a page between its sections the way the Apple TV app does: the motion starts softly,
 * settles slowly, and a new press mid-glide bends it toward the new spot without stopping first.
 *
 * The position follows the target through two stages: a smoothed copy of the target (which gives
 * the soft start) pulls on a critically damped spring (which gives the long, overshoot-free
 * settle). Changing the target only moves what is being chased, so speed carries over.
 */
class Glider(private val list: LazyListState, private val scope: CoroutineScope) {
    private var target = 0f
    private var chased = 0f
    private var position = 0f
    private var velocity = 0f
    private var job: Job? = null

    /** Glides item [index] to [topPx] from the top of the list. */
    fun glideTo(index: Int, topPx: Float = 0f) {
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        if (item == null) {
            job?.cancel()
            scope.launch { list.animateScrollToItem(index) }
            return
        }
        // Never past the end of the page: the last row stops at the bottom edge, not up at the top.
        val distance = (item.offset - topPx).let { d -> room()?.let { minOf(d, it) } ?: d }
        if (job?.isActive == true) {
            target = position + distance
            return
        }
        if (abs(distance) < 1f) return
        target = distance; chased = 0f; position = 0f; velocity = 0f
        job = scope.launch {
            list.scroll {
                var last = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    val dt = ((now - last) / 1e9f).coerceIn(0f, 1f / 20f)
                    last = now
                    // The end may only come into view mid-glide: ease to it rather than hit it.
                    room()?.let { if (target > position + it) target = position + it }
                    chased += (target - chased) * (1f - exp(-Ease * dt))
                    velocity += (Spring * Spring * (chased - position) - 2f * Spring * velocity) * dt
                    val step = velocity * dt
                    val moved = scrollBy(step)
                    position += moved
                    if (abs(moved - step) > 0.5f) break // the list ran out of room
                    if (abs(target - position) < 0.5f && abs(velocity) < 6f) {
                        position += scrollBy(target - position)
                        break
                    }
                }
            }
        }
    }

    /** How much further the list can scroll, when its end is on screen. */
    private fun room(): Float? {
        val info = list.layoutInfo
        val last = info.visibleItemsInfo.lastOrNull() ?: return null
        if (last.index != info.totalItemsCount - 1) return null
        return (last.offset + last.size + info.afterContentPadding - info.viewportEndOffset).toFloat().coerceAtLeast(0f)
    }

    private companion object {
        /** How quickly the chased point catches the target (per second): lower starts softer. */
        const val Ease = 11f
        /** The spring's natural frequency (rad/s): lower settles longer. */
        const val Spring = 10f
    }
}

@Composable
fun rememberGlider(list: LazyListState): Glider {
    val scope = rememberCoroutineScope()
    return remember(list) { Glider(list, scope) }
}
