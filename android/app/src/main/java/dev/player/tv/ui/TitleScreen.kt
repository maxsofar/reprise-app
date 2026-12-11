package dev.player.tv.ui

import dev.player.tv.label
import androidx.compose.ui.platform.LocalContext
import android.net.Uri
import android.content.Intent
import dev.player.tv.data.TmdbVideo
import androidx.tv.material3.Border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import dev.player.tv.data.TmdbEpisode
import dev.player.tv.data.CastMember
import android.os.Build
import kotlinx.coroutines.delay
import androidx.compose.foundation.focusable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.data.TmdbTitle
import dev.player.tv.data.CatalogEntry
import dev.player.tv.PlayRequest
import dev.player.tv.data.MediaSource
import dev.player.tv.data.Release
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.Torrent
import dev.player.tv.data.TorrentFile
import dev.player.tv.data.WatchState
import dev.player.tv.data.cardBackdropUrl
import dev.player.tv.data.isShow
import dev.player.tv.mainAction
import dev.player.tv.orderedVideos
import dev.player.tv.qualityBadges
import dev.player.tv.upNext
import dev.player.tv.watchState
import kotlinx.coroutines.launch

/** How small a title's page is while it's a card among its neighbours (before going down). */
private const val CardScale = 0.88f
private val CardGap = 22.dp
private val CardCorner = 26.dp
private val Glide = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

private fun cardScale(expansion: Float) = CardScale + (1f - CardScale) * expansion

/**
 * Title pages side by side, like the TV app: opened from a row, the page is a card with its
 * neighbours showing at the edges, and Left and Right slide between them; Down dives into the
 * card, which grows to the whole screen. Opened [full], it starts there.
 */
@Composable
fun TitlePages(
    model: AppModel,
    hash: String,
    siblings: List<String>,
    full: Boolean,
    onSwitch: (String) -> Unit,
    onPlay: (PlayRequest) -> Unit,
    onOpenTitle: (String) -> Unit,
    /** Close the page for the title given (once it's been left, a second call for it is ignored). */
    onClose: (String) -> Unit,
) {
    var forward by remember { mutableStateOf(true) }
    val gap = with(LocalDensity.current) { CardGap.toPx() }
    Box(Modifier.fillMaxSize().background(Color(0xFF111216))) {
        AnimatedContent(
            targetState = hash,
            transitionSpec = {
                val d = if (forward) 1 else -1
                val step = { width: Int -> (width * CardScale + gap).toInt() }
                (slideInHorizontally(tween(480, easing = Glide)) { d * step(it) } togetherWith
                    slideOutHorizontally(tween(480, easing = Glide)) { -d * step(it) })
                    .using(SizeTransform(clip = false))
            },
            label = "title",
        ) { h ->
            val i = siblings.indexOf(h)
            val prev = if (i > 0) siblings[i - 1] else null
            val next = if (i >= 0) siblings.getOrNull(i + 1) else null
            TitleScreen(
                model, h, prev, next, full,
                onStep = { dir ->
                    val to = if (dir < 0) prev else next
                    if (to != null) { forward = dir > 0; onSwitch(to) }
                },
                onPlay = onPlay,
                onOpenTitle = onOpenTitle,
                onClose = { onClose(h) },
            )
        }
    }
}

