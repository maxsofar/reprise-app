package dev.reprise.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.player.tv.data.GoogleSignIn
import dev.player.tv.data.MediaSource
import dev.player.tv.data.Release
import dev.player.tv.data.ServerDiscovery
import dev.player.tv.data.SyncState
import dev.player.tv.data.Torrent
import dev.player.tv.data.UpNextItem
import dev.player.tv.data.formatTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.net.URI

private val secondary = Color(0xFF9A9AA0)

private sealed interface Screen {
    data object Home : Screen
    data class Title(val hash: String) : Screen
    data object Settings : Screen
}

fun main() = application {
    val scope = rememberCoroutineScope()
    val model = remember { Model(scope) }
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }

    Window(
        onCloseRequest = { model.close(); exitApplication() },
        title = "Reprise",
        state = rememberWindowState(size = DpSize(1180.dp, 800.dp)),
        onPreviewKeyEvent = {
            if (it.type == KeyEventType.KeyDown && it.key == Key.Escape && screen != Screen.Home) { screen = Screen.Home; true } else false
        },
    ) {
        androidx.compose.runtime.LaunchedEffect(Unit) {
            // The native window may take a moment to exist.
            repeat(20) { if (window.windowHandle == 0L) delay(100) }
            darkTitleBar(window.windowHandle)
        }
        MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF9E8FEB), background = Color.Black, surface = Color.Black)) {
            Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
                Column {
                    model.message?.let { text ->
                        Row(Modifier.fillMaxWidth().background(Color(0xFF3A2A12)).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(text, Modifier.weight(1f), fontSize = 13.sp)
                            TextButton(onClick = { model.message = null }) { Text("Dismiss") }
                        }
                    }
                    if (model.config == null && screen != Screen.Settings) Setup(model)
                    else when (val s = screen) {
                        Screen.Home -> Home(model, open = { screen = Screen.Title(it.hash) }, settings = { screen = Screen.Settings })
                        is Screen.Title -> model.torrents.firstOrNull { it.hash == s.hash }?.let { TitlePage(model, it) { screen = Screen.Home } }
                        Screen.Settings -> SettingsPage(model) { screen = Screen.Home }
                    }
                }
            }
        }
    }
}

@Composable
private fun Home(model: Model, open: (Torrent) -> Unit, settings: () -> Unit) {
    val scope = rememberCoroutineScope()
    LazyVerticalGrid(
        GridCells.Adaptive(160.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(32.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Reprise", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                model.playing?.let { Text("Playing in mpv: $it", color = secondary, fontSize = 13.sp, maxLines = 1) }
                TextButton(onClick = { scope.launch { model.refresh() } }, enabled = !model.loading) { Text(if (model.loading) "Loading…" else "Refresh") }
                TextButton(onClick = settings) { Text("Settings") }
            }
        }
        if (model.upNext.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { ContinueWatching(model) }
        item(span = { GridItemSpan(maxLineSpan) }) { Heading(if (model.torrents.isEmpty() && !model.loading) "Your library is empty" else "Library") }
        items(model.torrents, key = { it.hash }) { torrent ->
            Hovering(onClick = { open(torrent) }) {
                Picture(torrent.info.posterUrl, Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)))
                Text(torrent.info.title, Modifier.padding(top = 8.dp), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                torrent.info.year?.let { Text(it.toString(), fontSize = 12.sp, color = secondary) }
            }
        }
    }
}

@Composable
private fun ContinueWatching(model: Model) {
    val row = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Heading("Continue Watching")
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { scope.launch { row.animateScrollToItem(maxOf(0, row.firstVisibleItemIndex - 3)) } }, enabled = row.canScrollBackward) { Text("‹", fontSize = 22.sp) }
            TextButton(onClick = { scope.launch { row.animateScrollToItem(row.firstVisibleItemIndex + 3) } }, enabled = row.canScrollForward) { Text("›", fontSize = 22.sp) }
        }
        LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            items(model.upNext, key = { it.group }) { item -> ContinueCard(model, item) }
        }
    }
}

