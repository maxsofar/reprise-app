package dev.player.tv.ui

import android.os.Build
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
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
import dev.player.tv.PlayRequest
import dev.player.tv.data.MediaSource
import dev.player.tv.data.Release
import dev.player.tv.data.Torrent
import dev.player.tv.data.TorrentFile
import dev.player.tv.data.WatchState
import dev.player.tv.data.cardBackdropUrl
import dev.player.tv.data.formatBytes
import dev.player.tv.data.isShow
import dev.player.tv.mainAction
import dev.player.tv.orderedVideos
import dev.player.tv.qualityBadges
import dev.player.tv.upNext
import dev.player.tv.watchState
import kotlinx.coroutines.launch

/**
 * A title's page, like the TV app's: the artwork full screen with the one button to press; below
 * it, season tabs over a row of episode cards on a softened copy of the artwork, with the title
 * centred above; then the release itself.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun TitleScreen(model: AppModel, hash: String, onPlay: (PlayRequest) -> Unit, onClose: () -> Unit) {
    val torrent = model.torrent(hash) ?: return
    val info = torrent.info
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val list = rememberLazyListState()
    val glider = rememberGlider(list)
    val mainFocus = remember { FocusRequester() }

    LaunchedEffect(hash) { model.loadDetails(hash) }

    val videos = model.orderedVideos(torrent)
    val seasons = seasons(videos)
    val upNextIndex = (model.upNext(torrent)?.source as? MediaSource.TorrentItem)?.fileIndex
    val upNextSeason = videos.firstOrNull { it.id == upNextIndex }?.let(::seasonOf)
    var season by remember(hash) { mutableStateOf<Int?>(null) }
    val shownSeason = season ?: upNextSeason?.takeIf { it in seasons } ?: seasons.firstOrNull()
    val shown = if (seasons.size > 1) videos.filter { seasonOf(it) == shownSeason } else videos
    val action = model.mainAction(torrent)
    val loading = hash in model.loadingDetails
    // A lone film needs no row of one.
    val hasRow = videos.size > 1 || torrent.isShow || videos.isEmpty()

    LaunchedEffect(action != null) {
        withFrameNanos { }
        runCatching { mainFocus.requestFocus() }
    }

    val heroHeight = LocalConfiguration.current.screenHeightDp.dp - 92.dp
    // Scrolled to the episodes, they sit this far down, under the centred title.
    val sectionTop = 96.dp
    val sectionTopPx = with(density) { sectionTop.toPx() }
    val travel = with(density) { (heroHeight - sectionTop).toPx() }
    val heroPx = with(density) { heroHeight.toPx() }
    // How far down the page is (exact through the hero and the section after it, which is all that matters).
    val scrolled by remember {
        derivedStateOf {
            list.firstVisibleItemScrollOffset + if (list.firstVisibleItemIndex > 0) heroPx else 0f
        }
    }
    // 0 on the artwork, 1 once the sections are up. A short page (a film, no episodes) gets there sooner.
    val progress by remember {
        derivedStateOf {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            val reach = if (last != null && last.index == info.totalItemsCount - 1) {
                scrolled + (last.offset + last.size + info.afterContentPadding - info.viewportEndOffset).coerceAtLeast(0)
            } else Float.MAX_VALUE
            (scrolled / minOf(travel, reach).coerceAtLeast(1f)).coerceIn(0f, 1f)
        }
    }
    // Further down than that, the sections pass under the centred title, so it gets out of the way.
    val titleAlpha by remember {
        derivedStateOf {
            val fadeIn = ((progress - 0.6f) / 0.4f).coerceIn(0f, 1f)
            fadeIn * (1f - (scrolled - travel) / (sectionTopPx * 0.6f)).coerceIn(0f, 1f)
        }
    }

    Box(Modifier.fillMaxSize().background(AppColors.background)) {
        // The artwork, sharp behind the top of the page…
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - progress }) {
            RemoteImage(info.backdropUrl ?: info.posterUrl, Modifier.matchParentSize(), placeholder = Color.Transparent)
            Box(Modifier.matchParentSize().artworkScrim(bottomFrom = 0.6f))
        }
        // …and softened behind the episodes: a small copy stretched (and blurred where the TV can).
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = progress }) {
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 30.dp, start = Gutter, end = Gutter)
                .graphicsLayer { alpha = titleAlpha },
        )

        CompositionLocalProvider(LocalBringIntoViewSpec provides NoScroll) {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 0.dp),
            ) {
                item(key = "hero") {
                    Box(
                        Modifier.fillMaxWidth().height(heroHeight)
                            .focusProperties { enter = { mainFocus } }
                            .focusGroup()
                            .onFocusChanged { if (it.hasFocus) glider.glideTo(0) }
                    ) {
                        Column(
                            Modifier.align(Alignment.BottomStart).padding(start = Gutter, bottom = 24.dp).widthIn(max = 500.dp)
                                .graphicsLayer { alpha = (1f - progress / 0.6f).coerceIn(0f, 1f) },
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(info.title, fontSize = 38.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            MetaLine(info, model.qualityBadges(torrent))
                            action?.detail?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                            info.overview?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xCCFFFFFF), maxLines = 3,
                                    overflow = TextOverflow.Ellipsis)
                            }
                            Row(
                                Modifier.padding(top = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (action != null) {
                                    PillButton(action.title, { onPlay(action.request) }, Modifier.focusRequester(mainFocus),
                                        primary = true, icon = Icons.Filled.PlayArrow)
                                }
                                CircleButton(
                                    Icons.Filled.Info, "About this release",
                                    { glider.glideTo(list.layoutInfo.totalItemsCount - 1, sectionTopPx) },
                                    if (action == null) Modifier.focusRequester(mainFocus) else Modifier,
                                )
                            }
                        }
                    }
                }

                if (hasRow) {
                    item(key = "episodes") {
                        Column(
                            Modifier.onFocusChanged { if (it.hasFocus) glider.glideTo(1, sectionTopPx) },
                        ) {
                            when {
                                videos.isEmpty() -> Hint(
                                    if (loading || model.files(torrent).isEmpty()) "Getting the file list from peers…" else "No video files in this torrent.",
                                    Modifier.padding(start = Gutter, top = 8.dp),
                                )
                                seasons.size > 1 -> SeasonTabs(seasons, shownSeason) { season = it }
                                else -> Text(
                                    if (torrent.isShow) "Episodes" else "Videos",
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(start = Gutter, top = 6.dp, bottom = 2.dp),
                                )
                            }
                            if (shown.isNotEmpty()) {
                                // A fresh row per season, starting at what's up next.
                                key(shownSeason) { EpisodeCards(model, torrent, shown, upNextIndex, onPlay) }
                            }
                        }
                    }
                }

                item(key = "release") {
                    // The page ends here: it comes up from the bottom edge, never past it.
                    Box(Modifier.onFocusChanged { f ->
                        if (f.hasFocus) glider.glideTo(list.layoutInfo.totalItemsCount - 1, sectionTopPx)
                    }) {
                        ReleaseFooter(model, torrent, onRemoved = onClose)
                    }
                }
            }
        }
    }
}

/** The tab for videos without a season number (shorts, featurettes), after the seasons. */
private const val EXTRAS = -1

