package dev.player.tv.phone

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.data.CastMember
import dev.player.tv.data.CatalogEntry
import dev.player.tv.label
import dev.player.tv.data.MediaSource
import dev.player.tv.data.Release
import dev.player.tv.data.Torrent
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.TmdbExtras
import dev.player.tv.data.TmdbTitle
import dev.player.tv.data.TmdbVideo
import dev.player.tv.data.WatchState
import dev.player.tv.data.isShow
import dev.player.tv.ReleaseFile
import dev.player.tv.releaseVideos
import dev.player.tv.releases
import dev.player.tv.titleMainAction
import dev.player.tv.titleUpNext
import dev.player.tv.qualityBadges
import dev.player.tv.ui.AppColors
import dev.player.tv.ui.MetaLine
import dev.player.tv.ui.QualityBadge
import dev.player.tv.ui.RemoteImage
import dev.player.tv.ui.TitleArt
import dev.player.tv.ui.countryName
import dev.player.tv.ui.languageName
import dev.player.tv.ui.longDate
import dev.player.tv.ui.runTime
import dev.player.tv.watchState
import kotlinx.coroutines.launch

/** The tab for videos without a season number (shorts, featurettes), after the seasons. */
private const val EXTRAS = -1

private fun seasonOf(file: ReleaseFile): Int = Release.episodeNumber(file.file.path)?.season ?: EXTRAS

private fun seasonName(s: Int) = when (s) {
    EXTRAS -> "Extras"
    0 -> "Specials"
    else -> "Season $s"
}

/** Wider than a phone: the page gets bigger artwork, wider cards and roomier margins. */
@Composable
private fun isWide() = LocalConfiguration.current.screenWidthDp >= 600

/**
 * One title, laid out like Apple's TV app (and the TV interface): the artwork with its logo,
 * the button to play or resume, the story, then one row through every episode with a season
 * picker, Bonus Content, trailers, cast, more like this, and the facts.
 */
@Composable
fun PhoneTitle(model: AppModel, hash: String, onBack: () -> Unit, onPlay: (PlayRequest) -> Unit, onOpen: (String) -> Unit = {}) {
    BackHandler(onBack = onBack)
    val torrent = model.torrent(hash)
    if (torrent == null) { onBack(); return }
    val info = torrent.info
    val wide = isWide()
    val gutter = if (wide) 32.dp else 18.dp

    val releases = model.releases(torrent)
    // A show's other releases (one per season or pack) are loaded too: their episodes join the row.
    LaunchedEffect(releases.map { it.hash }) { releases.forEach { model.loadDetails(it.hash) } }
    LaunchedEffect(info.tmdbId) { model.loadExtras(info) }
    val extras = model.extras(info)

    val videos = model.releaseVideos(torrent)
    val isShow = torrent.isShow
    // Numbered episodes go in one row; extras (shorts, featurettes) in a Bonus Content row of their own.
    val bonus = remember(videos, isShow) {
        if (isShow && videos.any { Release.episodeNumber(it.file.path) != null }) videos.filter { Release.episodeNumber(it.file.path) == null } else emptyList()
    }
    val episodes = remember(videos, bonus) { if (bonus.isEmpty()) videos else videos - bonus.toSet() }
    val seasons = remember(episodes) {
        episodes.mapNotNull { Release.episodeNumber(it.file.path)?.season }.distinct().sorted()
    }
    LaunchedEffect(info.tmdbId, videos) {
        videos.mapNotNull { Release.episodeNumber(it.file.path)?.season }.distinct().sorted().forEach { model.loadSeason(info, it) }
    }
    val action = model.titleMainAction(torrent)
    val upNextItem = (model.titleUpNext(torrent)?.source as? MediaSource.TorrentItem)
    val upNextId = upNextItem?.let { "${it.hash.lowercase()}:${it.fileIndex}" }
    val loading = releases.any { it.hash in model.loadingDetails }
    val hasList = videos.size > 1 || isShow

    // Where it plays from: TorrServer or the online catalog. Online-only titles have no choice.
    val source = if (!CatalogEntry.isCatalogHash(torrent.hash) && info.tmdbId != null && model.catalogClient != null) {
        val online = model.onlineFor(torrent)
        if (online != null && model.usesOnline(torrent)) "Online · ${online.label} ▾" else "Torrent ▾"
    } else null
    var choosingSource by remember(torrent.hash) { mutableStateOf(false) }
    if (choosingSource) PhoneSourceSheet(model, torrent) { choosingSource = false }

    var sheet by remember { mutableStateOf<TmdbTitle?>(null) }
    sheet?.let { t -> PhoneRelatedSheet(model, t, onDismiss = { sheet = null }, onAdded = { hash -> sheet = null; onOpen(hash) }) }

    LazyColumn(Modifier.fillMaxSize().navigationBarsPadding()) {
        item { Hero(model, torrent, extras, action?.let { it.label }, wide, gutter, onBack, onPlay = { action?.let { a -> onPlay(a.request) } }, loading = loading, hasAction = action != null, source = source, onSource = { choosingSource = true }) }

        if (hasList) {
            item {
                if (episodes.isNotEmpty()) {
                    EpisodeStrip(
                        model, torrent, if (isShow) "Episodes" else "Videos", episodes, seasons, upNextId, wide, gutter, onPlay,
                    )
                } else if (bonus.isEmpty()) {
                    Text(
                        if (loading) "Getting the file list from peers…" else "No video files found.",
                        color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp, modifier = Modifier.padding(horizontal = gutter, vertical = 16.dp),
                    )
                }
            }
            if (bonus.isNotEmpty()) item { EpisodeStrip(model, torrent, "Bonus Content", bonus, emptyList(), upNextId, wide, gutter, onPlay) }
        }

        extras?.trailers?.takeIf { it.isNotEmpty() }?.let { trailers ->
            item { Shelf("Trailers", gutter) { items(trailers, key = { it.key }) { TrailerCard(it, wide) { model.errorMessage = it } } } }
        }
        extras?.cast?.takeIf { it.isNotEmpty() }?.let { cast ->
            item { Shelf("Cast & Crew", gutter) { items(cast, key = { it.name + it.character }) { CastCard(it, wide) } } }
        }
        extras?.related?.takeIf { it.isNotEmpty() }?.let { related ->
            item {
                Shelf("More Like This", gutter) {
                    items(related, key = { (if (it.isSeries) "tv" else "movie") + it.id }) { t ->
                        val owned = model.torrentFor(t.id, t.isSeries)
                        RelatedCard(t, owned != null, wide) { if (owned != null) onOpen(owned.hash) else sheet = t }
                    }
                }
            }
        }
        item { Facts(model, torrent, extras, wide, gutter) }
        item { Spacer(Modifier.height(40.dp)) }
    }
}

