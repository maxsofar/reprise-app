package dev.player.tv.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

/*
 * The player's own controls, after the Apple TV app's. Nothing covers the picture until asked:
 * a tap of Left or Right shows just the bar while it jumps 10 s; Up shows the whole overlay
 * (title, bar, tabs below it, round buttons above its end); holding Left or Right scans, and
 * each further press goes faster.
 */

/** Where playback stands, for the bar. Times in milliseconds; duration 0 when unknown. */
data class Transport(
    val position: Long = 0,
    val duration: Long = 0,
    val buffered: Long = 0,
    val paused: Boolean = false,
    val loading: Boolean = false,
)

/** Scanning speeds, as shown ("2×") and how many seconds of video each covers per second. */
object Scan {
    val labels = listOf("", "2×", "4×", "8×", "16×", "32×")

    /** The slowest scan covers 10 s of video a second, so 32× crosses an hour in about 11 s. */
    private const val BASE = 10

    val top get() = labels.lastIndex

    /** Video milliseconds per real millisecond at [level]. */
    fun rate(level: Int): Int = BASE * (1 shl level.coerceIn(0, top))
}

/** "1:02:03", "04:05". */
fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

/** "+10 s", "−1:30". */
fun offsetLabel(ms: Long): String {
    val sign = if (ms < 0) "−" else "+"
    val s = kotlin.math.abs(ms) / 1000
    return if (s < 60) "$sign$s s" else sign + clock(kotlin.math.abs(ms)).trimStart('0')
}

/** What the time under the playhead is doing. */
sealed interface BarState {
    data object Playing : BarState
    data object Paused : BarState
    /** Jumping by taps: [offset] from where playback was. */
    data class Jump(val offset: Long) : BarState
    /** Scanning: [forward], at [level] of [Scan]. */
    data class Scanning(val forward: Boolean, val level: Int) : BarState
}

private val Shadowed = Color(0xFFFFFFFF)

/** The bar with the time under the playhead and what's left at the end. */
@Composable
fun ProgressBar(t: Transport, target: Long?, state: BarState, modifier: Modifier = Modifier) {
    val shown = target ?: t.position
    val known = t.duration > 0
    fun at(ms: Long) = if (!known) 0f else (ms.toFloat() / t.duration).coerceIn(0f, 1f)
    BoxWithConstraints(modifier.fillMaxWidth().height(44.dp)) {
        val width = maxWidth
        val track = Modifier.align(Alignment.TopStart).padding(top = 4.dp).height(6.dp).clip(RoundedCornerShape(3.dp))
        Box(track.fillMaxWidth().background(Color(0x59FFFFFF)))
        if (known) {
            Box(track.width(width * at(t.buffered)).background(Color(0x40FFFFFF)))
            Box(track.width(width * at(shown)).background(Color.White))
            // The playhead.
            Box(
                Modifier.align(Alignment.TopStart).offset(x = (width * at(shown) - 1.5.dp).coerceIn(0.dp, width - 3.dp))
                    .width(3.dp).height(14.dp).clip(RoundedCornerShape(2.dp)).background(Color.White),
            )
        }
        // Under the playhead: the time, and what it's doing.
        val labelWidth = 200.dp
        val x = if (known) (width * at(shown) - 40.dp).coerceIn(0.dp, width - labelWidth) else 0.dp
        Row(
            Modifier.align(Alignment.TopStart).offset(x = x, y = 20.dp).width(labelWidth),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(clock(shown), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Shadowed)
            Spacer(Modifier.width(8.dp))
            StateIcon(state)
        }
        if (known) {
            Text(
                "−" + clock((t.duration - shown).coerceAtLeast(0)), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Shadowed,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 20.dp),
            )
        }
    }
}

@Composable
private fun StateIcon(state: BarState) {
    when (state) {
        BarState.Paused -> RoundGlyph(Glyphs.Pause)
        BarState.Playing -> RoundGlyph(Glyphs.Play)
        is BarState.Jump -> Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(24.dp).border(2.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
                Text("10", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
            Spacer(Modifier.width(8.dp))
            Text(offsetLabel(state.offset), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color(0xCCFFFFFF))
        }
        is BarState.Scanning -> Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (state.forward) Glyphs.FastForward else Glyphs.FastRewind, null, tint = Color.White, modifier = Modifier.size(24.dp))
            Scan.labels[state.level].takeIf { it.isNotEmpty() }?.let {
                Spacer(Modifier.width(4.dp))
                Text(it, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
    }
}

@Composable
private fun RoundGlyph(icon: ImageVector) {
    Box(Modifier.size(24.dp).border(2.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(14.dp))
    }
}

private val sidePadding = 64.dp

/** While jumping or scanning without the overlay: just the bar, low on the picture. */
@Composable
fun MiniOverlay(t: Transport, target: Long?, state: BarState) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000))))
                .padding(start = sidePadding, end = sidePadding, top = 60.dp, bottom = 34.dp),
        ) { ProgressBar(t, target, state) }
    }
}

