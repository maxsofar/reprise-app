package dev.player.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.data.UpNextItem
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.Torrent
import dev.player.tv.data.formatTime
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    model: AppModel,
    onOpenTorrent: (Torrent) -> Unit,
    onOpenSettings: () -> Unit,
    onPlay: (PlayRequest) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val firstFocus = remember { FocusRequester() }
    var forgetting by remember { mutableStateOf<UpNextItem?>(null) }
    val hasContinue = model.upNext.isNotEmpty()

    // Land on the first thing worth pressing once something has loaded.
    LaunchedEffect(hasContinue, model.torrents.isNotEmpty()) {
        runCatching { firstFocus.requestFocus() }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 58.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Player", style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.width(24.dp))
                Text(model.syncState.description, color = AppColors.secondaryText, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { scope.launch { model.syncNow(); model.refresh() } }) {
                    Text(if (model.isRefreshing) "Refreshing…" else "Refresh")
                }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = onOpenSettings) { Text("Settings") }
            }
        }

        model.errorMessage?.let { message ->
            item { Text(message, color = AppColors.danger) }
        }

        if (hasContinue) {
            item { SectionTitle("Continue Watching") }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                    itemsIndexed(model.upNext, key = { _, p -> p.group }) { index, p ->
                        ContinueCard(
                            item = p,
                            info = model.titleInfo(p.record),
                            isForgetting = forgetting?.group == p.group,
                            modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                            onClick = {
                                if (forgetting?.group == p.group) {
                                    forgetting = null
                                    scope.launch { model.forget(p) }
                                } else {
                                    forgetting = null
                                    onPlay(model.playRequest(p))
                                }
                            },
                            onLongClick = { forgetting = if (forgetting?.group == p.group) null else p },
                        )
                    }
                }
            }
        }

        item { SectionTitle("TorrServer") }
        if (!model.isConfigured) {
            item {
                Button(onClick = onOpenSettings, modifier = if (!hasContinue) Modifier.focusRequester(firstFocus) else Modifier) {
                    Text("Set up TorrServer")
                }
            }
        } else if (model.torrents.isEmpty() && !model.isRefreshing) {
            item { Text("No torrents on the server. Add some from Lampa or TorrServer's web page.", color = AppColors.secondaryText) }
        }
        // Posters, a row at a time so up/down moves between rows.
        // Cards share the width equally; a short last row keeps the same card size.
        val perRow = 5
        itemsIndexed(model.torrents.chunked(perRow), key = { _, row -> row.first().hash }) { rowIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                row.forEachIndexed { i, torrent ->
                    PosterCard(
                        torrent = torrent,
                        modifier = Modifier.weight(1f)
                            .then(if (rowIndex == 0 && i == 0 && !hasContinue) Modifier.focusRequester(firstFocus) else Modifier),
                        onClick = { onOpenTorrent(torrent) },
                    )
                }
                repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun PosterCard(torrent: Torrent, modifier: Modifier, onClick: () -> Unit) {
    val info = torrent.info
    Column(modifier) {
        Card(onClick = onClick, modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
            RemoteImage(info.posterUrl, Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(8.dp))
        Text(info.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (info.subtitle.isNotEmpty()) {
            Text(info.subtitle, style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun ContinueCard(
    item: UpNextItem,
    info: TitleInfo?,
    isForgetting: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Card(onClick = onClick, onLongClick = onLongClick, modifier = modifier.width(440.dp)) {
      Row {
        RemoteImage(info?.posterUrl, Modifier.width(120.dp).height(180.dp))
        Column(Modifier.padding(16.dp).height(148.dp), verticalArrangement = Arrangement.SpaceBetween) {
            if (isForgetting) {
                Text("Remove from Continue Watching?", style = MaterialTheme.typography.titleMedium)
                Text("Press OK to remove, or move away to keep it.", color = AppColors.secondaryText,
                    style = MaterialTheme.typography.bodySmall)
            } else {
                Column {
                    Text(info?.title ?: item.record.collectionTitle ?: item.fileName, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(TitleInfo.episodeLabel(item.fileName), item.fileName).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Column {
                    val r = item.record
                    Text(
                        if (item.isNextEpisode) "Up next · finished ${TitleInfo.episodeLabel(r.title) ?: "the last one"} on ${r.deviceName}"
                        else "${formatTime(r.duration - r.position)} left · ${r.deviceName}",
                        style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText, maxLines = 1,
                    )
                    Spacer(Modifier.height(8.dp))
                    ProgressBar(item.fraction)
                }
            }
        }
      }
    }
}