/** Artwork with the logo, facts, Play and the story over it. */
@Composable
private fun Hero(
    model: AppModel,
    torrent: Torrent,
    extras: TmdbExtras?,
    label: String?,
    wide: Boolean,
    gutter: Dp,
    onBack: () -> Unit,
    onPlay: () -> Unit,
    loading: Boolean,
    hasAction: Boolean,
    source: String?,
    onSource: () -> Unit,
) {
    val info = torrent.info
    var more by remember(info.title) { mutableStateOf(false) }
    // The page leans toward the artwork's colour: a dark wash under the hero, fading to black.
    val tint = artworkTint(info.backdropUrl ?: info.posterUrl)
    val wash by androidx.compose.animation.animateColorAsState(
        tint?.let { androidx.compose.ui.graphics.lerp(Color.Black, it, 0.34f) } ?: Color.Black, androidx.compose.animation.core.tween(600), label = "wash")
    Column {
        val screen = LocalConfiguration.current
        // On a landscape tablet the artwork stops short of the whole screen, so the story shows under it.
        val heroHeight = minOf(screen.screenWidthDp / (if (wide) 16f / 8f else 16f / 11f), screen.screenHeightDp * 0.62f).dp
        Box(Modifier.fillMaxWidth().height(heroHeight)) {
            RemoteImage(info.backdropUrl ?: info.posterUrl, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to wash)))
            Box(
                Modifier.statusBarsPadding().padding(12.dp).size(42.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)).clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White) }
            Column(
                Modifier.align(Alignment.BottomStart).padding(horizontal = gutter),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TitleArt(info.title, extras?.logo, maxWidth = if (wide) 420.dp else 260.dp, maxHeight = if (wide) 110.dp else 84.dp)
                if (extras?.logo == null) {
                    Text(info.title, fontSize = if (wide) 36.sp else 28.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                // A phone's width has room for one genre; a tablet's for two.
                MetaLine(info, model.qualityBadges(torrent), if (wide) extras else extras?.copy(genres = extras.genres.take(1)))
            }
        }
        Column(Modifier.background(Brush.verticalGradient(0f to wash, 1f to Color.Black)).padding(horizontal = gutter).padding(top = 14.dp)) {
            if (hasAction) {
                Row(
                    Modifier.then(if (wide) Modifier.widthIn(max = 360.dp) else Modifier).fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp)).background(tint?.let { androidx.compose.ui.graphics.lerp(Color.White, it, 0.22f) } ?: Color.White).clickable(onClick = onPlay).padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(22.dp))
                    Text("  " + (label ?: "Play"), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(if (loading) "Getting the file list from peers…" else "No video files found.", color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp)
            }
            source?.let {
                Box(
                    Modifier.padding(top = 10.dp).then(if (wide) Modifier.widthIn(max = 360.dp) else Modifier).fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.14f)).clickable(onClick = onSource).padding(vertical = 12.dp, horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(it, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            info.overview?.takeIf { it.isNotBlank() }?.let {
                Column(Modifier.then(if (wide) Modifier.widthIn(max = 720.dp) else Modifier).padding(top = 16.dp).clickable { more = !more }) {
                    Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = Color.White.copy(alpha = 0.85f),
                        maxLines = if (more) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                    Text(if (more) "LESS" else "MORE", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(top = 4.dp))
                }
            }
            extras?.cast?.take(3)?.map { it.name }?.takeIf { it.isNotEmpty() }?.let {
                Text("Starring " + it.joinToString(", "), fontSize = 13.sp, color = Color.White.copy(alpha = 0.6f), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
}

/** A titled row of cards. */
@Composable
private fun Shelf(title: String, gutter: Dp, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(Modifier.padding(top = 26.dp)) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(horizontal = gutter))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(horizontal = gutter, vertical = 12.dp),
            content = content,
        )
    }
}

/**
 * Every episode in one row, scrolling through the seasons. With more than one, the heading is
 * a season picker: it follows the row and jumps within it.
 */
@Composable
private fun EpisodeStrip(
    model: AppModel,
    torrent: Torrent,
    heading: String,
    files: List<ReleaseFile>,
    seasons: List<Int>,
    upNextId: String?,
    wide: Boolean,
    gutter: Dp,
    onPlay: (PlayRequest) -> Unit,
) {
    val info = torrent.info
    val scope = rememberCoroutineScope()
    val first = remember(files, upNextId) { files.indexOfFirst { it.id == upNextId }.coerceAtLeast(0) }
    val state = rememberLazyListState()
    // Start at the one up next, once the files are in.
    var placed by remember(torrent.hash, heading) { mutableStateOf(false) }
    LaunchedEffect(files.isNotEmpty(), first) {
        if (placed || files.isEmpty()) return@LaunchedEffect
        placed = true
        state.scrollToItem(first)
    }
    val current by remember(files, seasons) {
        derivedStateOf { files.getOrNull(state.firstVisibleItemIndex)?.let(::seasonOf) }
    }
    Column(Modifier.padding(top = 26.dp)) {
        if (seasons.size > 1) {
            SeasonPicker(seasons, current ?: seasons.first(), Modifier.padding(horizontal = gutter)) { s ->
                val at = files.indexOfFirst { seasonOf(it) == s }
                if (at >= 0) scope.launch { state.animateScrollToItem(at) }
            }
        } else {
            Text(heading, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(horizontal = gutter))
        }
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(horizontal = gutter, vertical = 12.dp),
        ) {
            items(files, key = { it.id }) { file -> EpisodeCard(model, torrent, info, file, file.id == upNextId, wide, onPlay) }
        }
    }
}

