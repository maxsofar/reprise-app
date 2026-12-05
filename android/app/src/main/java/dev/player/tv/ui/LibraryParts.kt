package dev.player.tv.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.foundation.Image
import dev.player.tv.data.TmdbLogo
import dev.player.tv.data.TmdbExtras
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.player.tv.data.TitleInfo

/** Left edge every screen lines up on: the TV's title-safe margin. */
val Gutter = 52.dp

private val pill = RoundedCornerShape(50)

/**
 * A pill button, like the TV app's Play: frosted, white with black text while focused, with an
 * optional icon in front. ([primary] marks the main action; it looks the same.)
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    icon: ImageVector? = null,
) {
    Button(
        onClick = onClick,
        modifier = modifier.returnsFocus(),
        shape = ButtonDefaults.shape(shape = pill),
        colors = ButtonDefaults.colors(
            // Like the TV app's, even Play is frosted until focused: one white button, the focused one.
            containerColor = AppColors.glass,
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ButtonDefaults.scale(focusedScale = 1.06f),
        contentPadding = PaddingValues(start = if (icon != null) 18.dp else 22.dp, end = 22.dp, top = 9.dp, bottom = 9.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** A round frosted button with an icon: the TV app's ⓘ and › beside Play. */
@Composable
fun CircleButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(
        onClick = onClick,
        modifier = modifier.returnsFocus().size(42.dp),
        shape = IconButtonDefaults.shape(shape = CircleShape),
        colors = IconButtonDefaults.colors(
            containerColor = AppColors.glass,
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = IconButtonDefaults.scale(focusedScale = 1.1f),
    ) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(24.dp))
    }
}

/**
 * Top-left of every page: "‹ ⌂ Home". OK (or left) opens the menu; it scrolls away with the
 * page, like the TV app's.
 */
