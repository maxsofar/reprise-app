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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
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

/** Apple's system blue for a dark screen: the chosen tab, as on the iPad. */
private val Selected = Color(0xFF0A84FF)

private enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Rounded.Home),
    Shows("Shows", Icons.Rounded.Tv),
    Movies("Movies", Icons.Rounded.Movie),
    Files("Files", Icons.Rounded.Folder),
    Search("Search", Icons.Rounded.Search),
    Settings("Settings", Icons.Rounded.Settings),
}

/** The phone's and tablet's frame, like the iPad's tab bar: Home, Shows, Movies and Search along the foot. */
@Composable
fun PhoneShell(model: AppModel, onPlay: (PlayRequest) -> Unit, onOpen: (String) -> Unit, onSettingsScreen: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val current = Tab.entries[tab]
    val haptic = LocalHapticFeedback.current
    val screen = LocalConfiguration.current
    val wide = screen.screenWidthDp >= 600
    // The tabs stand along the side only when the screen is on its side; upright they run along the foot.
    val rail = wide && screen.screenWidthDp > screen.screenHeightDp
    // With the width for it Settings is a tab, so the pages carry no gear; on an upright phone it is its own screen.
    val onSettings: (() -> Unit)? = if (wide) null else onSettingsScreen
    val tabs = if (wide) Tab.entries else Tab.entries.filter { it != Tab.Settings }
    val colors = NavigationBarItemDefaults.colors(
        selectedIconColor = Selected, selectedTextColor = Selected,
        unselectedIconColor = Color.White.copy(alpha = 0.55f), unselectedTextColor = Color.White.copy(alpha = 0.55f),
        indicatorColor = Color.White.copy(alpha = 0.14f),
    )
    val content: @Composable () -> Unit = {
        when (current) {
            Tab.Home -> PhoneLibrary(model, onPlay, onOpen, onSettings)
            Tab.Shows -> Browse(model, shows = true, onOpen, onSettings)
            Tab.Movies -> Browse(model, shows = false, onOpen, onSettings)
            Tab.Files -> PhoneFiles(model, onPlay)
            Tab.Search -> PhoneSearch(model, onOpen)
            Tab.Settings -> PhoneSettings(model, onBack = null)
        }
    }
    fun pick(i: Int) { if (tab != i) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); tab = i }
    if (rail) {
        // Landscape: the tabs stand along the side, as in the iPad's sidebar.
        Row(Modifier.fillMaxSize()) {
            // A phone on its side is too short for six labelled tabs: icons only, so all of them fit.
            val short = screen.screenHeightDp < 520
            NavigationRail(containerColor = Color(0xFF0A0A0B), contentColor = Color.White, modifier = Modifier.fillMaxHeight()) {
                Spacer(Modifier.weight(1f))
                tabs.forEach { t -> val i = t.ordinal
                    NavigationRailItem(
                        selected = t == current, onClick = { pick(i) },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = if (short) null else ({ Text(t.label, fontSize = 12.sp, fontWeight = if (t == current) FontWeight.SemiBold else FontWeight.Normal) }),
                        colors = androidx.compose.material3.NavigationRailItemDefaults.colors(
                            selectedIconColor = Selected, selectedTextColor = Selected,
                            unselectedIconColor = Color.White.copy(alpha = 0.55f), unselectedTextColor = Color.White.copy(alpha = 0.55f),
                            indicatorColor = Color.White.copy(alpha = 0.14f),
                        ),
                        modifier = Modifier.padding(vertical = if (short) 0.dp else 4.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
            }
            Box(Modifier.weight(1f).fillMaxHeight()) { content() }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            NavigationBar(containerColor = Color.Black, contentColor = Color.White, tonalElevation = 0.dp) {
                tabs.forEach { t -> val i = t.ordinal
                    NavigationBarItem(
                        selected = t == current, onClick = { pick(i) },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label, fontSize = 11.sp, fontWeight = if (t == current) FontWeight.SemiBold else FontWeight.Normal) },
                        colors = colors,
                    )
                }
            }
        }
    }
}

private enum class Sort(val label: String) { Added("Recently Added"), Title("Title"), Year("Year") }

