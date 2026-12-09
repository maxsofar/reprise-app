package dev.player.tv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import dev.player.tv.carousel
import dev.player.tv.releases
import dev.player.tv.qualityBadges
import dev.player.tv.titleMainAction
import dev.player.tv.titleUpNext
import dev.player.tv.data.heroBackdropUrl
import dev.player.tv.data.isShow
import dev.player.tv.ui.MetaLine
import dev.player.tv.ui.TitleArt
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.titles
import dev.player.tv.data.MediaSource
import dev.player.tv.PlayRequest
import dev.player.tv.data.Torrent
import dev.player.tv.data.UpNextItem
import dev.player.tv.ui.AppColors
import dev.player.tv.ui.RemoteImage
import kotlinx.coroutines.launch

/** What the home's hero carousel turns through: the carousel, one slide per show however many releases it has. */
private fun AppModel.heroSlides(): List<Torrent> =
    carousel.distinctBy { t -> t.info.tmdbId?.takeIf { t.isShow }?.let { "tv$it" } ?: t.hash }

/**
 * The phone's and tablet's home, like the TV's and Apple's: the titles in a swipeable hero (turning
 * by itself every ten seconds), then Continue Watching and shelves of posters.
 */
@Composable
fun PhoneLibrary(model: AppModel, onPlay: (PlayRequest) -> Unit, onOpen: (String) -> Unit, onSettings: (() -> Unit)?) {
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val gutter = if (wide) 32.dp else 16.dp
    val slides = model.heroSlides()

    LazyColumn(Modifier.fillMaxSize()) {
        if (slides.isNotEmpty()) {
            item {
                Box {
                    Hero(model, slides, wide, gutter, onOpen, onPlay)
                    TopButtons(model, onSettings, Modifier.align(Alignment.TopEnd))
                }
            }
        } else {
            item { TopButtons(model, onSettings); Spacer(Modifier.height(8.dp)) }
        }

        val upNext = model.upNext
        if (upNext.isNotEmpty()) {
            item {
                Shelf("Continue Watching", gutter) {
                    items(upNext, key = { it.group }) { item -> UpNextCard(model, item, wide) { onPlay(model.playRequest(item)) } }
                }
            }
        }
        if (model.torrents.isEmpty()) {
            item {
                Text(
                    model.errorMessage ?: if (model.hasLoaded) "Nothing in your library yet." else "Loading…",
                    color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp, modifier = Modifier.padding(horizontal = gutter, vertical = 8.dp),
                )
            }
        }
        val titles = model.titles
        item { Posters("Recently Added", titles.take(20), wide, gutter, onOpen) }
        item { Posters("Shows", titles.filter { it.isShow }, wide, gutter, onOpen) }
        item { Posters("Movies", titles.filterNot { it.isShow }, wide, gutter, onOpen) }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

/** Refresh and settings, in the page's top corner (they scroll away with the hero). */
@Composable
internal fun TopButtons(model: AppModel, onSettings: (() -> Unit)?, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    Row(modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.End) {
        RoundButton(Icons.Rounded.Refresh, "Refresh", alpha = if (model.isRefreshing) 0.4f else 0.95f) { scope.launch { model.syncNow(); model.refresh() } }
        if (onSettings != null) RoundButton(Icons.Rounded.Settings, "Settings", onClick = onSettings)
    }
}

@Composable
private fun RoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, alpha: Float = 0.95f, onClick: () -> Unit) {
    Box(
        Modifier.padding(horizontal = 4.dp).size(42.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = label, tint = Color.White.copy(alpha = alpha)) }
}

@Composable
private fun Hero(
    model: AppModel,
    slides: List<Torrent>,
    wide: Boolean,
    gutter: Dp,
    onOpen: (String) -> Unit,
    onPlay: (PlayRequest) -> Unit,
) {
    val screen = LocalConfiguration.current
    val height = minOf(screen.screenWidthDp / (if (wide) 1.9f else 0.78f), screen.screenHeightDp * (if (wide) 0.62f else 0.68f)).dp
    // Endless: a huge page count wrapped around the slides, starting in the middle, so swiping
    // past the last goes to the first (and back from the first to the last).
    val loopPages = 10_000
    val pager = rememberPagerState(initialPage = loopPages / 2 - (loopPages / 2) % maxOf(1, slides.size)) { if (slides.size < 2) slides.size else loopPages }
    val current = if (slides.isEmpty()) 0 else pager.currentPage % slides.size
    // Turns by itself every ten seconds; a swipe restarts the wait.
    // Keyed on the settled page: currentPage flips halfway through the animation, which would cancel it and leave two slides half in view.
    LaunchedEffect(pager.settledPage, slides.size) {
        if (slides.size < 2) return@LaunchedEffect
        delay(10_000)
        if (!pager.isScrollInProgress) pager.animateScrollToPage(pager.settledPage + 1)
    }
    Box(Modifier.fillMaxWidth().height(height)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { it }) { page ->
            Slide(model, slides[page % slides.size], page == pager.currentPage, wide, gutter, onOpen, onPlay)
        }
        if (slides.size > 1) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(slides.size) { n ->
                    Box(Modifier.size(6.dp).clip(CircleShape).background(Color.White.copy(alpha = if (n == current) 1f else 0.4f)))
                }
            }
        }
    }
}

