package dev.player.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.movies
import dev.player.tv.shows
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Date

/** Icons the core set doesn't have (Material's Tv and Movie). */
object Glyphs {
    val Tv = glyph("Tv", "M21,3H3c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h5v2h8v-2h5c1.1,0 1.99,-0.9 1.99,-2L23,5c0,-1.1 -0.9,-2 -2,-2zM21,17H3V5h18v12z")
    val Movie = glyph("Movie", "M18,4l2,4h-3l-2,-4h-2l2,4h-3l-2,-4H8l2,4H7L5,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V4h-4z")

    private fun glyph(name: String, path: String) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()
}

/** The menu's sections, in its order. */
enum class Tab(val label: String, val icon: ImageVector) {
    Search("Search", Icons.Filled.Search),
    Home("Home", Icons.Filled.Home),
    Shows("Shows", Glyphs.Tv),
    Movies("Movies", Glyphs.Movie),
    Settings("Settings", Icons.Filled.Settings),
}

/** Puts a page's "‹ ⌂ Home" pill where the page wants it. */
typealias NavSlot = @Composable (Modifier) -> Unit

/**
 * The library: a page per tab, the menu that slides over it, and a title's page over both.
 * The tabs stay composed under a title's page, so Back returns to the same card.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun App(model: AppModel, onPlay: (PlayRequest) -> Unit) {
    var tab by rememberSaveable { mutableStateOf(if (model.isConfigured) Tab.Home else Tab.Settings) }
    var title by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val shellFocus = remember { FocusRequester() }
    val view = LocalView.current
    var shellHasFocus by remember { mutableStateOf(false) }

    BackHandler(enabled = title != null) { title = null }
    LaunchedEffect(title) {
        if (title == null) {
            withFrameNanos { }
            // Removing the page took Android's focus off the whole view too; without taking it back
            // the next press would only do that, and seem lost.
            if (!view.hasFocus()) view.requestFocus()
            // Usually focus is already back where it was; asking again would send it on a detour.
            if (!shellHasFocus) runCatching { shellFocus.requestFocus() }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (title == null) 1f else 0f }
                .focusRequester(shellFocus)
                .onFocusChanged { shellHasFocus = it.hasFocus }
                // Hidden under a title's page: the remote mustn't wander into it.
                .focusProperties { enter = { if (title != null) FocusRequester.Cancel else FocusRequester.Default } }
                .focusRestorer()
        ) {
            TabShell(
                model = model,
                tab = tab,
                active = title == null,
                onTab = { tab = it; scope.launch { model.refresh() } },
                onOpen = { title = it },
                onPlay = onPlay,
            )
        }
        title?.let { hash -> TitleScreen(model, hash, onPlay = onPlay, onClose = { title = null }) }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TabShell(
    model: AppModel,
    tab: Tab,
    active: Boolean,
    onTab: (Tab) -> Unit,
    onOpen: (String) -> Unit,
    onPlay: (PlayRequest) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val pageFocus = remember { FocusRequester() }
    val pages = rememberSaveableStateHolder()

    // Back on a page opens the menu, as in the TV app; Back again (menu open) leaves the app.
    BackHandler(enabled = active && !menuOpen) { menuOpen = true }
    LaunchedEffect(menuOpen) {
        if (!menuOpen && active) {
            withFrameNanos { }
            runCatching { pageFocus.requestFocus() }
        }
    }

    val nav: NavSlot = { modifier -> NavPill(tab.label, tab.icon, { menuOpen = true }, modifier) }
    val open: (String) -> Unit = onOpen

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(pageFocus)
                .focusProperties { enter = { if (menuOpen) FocusRequester.Cancel else FocusRequester.Default } }
                .focusRestorer()
        ) {
            pages.SaveableStateProvider(tab.name) {
                when (tab) {
                    Tab.Home -> HomePage(model, active && !menuOpen, nav, { open(it.hash) }, onPlay, onTab)
                    Tab.Shows -> LibraryGrid("Shows", model.shows, model, nav, { open(it.hash) }, "Shows from TorrServer appear here.")
                    Tab.Movies -> LibraryGrid("Movies", model.movies, model, nav, { open(it.hash) }, "Movies from TorrServer appear here.")
                    Tab.Search -> SearchPage(model, nav, { open(it.hash) })
                    Tab.Settings -> SettingsScreen(model, nav)
                }
            }
        }

        AnimatedVisibility(visible = menuOpen, enter = fadeIn(tween(220)), exit = fadeOut(tween(220))) {
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xB3000000), 0.55f to Color(0x33000000))))
        }
        AnimatedVisibility(
            visible = menuOpen,
            enter = slideInHorizontally(tween(280)) { -it / 4 } + fadeIn(tween(220)),
            exit = slideOutHorizontally(tween(220)) { -it / 4 } + fadeOut(tween(180)),
            modifier = Modifier.padding(start = 24.dp, top = 20.dp),
        ) {
            Menu(
                model = model,
                current = tab,
                onSelect = { t ->
                    menuOpen = false
                    if (t != tab) onTab(t)
                },
                onClose = { menuOpen = false },
            )
        }
    }
}

/** The floating panel: app and time on top, then the sections. Right (or OK) closes it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Menu(model: AppModel, current: Tab, onSelect: (Tab) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val currentItem = remember { FocusRequester() }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(10_000)
            value = System.currentTimeMillis()
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { currentItem.requestFocus() }
    }

    Column(
        Modifier
            .width(232.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(AppColors.panel)
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight) { onClose(); true } else false
            }
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(10.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).clip(CircleShape).background(Color(0x40FFFFFF)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color.White)
            }
            Spacer(Modifier.width(10.dp))
            Text("Player", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(android.text.format.DateFormat.getTimeFormat(context).format(Date(now)),
                style = MaterialTheme.typography.bodySmall, color = Color(0xCCFFFFFF))
        }
        Text(model.syncState.description, style = MaterialTheme.typography.labelSmall, color = AppColors.secondaryText,
            maxLines = 1, modifier = Modifier.padding(start = 46.dp, bottom = 10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Tab.entries.forEach { t ->
                MenuItem(t, selected = t == current, onClick = { onSelect(t) },
                    modifier = if (t == current) Modifier.focusRequester(currentItem) else Modifier)
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun MenuItem(tab: Tab, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color(0x24FFFFFF) else Color.Transparent,
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(Color(0x33808080)), contentAlignment = Alignment.Center) {
                Icon(tab.icon, contentDescription = null, modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(tab.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}
