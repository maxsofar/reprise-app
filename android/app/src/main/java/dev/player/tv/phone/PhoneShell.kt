package dev.player.tv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.data.Torrent
import dev.player.tv.data.isShow
import dev.player.tv.titles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Rounded.Home),
    Shows("Shows", Icons.Rounded.Tv),
    Movies("Movies", Icons.Rounded.Movie),
    Search("Search", Icons.Rounded.Search),
}

/** The phone's and tablet's frame, like the iPad's tab bar: Home, Shows, Movies and Search along the foot. */
@Composable
fun PhoneShell(model: AppModel, onPlay: (PlayRequest) -> Unit, onOpen: (String) -> Unit, onSettings: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val current = Tab.entries[tab]
    val haptic = LocalHapticFeedback.current
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (current) {
                Tab.Home -> PhoneLibrary(model, onPlay, onOpen, onSettings)
                Tab.Shows -> Browse(model, shows = true, onOpen, onSettings)
                Tab.Movies -> Browse(model, shows = false, onOpen, onSettings)
                Tab.Search -> PhoneSearch(model, onOpen)
            }
        }
        NavigationBar(containerColor = Color.Black, contentColor = Color.White, tonalElevation = 0.dp) {
            Tab.entries.forEachIndexed { i, t ->
                NavigationBarItem(
                    selected = t == current,
                    onClick = { if (tab != i) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); tab = i },
                    icon = { Icon(t.icon, contentDescription = t.label) },
                    label = { Text(t.label, fontSize = 11.sp, fontWeight = if (t == current) FontWeight.SemiBold else FontWeight.Normal) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Color.White, selectedTextColor = Color.White,
                        unselectedIconColor = Color.White.copy(alpha = 0.55f), unselectedTextColor = Color.White.copy(alpha = 0.55f),
                        indicatorColor = Color.White.copy(alpha = 0.2f),
                    ),
                )
            }
        }
    }
}

private enum class Sort(val label: String) { Added("Recently Added"), Title("Title"), Year("Year") }

/** Shows or Movies: every poster in a grid, with the count and a sort menu. */
@Composable
private fun Browse(model: AppModel, shows: Boolean, onOpen: (String) -> Unit, onSettings: () -> Unit) {
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val gutter = if (wide) 32.dp else 16.dp
    var sort by rememberSaveable { mutableIntStateOf(0) }
    val items = model.titles.filter { it.isShow == shows }.let { list ->
        when (Sort.entries[sort]) {
            Sort.Added -> list
            Sort.Title -> list.sortedBy { it.info.title.lowercase() }
            Sort.Year -> list.sortedByDescending { it.info.year ?: 0 }
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (wide) 150.dp else 104.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = gutter, end = gutter, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (shows) "Shows" else "Movies", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("  ${items.size}", fontSize = 20.sp, color = Color.White.copy(alpha = 0.4f), modifier = Modifier.weight(1f))
                    TopButtons(model, onSettings, Modifier.width(100.dp))
                }
                SortMenu(Sort.entries[sort]) { sort = it.ordinal }
            }
        }
        if (items.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(if (shows) "No shows" else "No movies", color = Color.White.copy(alpha = 0.6f), fontSize = 16.sp, modifier = Modifier.padding(top = 40.dp))
            }
        }
        items(items, key = { it.hash }) { t -> Poster(t, Modifier.fillMaxWidth()) { onOpen(t.hash) } }
    }
}

@Composable
private fun SortMenu(selected: Sort, select: (Sort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(vertical = 8.dp)) {
        Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(selected.label, fontSize = 15.sp, color = Color.White.copy(alpha = 0.7f))
            Column(Modifier.padding(start = 4.dp)) {
                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(14.dp))
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(14.dp))
            }
        }
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(16.dp), containerColor = Color(0xFF2C2C2E)) {
            Sort.entries.forEach { s ->
                DropdownMenuItem(text = { Text(s.label, fontSize = 16.sp) }, onClick = { open = false; select(s) })
            }
        }
    }
}

/** A search line over the library's titles: by title, original title or release name (and TMDB's other names for them). */
@Composable
private fun PhoneSearch(model: AppModel, onOpen: (String) -> Unit) {
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val gutter = if (wide) 32.dp else 16.dp
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim()
    val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    // TMDB knows titles by other names (its English one, say): asked once typing pauses.
    var found by remember { mutableStateOf<Pair<String, List<dev.player.tv.data.TmdbTitle>>?>(null) }
    LaunchedEffect(q) {
        if (q.length < 2) { found = null; return@LaunchedEffect }
        delay(450)
        try { found = q to model.searchTmdb(q) } catch (e: CancellationException) { throw e } catch (e: Exception) { /* library matches still show */ }
    }
    val tmdbHits = found?.takeIf { it.first == q }?.second.orEmpty()
    val results: List<Torrent> = if (words.isEmpty()) emptyList() else {
        val byName = model.titles.filter { t ->
            val hay = listOfNotNull(t.info.title, t.info.originalTitle, t.title).joinToString(" ").lowercase()
            words.all { it in hay }
        }
        val byTmdb = tmdbHits.mapNotNull { model.torrentFor(it.id, it.isSeries) }
        (byName + byTmdb).distinctBy { it.hash }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (wide) 150.dp else 104.dp),
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(start = gutter, end = gutter, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.statusBarsPadding().padding(top = 14.dp)) {
                Text("Search", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Row(
                    Modifier.padding(top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF1C1C1E)).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.size(20.dp))
                    Box(Modifier.padding(start = 10.dp).weight(1f)) {
                        if (query.isEmpty()) Text("Shows and movies", fontSize = 17.sp, color = Color.White.copy(alpha = 0.4f))
                        BasicTextField(
                            query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus),
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 17.sp),
                            cursorBrush = SolidColor(Color.White),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        )
                    }
                }
                Text(
                    when {
                        words.isEmpty() -> "Find shows and movies by title, original title or release name."
                        results.isEmpty() -> "Nothing matches “$q”"
                        results.size == 1 -> "1 result"
                        else -> "${results.size} results"
                    },
                    fontSize = 14.sp, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(top = 14.dp),
                )
            }
        }
        items(results, key = { it.hash }) { t -> Poster(t, Modifier.fillMaxWidth()) { onOpen(t.hash) } }
    }
}
