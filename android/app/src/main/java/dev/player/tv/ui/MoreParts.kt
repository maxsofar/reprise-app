package dev.player.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.data.Torrent
import dev.player.tv.data.isShow
import dev.player.tv.qualityBadges
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.TmdbExtras
import dev.player.tv.data.TmdbTitle

/*
 * The bottom of a title's page, as in the TV app: More Like This, About, and the Information and
 * Languages columns.
 */

internal val RelatedWidth = 232.dp

/** A title like this one: its picture and name, and whether it's already in the library. */
@Composable
internal fun RelatedCard(item: TmdbTitle, inLibrary: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.width(RelatedWidth)) {
        ArtworkCard(onClick = onClick, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f), onFocus = { focused = it }) {
            Box(Modifier.fillMaxSize()) {
                RemoteImage(item.backdropUrl ?: item.posterUrl, Modifier.matchParentSize())
                if (inLibrary) {
                    Text("IN LIBRARY", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.Black,
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(50))
                            .background(Color(0xE6FFFFFF)).padding(horizontal = 6.dp, vertical = 1.dp))
                }
            }
        }
        Column(
            Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(if (focused) Color(0x2EFFFFFF) else Color.Transparent)
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            Text(item.title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(if (item.isSeries) "TV Show" else "Movie", item.year?.toString()).joinToString(" · "),
                fontSize = 12.sp, color = Color(0x99FFFFFF))
        }
    }
}

/** A title that isn't in the library: what it is, and where to get it. */
@Composable
internal fun RelatedSheet(item: TmdbTitle, onDismiss: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(560.dp).clip(RoundedCornerShape(28.dp)).background(Color(0xF22B2E35)),
            ) {
                RemoteImage(item.backdropUrl ?: item.posterUrl, Modifier.fillMaxWidth().aspectRatio(16f / 5f))
                Column(Modifier.padding(horizontal = 36.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(item.title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(listOfNotNull(if (item.isSeries) "TV Show" else "Movie", item.year?.toString()).joinToString(" · "),
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color(0xB3FFFFFF))
                    item.overview?.let {
                        Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = Color.White, maxLines = 4, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                    Text("Not in your library. Find it in Lampa to add it.", fontSize = 14.sp, color = Color(0x99FFFFFF),
                        modifier = Modifier.padding(top = 8.dp))
                    PillButton("Close", onDismiss, Modifier.padding(top = 10.dp).focusRequester(focus))
                }
            }
        }
    }
}

/** The description in a card: OK opens the details sheet, as the TV app's About does. */
@Composable
internal fun AboutCard(info: TitleInfo, extras: TmdbExtras?, isShow: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    androidx.tv.material3.Surface(
        onClick = onClick,
        // The last thing on the page: Down stays here rather than leaving for whatever is behind it.
        modifier = Modifier.width(560.dp).returnsFocus().focusProperties { down = FocusRequester.Cancel }
            .onFocusChanged { focused = it.isFocused },
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = Color(0x1FFFFFFF), focusedContainerColor = Color(0x3DFFFFFF),
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
    ) {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(info.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text((listOf(if (isShow) "TV Show" else "Movie") + extras?.genres.orEmpty()).joinToString(" · "),
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xB3FFFFFF))
            info.overview?.let {
                Text(it, fontSize = 14.sp, lineHeight = 20.sp, color = Color(0xE6FFFFFF), maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (focused) Text("More", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}

/** Information and Languages, side by side, as at the foot of the TV app's pages. */
@Composable
internal fun InfoColumns(model: AppModel, torrent: Torrent, extras: TmdbExtras?) {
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
    Row(Modifier.fillMaxWidth().padding(start = Gutter, end = Gutter), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
        if (information.isNotEmpty()) FactColumn("Information", information, Modifier.weight(1f))
        if (languages.isNotEmpty()) FactColumn("Languages", languages, Modifier.weight(1f))
    }
}

@Composable
private fun FactColumn(heading: String, facts: List<Pair<String, String>>, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(heading, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
        facts.chunked(2).forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                line.forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0x99FFFFFF))
                        Text(value, fontSize = 14.sp, color = Color.White)
                    }
                }
                if (line.size == 1) androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            }
        }
    }
}