@Composable
private fun ContinueCard(model: Model, item: UpNextItem) {
    val info = model.torrentOf(item)?.info
    val episode = Release.episodeNumber(item.fileName)?.let { "S${it.season} · E${it.episode}" }
    val line = if (item.isNextEpisode) listOfNotNull("Up Next", episode).joinToString(" · ")
    else listOfNotNull(episode, Release.timeLeft(item.record.duration - item.record.position)).joinToString(" · ")
    Column(Modifier.width(280.dp)) {
        Hovering(onClick = { model.play(item) }) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))) {
                Picture(info?.backdropUrl?.replace("/w1280/", "/w780/") ?: info?.posterUrl, Modifier.fillMaxSize())
                if (item.fraction > 0) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(10.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x66FFFFFF))) {
                    Box(Modifier.fillMaxWidth(item.fraction.toFloat()).fillMaxHeight().background(Color.White))
                }
            }
            Text(info?.title ?: item.record.collectionTitle ?: item.fileName, Modifier.padding(top = 8.dp), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(line, Modifier.weight(1f), fontSize = 12.sp, color = secondary, maxLines = 1)
            Text("Remove", Modifier.clickable { model.forget(item) }.padding(4.dp), fontSize = 12.sp, color = secondary)
        }
    }
}

@Composable
private fun TitlePage(model: Model, torrent: Torrent, back: () -> Unit) {
    LaunchedEffect(torrent.hash) { model.loadFiles(torrent) }
    val files = model.files(torrent)
    val info = torrent.info
    val current = model.upNext.firstOrNull { (it.source as? MediaSource.TorrentItem)?.hash?.lowercase() == torrent.hash }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Box(Modifier.fillMaxWidth().height(420.dp)) {
                Picture(info.backdropUrl ?: info.posterUrl, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color.Black)))
                TextButton(onClick = back, Modifier.padding(16.dp).clip(RoundedCornerShape(50)).background(Color(0x99000000))) { Text("‹ Back", color = Color.White) }
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 40.dp).widthIn(max = 720.dp)) {
                    Text(info.title, fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold)
                    info.year?.let { Text(it.toString(), color = secondary) }
                    info.overview?.let { Text(it, Modifier.padding(top = 8.dp), fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                    Button(
                        onClick = { current?.let(model::play) ?: files.firstOrNull()?.let { model.play(torrent, it) } },
                        enabled = current != null || files.isNotEmpty(),
                        modifier = Modifier.padding(top = 14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                    ) { Text(if (current == null) "Play" else if (current.isNextEpisode) "Play next" else "Resume", fontWeight = FontWeight.SemiBold) }
                }
            }
            if (files.isEmpty()) Text("Reading the file list…", Modifier.padding(40.dp), color = secondary)
        }
        items(files, key = { it.id }) { file ->
            val record = model.record(MediaSource.TorrentItem(torrent.hash, file.id))
            Column(Modifier.fillMaxWidth().clickable { model.play(torrent, file) }.padding(horizontal = 40.dp, vertical = 10.dp)) {
                Text(file.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val state = when {
                    record == null -> null
                    record.isFinished -> "Watched"
                    record.isResumable -> "${formatTime(record.position)} of ${formatTime(record.duration)}"
                    else -> null
                }
                state?.let { Text(it, fontSize = 12.sp, color = secondary) }
            }
        }
        item { Spacer(Modifier.height(40.dp)) }
    }
}

@Composable
private fun Setup(model: Model) {
    Column(Modifier.fillMaxSize().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text("Welcome to Reprise", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text("Where is your TorrServer?", Modifier.padding(top = 8.dp, bottom = 20.dp), color = secondary)
        Column(Modifier.widthIn(max = 420.dp)) { ServerForm(model) }
    }
}

@Composable
private fun ServerForm(model: Model) {
    var address by remember { mutableStateOf(model.settings["server"]) }
    var user by remember { mutableStateOf(model.settings["username"]) }
    var password by remember { mutableStateOf(model.settings["password"]) }
    var found by remember { mutableStateOf<List<String>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val action = rememberAction()
    Field("Server address", address) { address = it }
    Field("Username (if the server asks for one)", user) { user = it }
    Field("Password", password, secret = true) { password = it }
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = { action.run { model.setServer(address, user, password) } }, enabled = !action.busy) { Text(if (action.busy) "Connecting…" else "Connect") }
        OutlinedButton(enabled = !scanning, onClick = {
            scope.launch {
                scanning = true
                found = emptyList()
                try {
                    ServerDiscovery.scan().collect { if (it.kind.name == "TorrServer") found = found + it.address }
                } finally { scanning = false }
            }
        }) { Text(if (scanning) "Searching…" else "Find on my network") }
    }
    found.forEach { TextButton(onClick = { address = it }) { Text(it) } }
    action.error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 13.sp) }
}

@Composable
private fun SettingsPage(model: Model, back: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(40.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = back) { Text("‹ Back") }
        Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Heading("TorrServer")
            ServerForm(model)
            Spacer(Modifier.height(16.dp))
            SyncSettings(model)
            Spacer(Modifier.height(16.dp))
            PlayerSettings(model)
        }
    }
}