/** One title in the hero: its artwork, then logo, facts, the story and the button over it. */
@Composable
private fun Slide(model: AppModel, torrent: Torrent, current: Boolean, wide: Boolean, gutter: Dp, onOpen: (String) -> Unit, onPlay: (PlayRequest) -> Unit) {
    val info = torrent.info
    LaunchedEffect(info.tmdbId) { model.loadExtras(info) }
    // The slide on screen gets its file list, so its button can say Play or Resume.
    LaunchedEffect(torrent.hash, current) { if (current) model.releases(torrent).forEach { model.loadDetails(it.hash) } }
    val extras = model.extras(info)
    val action = model.titleMainAction(torrent)
    val watching = model.titleUpNext(torrent) != null
    Box(Modifier.fillMaxSize().clickable { onOpen(torrent.hash) }) {
        RemoteImage(info.heroBackdropUrl ?: info.backdropUrl ?: info.posterUrl, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color.Black)))
        Column(
            Modifier.align(Alignment.BottomStart).padding(start = gutter, end = gutter, bottom = 30.dp).then(if (wide) Modifier.widthIn(max = 520.dp) else Modifier),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                (if (watching) "Continue Watching" else "Just Added").uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.75f),
                letterSpacing = 0.8.sp,
            )
            TitleArt(info.title, extras?.logo, maxWidth = if (wide) 380.dp else 250.dp, maxHeight = if (wide) 96.dp else 78.dp)
            if (extras?.logo == null) Text(info.title, fontSize = if (wide) 34.sp else 28.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            MetaLine(info, model.qualityBadges(torrent), if (wide) extras else extras?.copy(genres = extras.genres.take(1)))
            action?.detail?.let { Text(it, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White) }
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (action != null) {
                    Row(
                        Modifier.then(if (wide) Modifier.width(260.dp) else Modifier.weight(1f)).clip(RoundedCornerShape(12.dp)).background(Color.White)
                            .clickable { onPlay(action.request) }.padding(vertical = 13.dp),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(22.dp))
                        Text("  " + action.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.Black)
                    }
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.22f)).clickable { onOpen(torrent.hash) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Info, contentDescription = "Details", tint = Color.White) }
                } else {
                    Box(
                        Modifier.then(if (wide) Modifier.width(260.dp) else Modifier.fillMaxWidth()).clip(RoundedCornerShape(12.dp)).background(Color.White)
                            .clickable { onOpen(torrent.hash) }.padding(vertical = 13.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("Open", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.Black) }
                }
            }
        }
    }
}

@Composable
private fun Shelf(title: String, gutter: Dp, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(Modifier.padding(top = 22.dp)) {
        SectionTitle(title, Modifier.padding(horizontal = gutter))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = gutter), content = content)
    }
}

@Composable
private fun Posters(title: String, titles: List<Torrent>, wide: Boolean, gutter: Dp, onOpen: (String) -> Unit) {
    if (titles.isEmpty()) return
    Shelf(title, gutter) { items(titles, key = { it.hash }) { t -> Poster(t, Modifier.width(if (wide) 150.dp else 118.dp)) { onOpen(t.hash) } } }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = modifier.padding(bottom = 10.dp))
}

@Composable
internal fun Poster(torrent: Torrent, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(onClick = onClick)) {
        RemoteImage(
            url = torrent.info.posterUrl ?: torrent.poster,
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)),
        )
        Text(
            torrent.info.title, fontSize = 13.sp, color = Color.White, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun UpNextCard(model: AppModel, item: UpNextItem, wide: Boolean, onClick: () -> Unit) {
    val torrent = (item.source as? MediaSource.TorrentItem)?.let { model.torrent(it.hash) }
    val record = item.record
    val info = torrent?.info ?: model.titleInfo(record)
    LaunchedEffect(item) { model.loadCardFiles(item) }
    val title = info?.title ?: record.collectionTitle ?: record.title
    val fraction = if (item.isNextEpisode || record.duration <= 0) 0f else (record.position / record.duration).toFloat().coerceIn(0f, 1f)
    Column(Modifier.width(if (wide) 300.dp else 240.dp).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1C1C1E))) {
            RemoteImage(url = model.continueArt(item), modifier = Modifier.fillMaxSize())
            if (fraction > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.25f))) {
                    Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(Color.White))
                }
            }
        }
        Text(title, fontSize = 14.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(
            model.cardLine(item).takeIf { item.isNextEpisode || it.isNotEmpty() } ?: record.title,
            fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
