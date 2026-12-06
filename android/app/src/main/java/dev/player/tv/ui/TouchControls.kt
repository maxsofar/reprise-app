package dev.player.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text

/**
 * The player's controls for a touch screen: a tap shows or hides them, a double tap on either side jumps
 * 10 s, and the bar is dragged. The TV's [FullOverlay] stays for the remote.
 */
@Composable
fun TouchOverlay(
    episodeLine: String?, title: String,
    t: Transport, target: Long?,
    buttons: List<OverlayButton>, episodesLabel: String?,
    onBack: () -> Unit, onPlayPause: () -> Unit, onSkip: (Long) -> Unit,
    onScrub: (Float) -> Unit, onScrubEnd: () -> Unit,
    onButton: (Int) -> Unit, onEpisodes: () -> Unit,
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x99000000), 0.3f to Color.Transparent, 0.6f to Color.Transparent, 1f to Color(0xCC000000))))
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            // Top: back and what's playing.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Round(Icons.Rounded.ArrowBack, "Back", 44.dp, onClick = onBack)
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    episodeLine?.let { Text(it, fontSize = 13.sp, color = Color(0xE6FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // Middle: jump back, play or pause, jump forward.
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Row(horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
                    Round(Icons.Rounded.Replay10, "Back 10 seconds", 52.dp, onClick = { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); onSkip(-10_000) })
                    Round(if (t.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (t.paused) "Play" else "Pause", 76.dp, solid = true, onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick); onPlayPause()
                    })
                    Round(Icons.Rounded.Forward10, "Forward 10 seconds", 52.dp, onClick = { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); onSkip(10_000) })
                }
            }
            // Bottom: the bar with its times, then the menus.
            Row(verticalAlignment = Alignment.CenterVertically) {
                val shown = target ?: t.position
                Text(clock(shown), fontSize = 13.sp, color = Color.White, modifier = Modifier.width(52.dp))
                SeekBar(shown, t.duration, t.buffered, onScrub, onScrubEnd, Modifier.weight(1f))
                Text("-" + clock((t.duration - shown).coerceAtLeast(0)), fontSize = 13.sp, color = Color.White,
                    modifier = Modifier.width(58.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                buttons.forEachIndexed { i, b -> Chip(b.icon, b.label) { onButton(i) } }
                episodesLabel?.let { Chip(null, it, onEpisodes) }
            }
        }
    }
}

@Composable
private fun Round(icon: ImageVector, description: String, size: androidx.compose.ui.unit.Dp, solid: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape).background(if (solid) Color.White else Color(0x66000000)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = description, tint = if (solid) Color.Black else Color.White, modifier = Modifier.size(size * 0.55f)) }
}

@Composable
private fun Chip(icon: ImageVector?, label: String, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Color(0x40FFFFFF)).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp)) }
        Text(label, fontSize = 14.sp, color = Color.White)
    }
}

/** The bar: tap to jump there, or drag; the jump is made when the finger lifts. */
@Composable
private fun SeekBar(position: Long, duration: Long, buffered: Long, onScrub: (Float) -> Unit, onEnd: () -> Unit, modifier: Modifier) {
    var dragging by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val thumb by androidx.compose.animation.core.animateDpAsState(if (dragging) 22.dp else 14.dp, label = "thumb")
    val track by androidx.compose.animation.core.animateDpAsState(if (dragging) 8.dp else 4.dp, label = "track")
    BoxWithConstraints(
        modifier.height(40.dp)
            .pointerInput(duration) {
                detectTapGestures { o -> onScrub((o.x / size.width).coerceIn(0f, 1f)); onEnd() }
            }
            .pointerInput(duration) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragging = true; onScrub((o.x / size.width).coerceIn(0f, 1f)) },
                    onDragEnd = { dragging = false; onEnd() }, onDragCancel = { dragging = false; onEnd() },
                ) { change, _ -> onScrub((change.position.x / size.width).coerceIn(0f, 1f)) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        fun frac(ms: Long) = if (duration > 0) (ms.toFloat() / duration).coerceIn(0f, 1f) else 0f
        Box(Modifier.fillMaxWidth().height(track).clip(CircleShape).background(Color(0x40FFFFFF)))
        Box(Modifier.fillMaxWidth(frac(buffered)).height(track).clip(CircleShape).background(Color(0x59FFFFFF)))
        Box(Modifier.fillMaxWidth(frac(position)).height(track).clip(CircleShape).background(Color.White))
        Box(Modifier.padding(start = (maxWidth - thumb) * frac(position)).size(thumb).clip(CircleShape).background(Color.White))
    }
}

/** Audio, Subtitles or Speed on a touch screen: a sheet from the bottom, rows you tap; a tap outside closes it. */
@Composable
fun TouchChoiceSheet(title: String, trailing: String?, choices: List<TrackChoice>, onDone: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0x66000000)).pointerInput(Unit) { detectTapGestures { onDone() } }, contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().navigationBarsPadding()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(Color(0xFF232326))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(top = 10.dp, bottom = 12.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp).clip(CircleShape).background(Color(0x4DFFFFFF)))
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                trailing?.let { Text(it, fontSize = 14.sp, color = Color(0x99FFFFFF)) }
            }
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                if (choices.isEmpty()) Text("None", fontSize = 16.sp, color = Color(0x99FFFFFF), modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                choices.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().clickable { c.choose(); onDone() }.padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(32.dp)) { if (c.selected) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = Color.White, modifier = Modifier.size(20.dp)) }
                        Column(Modifier.weight(1f)) {
                            Text(c.label, fontSize = 17.sp, fontWeight = if (c.selected) FontWeight.Bold else FontWeight.Medium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            c.detail?.let { Text(it, fontSize = 13.sp, color = Color(0x99FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
        }
    }
}