@Composable
fun NavPill(label: String, icon: ImageVector, onOpenMenu: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onOpenMenu,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(shape = pill),
        colors = ClickableSurfaceDefaults.colors(
            // Grey glass, as in the TV app: lighter than the page, darker than a bright picture.
            containerColor = Color(0x8C3A3D44),
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
    ) {
        Row(Modifier.padding(start = 6.dp, end = 16.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, modifier = Modifier.size(18.dp))
            Box(Modifier.size(26.dp).clip(CircleShape).background(Color(0x59000000)), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Where [NavPill] sits on every page. */
val NavPillPadding = Modifier.padding(start = 34.dp, top = 24.dp)

/** "Just Added", "Continue Watching": a small frosted label over artwork. */
@Composable
fun Chip(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(Color(0x66202226))
            .border(BorderStroke(1.dp, Color(0x40FFFFFF)), RoundedCornerShape(7.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** "4K", "DOLBY VISION": outlined small caps, like the labels on a disc case. */
@Composable
fun QualityBadge(text: String) {
    Text(
        text.uppercase(),
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.5.sp,
        color = Color(0xD9FFFFFF),
        modifier = Modifier
            .border(BorderStroke(1.dp, Color(0x99FFFFFF)), RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

/** "TV Show · Comedy · Drama · 2012 · 2 seasons · ★ 8.6  [16+] [HD]" (genres and age with [extras]). */
@Composable
fun MetaLine(info: TitleInfo, badges: List<String>, extras: TmdbExtras? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val parts = listOfNotNull(if (info.isSeries) "TV Show" else "Movie") +
            extras?.genres.orEmpty().take(2) +
            listOfNotNull(
                info.year?.toString(),
                // With genres there's no room for it, as in the TV app.
                info.seasons?.takeIf { info.isSeries && extras?.genres.isNullOrEmpty() }?.let { if (it == 1) "1 season" else "$it seasons" },
                info.rating?.let { "★ %.1f".format(it) },
            )
        // The words give way (ellipsis) before the badges do.
        Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium.copy(shadow = WordShadow), fontWeight = FontWeight.SemiBold,
            color = Color(0xE6FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        extras?.ageRating?.let { QualityBadge(it) }
        badges.forEach { QualityBadge(it) }
    }
}

/** Darkens artwork where text sits: from the left, and into the page at the bottom. */
fun Modifier.artworkScrim(bottomFrom: Float = 0.55f): Modifier = this
    .background(
        Brush.horizontalGradient(
            0f to Color(0xD9101217),
            0.35f to Color(0x99101217),
            0.7f to Color.Transparent,
        )
    )
    .background(
        Brush.verticalGradient(
            0f to Color(0x40000000),
            0.18f to Color.Transparent,
            bottomFrom to Color.Transparent,
            1f to AppColors.background,
        )
    )

/**
 * The Home banner's shade, faint like the TV app's: a little darker toward the lower left, behind
 * the words, and the picture left as it is elsewhere.
 */
fun Modifier.heroScrim(): Modifier = this
    .background(
        Brush.horizontalGradient(
            0f to Color(0x59000000),
            0.25f to Color(0x33000000),
            0.55f to Color.Transparent,
        )
    )
    .background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color(0x33000000)))

/** Keeps words readable on a bright picture with no shade behind them. */
val WordShadow = androidx.compose.ui.graphics.Shadow(Color(0x99000000), androidx.compose.ui.geometry.Offset(0f, 1f), blurRadius = 6f)

/** Eased, unhurried scrolling for every page and row (the system's is a quick jump). */
/**
 * Along a row: a critically damped spring, so a quick run of presses keeps its speed from card to
 * card instead of stopping and restarting at each one.
 */
val GlideSpec: AnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 190f)

/**
 * A row that keeps a few cards laid out past the screen's edge, so gliding along it shows cards
 * already built rather than building one mid-glide (which a TV feels as a hitch).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberRowState(initialIndex: Int = 0): LazyListState =
    rememberLazyListState(LazyLayoutCacheWindow(ahead = 520.dp, behind = 260.dp), initialIndex)

/** For pages that place each section themselves ([glideTo]): focus moves never scroll them. */
@OptIn(ExperimentalFoundationApi::class)
object NoScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

/**
 * How the library's pages scroll as focus moves: not at all while the focused thing is fully on
 * screen, otherwise just enough to put it [lead] from the near edge, gliding there. (Android TV's
 * default keeps the focused item near the middle.)
 */
@OptIn(ExperimentalFoundationApi::class)
class CalmScroll(private val lead: Float) : BringIntoViewSpec {
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float> get() = GlideSpec

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
        offset >= 0 && offset + size <= containerSize -> 0f
        else -> offset - lead
    }
}

/** Pages scroll calmly, keeping the focused row [lead] below the top. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CalmScrolling(lead: Dp = 64.dp, content: @Composable () -> Unit) {
    val px = with(LocalDensity.current) { lead.toPx() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides CalmScroll(px), content = content)
}

/** A titled row of same-width cards; left/right glides along it, up/down between rows. */
@Composable
fun <T> Shelf(
    title: String,
    items: List<T>,
    key: (T) -> Any,
    itemWidth: Dp,
    spacing: Dp = 18.dp,
    item: @Composable (T) -> Unit,
) {
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = Gutter, bottom = 2.dp))
        GlideRow(
            items, key, itemWidth, spacing,
            // The end gets a little more: the focused card grows, and would eat into the margin.
            padding = PaddingValues(start = Gutter, end = Gutter + 10.dp, top = 12.dp, bottom = 12.dp),
            item = item,
        )
    }
}

/** A poster's width in the rows. */
val PosterWidth = 132.dp

/** Artwork card: lifts and gains a bright edge when focused. */
@Composable
fun ArtworkCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocus: (Boolean) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.returnsFocus().onFocusChanged { onFocus(it.isFocused) },
        shape = CardDefaults.shape(shape = shape),
        scale = CardDefaults.scale(focusedScale = 1.08f),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Color(0xE6FFFFFF)), shape = shape)),
        colors = CardDefaults.colors(containerColor = AppColors.field),
    ) { content() }
}

