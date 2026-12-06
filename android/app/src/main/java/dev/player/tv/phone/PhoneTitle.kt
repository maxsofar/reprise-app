package dev.player.tv.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.data.MediaSource
import dev.player.tv.data.Release
import dev.player.tv.data.TorrentFile
import dev.player.tv.data.WatchState
import dev.player.tv.mainAction
import dev.player.tv.orderedVideos
import dev.player.tv.qualityBadges
import dev.player.tv.ui.AppColors
import dev.player.tv.ui.RemoteImage
import dev.player.tv.watchState

/** The tab for videos without a season number (shorts, featurettes), after the seasons. */
private const val EXTRAS = -1

private fun seasonOf(file: TorrentFile): Int = Release.episodeNumber(file.path)?.season ?: EXTRAS

private fun seasonName(s: Int) = when (s) {
    EXTRAS -> "Extras"
    0 -> "Specials"
    else -> "Season $s"
}

/** One title: its artwork, the button to play or resume, the story, and every episode. */
@Composable
fun PhoneTitle(model: AppModel, hash: String, onBack: () -> Unit, onPlay: (PlayRequest) -> Unit) {
    BackHandler(onBack = onBack)
    val torrent = model.torrent(hash)
    if (torrent == null) { onBack(); return }
    val info = torrent.info

    LaunchedEffect(hash) { model.loadDetails(hash) }
    LaunchedEffect(info.tmdbId) { model.loadExtras(info) }
    val extras = model.extras(info)

    val videos = model.orderedVideos(torrent)
    val seasons = remember(videos) {
        val numbered = videos.mapNotNull { Release.episodeNumber(it.path)?.season }.distinct().sorted()
        if (numbered.size < 2) emptyList()
        else if (videos.any { Release.episodeNumber(it.path) == null }) numbered + EXTRAS else numbered
    }
    LaunchedEffect(info.tmdbId, videos) {
        videos.mapNotNull { Release.episodeNumber(it.path)?.season }.distinct().sorted().forEach { model.loadSeason(info, it) }
    }
    val action = model.mainAction(torrent)
    val upNextIndex = (action?.request?.source as? MediaSource.TorrentItem)?.fileIndex
    var chosen by remember(hash) { mutableStateOf<Int?>(null) }
    val season = chosen ?: videos.firstOrNull { it.id == upNextIndex }?.let(::seasonOf)?.takeIf { it in seasons } ?: seasons.firstOrNull()
    val shown = if (season == null) videos else videos.filter { seasonOf(it) == season }
    val hasList = videos.size > 1 || torrent.isShowLike()
    val loading = hash in model.loadingDetails

    LazyColumn(Modifier.fillMaxSize().navigationBarsPadding()) {
        item {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f)) {
                RemoteImage(info.backdropUrl ?: info.posterUrl, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to AppColors.background)))
                Box(
                    Modifier.statusBarsPadding().padding(12.dp).size(42.dp).clip(RoundedCornerShape(21.dp))
                        .background(Color.Black.copy(alpha = 0.45f)).clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White) }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 18.dp)) {
                Text(info.title, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                val meta = listOfNotNull(
                    if (info.isSeries) "Series" else "Movie",
                    extras?.genres?.take(2)?.joinToString(", ")?.takeIf { it.isNotEmpty() },
                    info.year?.toString(),
                    extras?.ageRating,
                ) + model.qualityBadges(torrent)
                Text(meta.joinToString(" · "), fontSize = 14.sp, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(16.dp))
                if (action != null) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White)
                            .clickable { onPlay(action.request) }.padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(22.dp))
                        Text("  " + action.label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    Text(if (loading) "Getting the file list from peers…" else "No video files found.", color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp)
                }
                info.overview?.takeIf { it.isNotBlank() }?.let {
                    Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = Color.White.copy(alpha = 0.85f), modifier = Modifier.padding(top = 16.dp))
                }
                if (seasons.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 20.dp)) {
                        items(seasons) { s ->
                            val on = s == season
                            Box(
                                Modifier.clip(RoundedCornerShape(18.dp)).background(if (on) Color.White else Color.White.copy(alpha = 0.12f))
                                    .clickable { chosen = s }.padding(horizontal = 16.dp, vertical = 8.dp),
                            ) { Text(seasonName(s), fontSize = 14.sp, color = if (on) Color.Black else Color.White) }
                        }
                    }
                }
                if (hasList && shown.isNotEmpty()) Text("Episodes", fontSize = 20.sp, color = Color.White, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp))
            }
        }
        if (hasList) items(shown, key = { it.id }) { file -> Episode(model, hash, info, file, file.id == upNextIndex, onPlay) }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

private fun dev.player.tv.data.Torrent.isShowLike() = info.isSeries

@Composable
private fun Episode(
    model: AppModel,
    hash: String,
    info: dev.player.tv.data.TitleInfo,
    file: TorrentFile,
    isUpNext: Boolean,
    onPlay: (PlayRequest) -> Unit,
) {
    val torrent = model.torrent(hash) ?: return
    val number = Release.episodeNumber(file.path)
    val tmdb = number?.let { model.tmdbEpisode(info, it.season, it.episode) }
    val state = model.watchState(MediaSource.TorrentItem(hash, file.id))
    Row(
        Modifier.fillMaxWidth().clickable { onPlay(model.playRequest(torrent, file)) }.padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(140.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(AppColors.field)) {
            RemoteImage(tmdb?.stillUrl ?: info.backdropUrl ?: info.posterUrl, Modifier.fillMaxSize())
            if (state is WatchState.InProgress) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.25f))) {
                    Box(Modifier.fillMaxWidth(state.record.fraction.toFloat()).height(4.dp).background(Color.White))
                }
            }
        }
        Column(Modifier.weight(1f)) {
            val label = number?.let { "E${it.episode}" }
            val name = tmdb?.name ?: file.name.substringBeforeLast('.')
            Text(listOfNotNull(label, name).joinToString(" · "), fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val sub = when {
                isUpNext && state !is WatchState.InProgress -> "Up next"
                state is WatchState.InProgress -> Release.timeLeft(state.record.duration - state.record.position)
                state is WatchState.Watched -> "Watched"
                else -> tmdb?.runtime?.let { "$it min" }
            }
            sub?.let { Text(it, fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(top = 2.dp)) }
            tmdb?.overview?.takeIf { it.isNotBlank() }?.let {
                Text(it, fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (state is WatchState.Watched) Icon(Icons.Rounded.CheckCircle, contentDescription = "Watched", tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(20.dp))
    }
}