/** "Season 1 ⇅": the heading, and a list of the seasons under it. */
@Composable
private fun SeasonPicker(seasons: List<Int>, selected: Int, modifier: Modifier, select: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = true }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(seasonName(selected), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Column(Modifier.padding(start = 6.dp)) {
                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(16.dp))
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(16.dp).padding(top = 0.dp))
            }
        }
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(16.dp), containerColor = Color(0xFF2C2C2E)) {
            seasons.forEach { s ->
                DropdownMenuItem(text = { Text(seasonName(s), fontSize = 17.sp) }, onClick = { open = false; select(s) })
            }
        }
    }
}

@Composable
private fun EpisodeCard(
    model: AppModel,
    torrent: Torrent,
    info: TitleInfo,
    file: ReleaseFile,
    isUpNext: Boolean,
    wide: Boolean,
    onPlay: (PlayRequest) -> Unit,
) {
    val number = Release.episodeNumber(file.file.path)
    val tmdb = number?.let { model.tmdbEpisode(info, it.season, it.episode) }
    val state = model.watchState(MediaSource.TorrentItem(file.torrent.hash, file.file.id))
    val width = if (wide) 300.dp else 240.dp
    Column(Modifier.width(width).clickable { onPlay(model.playRequest(file.torrent, file.file)) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1C1C1E))) {
            RemoteImage(tmdb?.stillUrl ?: info.backdropUrl ?: info.posterUrl, Modifier.fillMaxSize())
            if (state is WatchState.InProgress) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.25f))) {
                    Box(Modifier.fillMaxWidth(state.record.fraction.toFloat()).height(4.dp).background(Color.White))
                }
            }
            if (state is WatchState.Watched) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = "Watched", tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(20.dp))
            }
        }
        number?.let {
            Text("EPISODE ${it.episode}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(top = 8.dp))
        }
        val name = tmdb?.name ?: file.file.name.substringBeforeLast('.')
        Text(name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = if (number == null) 8.dp else 2.dp))
        if (tmdb != null) (tmdb.overview ?: "").let {
            Text(it, fontSize = 12.sp, lineHeight = 16.sp, color = Color.White.copy(alpha = 0.6f), minLines = 3, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        val sub = when {
            isUpNext && state !is WatchState.InProgress -> "Up next"
            state is WatchState.InProgress -> Release.timeLeft(state.record.duration - state.record.position)
            state is WatchState.Watched -> "Watched"
            else -> tmdb?.runtime?.let { "$it min" }
        }
        sub?.let { Text(it, fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(top = 4.dp)) }
    }
}