private fun seasonOf(file: TorrentFile): Int = Release.episodeNumber(file.name)?.season ?: EXTRAS

/** Tabs to split a release into: only with two or more seasons; anything unnumbered goes last under Extras. */
private fun seasons(videos: List<TorrentFile>): List<Int> {
    val numbered = videos.mapNotNull { Release.episodeNumber(it.name)?.season }.distinct().sorted()
    if (numbered.size < 2) return emptyList()
    return if (videos.any { Release.episodeNumber(it.name) == null }) numbered + EXTRAS else numbered
}

private fun seasonName(s: Int) = when (s) {
    EXTRAS -> "Extras"
    0 -> "Specials"
    else -> "Season $s"
}

/** Season tabs: moving onto one shows its episodes, like the TV app. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SeasonTabs(seasons: List<Int>, selected: Int?, select: (Int) -> Unit) {
    // Coming down from above, land on the season being shown, not whichever tab is nearest.
    val selectedTab = remember { FocusRequester() }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = Gutter - 14.dp, vertical = 4.dp),
        modifier = Modifier.focusProperties { enter = { selectedTab } },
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

/** A season's episodes (or a release's videos) as a row of cards, starting at what's up next. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeCards(
    model: AppModel,
    torrent: Torrent,
    files: List<TorrentFile>,
    upNextIndex: Int?,
    onPlay: (PlayRequest) -> Unit,
) {
    val start = files.indexOfFirst { it.id == upNextIndex }.coerceAtLeast(0)
    val row = rememberLazyListState(initialFirstVisibleItemIndex = start)
    val first = remember { FocusRequester() }
    val lead = with(LocalDensity.current) { Gutter.toPx() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides CalmScroll(lead)) {
        LazyRow(
            state = row,
            modifier = Modifier.focusRestorer(first),
            contentPadding = PaddingValues(start = Gutter, end = Gutter, top = 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(files, key = { _, f -> f.id }) { i, file ->
                EpisodeCard(
                    model, torrent, file,
                    isUpNext = file.id == upNextIndex,
                    modifier = if (i == start) Modifier.focusRequester(first) else Modifier,
                    onPlay = onPlay,
                )
            }
        }
    }
}

/**
 * One episode: the show's artwork with the episode number and where you are in it; under it, its
 * name and file, frosted while focused. OK plays it.
 */