/**
 * A title's page, like the TV app's: the artwork with the one button to press, as a card until
 * you go down; below it, season tabs over one row of every episode on a softened copy of the
 * artwork, with the title centred above.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun TitleScreen(
    model: AppModel,
    hash: String,
    prev: String?,
    next: String?,
    /** Opened on its own: straight to the full page, with no card to go back up to. */
    full: Boolean,
    onStep: (Int) -> Unit,
    onPlay: (PlayRequest) -> Unit,
    onOpenTitle: (String) -> Unit,
    onClose: () -> Unit,
) {
    val torrent = model.torrent(hash) ?: return
    val info = torrent.info
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val glider = rememberGlider()
    val mainFocus = remember { FocusRequester() }
    val cardFocus = remember { FocusRequester() }
    var showInfo by remember { mutableStateOf(false) }
    var showRelated by remember { mutableStateOf<TmdbTitle?>(null) }
    var showVoices by remember { mutableStateOf(false) }
    // Focus goes back to the source button when its menu closes.
    val sourceFocus = remember { FocusRequester() }
    var voicesWereShown by remember { mutableStateOf(false) }
    LaunchedEffect(showVoices) {
        if (showVoices) voicesWereShown = true
        else if (voicesWereShown) {
            withFrameNanos { }
            withFrameNanos { }
            runCatching { sourceFocus.requestFocus() }
        }
    }
    // A card among its neighbours (nothing on it focused: Left and Right go to them), until Down
    // or OK dives in, and the page grows to the whole screen with Play focused.
    var inside by remember(hash) { mutableStateOf(full) }
    var heroHasFocus by remember { mutableStateOf(false) }
    // The card arrives as just its artwork; the words and buttons fade in over it after.
    val contentAlpha = remember(hash) { Animatable(if (full) 1f else 0f) }
    // Built only once the card has come to rest (or you dive in): building the whole page, its
    // rows and their pictures, and fetching what goes on it, while the cards slide made them judder.
    var settled by remember(hash) { mutableStateOf(full) }
    LaunchedEffect(hash) {
        if (contentAlpha.value < 1f) {
            delay(700)
            settled = true
            contentAlpha.animateTo(1f, tween(1400, easing = Glide))
        }
    }
    LaunchedEffect(inside) { if (inside) settled = true }
    val ready = settled || inside

    LaunchedEffect(hash, ready) { if (ready) model.loadDetails(hash) }
    LaunchedEffect(info.tmdbId, ready) { if (ready) model.loadExtras(info) }
    val extras = model.extras(info)

    val videos = model.orderedVideos(torrent)
    val seasons = remember(videos) { seasons(videos) }
    // One row through every season (Extras last); the tabs follow along and jump within it.
    val episodes = remember(videos, seasons) {
        if (seasons.size > 1) videos.sortedBy { seasonOf(it).let { s -> if (s == EXTRAS) Int.MAX_VALUE else s } } else videos
    }
    val upNextIndex = (model.upNext(torrent)?.source as? MediaSource.TorrentItem)?.fileIndex
    val start = episodes.indexOfFirst { it.id == upNextIndex }.coerceAtLeast(0)
    val row = rememberRowGlider(start)
    // The episodes (and where you are in them) can arrive after the page opens: once they have,
    // start the row at the one up next.
    var placed by remember(hash) { mutableStateOf(false) }
    val detailsReady = episodes.isNotEmpty() && hash !in model.loadingDetails
    LaunchedEffect(detailsReady, start) {
        if (placed || !detailsReady) return@LaunchedEffect
        placed = true
        row.scrollTo(start)
    }
    // Each season's episode names, pictures and overviews.
    val seasonNumbers = remember(videos) { videos.mapNotNull { Release.episodeNumber(it.path)?.season }.distinct().sorted() }
    LaunchedEffect(info.tmdbId, seasonNumbers, ready) {
        if (ready) seasonNumbers.forEach { model.loadSeason(info, it) }
    }
    var currentSeason by remember(hash) { mutableStateOf<Int?>(null) }
    val shownSeason = currentSeason ?: episodes.getOrNull(start)?.let(::seasonOf)?.takeIf { it in seasons } ?: seasons.firstOrNull()
    val action = model.mainAction(torrent)
    val loading = hash in model.loadingDetails
    // A lone film needs no row of one.
    val hasRow = videos.size > 1 || torrent.isShow || videos.isEmpty()

    LaunchedEffect(action != null, inside, ready) {
        // Diving in builds the page: give its buttons a frame to appear.
        withFrameNanos { }
        withFrameNanos { }
        runCatching { (if (inside) mainFocus else cardFocus).requestFocus() }
    }

    val heroHeight = LocalConfiguration.current.screenHeightDp.dp - 92.dp
    // Scrolled to the episodes, they sit this far down, under the centred title.
    val sectionTop = 96.dp
    val sectionTopPx = with(density) { sectionTop.toPx() }
    val travel = with(density) { (heroHeight - sectionTop).toPx() }
    val expandOver = with(density) { 150.dp.toPx() }
    val scrolled by remember { derivedStateOf { glider.offset } }
    // 0 on the artwork, 1 once the sections are up. A short page (a film, no episodes) gets there sooner.
    val progress by remember {
        derivedStateOf { (glider.offset / minOf(travel, glider.end).coerceAtLeast(1f)).coerceIn(0f, 1f) }
    }
    // 0 while a card among its neighbours; 1 once diving in has made it the whole screen.
    val dive by animateFloatAsState(if (inside) 1f else 0f, tween(460, easing = Glide), label = "dive")
    val expansion by remember { derivedStateOf { maxOf(dive, (glider.offset / expandOver).coerceIn(0f, 1f)) } }
    // Further down than that, the sections pass under the centred title, so it gets out of the way.
    val titleAlpha by remember {
        derivedStateOf {
            val fadeIn = ((progress - 0.6f) / 0.4f).coerceIn(0f, 1f)
            fadeIn * (1f - (scrolled - travel) / (sectionTopPx * 0.6f)).coerceIn(0f, 1f)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { e ->
                // Back closes the page on the first press, whatever is focused on it (left to
                // the system, a press could go astray on some TVs while focus was settling).
                if (e.key == Key.Back) {
                    if (e.type == KeyEventType.KeyUp) onClose()
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (!inside) {
                    when (e.key) {
                        Key.DirectionLeft -> onStep(-1)
                        Key.DirectionRight -> onStep(1)
                        Key.DirectionDown, Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> inside = true
                        Key.DirectionUp -> {}
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                } else if (e.key == Key.DirectionUp && heroHasFocus && !full) {
                    // Up from the buttons: back out to the card among its neighbours.
                    inside = false
                    true
                } else false
            }
            .focusRequester(cardFocus)
            .focusable()
    ) {
        prev?.let(model::torrent)?.let { Peek(it.info, -1) { expansion } }
        next?.let(model::torrent)?.let { Peek(it.info, 1) { expansion } }

        // The page itself, drawn as a card until it fills the screen.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = cardScale(expansion)
                    scaleX = s; scaleY = s
                    shape = RoundedCornerShape(CardCorner * (1f - expansion))
                    clip = true
                    // While a card, drawn once into a picture of its own that the slide just
                    // moves: redrawing its artwork, shading and words every frame was more than
                    // a TV's graphics chip could do in time, and the slides stuttered.
                    compositingStrategy = if (expansion < 1f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                }
                .background(AppColors.background)
        ) {
            // The artwork, sharp behind the top of the page…
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - progress; compositingStrategy = CompositingStrategy.ModulateAlpha }) {
                RemoteImage(info.backdropUrl ?: info.posterUrl, Modifier.matchParentSize(), placeholder = Color.Transparent)
                Box(Modifier.matchParentSize().artworkScrim(bottomFrom = 0.6f))
            }
            // …and softened behind the episodes: a small copy stretched (and blurred where the TV can).
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = progress; compositingStrategy = CompositingStrategy.ModulateAlpha }) {
                RemoteImage(
                    info.backdropUrl?.replace("/w1280/", "/w300/") ?: info.posterUrl,
                    Modifier.matchParentSize().then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(36.dp) else Modifier),
                    placeholder = Color.Transparent,
                )
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to Color(0x8C1C1F26), 1f to Color(0xD91C1F26))))
            }
            Text(
                info.title,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 30.dp, start = Gutter, end = Gutter)
                    .graphicsLayer { alpha = titleAlpha * contentAlpha.value; compositingStrategy = CompositingStrategy.ModulateAlpha },
            )

            if (ready) CompositionLocalProvider(LocalBringIntoViewSpec provides NoScroll) {
                GlidePage(
                    glider,
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = contentAlpha.value }
                        // Nothing on a card takes focus until you dive in.
                        .focusProperties { canFocus = inside; enter = { if (inside) FocusRequester.Default else FocusRequester.Cancel } }
                        .focusGroup(),
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(heroHeight)
                            .then(glider.section("hero"))
                            .focusProperties { enter = { mainFocus } }
                            .focusGroup()
                            .onFocusChanged { heroHasFocus = it.hasFocus; if (it.hasFocus) glider.glideTo("hero") }
                    ) {
                        Column(
                            Modifier.align(Alignment.BottomStart).padding(start = Gutter, bottom = 24.dp).widthIn(max = 500.dp)
                                .graphicsLayer { alpha = (1f - progress / 0.6f).coerceIn(0f, 1f); compositingStrategy = CompositingStrategy.ModulateAlpha },
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TitleArt(info.title, extras?.logo)
                            MetaLine(info, model.qualityBadges(torrent), extras)
                            action?.detail?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                            info.overview?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xCCFFFFFF), maxLines = 3,
                                    overflow = TextOverflow.Ellipsis)
                            }
                            // Left past the first button, or right past the last, goes to the neighbour.
                            // Inside the page, Left and Right stay among its buttons.
                            ButtonRow({}, Modifier.padding(top = 6.dp)) {
                                if (action != null) {
                                    PillButton(action.title, { onPlay(action.request) }, Modifier.focusRequester(mainFocus),
                                        primary = true, icon = Icons.Filled.PlayArrow)
                                }
                                // Where it plays from: TorrServer or the online catalog. Online-only titles have no choice.
                                if (!CatalogEntry.isCatalogHash(torrent.hash) && info.tmdbId != null && model.catalogClient != null) {
                                    val online = model.onlineFor(torrent)
                                    // One button whatever it says, so focus stays on it as it changes.
                                    val usesOnline = model.usesOnline(torrent)
                                    PillButton(
                                        if (online != null && usesOnline) "Online · ${online.label} ▾" else "Torrent ▾",
                                        { showVoices = true },
                                        Modifier.focusRequester(sourceFocus),
                                    )
                                }
                                CircleButton(
                                    Glyphs.More, "More about this title", { showInfo = true },
                                    if (action == null) Modifier.focusRequester(mainFocus) else Modifier,
                                )
                            }
                        }
                    }

                    if (hasRow) {
                        Column(
                            glider.section("episodes").onFocusChanged { if (it.hasFocus) glider.glideTo("episodes", sectionTopPx) },
                        ) {
                            when {
                                videos.isEmpty() -> Hint(
                                    when {
                                        CatalogEntry.isCatalogHash(torrent.hash) -> if (loading) "Getting the episodes from the catalog…" else "The catalog has no episodes for this voice."
                                        loading || model.files(torrent).isEmpty() -> "Getting the file list from peers…"
                                        else -> "No video files in this torrent."
                                    },
                                    Modifier.padding(start = Gutter, top = 8.dp),
                                )
                                seasons.size > 1 -> SeasonTabs(seasons, shownSeason) { s ->
                                    if (s == shownSeason) return@SeasonTabs
                                    currentSeason = s
                                    val first = episodes.indexOfFirst { seasonOf(it) == s }
                                    if (first >= 0) row.glideTo(first)
                                }
                                else -> Text(
                                    if (torrent.isShow) "Episodes" else "Videos",
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White,
                                    modifier = Modifier.padding(start = Gutter, top = 6.dp, bottom = 2.dp),
                                )
                            }
                            if (episodes.isNotEmpty()) {
                                EpisodeCards(model, torrent, episodes, row, upNextIndex, extras?.ageRating, onPlay,
                                    onFocusFile = { f -> if (seasons.size > 1) currentSeason = seasonOf(f) })
                            }
                            Box(Modifier.height(28.dp))
                        }
                    }

                    extras?.trailers?.takeIf { it.isNotEmpty() }?.let { trailers ->
                        Column(glider.section("trailers").onFocusChanged { if (it.hasFocus) glider.glideTo("trailers", sectionTopPx) }) {
                            Text("Trailers", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White,
                                modifier = Modifier.padding(start = Gutter, top = 6.dp))
                            GlideRow(
                                trailers, key = { it.key }, itemWidth = EpisodeWidth, spacing = 20.dp,
                                padding = PaddingValues(start = Gutter, end = Gutter + 10.dp, top = 12.dp, bottom = 28.dp),
                            ) { TrailerCard(it) { model.errorMessage = it } }
                        }
                    }

                    extras?.cast?.takeIf { it.isNotEmpty() }?.let { cast ->
                        Column(glider.section("cast").onFocusChanged { if (it.hasFocus) glider.glideTo("cast", sectionTopPx) }) {
                            Text("Cast & Crew", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White,
                                modifier = Modifier.padding(start = Gutter, top = 6.dp))
                            GlideRow(
                                cast, key = { it.name + it.character }, itemWidth = CastWidth, spacing = 22.dp,
                                padding = PaddingValues(start = Gutter, end = Gutter + 10.dp, top = 12.dp, bottom = 28.dp),
                            ) { CastCard(it) }
                        }
                    }

                    extras?.related?.takeIf { it.isNotEmpty() }?.let { related ->
                        Column(glider.section("related").onFocusChanged { if (it.hasFocus) glider.glideTo("related", sectionTopPx) }) {
                            Text("More Like This", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White,
                                modifier = Modifier.padding(start = Gutter, top = 6.dp))
                            GlideRow(
                                related, key = { (if (it.isSeries) "tv" else "movie") + it.id }, itemWidth = RelatedWidth, spacing = 20.dp,
                                padding = PaddingValues(start = Gutter, end = Gutter + 10.dp, top = 12.dp, bottom = 28.dp),
                            ) { t ->
                                val owned = model.torrentFor(t.id, t.isSeries)
                                RelatedCard(t, owned != null) { if (owned != null) onOpenTitle(owned.hash) else showRelated = t }
                            }
                        }
                    }

                    Column(
                        // The last section: all the way down, so Information and Languages below the card show in full.
                        glider.section("about").onFocusChanged { if (it.hasFocus) glider.glideToEnd() }
                            .padding(bottom = 60.dp),
                        verticalArrangement = Arrangement.spacedBy(28.dp),
                    ) {
                        Column {
                            Text("About", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White,
                                modifier = Modifier.padding(start = Gutter, top = 6.dp))
                            Box(Modifier.padding(start = Gutter, top = 12.dp)) {
                                AboutCard(info, extras, isShow = info.isSeries) { showInfo = true }
                            }
                        }
                        InfoColumns(model, torrent, extras)
                    }
                }
            }
        }
    }

    showRelated?.let { t ->
        RelatedSheet(model, t, onDismiss = { showRelated = null }, onAdded = { h -> showRelated = null; onOpenTitle(h) })
    }
    if (showVoices) SourceMenu(model, torrent) { showVoices = false }
    if (showInfo) InfoSheet(model, torrent, onDismiss = { showInfo = false }, onRemoved = { showInfo = false; onClose() })
}

