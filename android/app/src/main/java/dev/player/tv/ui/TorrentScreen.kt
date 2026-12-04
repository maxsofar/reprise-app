package dev.player.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.data.MediaSource
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.formatBytes
import dev.player.tv.data.formatTime

@Composable
fun TorrentScreen(model: AppModel, hash: String, onPlay: (PlayRequest) -> Unit) {
    val torrent = model.torrent(hash) ?: return
    var showAll by remember { mutableStateOf(false) }
    val firstFocus = remember { FocusRequester() }

    LaunchedEffect(hash) { model.loadDetails(hash) }

    val all = model.files(torrent)
    val files = if (showAll) all else all.filter { it.isVideo }
    val loading = hash in model.loadingDetails

    LaunchedEffect(files.isNotEmpty()) { runCatching { firstFocus.requestFocus() } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 58.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { TitleHeader(torrent.info) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                Text(
                    when {
                        loading && all.isEmpty() -> "Asking TorrServer for the file list…"
                        files.isEmpty() -> "No video files."
                        else -> "${files.size} ${if (showAll) "files" else "videos"}"
                    },
                    color = AppColors.secondaryText,
                )
                Spacer(Modifier.width(20.dp))
                if (all.any { !it.isVideo }) {
                    OutlinedButton(onClick = { showAll = !showAll }) {
                        Text(if (showAll) "Videos only" else "Show all files")
                    }
                }
            }
        }
        itemsIndexed(files, key = { _, f -> f.id }) { index, file ->
            val progress = model.progress(MediaSource.TorrentItem(torrent.hash, file.id))
            ListItem(
                selected = false,
                enabled = file.isVideo,
                onClick = { onPlay(model.playRequest(torrent, file)) },
                modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                headlineContent = {
                    val episode = TitleInfo.episodeLabel(file.name)
                    Column {
                        if (episode != null) Text(episode, style = MaterialTheme.typography.titleMedium)
                        Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = if (episode != null) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyLarge)
                    }
                },
                supportingContent = {
                    Column {
                        val folder = file.path.substringBeforeLast('/', "")
                        Text(
                            listOfNotNull(formatBytes(file.length), folder.ifEmpty { null },
                                progress?.let { "${formatTime(it.duration - it.position)} left" }).joinToString("  ·  "),
                            color = AppColors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (progress != null) {
                            Spacer(Modifier.height(6.dp))
                            ProgressBar(progress.fraction)
                        }
                    }
                },
            )
        }
    }
}

/** Backdrop with poster, title, year, rating and description on top. */
@Composable
private fun TitleHeader(info: TitleInfo) {
    Box(Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(12.dp))) {
        RemoteImage(info.backdropUrl, Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(
            Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.92f), Color.Black.copy(alpha = 0.55f), Color.Transparent))))
        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.Bottom) {
            RemoteImage(info.posterUrl, Modifier.width(168.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)))
            Spacer(Modifier.width(28.dp))
            Column(Modifier.widthIn(max = 900.dp)) {
                Text(info.title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(
                    info.originalTitle, info.year?.toString(),
                    info.seasons?.takeIf { info.isSeries }?.let { if (it == 1) "1 season" else "$it seasons" },
                    info.rating?.let { "★ %.1f".format(it) },
                ).joinToString("  ·  ")
                if (meta.isNotEmpty()) Text(meta, color = AppColors.secondaryText, modifier = Modifier.padding(top = 6.dp))
                info.overview?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 12.dp))
                }
            }
        }
    }
}