/** A poster, with a small label over its foot (year · quality), like the TV app's genre line. */
@Composable
fun PosterTile(info: TitleInfo, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp? = PosterWidth) {
    ArtworkCard(onClick = onClick, modifier = modifier.then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()).aspectRatio(2f / 3f)) {
        Box(Modifier.fillMaxSize()) {
            RemoteImage(info.posterUrl, Modifier.matchParentSize())
            if (info.posterUrl == null) {
                Text(info.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(12.dp))
            }
            if (label.isNotEmpty()) {
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color(0xB3000000)))
                        .padding(top = 18.dp, bottom = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
                }
            }
        }
    }
}

/** Page dots under a carousel: the current one drawn as a short bar. */
@Composable
fun PageDots(count: Int, current: Int, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(pill)
            .background(Color(0x26FFFFFF))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            Box(
                Modifier
                    .size(width = if (i == current) 14.dp else 5.dp, height = 5.dp)
                    .clip(pill)
                    .background(if (i == current) Color.White else Color(0x80FFFFFF))
            )
        }
    }
}

/** A lone line of secondary text for empty and loading states. */
@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = AppColors.secondaryText, modifier = modifier)
}

/**
 * A row of buttons whose ends lead somewhere: Left off the first one calls [onStep] with -1, Right
 * off the last with 1 (the next slide, the next title), and focus stays in the row.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ButtonRow(onStep: (Int) -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val focusManager = LocalFocusManager.current
    var hasFocus by remember { mutableStateOf(false) }
    var stepped by remember { mutableStateOf(false) }
    Row(
        modifier
            .onFocusChanged { hasFocus = it.hasFocus }
            // Something beside the row (the corner pill): don't go there, step.
            .focusProperties {
                exit = { dir ->
                    when (dir) {
                        FocusDirection.Left -> { stepped = true; onStep(-1); FocusRequester.Cancel }
                        FocusDirection.Right -> { stepped = true; onStep(1); FocusRequester.Cancel }
                        else -> FocusRequester.Default
                    }
                }
            }
            // Nothing beside the row at all: the focus system just stays put, so step here.
            .onPreviewKeyEvent { e ->
                if (!hasFocus || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val dir = when (e.key) {
                    Key.DirectionLeft -> FocusDirection.Left
                    Key.DirectionRight -> FocusDirection.Right
                    else -> return@onPreviewKeyEvent false
                }
                stepped = false
                val moved = focusManager.moveFocus(dir)
                if (!moved && !stepped) onStep(if (dir == FocusDirection.Left) -1 else 1)
                true
            }
            .focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/**
 * Where focus goes back to when a title's page closes: the last button or card focused in the
 * library. (The page takes focus out of the library, and Compose's own restoring only gets as far
 * as the page, then lands on its first button.) Only the library provides one ([App]).
 */
class ReturnFocus { var target: FocusRequester? = null }

val LocalReturnFocus = staticCompositionLocalOf<ReturnFocus?> { null }

/** Marks a focusable as the place to come back to (see [ReturnFocus]) while it has focus. */
@Composable
fun Modifier.returnsFocus(): Modifier {
    val home = LocalReturnFocus.current ?: return this
    val me = remember { FocusRequester() }
    return focusRequester(me).onFocusChanged { if (it.isFocused) home.target = me }
}

/**
 * A title as the TV app shows it: its logo artwork from TMDB, fitted within [maxWidth] by
 * [maxHeight], or its name in large type until (or unless) there is one.
 */
@Composable
fun TitleArt(title: String, logo: TmdbLogo?, maxWidth: Dp = 380.dp, maxHeight: Dp = 92.dp) {
    val context = LocalContext.current
    val url = logo?.url
    val bitmap by key(url) {
        produceState(url?.let(ImageLoader::cached), url) {
            if (url != null && value == null) value = ImageLoader.load(context, url)
        }
    }
    val art = bitmap
    if (logo != null && art != null) {
        val width = minOf(maxWidth.value, maxHeight.value * logo.aspectRatio)
        Image(
            art.asImageBitmap(), contentDescription = title, contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
            modifier = Modifier.padding(vertical = 6.dp).size(width.dp, (width / logo.aspectRatio).dp),
        )
    } else {
        Text(title, fontSize = 38.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, color = Color.White,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
