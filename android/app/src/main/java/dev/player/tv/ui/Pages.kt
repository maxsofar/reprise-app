package dev.player.tv.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import dev.player.tv.data.TmdbTitle
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.data.Torrent

/** Every show or every movie, as a wall of posters. */
@Composable
fun LibraryGrid(title: String, torrents: List<Torrent>, model: AppModel, nav: NavSlot, onOpen: OpenTitle, noun: String, onSettings: () -> Unit) {
    if (torrents.isEmpty()) {
        Box(Modifier.fillMaxSize()) {
            EmptyLibrary(model, onSettings, noun = if (model.torrents.isEmpty()) null else noun)
            nav(Modifier.padding(top = 24.dp).padding(start = 34.dp))
        }
        return
    }
    PosterGrid(torrents, model, onOpen) {
        Column {
            nav(Modifier.padding(top = 24.dp).offset(x = 34.dp - Gutter))
            Text(title, fontSize = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
        }
    }
}

/**
 * Search as you type, with the TV's own keyboard; the library's newest titles until then. Under
 * what the library has, TMDB's films and shows by that name that it doesn't, to find in Lampa.
 */
@Composable
fun SearchPage(model: AppModel, nav: NavSlot, onOpen: OpenTitle) {
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim()
    val words = q.lowercase().split(whitespace).filter { it.isNotEmpty() }
    var found by remember { mutableStateOf<Pair<String, List<TmdbTitle>>?>(null) }
    var searchFailed by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<TmdbTitle?>(null) }
    // Asked once typing pauses, not on every letter; a newer query cancels an older one's request.
    LaunchedEffect(q) {
        searchFailed = false
        if (q.length < 2) { found = null; return@LaunchedEffect }
        delay(450)
        try {
            found = q to model.searchTmdb(q)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("Tmdb", "search failed: $e")
            searchFailed = true
        }
    }
    val tmdbHits = found?.takeIf { it.first == q }?.second.orEmpty()

    val results = if (words.isEmpty()) model.torrents else {
        val byName = model.torrents.filter { t ->
            val haystack = listOfNotNull(t.info.title, t.info.originalTitle, t.title).joinToString(" ").lowercase()
            words.all { it in haystack }
        }
        // Titles in the library TMDB found by another name (its English one, say) count too.
        val byTmdb = tmdbHits.mapNotNull { model.torrentFor(it.id, it.isSeries) }
        (byName + byTmdb).distinctBy { it.hash }
    }
    val elsewhere = if (words.isEmpty()) emptyList() else tmdbHits.filter { model.torrentFor(it.id, it.isSeries) == null }

    PosterGrid(results, model, onOpen, more = {
        if (elsewhere.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "elsewhere") {
                Text("Not in Your Library", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 18.dp))
            }
            items(elsewhere, key = { (if (it.isSeries) "tv" else "movie") + it.id }) { t ->
                TmdbPosterTile(t) { sheet = t }
            }
        }
    }) {
        Column {
            nav(Modifier.padding(top = 24.dp).offset(x = 34.dp - Gutter))
            Spacer(Modifier.height(14.dp))
            SearchField(query, { query = it })
            Box(Modifier.padding(start = 14.dp, top = 2.dp).fillMaxWidth().height(1.dp).background(Color(0x40FFFFFF)))
            Text(
                when {
                    words.isEmpty() -> "Browse"
                    results.isNotEmpty() -> "In Your Library"
                    elsewhere.isNotEmpty() -> "Nothing in your library matches “$q”"
                    searchFailed -> "Nothing in your library matches “$q”, and TMDB couldn't be reached"
                    else -> "Nothing matches “$q”"
                },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 18.dp),
            )
        }
    }
    sheet?.let { t ->
        RelatedSheet(model, t, onDismiss = { sheet = null }, onAdded = { hash ->
            sheet = null
            model.torrent(hash)?.let { onOpen(it, emptyList()) }
        })
    }
}

/** Posters in a grid under a header that scrolls with them; [more] adds items after them. */
@Composable
private fun PosterGrid(
    torrents: List<Torrent>,
    model: AppModel,
    onOpen: OpenTitle,
    more: LazyGridScope.() -> Unit = {},
    header: @Composable () -> Unit,
) {
    CalmScrolling(lead = 40.dp) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(120.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Gutter, end = Gutter, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "header") { header() }
            items(torrents, key = { it.hash }) { torrent ->
                PosterTile(torrent.info, posterLabel(model, torrent), onClick = { onOpen(torrent, torrents) }, width = null)
            }
            more()
        }
    }
}

/**
 * The big search line. It opens the keyboard straight away; afterwards the D-pad passes over it
 * and OK opens the keyboard again. The keyboard's search key goes down to the results.
 */
@Composable
private fun SearchField(value: String, onValueChange: (String) -> Unit) {
    var editing by remember { mutableStateOf(true) }
    var highlighted by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    val box = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher

    LaunchedEffect(editing) {
        if (editing) {
            withFrameNanos { }
            runCatching { field.requestFocus() }
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .focusRequester(box)
            .onFocusChanged { highlighted = it.hasFocus }
            .clip(RoundedCornerShape(14.dp))
            .background(if (highlighted && !editing) Color(0x2EFFFFFF) else Color.Transparent)
            // Start editing on OK, but only when the press began here.
            .onKeyEvent { e ->
                if (editing || e.key !in okKeys) return@onKeyEvent false
                when (e.type) {
                    KeyEventType.KeyDown -> armed = true
                    KeyEventType.KeyUp -> if (armed) { armed = false; editing = true }
                }
                true
            }
            .focusable()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(32.dp), tint = Color(0xCCFFFFFF))
        Spacer(Modifier.width(14.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold),
            cursorBrush = SolidColor(Color.White),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = {
                editing = false
                runCatching { box.requestFocus() }
                focusManager.moveFocus(FocusDirection.Down)
            }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(field)
                .focusProperties { canFocus = editing }
                // With the keyboard already closed, Back would only take focus off the field: end editing
                // and let Back do what it does everywhere else (open the menu).
                .onPreviewKeyEvent { e ->
                    if (e.key != Key.Back) return@onPreviewKeyEvent false
                    if (e.type == KeyEventType.KeyUp) {
                        editing = false
                        runCatching { box.requestFocus() }
                        backDispatcher?.onBackPressed()
                    }
                    true
                }
                // Leaving the field (the keyboard closed, or the D-pad moved off) ends editing.
                .onFocusChanged { f ->
                    if (fieldFocused && !f.isFocused) editing = false
                    fieldFocused = f.isFocused
                },
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text("Movies and Shows", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color(0x80FFFFFF))
                    }
                    inner()
                }
            },
        )
    }
}

private val okKeys = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

// Split the query on every keystroke: compiled once.
private val whitespace = Regex("\\s+")
