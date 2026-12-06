package dev.player.tv.phone

import android.widget.Toast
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.titles
import dev.player.tv.data.MediaSource
import dev.player.tv.PlayRequest
import dev.player.tv.data.Torrent
import dev.player.tv.data.UpNextItem
import dev.player.tv.ui.AppColors
import dev.player.tv.ui.RemoteImage
import kotlinx.coroutines.launch

/** The phone's home: Continue Watching on top, then every title as a poster. */
@Composable
fun PhoneLibrary(model: AppModel, onPlay: (PlayRequest) -> Unit, onOpen: (String) -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LazyVerticalGrid(
        columns = GridCells.Adaptive(104.dp),
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Library", fontSize = 32.sp, color = Color.White, modifier = Modifier.weight(1f))
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable { scope.launch { model.syncNow(); model.refresh() } },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = Color.White.copy(alpha = if (model.isRefreshing) 0.4f else 0.9f)) }
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(onClick = onSettings),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = Color.White.copy(alpha = 0.9f)) }
            }
        }

        val upNext = model.upNext
        if (upNext.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    SectionTitle("Continue Watching")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(upNext, key = { it.group }) { item -> UpNextCard(model, item) { onPlay(model.playRequest(item)) } }
                    }
                }
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("All Titles") }

        if (model.torrents.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    model.errorMessage ?: if (model.hasLoaded) "Nothing in your library yet." else "Loading…",
                    color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp, modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
        items(model.titles, key = { it.hash }) { torrent -> Poster(torrent) { onOpen(torrent.hash) } }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 20.sp, color = Color.White, modifier = Modifier.padding(top = 8.dp, bottom = 10.dp))
}

@Composable
private fun Poster(torrent: Torrent, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick)) {
        RemoteImage(
            url = torrent.info.posterUrl ?: torrent.poster,
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)),
        )
        Text(
            torrent.info.title, fontSize = 13.sp, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun UpNextCard(model: AppModel, item: UpNextItem, onClick: () -> Unit) {
    val torrent = (item.source as? MediaSource.TorrentItem)?.let { model.torrent(it.hash) }
    val record = item.record
    val title = torrent?.info?.title ?: record.collectionTitle ?: record.title
    val fraction = if (item.isNextEpisode || record.duration <= 0) 0f else (record.position / record.duration).toFloat().coerceIn(0f, 1f)
    Column(Modifier.width(240.dp).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(AppColors.field)) {
            RemoteImage(url = torrent?.info?.backdropUrl ?: torrent?.info?.posterUrl, modifier = Modifier.fillMaxSize())
            if (fraction > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.25f))) {
                    Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(Color.White))
                }
            }
        }
        Text(title, fontSize = 14.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(
            if (item.isNextEpisode) "Up next" else record.title,
            fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
