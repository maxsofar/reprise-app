package dev.player.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.Crossfade

/** Colours for the big icon tile, as in Apple's Settings. */
object Tint {
    val blue = Color(0xFF0A84FF)
    val purple = Color(0xFFBF5AF2)
    val green = Color(0xFF30D158)
    val orange = Color(0xFFFF9F0A)
    val teal = Color(0xFF40C8E0)
    val gray = Color(0xFF8E8E93)
}

enum class Tone { Plain, Ok, Danger }

/** What the left of a Settings page shows: a big tile in the row's colour, and a few words under it. */
class RowArt(
    val tint: Color,
    val text: String,
    val icon: ImageVector? = null,
    val glyph: String? = null,
    /** Live state under the words, in green when [good]: "Connected", the account signed in. */
    val status: String? = null,
    val good: Boolean = false,
)

/** Rows tell the page what to show on the left when they take focus. */
private val LocalShow = compositionLocalOf<(RowArt?) -> Unit> { {} }

/**
 * One row of Settings: a title (with a caption under it), and on the right a value, a ✓, or a
 * chevron. It turns white when focused, like the menu's items, and shows [art] on the left.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SettingsRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    caption: String? = null,
    value: String? = null,
    tone: Tone = Tone.Plain,
    art: RowArt? = null,
    checked: Boolean = false,
    chevron: Boolean = true,
) {
    var focused by remember { mutableStateOf(false) }
    val show = LocalShow.current
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().onFocusChanged {
            focused = it.hasFocus
            if (it.hasFocus && art != null) show(art)
        },
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(16.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color(0x1AFFFFFF),
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 22.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (caption != null) {
                    Text(caption, fontSize = 16.sp, maxLines = 2,
                        color = LocalContentColor.current.copy(alpha = 0.6f))
                }
            }
            if (value != null) {
                Spacer(Modifier.width(12.dp))
                Text(
                    value, fontSize = 20.sp, maxLines = 1,
                    color = when (tone) {
                        Tone.Ok -> if (focused) Color(0xFF168A45) else AppColors.ok
                        Tone.Danger -> if (focused) Color(0xFFC62828) else AppColors.danger
                        Tone.Plain -> LocalContentColor.current.copy(alpha = 0.6f)
                    },
                )
            }
            if (checked) {
                Spacer(Modifier.width(10.dp))
                Icon(Icons.Filled.Check, contentDescription = "In use", tint = if (focused) Color(0xFF168A45) else AppColors.ok,
                    modifier = Modifier.size(28.dp))
            } else if (chevron) {
                Spacer(Modifier.width(6.dp))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                    tint = LocalContentColor.current.copy(alpha = 0.45f), modifier = Modifier.size(28.dp))
            }
        }
    }
}

/**
 * A page of Settings, laid out like Apple TV's: the title across the top, a big tile and a few
 * words on the left (they follow the focused row, starting from [art]), and [content], a narrow
 * column of rows, on the right.
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
fun SettingsPage(title: String, nav: NavSlot, art: RowArt, content: LazyListScope.() -> Unit) {
    // What the focused row asked to show; otherwise the page's own, which follows live state.
    var chosen by remember { mutableStateOf<RowArt?>(null) }
    val shown = chosen ?: art
    val glow by animateColorAsState(shown.tint.copy(alpha = 0.30f), tween(500), label = "glow")
    CompositionLocalProvider(LocalShow provides { chosen = it }) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(
                    0f to glow, 1f to Color.Transparent,
                    center = Offset(420f, 560f), radius = 1100f,
                )
            )
        ) {
            Row(Modifier.fillMaxSize().padding(top = 100.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight().padding(start = Gutter, end = 24.dp, bottom = 36.dp), contentAlignment = Alignment.Center) {
                    Crossfade(targetState = shown, animationSpec = tween(220), label = "art") { a ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = spacedBy(20.dp)) {
                            Box(
                                Modifier.size(190.dp).clip(RoundedCornerShape(44.dp)).background(a.tint),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (a.icon != null) Icon(a.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(108.dp))
                                else Text(a.glyph.orEmpty(), color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Bold)
                            }
                            Text(a.text, fontSize = 20.sp, lineHeight = 28.sp, color = Color(0xFFC5CBD6),
                                textAlign = TextAlign.Center, modifier = Modifier.width(400.dp))
                            if (a.status != null) {
                                Text(a.status, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                                    color = if (a.good) AppColors.ok else Color.White, modifier = Modifier.width(400.dp))
                            }
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier.weight(1.1f).fillMaxHeight(),
                    contentPadding = PaddingValues(end = Gutter, bottom = 28.dp, top = 8.dp),
                    verticalArrangement = spacedBy(10.dp),
                ) { content() }
            }
            // The title is centred over the page, with the menu pill at the left.
            Box(Modifier.fillMaxWidth().padding(top = 22.dp), contentAlignment = Alignment.TopCenter) {
                Text(title, fontSize = 36.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
            }
            nav(Modifier.padding(top = 24.dp).padding(start = 34.dp))
        }
    }
}

/** A block of controls or text in the rows' column. */
fun LazyListScope.column(content: @Composable () -> Unit) {
    item { Column(Modifier.fillMaxWidth(), verticalArrangement = spacedBy(10.dp)) { content() } }
}

/** A small heading over a group of rows. */
fun LazyListScope.groupLabel(text: String) {
    item {
        Text(text.uppercase(), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            color = AppColors.secondaryText, modifier = Modifier.padding(start = 8.dp, top = 14.dp))
    }
}

/** A footnote under a group. */
fun LazyListScope.note(text: String) {
    item {
        Text(text, fontSize = 16.sp, lineHeight = 22.sp, color = AppColors.secondaryText,
            modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 2.dp))
    }
}

/** A little air between groups of rows. */
fun LazyListScope.gap() {
    item { Spacer(Modifier.height(6.dp)) }
}