@Composable
private fun EpisodeCard(
    model: AppModel,
    torrent: Torrent,
    file: TorrentFile,
    isUpNext: Boolean,
    modifier: Modifier,
    onPlay: (PlayRequest) -> Unit,
) {
    val state = model.watchState(MediaSource.TorrentItem(torrent.hash, file.id))
    val number = Release.episodeNumber(file.name)
    var focused by remember { mutableStateOf(false) }
    Column(modifier.width(216.dp)) {
        ArtworkCard(
            onClick = { onPlay(model.playRequest(torrent, file)) },
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            onFocus = { focused = it },
        ) {
            Box(Modifier.fillMaxSize()) {
                RemoteImage(torrent.info.cardBackdropUrl ?: torrent.info.posterUrl, Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(
                    Brush.verticalGradient(0f to Color(0x40000000), 0.5f to Color(0x26000000), 1f to Color(0xCC000000))))
                number?.let {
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
                                fontWeight = FontWeight.SemiBold)
                        }
                        WatchState.Watched -> {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = Color.White)
                            Text("Watched", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                        WatchState.Unwatched -> Text(formatBytes(file.length), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            color = Color(0xD9FFFFFF))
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
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when {
                        number != null -> "EPISODE ${number.episode}"
                        torrent.isShow -> "EXTRA"
                        else -> "VIDEO"
                    },
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp, color = Color(0xB3FFFFFF),
                )
                if (isUpNext && state == WatchState.Unwatched) UpNextTag()
            }
            Text(
                number?.let { "Episode ${it.episode}" } ?: file.name.substringBeforeLast('.').replace('.', ' ').replace('_', ' '),
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(file.name, style = MaterialTheme.typography.bodySmall, color = Color(0x99FFFFFF), maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun UpNextTag() {
    Text("UP NEXT", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.Black,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xE6FFFFFF))
            .padding(horizontal = 6.dp, vertical = 1.dp))
}

/** The release itself: name, size, every file, and removing it from the server. */
@Composable
private fun ReleaseFooter(model: AppModel, torrent: Torrent, onRemoved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var showAll by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    val files = model.files(torrent)

    Column(Modifier.padding(start = Gutter, end = Gutter, top = 30.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("About This Release", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(torrent.title, style = MaterialTheme.typography.bodyMedium, color = Color(0xE6FFFFFF))
        Text(
            listOfNotNull(
                torrent.torrentSize?.takeIf { it > 0 }?.let(::formatBytes),
                files.size.takeIf { it > 0 }?.let { if (it == 1) "1 file" else "$it files" },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 8.dp)) {
            PillButton(if (showAll) "Hide Files" else "Show All Files", { showAll = !showAll })
            // Two presses to remove: the first asks, moving away cancels.
            PillButton(
                if (confirming) "Press Again to Remove" else "Remove from TorrServer",
                {
                    if (confirming) scope.launch { model.remove(torrent); onRemoved() } else confirming = true
                },
                Modifier.onFocusChanged { if (!it.isFocused) confirming = false },
            )
        }
        if (showAll) {
            files.forEach { f ->
                Row(Modifier.fillMaxWidth()) {
                    Text(f.path, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    Text(formatBytes(f.length), style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText,
                        modifier = Modifier.padding(start = 16.dp))
                }
            }
        }
    }
}
