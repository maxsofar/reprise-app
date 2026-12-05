package dev.player.tv.ui

import androidx.compose.ui.util.lerp
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.carousel
import dev.player.tv.data.heroBackdropUrl
import dev.player.tv.data.Torrent
import dev.player.tv.data.UpNextItem
import dev.player.tv.data.cardBackdropUrl
import dev.player.tv.data.cardLine
import dev.player.tv.mainAction
import dev.player.tv.movies
import dev.player.tv.qualityBadges
import dev.player.tv.shows
import dev.player.tv.upNext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Home, like the TV app's: a full-screen carousel of what you're watching and what's new, with
 * the first row peeking up from the bottom; below it, rows of artwork on slate. Each row glides
 * to the top as focus reaches it.
 */
@OptIn(ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun HomePage(
    model: AppModel,
    active: Boolean,
    nav: NavSlot,
    onOpen: OpenTitle,
    onPlay: (PlayRequest) -> Unit,
    onTab: (Tab) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = LocalDensity.current
    val glider = rememberGlider()
    val playFocus = remember { FocusRequester() }
    var forgetting by remember { mutableStateOf<UpNextItem?>(null) }

    val features = model.carousel
    var index by rememberSaveable { mutableIntStateOf(0) }
    val current = features.getOrNull(index.coerceIn(0, maxOf(0, features.size - 1)))
    fun advance() { if (features.size > 1) index = (index + 1) % features.size }
    fun back() { if (features.size > 1) index = (index - 1 + features.size) % features.size }
    // Turning the carousel by hand keeps focus on the button at that edge: the first going back,
    // the arrow going on (a new slide's buttons can differ, so it's put back by hand).
    val nextFocus = remember { FocusRequester() }
    var stepped by remember { mutableIntStateOf(0) }
    LaunchedEffect(stepped) {
        if (stepped == 0) return@LaunchedEffect
        withFrameNanos { }
        runCatching { (if (stepped < 0) playFocus else nextFocus).requestFocus() }
    }
    fun step(dir: Int) {
        if (features.size < 2) return
        if (dir < 0) back() else advance()
        // A new value each time, so the effect runs again; the sign says which edge.
        stepped = if (dir < 0) minOf(stepped, 0) - 1 else maxOf(stepped, 0) + 1
    }
    val focusManager = LocalFocusManager.current

    // The banner reaches nearly to the foot of the screen, as in the TV app: only the first row's
    // title and the top of its cards show beneath it.
    val heroHeight = LocalConfiguration.current.screenHeightDp.dp - 94.dp
    val heroPx = with(density) { heroHeight.toPx() }
    val rowTop = with(density) { 18.dp.toPx() }
    // The first row, coming down from the banner, stops a third of the way down, under the
    // banner's buttons, like the TV app; the rows after it go to the top.
    val firstRowTop = LocalConfiguration.current.screenHeightDp * 0.38f * density.density
    // Where the page stops when the first row comes up under the banner.
    val firstStop = heroPx + with(density) { 8.dp.toPx() } - firstRowTop
    val dotsLift = with(density) { 22.dp.toPx() }

    // Land on Play as the library loads (the banner can arrive, or its button change, after the
    // system has focused something else), until the viewer moves; after that only if focus is
    // lost altogether, giving the page a moment to put it back where it was.
    var pageHasFocus by remember { mutableStateOf(false) }
    var viewerMoved by remember { mutableStateOf(false) }
    var lastKey by remember { mutableLongStateOf(0L) }
    val hasAction = current?.let { model.mainAction(it) } != null
    LaunchedEffect(current?.hash, hasAction, model.isConfigured, pageHasFocus, active) {
        if (!active) return@LaunchedEffect
        if (viewerMoved) {
            if (pageHasFocus) return@LaunchedEffect
            delay(300)
        }
        withFrameNanos { }
        runCatching { playFocus.requestFocus() }
    }

    // The carousel turns on its own while the banner is in view and the remote is idle.
    LaunchedEffect(index, features.size, lastKey, active) {
        if (features.size < 2 || !active) return@LaunchedEffect
        delay(10_000)
        if (glider.offset < 40) advance()
    }
    LaunchedEffect(index, features) {
        if (features.isNotEmpty()) ImageLoader.prefetch(context, features[(index + 1) % features.size].info.heroBackdropUrl)
    }

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown) { viewerMoved = true; lastKey = SystemClock.uptimeMillis() }
                false
            }
    ) {
        // The artwork, as in the TV app: the whole screen while on the banner; going down to the
        // first row, its foot rises with the glide to just above that row, leaving the rows on
        // the plain page colour; further down, it goes up with the page.
        if (current != null) {
            Crossfade(
                targetState = current.info.heroBackdropUrl ?: current.info.posterUrl,
                animationSpec = tween(700),
                modifier = Modifier
                    .fillMaxSize()
                    // Whole pixels only: a large photo moved by fractions is resampled every frame and
                    // shimmers as the glide slows down (the rows, mostly flat colour, don't show it).
                    .graphicsLayer { translationY = -glider.offset.coerceIn(0f, glider.end).roundToInt().toFloat() }
                    .drawWithContent {
                        val o = glider.offset.coerceIn(0f, glider.end).roundToInt().toFloat()
                        // How far the foot has let go of the screen's bottom edge: at rest the picture
                        // fills the screen behind the rows; early in the glide down its foot joins the
                        // banner's (just above the first row) and from then on moves with the page, so
                        // picture, foot and rows travel as one and stop together.
                        val joined = (o / (firstStop * 0.25f)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
                        val foot = lerp(size.height, heroPx - o, joined)
                        // In the artwork's own place, which moves up by o; on a whole pixel, or the
                        // last row of the picture is cut at a different fraction each frame and flickers.
                        val edge = (foot + o).roundToInt().toFloat()
                        if (edge <= 0f) return@drawWithContent
                        clipRect(bottom = edge) { this@drawWithContent.drawContent() }
                        // At rest the picture fades into the page at the screen's foot; the fade goes
                        // as the foot joins the banner's, which then ends in a sharp line, as in the TV app.
                        val fade = lerp(size.height * 0.3f, 0f, joined).roundToInt().toFloat()
                        if (fade >= 1f) drawRect(
                            Brush.verticalGradient(0f to Color.Transparent, 1f to AppColors.background, startY = edge - fade, endY = edge),
                            topLeft = Offset(0f, edge - fade),
                            size = Size(size.width, fade),
                        )
                    },
                label = "banner",
            ) { url ->
                // Drawn once into its own layer and then only moved: the picture and its shading
                // would otherwise be painted again each frame of a glide, more than this TV's
                // graphics keep up with (frames get dropped, and the picture judders).
                Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                    RemoteImage(url, Modifier.matchParentSize(), placeholder = Color.Transparent)
                    // A faint shade behind the words, as in the TV app (they carry a soft shadow
                    // too); the foot's fade is drawn above, where the foot is.
                    Box(Modifier.matchParentSize().heroScrim())
                }
            }
        }

        CompositionLocalProvider(LocalBringIntoViewSpec provides NoScroll) {
            GlidePage(
                glider,
                modifier = Modifier.fillMaxSize().onFocusChanged { pageHasFocus = it.hasFocus },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(heroHeight)
                        .then(glider.section("banner"))
                        // Back up from the rows: land on Play, not whichever button is nearest.
                        .focusProperties { enter = { if (current != null && hasAction) playFocus else FocusRequester.Default } }
                        .focusGroup()
                        .onFocusChanged { if (it.hasFocus) glider.glideTo("banner") }
                ) {
                    nav(NavPillPadding.align(Alignment.TopStart))
                    if (current != null) {
                        // Opened from here, a title goes straight to its full page (no neighbours).
                        Banner(model, current, playFocus, nextFocus.takeIf { features.size > 1 }, { onOpen(it, emptyList()) }, onPlay,
                            onStep = ::step,
                            modifier = Modifier.align(Alignment.BottomStart))
                        if (features.size > 1) {
                            // Going down to the rows they rise off the banner's foot, so some picture stays under
                            // them, as in the TV app (at rest they sit just above the rows).
                            PageDots(features.size, index, Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)
                                .graphicsLayer { translationY = -dotsLift * (glider.offset / firstStop).coerceIn(0f, 1f) })
                        }
                    } else {
                        EmptyHome(model, playFocus, onTab, Modifier.align(Alignment.CenterStart))
                    }
                }

                model.errorMessage?.let { message ->
                    Text(message, color = AppColors.danger, modifier = Modifier.padding(horizontal = Gutter))
                }

                val firstRow = if (model.upNext.isNotEmpty()) "continue" else "Recently Added"
                @Composable
                fun HomeRow(key: String, content: @Composable () -> Unit) {
                    val top = if (key == firstRow) firstRowTop else rowTop
                    Box(glider.section(key).onFocusChanged { if (it.hasFocus) glider.glideTo(key, top) }) { content() }
                }

                if (model.upNext.isNotEmpty()) {
                    HomeRow("continue") {
                        Shelf("Continue Watching", model.upNext, key = { it.group }, itemWidth = ContinueWidth) { item ->
                                ContinueCard(
                                    model = model,
                                    item = item,
                                    isForgetting = forgetting?.group == item.group,
                                    onClick = {
                                        if (forgetting?.group == item.group) {
                                            forgetting = null
                                            scope.launch { model.forget(item) }
                                        } else {
                                            forgetting = null
                                            onPlay(model.playRequest(item))
                                        }
                                    },
                                    onLongClick = { forgetting = if (forgetting?.group == item.group) null else item },
                                )
                        }
                    }
                }

                @Composable
                fun Posters(title: String, torrents: List<Torrent>) {
                    if (torrents.isEmpty()) return
                    HomeRow(title) {
                        Shelf(title, torrents, key = { it.hash }, itemWidth = PosterWidth) { torrent ->
                            PosterTile(torrent.info, posterLabel(model, torrent), onClick = { onOpen(torrent, torrents) })
                        }
                    }
                }
                Posters("Recently Added", model.torrents.take(20))
                Posters("Shows", model.shows)
                Posters("Movies", model.movies)
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

/** "2021 · 4K" over a poster's foot. */
fun posterLabel(model: AppModel, torrent: Torrent): String =
    listOfNotNull(torrent.info.year?.toString(), model.qualityBadges(torrent).firstOrNull()).joinToString(" · ")

/** The featured title's words and buttons, bottom left over its artwork. */
@Composable
private fun Banner(
    model: AppModel,
    torrent: Torrent,
    playFocus: FocusRequester,
    /** The arrow to the next slide, when there is more than one. */
    nextFocus: FocusRequester?,
    onOpen: (Torrent) -> Unit,
    onPlay: (PlayRequest) -> Unit,
    onStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val info = torrent.info
    val action = model.mainAction(torrent)
    val watching = model.upNext(torrent) != null

    // The carousel turning on its own can take away the focused button (a slide with no Play has
    // no ⓘ either): then focus goes to the new slide's first button, not off into the page.
    var rowFocused by remember { mutableStateOf(false) }
    val hadFocus = remember(torrent.hash) { rowFocused }
    LaunchedEffect(torrent.hash) {
        if (!hadFocus) return@LaunchedEffect
        withFrameNanos { }
        if (!rowFocused) runCatching { playFocus.requestFocus() }
    }

    Column(
        modifier.padding(start = Gutter, bottom = 34.dp).widthIn(max = 470.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Chip(if (watching) "Continue Watching" else "Just Added")
        LaunchedEffect(info.tmdbId) { model.loadExtras(info) }
        TitleArt(info.title, model.extras(info)?.logo)
        MetaLine(info, model.qualityBadges(torrent), model.extras(info))
        action?.detail?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium.copy(shadow = WordShadow), fontWeight = FontWeight.SemiBold, color = Color.White)
        }
        info.overview?.let {
            Text(it, style = MaterialTheme.typography.bodySmall.copy(shadow = WordShadow), color = Color(0xE6FFFFFF), maxLines = 3,
                overflow = TextOverflow.Ellipsis)
        }
        // Left past the first button, or right past the arrow, turns the carousel; so does the arrow.
        ButtonRow(onStep, Modifier.padding(top = 6.dp).onFocusChanged { rowFocused = it.hasFocus }) {
            if (action != null) {
                PillButton(action.title, { onPlay(action.request) }, Modifier.focusRequester(playFocus), primary = true,
                    icon = Icons.Filled.PlayArrow)
                CircleButton(Icons.Filled.Info, "Details", { onOpen(torrent) })
            } else {
                PillButton("Open", { onOpen(torrent) }, Modifier.focusRequester(playFocus), primary = true)
            }
            nextFocus?.let {
                CircleButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next", { onStep(1) }, Modifier.focusRequester(it))
            }
        }
    }
}