private val CastWidth = 120.dp

/** A trailer: its YouTube still with a play mark, and its name. OK opens it in the YouTube app. */
@Composable
private fun TrailerCard(video: TmdbVideo, onError: (String) -> Unit) {
    val context = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.width(EpisodeWidth)) {
        ArtworkCard(
            onClick = {
                val watch = Intent(Intent.ACTION_VIEW, Uri.parse(video.watchUrl))
                runCatching { context.startActivity(watch) }
                    .recoverCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:${video.key}"))) }
                    .onFailure { onError("Couldn't open YouTube to play the trailer.") }
            },
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            onFocus = { focused = it },
        ) {
            Box(Modifier.fillMaxSize()) {
                RemoteImage(video.thumbnailUrl, Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color(0x99000000))))
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).size(18.dp))
            }
        }
        Text(
            video.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = Color.White,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(if (focused) Color(0x2EFFFFFF) else Color.Transparent).padding(horizontal = 10.dp, vertical = 7.dp),
        )
    }
}

/** Someone in it: their photo in a circle (lifting when focused), their name, and who they play. */
@Composable
private fun CastCard(person: CastMember) {
    Column(Modifier.width(CastWidth), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = {},
            modifier = Modifier.size(CastWidth),
            shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
            colors = ClickableSurfaceDefaults.colors(containerColor = Color(0x26FFFFFF), focusedContainerColor = Color(0x40FFFFFF)),
            border = ClickableSurfaceDefaults.border(
                focusedBorder = Border(BorderStroke(3.dp, Color.White), shape = CircleShape),
            ),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        ) {
            if (person.photoUrl != null) {
                RemoteImage(person.photoUrl, Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(person.name.split(' ').mapNotNull { it.firstOrNull()?.uppercase() }.take(2).joinToString(""),
                        fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color(0xCCFFFFFF))
                }
            }
        }
        Text(person.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
        person.character?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xB3FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A neighbouring title's card, peeking in at the edge while this page is a card too. */
@Composable
private fun Peek(info: TitleInfo, side: Int, expansion: () -> Float) {
    val gap = with(LocalDensity.current) { CardGap.toPx() }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val s = cardScale(expansion())
                scaleX = s; scaleY = s
                // Just past this card's edge; as it grows to the full screen, they slide off.
                translationX = side * (size.width * s + gap)
                shape = RoundedCornerShape(CardCorner)
                clip = true
                compositingStrategy = CompositingStrategy.Offscreen
            }
    ) {
        RemoteImage(info.cardBackdropUrl ?: info.posterUrl, Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Color(0x59000000)))
    }
}