/** Where the remote is in the overlay. */
enum class OverlayRow { Buttons, Bar, Tabs }

/** A round button above the bar's end (Subtitles, Audio, Speed). */
data class OverlayButton(val icon: ImageVector, val label: String)

/** The whole overlay (Up): the age rating, the title, the bar, tabs below, buttons above its end. */
@Composable
fun FullOverlay(
    episodeLine: String?, title: String, ageRating: String?,
    t: Transport, target: Long?, state: BarState,
    tabs: List<String>, buttons: List<OverlayButton>,
    row: OverlayRow, index: Int, tabsDimmed: Boolean,
) {
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xCC000000))))
        ageRating?.let {
            Text(it, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(start = sidePadding, top = 44.dp))
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = sidePadding, end = sidePadding, bottom = 30.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    episodeLine?.let {
                        Text(it, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xE6FFFFFF), maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    Text(title, fontSize = 38.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 760.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                    buttons.forEachIndexed { i, b -> CircleControl(b.icon, focused = row == OverlayRow.Buttons && index == i) }
                }
            }
            Spacer(Modifier.height(16.dp))
            ProgressBar(t, target, state)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                tabs.forEachIndexed { i, label ->
                    TabPill(label, focused = row == OverlayRow.Tabs && index == i, selected = tabsDimmed && row == OverlayRow.Tabs && index == i)
                }
            }
        }
    }
}

@Composable
private fun CircleControl(icon: ImageVector, focused: Boolean) {
    val size: Dp = if (focused) 52.dp else 46.dp
    Box(
        Modifier.size(size).clip(CircleShape).background(if (focused) Color.White else Color(0x66FFFFFF)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = if (focused) Color.Black else Color.White, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun TabPill(label: String, focused: Boolean, selected: Boolean) {
    Text(
        label, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = if (focused) Color.Black else Color.White,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else if (selected) Color(0x80FFFFFF) else Color(0x4DFFFFFF))
            .padding(horizontal = 20.dp, vertical = 9.dp),
    )
}

/** One choice in a popup. */
data class TrackChoice(val label: String, val detail: String?, val selected: Boolean, val choose: () -> Unit)

/** A small menu above the overlay's buttons: Audio, Subtitles or Speed. Back closes it. */
@Composable
fun ChoicePopup(title: String, trailing: String?, choices: List<TrackChoice>, onDone: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    val focusIndex = choices.indexOfFirst { it.selected }.coerceAtLeast(0)
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.BottomEnd).padding(end = sidePadding, bottom = 190.dp).width(380.dp)
                .clip(RoundedCornerShape(24.dp)).background(Color(0xE6474A52))
                .padding(horizontal = 10.dp, vertical = 14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xCCFFFFFF), modifier = Modifier.weight(1f))
                trailing?.let { Text(it, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color(0xCCFFFFFF)) }
            }
            if (choices.isEmpty()) {
                Text("None", fontSize = 16.sp, color = Color(0xB3FFFFFF), modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
            }
            choices.forEachIndexed { i, c ->
                ChoiceRow(c, if (i == focusIndex) Modifier.focusRequester(first) else Modifier) { c.choose(); onDone() }
            }
        }
    }
}

