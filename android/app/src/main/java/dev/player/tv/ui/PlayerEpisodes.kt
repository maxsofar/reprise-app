package dev.player.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.data.Release
import dev.player.tv.data.TorrentFile

/** A show's episodes over the video: season tabs, then a row of episodes; OK plays one. */
@Composable
fun PlayerEpisodes(model: AppModel, hash: String, currentFileId: Int, onPick: (TorrentFile) -> Unit) {
    val torrent = model.torrent(hash)
    LaunchedEffect(hash) { if (model.details[hash] == null) model.loadDetails(hash) }
    val files = torrent?.let { model.files(it) }.orEmpty().filter { it.isVideo }
    val numbered = files.mapNotNull { f -> Release.episodeNumber(f.path)?.let { f to it } }
    val seasons = numbered.map { it.second.season }.distinct().sorted()
    val current = numbered.firstOrNull { it.first.id == currentFileId }?.second
    var season by remember(seasons.isEmpty()) { mutableIntStateOf(current?.season ?: seasons.firstOrNull() ?: 1) }
    val episodes = numbered.filter { it.second.season == season }.sortedBy { it.second.episode }
    val info = torrent?.info

    LaunchedEffect(info?.tmdbId, season) { if (info != null) model.loadSeason(info, season) }

    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    val start = episodes.indexOfFirst { it.first.id == currentFileId }.coerceAtLeast(0)
    var focusedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(episodes.size, season) {
        if (episodes.isEmpty()) return@LaunchedEffect
        list.scrollToItem(start)
        withFrameNanos { }
        if (!focusedOnce) { runCatching { focus.requestFocus() }; focusedOnce = true }
    }

    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.35f to Color(0xB3000000), 1f to Color(0xF2000000))),
        contentAlignment = Alignment.BottomStart,
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(info?.title ?: "Episodes", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White,
                modifier = Modifier.padding(start = 58.dp))
            if (seasons.size > 1) {
                LazyRow(Modifier.keepsSidewaysFocus(), contentPadding = PaddingValues(horizontal = 58.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(seasons) { _, s ->
                        PillButton("Season $s", { season = s }, primary = s == season)
                    }
                }
            }
            if (episodes.isEmpty()) {
                Text(if (torrent == null || model.details[hash] == null) "Loading episodes…" else "No episodes",
                    color = Color(0xB3FFFFFF), modifier = Modifier.padding(start = 58.dp))
            } else {
                LazyRow(Modifier.keepsSidewaysFocus(), state = list, contentPadding = PaddingValues(horizontal = 58.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    itemsIndexed(episodes, key = { _, e -> e.first.id }) { i, (file, number) ->
                        val ep = info?.let { model.tmdbEpisode(it, number.season, number.episode) }
                        Column(Modifier.width(232.dp)) {
                            ArtworkCard(
                                onClick = { onPick(file) },
                                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).then(if (i == start) Modifier.focusRequester(focus) else Modifier),
                            ) {
                                Box(Modifier.fillMaxSize()) {
                                    RemoteImage(ep?.stillUrl ?: info?.backdropUrl, Modifier.matchParentSize())
                                    if (file.id == currentFileId) {
                                        Text("PLAYING", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.Black,
                                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(50))
                                                .background(Color(0xE6FFFFFF)).padding(horizontal = 6.dp, vertical = 1.dp))
                                    }
                                }
                            }
                            Text("EPISODE ${number.episode}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0x99FFFFFF),
                                modifier = Modifier.padding(top = 8.dp))
                            Text(ep?.name ?: "Episode ${number.episode}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