/** The tab for videos without a season number (shorts, featurettes), after the seasons. */
private const val EXTRAS = -1

private fun seasonOf(file: TorrentFile): Int = Release.episodeNumber(file.path)?.season ?: EXTRAS

/** Tabs to split a release into: only with two or more seasons; anything unnumbered goes last under Extras. */
private fun seasons(videos: List<TorrentFile>): List<Int> {
    val numbered = videos.mapNotNull { Release.episodeNumber(it.path)?.season }.distinct().sorted()
    if (numbered.size < 2) return emptyList()
    return if (videos.any { Release.episodeNumber(it.path) == null }) numbered + EXTRAS else numbered
}

private fun seasonName(s: Int) = when (s) {
    EXTRAS -> "Extras"
    0 -> "Specials"
    else -> "Season $s"
}

/** Season tabs: moving onto one takes the row to its first episode, like the TV app. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SeasonTabs(seasons: List<Int>, selected: Int?, select: (Int) -> Unit) {
    // Coming down from above, land on the season being shown, not whichever tab is nearest.
    val selectedTab = remember { FocusRequester() }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = Gutter - 14.dp, vertical = 4.dp),
        modifier = Modifier.focusProperties { enter = { selectedTab } }.keepsSidewaysFocus(),
    ) {
        items(seasons) { s ->
            val on = s == selected
            Surface(
                onClick = { select(s) },
                modifier = (if (on) Modifier.focusRequester(selectedTab) else Modifier)
                    .onFocusChanged { if (it.isFocused) select(s) },
                shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(50)),
                colors = ClickableSurfaceDefaults.colors(
                    containerColor = if (on) Color(0x38FFFFFF) else Color.Transparent,
                    contentColor = if (on) Color.White else Color(0xCCFFFFFF),
                    focusedContainerColor = Color.White,
                    focusedContentColor = Color.Black,
                ),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            ) {
                Text(seasonName(s), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
            }
        }
    }
}

/** Every episode (or a release's videos) as one row of cards, opening at what's up next. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeCards(
    model: AppModel,
    torrent: Torrent,
    files: List<TorrentFile>,
    row: RowGlider,
    upNextIndex: Int?,
    ageRating: String?,
    onPlay: (PlayRequest) -> Unit,
    onFocusFile: (TorrentFile) -> Unit,
) {
    // An episode's length is known once it's been played; the others get the show's usual length.
    val usual = remember(files, model.continueWatching) {
        files.mapNotNull { f -> model.record(MediaSource.TorrentItem(torrent.hash, f.id))?.duration?.takeIf { it > 0 } }
            .sorted().let { it.getOrNull(it.size / 2) }
    }
    GlideRow(
        files, key = { it.id }, itemWidth = EpisodeWidth, spacing = 20.dp,
        padding = PaddingValues(start = Gutter, end = Gutter + 10.dp, top = 10.dp, bottom = 4.dp),
        state = row,
    ) { file ->
        val number = Release.episodeNumber(file.path)
        val tmdb = number?.let { model.tmdbEpisode(torrent.info, it.season, it.episode) }
        EpisodeCard(
            model, torrent, file, tmdb, ageRating,
            length = model.record(MediaSource.TorrentItem(torrent.hash, file.id))?.duration?.takeIf { it > 0 }
                ?: tmdb?.runtime?.let { it * 60.0 } ?: usual,
            isUpNext = file.id == upNextIndex,
            modifier = Modifier.onFocusChanged { if (it.hasFocus) onFocusFile(file) },
            onPlay = onPlay,
        )
    }
}

private val EpisodeWidth = 232.dp

/**
 * One episode, as in the TV app: its own picture (the show's, until TMDB has one) with its length
 * or where you are in it; under it "EPISODE 3", its name, a few lines about it and when it aired,
 * frosted while focused. OK plays it.
 */