/** Shows or Movies: every poster in a grid, with the count and a sort menu. */
@Composable
private fun Browse(model: AppModel, shows: Boolean, onOpen: (String) -> Unit, onSettings: (() -> Unit)?) {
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
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        state = grid,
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
    // The big title scrolls away; a compact bar takes its place, so the page always says where it is.
    val collapsed by remember { androidx.compose.runtime.derivedStateOf { grid.firstVisibleItemIndex > 0 } }
    val barAlpha by androidx.compose.animation.core.animateFloatAsState(if (collapsed) 1f else 0f, androidx.compose.animation.core.tween(180), label = "bar")
    if (barAlpha > 0f) {
        Row(
            Modifier.fillMaxWidth().graphicsLayer { alpha = barAlpha }.background(Color.Black.copy(alpha = 0.92f)).statusBarsPadding()
                .padding(horizontal = gutter).height(52.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (shows) "Shows" else "Movies", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
            Text(Sort.entries[sort].label, fontSize = 13.sp, color = Color.White.copy(alpha = 0.55f))
        }
    }
    }
}

@Composable
private fun SortMenu(selected: Sort, select: (Sort) -> Unit) {
    Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Sort.entries.forEach { s ->
            FilterChip(
                selected = s == selected, onClick = { select(s) },
                label = { Text(s.label, fontSize = 14.sp) },
                shape = RoundedCornerShape(10.dp),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = Color.Transparent, labelColor = Color.White.copy(alpha = 0.75f),
                    selectedContainerColor = Color.White, selectedLabelColor = Color.Black,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true, selected = s == selected, borderColor = Color.White.copy(alpha = 0.25f), selectedBorderColor = Color.White,
                ),
            )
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
    val words = q.lowercase().split(whitespace).filter { it.isNotEmpty() }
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
    // What TMDB found that the library doesn't hold: tapping one offers to add it.
    val elsewhere = if (words.isEmpty()) emptyList() else tmdbHits.filter { model.torrentFor(it.id, it.isSeries) == null }
    var sheet by remember { mutableStateOf<dev.player.tv.data.TmdbTitle?>(null) }
    sheet?.let { t -> PhoneRelatedSheet(model, t, onDismiss = { sheet = null }, onAdded = { hash -> sheet = null; onOpen(hash) }) }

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
                TextField(
                    query, { query = it }, Modifier.padding(top = 14.dp).fillMaxWidth().focusRequester(focus),
                    placeholder = { Text("Shows and movies", fontSize = 17.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = { if (query.isNotEmpty()) Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.clip(CircleShape).clickable { query = "" }.padding(4.dp)) },
                    singleLine = true, shape = RoundedCornerShape(28.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color(0xFF1C1C1E), unfocusedContainerColor = Color(0xFF1C1C1E),
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Color.White,
                        focusedLeadingIconColor = Color.White.copy(alpha = 0.6f), unfocusedLeadingIconColor = Color.White.copy(alpha = 0.6f),
                        focusedTrailingIconColor = Color.White.copy(alpha = 0.6f), unfocusedTrailingIconColor = Color.White.copy(alpha = 0.6f),
                        focusedPlaceholderColor = Color.White.copy(alpha = 0.4f), unfocusedPlaceholderColor = Color.White.copy(alpha = 0.4f),
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                )
                Text(
                    when {
                        words.isEmpty() -> "Find shows and movies by title, original title or release name."
                        results.isEmpty() && elsewhere.isNotEmpty() -> "Nothing in your library matches “$q”"
                        results.isEmpty() -> "Nothing matches “$q”"
                        results.size == 1 -> "1 result"
                        else -> "${results.size} results"
                    },
                    fontSize = 14.sp, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(top = 14.dp),
                )
            }
        }
        items(results, key = { it.hash }) { t -> Poster(t, Modifier.fillMaxWidth()) { onOpen(t.hash) } }
        if (elsewhere.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "elsewhere") {
                Text("Not in Your Library", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(top = 10.dp))
            }
            items(elsewhere, key = { (if (it.isSeries) "tv" else "movie") + it.id }) { t -> ElsewherePoster(t) { sheet = t } }
        }
    }
}

/** A TMDB title the library doesn't hold: its poster, and the year beneath. */
@Composable
private fun ElsewherePoster(item: dev.player.tv.data.TmdbTitle, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(Color(0xFF1C1C1E))) {
            dev.player.tv.ui.RemoteImage(item.posterUrl ?: item.backdropUrl, Modifier.fillMaxSize())
        }
        Text(item.title, fontSize = 14.sp, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(listOfNotNull(if (item.isSeries) "Show" else "Movie", item.year?.toString()).joinToString(" · "), fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f))
    }
}

// Split the query on every keystroke: compiled once.
private val whitespace = Regex("\\s+")
