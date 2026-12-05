package dev.player.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import java.text.DateFormat
import java.util.Date

/*
 * The player's own controls, drawn over the video in place of Media3's: a transport bar that
 * Left and Right move along directly (tap to jump 10 s, hold to scrub faster and faster), and a
 * menu of audio tracks and subtitles.
 */

/** Where playback stands, for the bar. Times in milliseconds; duration 0 when unknown. */
data class Transport(
    val position: Long = 0,
    val duration: Long = 0,
    val buffered: Long = 0,
    val paused: Boolean = false,
    val loading: Boolean = false,
)

/**
 * How far a held Left or Right moves the marker (ms of video) for one key repeat, [sinceLastMs]
 * after the one before, having been held [heldMs]: 30 s of video per second at first, then 90,
 * 240 and 600, so a long hold crosses an hour in a few seconds.
 */
fun scrubStep(heldMs: Long, sinceLastMs: Long): Long {
    val speed = when {
        heldMs < 1_500 -> 30
        heldMs < 3_000 -> 90
        heldMs < 5_000 -> 240
        else -> 600
    }
    // A late repeat (the TV busy) doesn't make one big leap.
    return speed * sinceLastMs.coerceIn(0, 200)
}

/** "1:02:03", "4:05". */
fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** "+10 s", "−1:30". */
fun offsetLabel(ms: Long): String {
    val sign = if (ms < 0) "−" else "+"
    val s = kotlin.math.abs(ms) / 1000
    return if (s < 60) "$sign$s s" else sign + clock(kotlin.math.abs(ms))
}

/**
 * The bar along the bottom, with the title above it. While Left/Right move it, [target] is where
 * playback will jump to and [from] where it was, for the "+1:30" over the marker.
 */
@Composable
fun PlayerBar(heading: String, subheading: String?, t: Transport, target: Long?, from: Long?, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.TopStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                .padding(horizontal = 58.dp, vertical = 32.dp),
        ) {
            Text(heading, style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subheading?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = AppColors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000))))
                .padding(start = 58.dp, end = 58.dp, top = 90.dp, bottom = 40.dp),
        ) {
            val shown = target ?: t.position
            val known = t.duration > 0
            BoxWithConstraints(Modifier.fillMaxWidth().height(56.dp)) {
                val width = maxWidth
                fun at(ms: Long) = if (!known) 0f else (ms.toFloat() / t.duration).coerceIn(0f, 1f)
                // The time (and how far it moves) over the marker while seeking.
                if (target != null && known) {
                    val label = clock(target) + (from?.let { "   " + offsetLabel(target - it) } ?: "")
                    val bubbleWidth = 190.dp
                    val x = (width * at(target) - bubbleWidth / 2).coerceIn(0.dp, width - bubbleWidth)
                    Box(Modifier.offset(x = x).width(bubbleWidth).align(Alignment.TopStart), contentAlignment = Alignment.Center) {
                        Text(
                            label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.Black, maxLines = 1,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White).padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    }
                }
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(14.dp)) {
                    val track = Modifier.align(Alignment.CenterStart).height(6.dp).clip(RoundedCornerShape(3.dp))
                    Box(track.fillMaxWidth().background(Color(0x40FFFFFF)))
                    if (known) {
                        Box(track.width(width * at(t.buffered)).background(Color(0x59FFFFFF)))
                        Box(track.width(width * at(if (target != null) minOf(t.position, target) else t.position)).background(Color.White))
                        // The stretch being skipped, ahead of or behind playback.
                        if (target != null) {
                            val a = minOf(t.position, target)
                            val b = maxOf(t.position, target)
                            Box(track.offset(x = width * at(a)).width(width * (at(b) - at(a))).background(AppColors.accent))
                        }
                        val dot = 14.dp
                        Box(
                            Modifier.align(Alignment.CenterStart).offset(x = (width * at(shown) - dot / 2).coerceIn(0.dp, width - dot))
                                .size(dot).clip(CircleShape).background(Color.White),
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (t.paused) "❚❚   " else "") + clock(shown), fontSize = 17.sp, color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                if (known) {
                    val left = (t.duration - shown).coerceAtLeast(0)
                    val ends = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(System.currentTimeMillis() + left))
                    Text("Ends at $ends", fontSize = 15.sp, color = AppColors.secondaryText)
                    Spacer(Modifier.width(24.dp))
                    Text("−" + clock(left), fontSize = 17.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
            Text(
                "◀ ▶  Skip 10 s · hold to scrub     OK  Pause     ▲  Audio & Subtitles     ▼  Episodes",
                fontSize = 13.sp, color = Color(0x99FFFFFF), modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

/** One choice in the track menu. */
data class TrackChoice(val label: String, val detail: String?, val selected: Boolean, val choose: () -> Unit)

/** Audio tracks and subtitles, in a panel on the right; Back closes it. */
@Composable
fun TrackMenu(audio: List<TrackChoice>, subtitles: List<TrackChoice>, onDone: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    // Focus starts on the audio track playing, else the first row.
    val focusIndex = audio.indexOfFirst { it.selected }.coerceAtLeast(0)
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0xB3000000))))) {
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(460.dp).padding(vertical = 40.dp, horizontal = 24.dp)
                .clip(RoundedCornerShape(24.dp)).background(Color(0xF22B2E35))
                .padding(horizontal = 14.dp, vertical = 20.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            TrackHeading("Audio")
            if (audio.isEmpty()) TrackNote("No audio tracks")
            audio.forEachIndexed { i, c ->
                TrackRow(c, if (i == focusIndex) Modifier.focusRequester(first) else Modifier) { c.choose(); onDone() }
            }
            TrackHeading("Subtitles")
            subtitles.forEachIndexed { i, c ->
                TrackRow(c, if (audio.isEmpty() && i == 0) Modifier.focusRequester(first) else Modifier) { c.choose(); onDone() }
            }
        }
    }
}

@Composable
private fun TrackHeading(text: String) {
    Text(text.uppercase(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0x99FFFFFF),
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
}

@Composable
private fun TrackNote(text: String) {
    Text(text, fontSize = 15.sp, color = Color(0xB3FFFFFF), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
private fun TrackRow(c: TrackChoice, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent, contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (c.selected) "✓" else "", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(26.dp))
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