@Composable
private fun ChoiceRow(c: TrackChoice, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent, contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (c.selected) "✓" else "", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(26.dp))
            Column(Modifier.weight(1f)) {
                Text(c.label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                c.detail?.let {
                    Text(it, fontSize = 13.sp, color = if (focused) Color(0x99000000) else Color(0x99FFFFFF), maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The Info tab: the episode (or film) with a picture, what it's about, and where to go from here. */
@Composable
fun InfoPanel(
    picture: String?, heading: String, overview: String?, meta: String, badges: List<String>,
    onFromBeginning: () -> Unit, onGoToShow: (() -> Unit)?,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = sidePadding, end = sidePadding, bottom = 36.dp)
                .clip(RoundedCornerShape(28.dp)).background(Color(0xE6474A52)).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(250.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).background(Color(0x33FFFFFF))) {
                picture?.let { RemoteImage(it, Modifier.fillMaxSize(), ContentScale.Crop) }
            }
            Column(Modifier.weight(1f).padding(horizontal = 26.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(heading, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                overview?.let {
                    Text(it, fontSize = 16.sp, color = Color(0xE6FFFFFF), maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 21.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 6.dp)) {
                    Text(meta, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
                    badges.forEach { QualityBadge(it) }
                }
            }
            Column(Modifier.width(250.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PanelButton("From Beginning", Glyphs.Replay, Modifier.focusRequester(first), onFromBeginning)
                onGoToShow?.let { PanelButton("Go to Show", Glyphs.More, Modifier, it) }
            }
        }
    }
}

@Composable
private fun PanelButton(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color(0xCC1C1D21), contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(label, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * Waiting for data: a turning arc. The framework's own indicator, because it animates on the
 * render thread and keeps turning smoothly while the main thread is busy loading the library.
 */
@Composable
fun Spinner(modifier: Modifier = Modifier) {
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { context ->
            android.widget.ProgressBar(context).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            }
        },
        modifier = modifier,
    )
}


/**
 * The app icon as a progress bar: a pill track, a lavender gridded fill.
 * [fraction] null: still waiting for numbers, so a short pane glides along the track (no invented progress).
 */
@Composable
fun LoadingBar(fraction: Float?, modifier: Modifier = Modifier) {
    val phase by androidx.compose.animation.core.rememberInfiniteTransition(label = "shimmer").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(1800, easing = androidx.compose.animation.core.LinearEasing),
        ),
        label = "shimmer",
    )
    val smooth by androidx.compose.animation.core.animateFloatAsState(
        fraction?.coerceIn(0.04f, 1f) ?: 0f,
        androidx.compose.animation.core.tween(600, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "fraction",
    )
    val shown = if (fraction == null) 0f else smooth
    androidx.compose.foundation.Canvas(modifier.height(26.dp)) {
        val h = size.height
        val w = size.width
        val indeterminate = fraction == null
        val stub = maxOf(h * 3, w * 0.3f)
        val eased = phase * phase * (3 - 2 * phase)
        val head = if (indeterminate) stub else h + (w - h) * shown
        val fillX = if (indeterminate) -stub + eased * (w + stub) else 0f
        val pill = androidx.compose.ui.geometry.CornerRadius(h / 2)
        val off = androidx.compose.ui.geometry.Offset.Zero
        val stroke = { px: Float -> androidx.compose.ui.graphics.drawscope.Stroke(px) }
        val full = androidx.compose.ui.graphics.Path().apply {
            addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, w, h, pill))
        }
        val cell = h / 4
        // The track: pale violet with the grid, cut into the surface (shaded along its top edge).
        drawPath(full, Color(0xFFC9BFF5))
        drawContext.canvas.save()
        drawContext.canvas.clipPath(full)
        var gx = 0f
        while (gx <= w) { drawLine(Color(0x52806DD1), androidx.compose.ui.geometry.Offset(gx, 0f), androidx.compose.ui.geometry.Offset(gx, h), 0.7.dp.toPx()); gx += cell }
        var gy = 0f
        while (gy <= h) { drawLine(Color(0x52806DD1), androidx.compose.ui.geometry.Offset(0f, gy), androidx.compose.ui.geometry.Offset(w, gy), 0.7.dp.toPx()); gy += cell }
        drawRect(Brush.verticalGradient(listOf(Color(0xBF5F4FB3), Color.Transparent), startY = 0f, endY = h * 0.35f), size = size)
        drawContext.canvas.restore()
        drawPath(full, Brush.verticalGradient(listOf(Color.Transparent, Color(0x8CFFFFFF)), startY = h * 0.5f, endY = h), style = stroke(1.dp.toPx()))
        // The fill: a deeper violet pane lying on it, the grid showing through, a shadow beneath.
        val fill = androidx.compose.ui.graphics.Path().apply {
            addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, head, h, pill))
        }
        drawContext.canvas.save()
        if (indeterminate) drawContext.canvas.clipPath(full)
        translate(left = fillX) {
            for (i in 1..4) {
                drawRoundRect(
                    Color(0xFF332673).copy(alpha = 0.1f),
                    topLeft = androidx.compose.ui.geometry.Offset(1.dp.toPx(), (1 + i).dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(head, h), cornerRadius = pill,
                )
            }
            drawPath(fill, Brush.verticalGradient(listOf(Color(0xEE8C7BDE), Color(0xEE9E8FEB))))
            drawContext.canvas.save()
            drawContext.canvas.clipPath(fill)
            var x = 0f
            while (x <= head) { drawLine(Color.White.copy(alpha = 0.2f), androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, h), 0.7.dp.toPx()); x += cell }
            var y = 0f
            while (y <= h) { drawLine(Color.White.copy(alpha = 0.2f), androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(head, y), 0.7.dp.toPx()); y += cell }
            drawRect(Brush.verticalGradient(listOf(Color(0xB35D4AAE), Color.Transparent), startY = 0f, endY = h * 0.3f), size = androidx.compose.ui.geometry.Size(head, h))
            drawContext.canvas.restore()
            drawPath(
                fill,
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.White.copy(alpha = 0.1f), Color.White.copy(alpha = 0.5f))),
                style = stroke(1.dp.toPx()),
            )
        }
        drawContext.canvas.restore()
        // A soft highlight sweeping along the fill once there are numbers.
        if (fraction != null) {
            val band = h * 4
            val bandLeft = -band + phase * (w + band)
            val clip = fill
            drawContext.canvas.save()
            drawContext.canvas.clipPath(clip)
            drawRect(
                Brush.horizontalGradient(
                    listOf(Color.Transparent, Color.White.copy(alpha = 0.4f), Color.Transparent),
                    startX = bandLeft, endX = bandLeft + band,
                ),
                topLeft = androidx.compose.ui.geometry.Offset(bandLeft, 0f), size = androidx.compose.ui.geometry.Size(band, h),
            )
            drawContext.canvas.restore()
        }
    }
}