/** A trailer: its YouTube still with a play mark; a tap opens it in YouTube. */
@Composable
private fun TrailerCard(video: TmdbVideo, wide: Boolean, onError: (String) -> Unit) {
    val context = LocalContext.current
    Column(Modifier.width(if (wide) 300.dp else 240.dp).clickable {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(video.watchUrl))) }
            .onFailure { onError("Couldn't open YouTube to play the trailer.") }
    }) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1C1C1E))) {
            RemoteImage(video.thumbnailUrl, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color(0x99000000))))
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).size(20.dp))
        }
        Text(video.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun CastCard(person: CastMember, wide: Boolean) {
    val size = if (wide) 112.dp else 92.dp
    Column(Modifier.width(size), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size).clip(CircleShape).background(Color.White.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
            if (person.photoUrl != null) RemoteImage(person.photoUrl, Modifier.fillMaxSize())
            else Text(person.name.split(' ').mapNotNull { it.firstOrNull()?.uppercase() }.take(2).joinToString(""), fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.8f))
        }
        Text(person.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        person.character?.let { Text(it, fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
    }
}

/** A title TMDB suggests: one in the library opens on a tap, another offers to find it. */
@Composable
private fun RelatedCard(item: TmdbTitle, inLibrary: Boolean, wide: Boolean, onClick: () -> Unit) {
    Column(Modifier.width(if (wide) 260.dp else 210.dp).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1C1C1E))) {
            RemoteImage(item.backdropUrl ?: item.posterUrl, Modifier.fillMaxSize())
            if (inLibrary) {
                Text("IN LIBRARY", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.Black,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.9f)).padding(horizontal = 6.dp, vertical = 1.dp))
            }
        }
        Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(listOfNotNull(if (item.isSeries) "TV Show" else "Movie", item.year?.toString()).joinToString(" · "), fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f))
    }
}

/** Information and Languages: side by side on a tablet, one under the other on a phone. */
@Composable
private fun Facts(model: AppModel, torrent: Torrent, extras: TmdbExtras?, wide: Boolean, gutter: Dp) {
    val info = torrent.info
    val information = listOf(
        (if (info.isSeries) "Network" else "Studio") to extras?.studios?.joinToString(", ")?.ifEmpty { null },
        (if (info.isSeries) "Created By" else "Directed By") to extras?.creators?.joinToString(", ")?.ifEmpty { null },
        (if (info.isSeries) "First Aired" else "Released") to (info.releaseDate?.let(::longDate) ?: info.year?.toString()),
        "Run Time" to info.runtime?.let(::runTime),
        "Rated" to extras?.ageRating,
        "Region of Origin" to info.countries.mapNotNull(::countryName).joinToString(", ").ifEmpty { null },
    ).mapNotNull { (k, v) -> v?.let { k to it } }
    val found = model.languages(torrent.hash)
    val languages = listOf(
        "Original Audio" to info.originalLanguage?.let(::languageName),
        "Spoken" to extras?.spokenLanguages?.joinToString(", ")?.ifEmpty { null },
        "Audio" to found?.audio?.joinToString(", ")?.ifEmpty { null },
        "Subtitles" to found?.subtitles?.joinToString(", ")?.ifEmpty { null },
    ).mapNotNull { (k, v) -> v?.let { k to it } }
    if (information.isEmpty() && languages.isEmpty()) return
    val badges = model.qualityBadges(torrent)
    Column(Modifier.padding(horizontal = gutter).padding(top = 30.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                if (information.isNotEmpty()) FactColumn("Information", information, Modifier.weight(1f))
                if (languages.isNotEmpty()) FactColumn("Languages", languages, Modifier.weight(1f))
            }
        } else {
            if (information.isNotEmpty()) FactColumn("Information", information, Modifier.fillMaxWidth())
            if (languages.isNotEmpty()) FactColumn("Languages", languages, Modifier.fillMaxWidth())
        }
        if (badges.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { badges.forEach { QualityBadge(it) } }
    }
}

@Composable
private fun FactColumn(heading: String, facts: List<Pair<String, String>>, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(heading, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
        facts.chunked(2).forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                line.forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.6f))
                        Text(value, fontSize = 14.sp, color = Color.White)
                    }
                }
                if (line.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
