package dev.player.tv.ui

import dev.player.tv.label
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

/**
 * About a title, over its page, like the TV app's: what it is, what it's about, and the facts
 * (released, run time, rating, where from, language). Up and Down read on; Back closes it.
 */
@Composable
fun InfoSheet(model: AppModel, torrent: Torrent, onDismiss: () -> Unit, onRemoved: () -> Unit) {
    val info = torrent.info
    val extras = model.extras(info)
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val textFocus = remember { FocusRequester() }
    var confirming by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { textFocus.requestFocus() }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .width(560.dp)
                    .heightIn(max = 500.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xF22B2E35))
                    .padding(horizontal = 36.dp, vertical = 26.dp),
            ) {
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .focusRequester(textFocus)
                        // Up and Down scroll the text; past its end, Down moves on to the button.
                        .onKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                            val by = when (e.key) {
                                Key.DirectionDown -> if (scroll.canScrollForward) 140f else return@onKeyEvent false
                                Key.DirectionUp -> if (scroll.canScrollBackward) -140f else return@onKeyEvent false
                                else -> return@onKeyEvent false
                            }
                            scope.launch { scroll.animateScrollBy(by) }
                            true
                        }
                        .focusable()
                        .verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(info.title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        (listOf(if (torrent.isShow || info.isSeries) "TV Show" else "Movie") + extras?.genres.orEmpty()).joinToString(" · "),
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color(0xB3FFFFFF),
                    )
                    info.overview?.let {
                        Text(it, fontSize = 16.sp, lineHeight = 22.sp, color = Color.White, modifier = Modifier.padding(top = 12.dp))
                    }
                    val summary = listOfNotNull(
                        info.releaseDate?.let(::longDate) ?: info.year?.toString(),
                        info.runtime?.let(::runTime),
                        extras?.ageRating,
                    ) + model.qualityBadges(torrent)
                    if (summary.isNotEmpty()) {
                        Text(summary.joinToString(" · "), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color(0xB3FFFFFF),
                            modifier = Modifier.padding(top = 4.dp))
                    }

                    Text("Information", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White,
                        modifier = Modifier.padding(top = 18.dp, bottom = 2.dp))
                    // Laid out in columns, as in the TV app, so they fit without scrolling.
                    val facts = listOf(
                        "Released" to (info.releaseDate?.let(::longDate) ?: info.year?.toString()),
                        "Seasons" to info.seasons?.takeIf { info.isSeries }?.let { s ->
                            listOfNotNull(if (s == 1) "1 season" else "$s seasons", info.episodes?.let { "$it episodes" }).joinToString(" · ")
                        },
                        "Run Time" to info.runtime?.let(::runTime),
                        "Rated" to extras?.ageRating,
                        "Rating" to info.rating?.let { "★ %.1f on TMDB".format(it) },
                        "Region of Origin" to info.countries.mapNotNull(::countryName).joinToString(", ").ifEmpty { null },
                        "Original Language" to info.originalLanguage?.let(::languageName),
                        "Original Title" to info.originalTitle,
                        "Status" to info.status,
                    ).mapNotNull { (label, value) -> value?.let { label to it } }
                    facts.chunked(3).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            line.forEach { (label, value) -> Fact(label, value, Modifier.weight(1f)) }
                            repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }

                // A torrent's online version, dropped on its own (the torrent stays).
                val online = model.onlineFor(torrent)?.takeIf { it.hash != torrent.hash }
                if (online != null) {
                    PillButton(
                        "Remove Online Version (${online.label})",
                        { scope.launch { model.removeOnline(torrent) } },
                        Modifier.padding(top = 22.dp),
                    )
                }
                // Two presses to remove: the first asks, moving away cancels.
                PillButton(
                    if (confirming) "Press Again to Remove" else "Remove from Library",
                    { if (confirming) scope.launch { model.remove(torrent); onRemoved() } else confirming = true },
                    Modifier.padding(top = 22.dp).onFocusChanged { if (!it.isFocused) confirming = false },
                )
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String, modifier: Modifier) {
    Column(modifier.padding(top = 8.dp)) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xB3FFFFFF))
        Text(value, fontSize = 15.sp, color = Color.White)
    }
}

/** "2021-07-11" → "Jul 11, 2021". */
internal fun longDate(iso: String): String? = runCatching {
    val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso) ?: return null
    SimpleDateFormat("MMM d, yyyy", Locale.US).format(date)
}.getOrNull()

/** 62 → "1 hr 2 mins". */
internal fun runTime(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return listOfNotNull(h.takeIf { it > 0 }?.let { "$it hr" }, m.takeIf { it > 0 }?.let { if (it == 1) "1 min" else "$it mins" })
        .joinToString(" ")
}

internal fun countryName(code: String): String? =
    Locale("", code).getDisplayCountry(Locale.US).takeIf { it.isNotBlank() && it != code }

internal fun languageName(code: String): String? =
    Locale(code).getDisplayLanguage(Locale.US).takeIf { it.isNotBlank() && it != code }