@Composable
private fun SyncSettings(model: Model) {
    val action = rememberAction()
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<GoogleSignIn.DeviceCode?>(null) }
    var waiting by remember { mutableStateOf<Job?>(null) }
    var server by remember { mutableStateOf(model.settings["syncAddress"]) }
    var token by remember { mutableStateOf(model.settings["syncToken"]) }
    var folder by remember { mutableStateOf(model.settings["folderUrl"]) }
    var user by remember { mutableStateOf(model.settings["folderUser"]) }
    var password by remember { mutableStateOf(model.settings["folderPassword"]) }
    var shown by remember { mutableStateOf(model.syncKind) }

    Heading("Progress sync")
    val state = when (val s = model.syncState) {
        SyncState.Off -> "Off: your place in each video stays on this PC."
        SyncState.Syncing -> "Syncing…"
        is SyncState.Synced -> "Synced."
        is SyncState.Failed -> "Sync failed: ${s.message}"
    }
    Text(state, color = secondary, fontSize = 13.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("off" to "Off", "drive" to "Google Drive", "server" to "Sync server", "folder" to "WebDAV folder").forEach { (kind, name) ->
            FilterChip(selected = shown == kind, onClick = {
                shown = kind
                waiting?.cancel(); code = null
                if (kind == "off") action.run { model.stopSync() }
            }, label = { Text(name) })
        }
    }
    when (shown) {
        "drive" -> if (!model.google.configured) Text("This build has no Google sign-in.", color = secondary) else {
            Button(onClick = {
                waiting?.cancel()
                waiting = scope.launch {
                    try {
                        val c = model.google.start()
                        code = c
                        runCatching { Desktop.getDesktop().browse(URI(c.url)) }
                        model.finishDrive(c)
                        code = null
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        code = null
                        model.message = "Google sign-in failed: ${e.message}"
                    }
                }
            }) { Text("Sign in with Google") }
            code?.let {
                SelectionContainer { Text("Enter the code ${it.userCode} at ${it.url}", fontSize = 16.sp) }
            }
        }
        "server" -> {
            Field("Sync server address", server) { server = it }
            Field("Token", token, secret = true) { token = it }
            Button(onClick = { action.run { model.setSyncServer(server, token) } }, enabled = !action.busy) { Text("Save") }
        }
        "folder" -> {
            Field("Folder address", folder) { folder = it }
            Field("Username", user) { user = it }
            Field("Password", password, secret = true) { password = it }
            Button(onClick = { action.run { model.setSyncFolder(folder, user, password) } }, enabled = !action.busy) { Text("Save") }
        }
    }
    action.error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 13.sp) }
}

@Composable
private fun PlayerSettings(model: Model) {
    var mpv by remember { mutableStateOf(model.settings["mpv"]) }
    var audio by remember { mutableStateOf(model.settings["audioLanguage"]) }
    var subtitles by remember { mutableStateOf(model.settings["subtitleLanguage"]) }
    Heading("Player")
    val found = Mpv.find(mpv)
    Text(found?.let { "Using ${it.absolutePath}" } ?: "mpv isn't found. Install it, or choose its program file.", color = secondary, fontSize = 13.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = {
            val dialog = FileDialog(null as Frame?, "Choose mpv", FileDialog.LOAD)
            dialog.isVisible = true
            dialog.file?.let { mpv = dialog.directory + it; model.settings["mpv"] = mpv; model.message = null }
        }) { Text("Choose mpv…") }
        TextButton(onClick = { runCatching { Desktop.getDesktop().browse(URI("https://mpv.io/installation/")) } }) { Text("How to install") }
    }
    Field("Preferred audio language (for example en or ru)", audio) { audio = it; model.settings["audioLanguage"] = it.trim() }
    Field("Preferred subtitle language (empty: none)", subtitles) { subtitles = it; model.settings["subtitleLanguage"] = it.trim() }
}

/** A button's work: busy while it runs, and what went wrong. */
private class Action(private val scope: kotlinx.coroutines.CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun run(work: suspend () -> Unit) {
        scope.launch {
            busy = true
            error = null
            try {
                work()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = e.message ?: e.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun rememberAction(): Action {
    val scope = rememberCoroutineScope()
    return remember { Action(scope) }
}

@Composable
private fun Field(label: String, value: String, secret: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(
        value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    )
}

@Composable
private fun Heading(text: String) = Text(text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

/** Grows a little under the mouse, as cards do on the TV under the remote. */
@Composable
private fun Hovering(onClick: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    Column(Modifier.scale(if (hovered) 1.04f else 1f).hoverable(source).clickable(source, indication = null, onClick = onClick), content = content)
}