/** Before there's anything to show: say why, and offer the way forward. */
@Composable
private fun EmptyHome(model: AppModel, focus: FocusRequester, onTab: (Tab) -> Unit, modifier: Modifier) {
    Column(modifier.padding(start = Gutter, end = Gutter), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Player", fontSize = 38.sp, fontWeight = FontWeight.Bold)
        Hint(
            when {
                !model.isConfigured -> "Connect to your TorrServer and your library shows up here."
                model.isRefreshing -> "Loading your library…"
                else -> "Nothing on the server yet. Add something from Lampa or TorrServer's web page."
            }
        )
        PillButton(if (model.isConfigured) "Settings" else "Set Up TorrServer", { onTab(Tab.Settings) },
            Modifier.focusRequester(focus), primary = true)
    }
}

private val ContinueWidth = 176.dp

/** A Continue Watching card: the show's artwork with its name and progress over the foot. OK plays; hold OK to remove. */
@Composable
private fun ContinueCard(
    model: AppModel,
    item: UpNextItem,
    isForgetting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val info = model.titleInfo(item.record)
    ArtworkCard(onClick = onClick, onLongClick = onLongClick, modifier = Modifier.width(ContinueWidth).aspectRatio(16f / 9f)) {
        Box(Modifier.fillMaxSize()) {
            RemoteImage(info?.cardBackdropUrl ?: info?.posterUrl, Modifier.matchParentSize())
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color(0xD9000000))))
            if (isForgetting) {
                Box(Modifier.matchParentSize().background(Color(0xD9000000)).padding(14.dp), contentAlignment = Alignment.Center) {
                    Text("Press OK to remove", style = MaterialTheme.typography.titleSmall)
                }
            } else {
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 11.dp, vertical = 9.dp)) {
                    Text(info?.title ?: item.record.collectionTitle ?: item.fileName, style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(13.dp), tint = Color.White)
                        if (!item.isNextEpisode) ProgressBar(item.fraction, Modifier.width(44.dp))
                        Text(item.cardLine, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xE6FFFFFF), maxLines = 1)
                    }
                }
            }
        }
    }
}