@Composable
private fun EpisodeCard(
    model: AppModel,
    torrent: Torrent,
    file: TorrentFile,
    tmdb: TmdbEpisode?,
    ageRating: String?,
    /** Seconds, when known. */
    length: Double?,
    isUpNext: Boolean,
    modifier: Modifier,
    onPlay: (PlayRequest) -> Unit,
) {
    val state = model.watchState(MediaSource.TorrentItem(torrent.hash, file.id))
    val number = Release.episodeNumber(file.path)
    var focused by remember { mutableStateOf(false) }
    Column(modifier.width(EpisodeWidth)) {
        ArtworkCard(
            onClick = { onPlay(model.playRequest(torrent, file)) },
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            onFocus = { focused = it },
        ) {
            Box(Modifier.fillMaxSize()) {
                val still = tmdb?.stillUrl
                RemoteImage(still ?: torrent.info.cardBackdropUrl ?: torrent.info.posterUrl, Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(
                    Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color(0xB3000000))))
                // The show's own artwork for every episode: tell them apart by number.
                if (still == null) number?.let {
                    Text("${it.episode}", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color(0x66FFFFFF),
                        modifier = Modifier.align(Alignment.TopEnd).padding(end = 10.dp))
                }
                Row(
                    Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    when (state) {
                        is WatchState.InProgress -> {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(13.dp), tint = Color.White)
                            ProgressBar(state.record.fraction, Modifier.width(52.dp))
                            Text(Release.timeLeft(state.record.duration - state.record.position), fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                        // Watched: OK starts it over.
                        WatchState.Watched -> {
                            Icon(Glyphs.Replay, contentDescription = "Start over", modifier = Modifier.size(14.dp), tint = Color.White)
                            length?.let { Text(lengthText(it), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White) }
                        }
                        WatchState.Unwatched -> length?.let {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(13.dp), tint = Color.White)
                            Text(lengthText(it), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                    }
                }
            }
        }
        Column(
            Modifier
                .padding(top = 8.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (focused) Color(0x2EFFFFFF) else Color.Transparent)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            val fileName = file.name.substringBeforeLast('.').replace('.', ' ').replace('_', ' ')
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (number != null) {
                    Text("EPISODE ${number.episode}", fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp, color = Color(0x99FFFFFF))
                }
                if (isUpNext && state == WatchState.Unwatched) UpNextTag()
            }
            Text(
                tmdb?.name ?: if (number == null) fileName else "Episode ${number.episode}",
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
            )
            tmdb?.overview?.let {
                Text(it, fontSize = 12.sp, lineHeight = 16.sp, color = Color(0xA6FFFFFF), maxLines = 3,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
            val aired = tmdb?.airDate?.let(::longDate)
            if (aired != null || (tmdb != null && ageRating != null)) {
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    aired?.let { Text(it, fontSize = 11.sp, color = Color(0x99FFFFFF)) }
                    ageRating?.let { QualityBadge(it) }
                }
            }
        }
    }
}

/** 1340 s → "22m", 3720 s → "1h 2m". */
private fun lengthText(seconds: Double): String {
    val minutes = (seconds / 60).toInt().coerceAtLeast(1)
    return if (minutes < 60) "${minutes}m" else if (minutes % 60 == 0) "${minutes / 60}h" else "${minutes / 60}h ${minutes % 60}m"
}

@Composable
private fun UpNextTag() {
    Text("UP NEXT", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.Black,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xE6FFFFFF))
            .padding(horizontal = 6.dp, vertical = 1.dp))
}
