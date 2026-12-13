package dev.player.tv.ui

import dev.player.tv.data.CatalogOption
import kotlinx.coroutines.coroutineScope
import androidx.compose.runtime.mutableStateMapOf
import dev.player.tv.isOnlyVoice
import dev.player.tv.data.CatalogSource
import dev.player.tv.CatalogMatch
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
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

/**
 * A title that isn't in the library: what it is, and a way to get it. Watch Online asks the
 * catalog for it and lists its voices; choosing one adds it to the library and opens its page.
 */
@Composable
internal fun RelatedSheet(model: AppModel, item: TmdbTitle, onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val voicesFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    // null: not asked yet; then asking, the answer, or why it failed.
    var match by remember { mutableStateOf<CatalogMatch?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
    LaunchedEffect(match) {
        if (match?.voices?.isNotEmpty() == true) {
            withFrameNanos { }
            runCatching { voicesFocus.requestFocus() }
        }
    }
    fun ask() {
        if (busy) return
        busy = true
        problem = null
        scope.launch {
            try {
                val m = model.catalogVoices(item)
                match = m
                if (m.voices.isEmpty()) problem = m.message ?: "The catalog doesn't have this one."
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                problem = e.message ?: "Couldn't reach the catalog."
            } finally {
                busy = false
            }
        }
    }
    fun add(voice: CatalogOption, isSeries: Boolean) {
        if (busy) return
        busy = true
        problem = null
        scope.launch {
            try {
                onAdded(model.addToLibrary(item, voice, isSeries))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                problem = e.message ?: "Couldn't add it to the library."
            } finally {
                busy = false
            }
        }
    }
    val voices = match?.voices.orEmpty()

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(620.dp).clip(RoundedCornerShape(28.dp)).background(Color(0xF22B2E35)),
            ) {
                RemoteImage(item.backdropUrl ?: item.posterUrl, Modifier.fillMaxWidth().aspectRatio(16f / 5f))
                Column(Modifier.padding(vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val inset = Modifier.padding(horizontal = 36.dp)
                    Text(item.title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = inset)
                    Text(listOfNotNull(if (item.isSeries) "TV Show" else "Movie", item.year?.toString()).joinToString(" · "),
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color(0xB3FFFFFF), modifier = inset)
                    if (voices.isEmpty()) {
                        item.overview?.let {
                            Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = Color.White, maxLines = 4, overflow = TextOverflow.Ellipsis,
                                modifier = inset.padding(top = 8.dp))
                        }
                    }
                    Text(
                        when {
                            problem != null -> problem!!
                            busy && voices.isEmpty() -> "Looking in the catalog…"
                            busy -> "Adding to your library…"
                            voices.isNotEmpty() -> "Choose a voice to add it to your library."
                            else -> "Not in your library. Watch it online, or find it in Lampa."
                        },
                        fontSize = 14.sp, color = Color(0x99FFFFFF), modifier = inset.padding(top = 8.dp),
                    )
                    if (voices.isNotEmpty()) {
                        val isSeries = match?.isSeries ?: item.isSeries
                        LazyRow(
                            Modifier.fillMaxWidth().padding(top = 10.dp).focusRequester(voicesFocus).keepsSidewaysFocus(),
                            contentPadding = PaddingValues(horizontal = 36.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(voices, key = { it.ref }) { v -> PillButton(v.name, { add(v, isSeries) }) }
                        }
                    }
                    Row(inset.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (voices.isEmpty()) PillButton("Watch Online", ::ask, Modifier.focusRequester(focus), primary = true)
                        PillButton("Close", onDismiss, if (voices.isEmpty()) Modifier else Modifier.focusRequester(focus))
                    }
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

/** A film or show from TMDB as a poster, its year beneath; for the search page's titles not in the library. */
@Composable
internal fun TmdbPosterTile(item: TmdbTitle, onClick: () -> Unit) {
    ArtworkCard(onClick = onClick, modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
        Box(Modifier.fillMaxSize()) {
            RemoteImage(item.posterUrl ?: item.backdropUrl, Modifier.matchParentSize())
            if (item.posterUrl == null) {
                Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier.align(Alignment.Center).padding(12.dp))
            }
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color(0xB3000000)))
                    .padding(top = 18.dp, bottom = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(listOfNotNull(if (item.isSeries) "Show" else "Movie", item.year?.toString()).joinToString(" · "),
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
            }
        }
    }
}

/**
 * Where a torrent title plays from: the torrent, or one of the catalog's providers (Rezka,
 * Filmix…) in one of its voices. A popup menu over the page; the providers are asked when it
 * opens, all at once, and each shows its voices as they come.
 */
internal class SourceRow(val label: String, val detail: String?, val current: Boolean, val choose: () -> Unit)

/** One provider's voices; [looking] while it hasn't answered yet. */
internal class SourceGroup(val name: String, val rows: List<SourceRow>, val looking: Boolean)

internal class SourceChoices(val torrent: SourceRow, val groups: List<SourceGroup>, val note: String?)

/** What "Play From" offers for a title, and what choosing does: the TV's menu and the touch one show the same. */
@Composable
internal fun rememberSourceChoices(model: AppModel, torrent: Torrent, onDone: () -> Unit): SourceChoices {
    val title = remember(torrent.hash) { model.tmdbTitle(torrent) }
    val scope = rememberCoroutineScope()
    val online = model.onlineFor(torrent)
    val usesOnline = model.usesOnline(torrent)
    // Saved before there were providers: from Rezka, the server's own.
    val savedSource = online?.let { CatalogSource(it.source ?: "rezka", it.sourceName ?: "Rezka") }
    var sources by remember { mutableStateOf<List<CatalogSource>?>(null) }
    val found = remember { mutableStateMapOf<String, CatalogMatch>() }
    val asked = remember { mutableStateMapOf<String, Boolean>() }
    var problem by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            if (title == null) throw IllegalStateException("This title has no TMDB record to look it up by.")
            val list = model.catalogSources(title).ifEmpty { listOfNotNull(savedSource) }
            sources = list
            coroutineScope {
                list.forEach { src ->
                    launch {
                        try { found[src.id] = model.catalogVoices(title, src) } catch (e: Exception) {
                            if (e is CancellationException) throw e
                        } finally { asked[src.id] = true }
                    }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            problem = e.message ?: "Couldn't reach the catalog."
        }
    }
    fun isSaved(src: CatalogSource, v: CatalogOption) = online != null && savedSource?.id == src.id &&
        (v.name == online.voice || isOnlyVoice(v.name) && isOnlyVoice(online.voice))
    fun choose(src: CatalogSource, v: CatalogOption) {
        if (saving != null) return
        if (isSaved(src, v)) { model.setUsesOnline(torrent, true); onDone(); return }
        if (title == null) return
        saving = src.id + "/" + v.name
        scope.launch {
            try {
                model.addToLibrary(title, v, found[src.id]?.isSeries ?: torrent.info.isSeries, src)
                model.setUsesOnline(torrent, true)
                onDone()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                problem = e.message ?: "Couldn't save it."
            } finally {
                saving = null
            }
        }
    }
    // The saved provider first, then the others in Lampac's order.
    val shown = buildList {
        savedSource?.let(::add)
        sources.orEmpty().filter { it.id != savedSource?.id }.forEach(::add)
    }
    val groups = shown.mapNotNull { src ->
        val voices = buildList {
            if (online != null && savedSource?.id == src.id) add(CatalogOption(online.ref, online.voice, true))
            found[src.id]?.voices.orEmpty().filter { !isSaved(src, it) }.forEach(::add)
        }
        val done = asked[src.id] == true
        // A provider that hasn't got it goes once it has answered.
        if (voices.isEmpty() && done) return@mapNotNull null
        SourceGroup(src.name, voices.map { v ->
            SourceRow(
                if (isOnlyVoice(v.name)) "Only Voice" else v.name,
                when { saving == src.id + "/" + v.name -> "Saving…"; isSaved(src, v) -> "Saved"; else -> null },
                current = usesOnline && isSaved(src, v),
            ) { choose(src, v) }
        }, looking = !done)
    }
    val note = when {
        problem != null -> problem
        sources == null -> "Looking in the catalog…"
        sources!!.all { asked[it.id] == true } && shown.none { found[it.id]?.voices?.isNotEmpty() == true } && online == null ->
            "None of the catalog's providers has this one."
        else -> null
    }
    val plain = SourceRow("Torrent", "TorrServer", current = !usesOnline || online == null) {
        model.setUsesOnline(torrent, false); onDone()
    }
    return SourceChoices(plain, groups, note)
}

@Composable
internal fun SourceMenu(model: AppModel, torrent: Torrent, onDismiss: () -> Unit) {
    val choices = rememberSourceChoices(model, torrent, onDismiss)
    val currentFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { currentFocus.requestFocus() }
    }
    @Composable
    fun Choice(row: SourceRow) = MenuRow(
        row.label, row.detail, checked = row.current,
        modifier = if (row.current) Modifier.focusRequester(currentFocus) else Modifier, onClick = row.choose,
    )
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(520.dp).heightIn(max = 470.dp).clip(RoundedCornerShape(28.dp)).background(Color(0xF22B2E35))
                    .padding(horizontal = 18.dp, vertical = 22.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("Play From", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier.padding(start = 18.dp, bottom = 8.dp))
                Choice(choices.torrent)
                choices.groups.forEach { group ->
                    MenuHeading(group.name)
                    group.rows.forEach { Choice(it) }
                    if (group.looking) MenuNote("Looking…")
                }
                choices.note?.let { MenuNote(it) }
            }
        }
    }
}

@Composable
private fun MenuHeading(text: String) {
    Text(text.uppercase(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0x99FFFFFF),
        modifier = Modifier.padding(start = 18.dp, top = 14.dp, bottom = 4.dp))
}

@Composable
private fun MenuNote(text: String) {
    Text(text, fontSize = 15.sp, color = Color(0xB3FFFFFF), modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
}

/** A menu choice: its name, a quiet detail, and a check when it's the current one. */
@Composable
private fun MenuRow(text: String, detail: String?, checked: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    androidx.tv.material3.Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent, contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (checked) "✓" else "", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp))
            Text(text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f))
            if (detail != null) Text(detail, fontSize = 14.sp, color = if (focused) Color(0x99000000) else Color(0x99FFFFFF))
        }
    }
}
