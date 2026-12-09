package dev.player.tv.phone

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.data.FileArt
import dev.player.tv.data.FileEntry
import dev.player.tv.data.LocalVolume
import dev.player.tv.data.MediaSource
import dev.player.tv.data.Release
import dev.player.tv.data.SmbPool
import dev.player.tv.data.SmbServer
import dev.player.tv.data.VideoFiles
import dev.player.tv.ui.Place
import dev.player.tv.ui.RemoteImage
import dev.player.tv.ui.fileDetail
import dev.player.tv.ui.list
import dev.player.tv.ui.openablePins
import dev.player.tv.ui.pin
import dev.player.tv.ui.pinWhere
import dev.player.tv.ui.sameName
import dev.player.tv.ui.smbProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private val Card = Color(0xFF1C1C1E)

/**
 * Files on a phone or tablet: videos on the device and its drives, and on network (SMB) shares,
 * folder by folder. Back goes up a folder, then out to the list of places.
 */
@Composable
fun PhoneFiles(model: AppModel, onPlay: (PlayRequest) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember { mutableStateOf(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val gutter = if (LocalConfiguration.current.screenWidthDp >= 600) 32.dp else 16.dp

    var place by remember { mutableStateOf<Place?>(null) }
    var path by remember { mutableStateOf("") }
    /** Where this visit started: "" from a place's row, the folder itself from a pin. Back goes out from there. */
    var base by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf<List<FileEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var volumes by remember { mutableStateOf<List<LocalVolume>?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    fun open(p: Place, at: String = "") { place = p; path = at; base = at }
    fun up() { if (path != base) path = VideoFiles.parent(path) else place = null }
    BackHandler(enabled = place != null || adding) { if (adding) adding = false else up() }

    LaunchedEffect(granted, place == null, reload) {
        if (granted && place == null) volumes = withContext(Dispatchers.IO) {
            model.localVideos.refresh()
            runCatching { model.localVideos.volumes() }.getOrDefault(emptyList())
        }
    }
    LaunchedEffect(place, path, reload) {
        val p = place ?: run { entries = null; error = null; return@LaunchedEffect }
        entries = null; error = null
        try { entries = withContext(Dispatchers.IO) { list(model, p, path) } }
        catch (e: Exception) { if (e is CancellationException) throw e; error = smbProblem(e) }
    }

    // What each name is on TMDB, looked up in the background: rows get pictures as answers come.
    val named = remember(entries) { entries.orEmpty().associate { it.path to FileArt.guessPath(it.path, !it.isFolder) } }
    var media by remember(entries) { mutableStateOf(emptySet<String>()) }
    val guesses = named.mapValues { (p, g) -> g?.takeIf { it.isRelease || p in media } }
    LaunchedEffect(named) {
        val p = place ?: return@LaunchedEffect
        val looks = Semaphore(3)
        named.forEach { (path, g) ->
            if (g == null) return@forEach
            launch {
                if (!g.isRelease) {
                    val inside = runCatching { looks.withPermit { withContext(Dispatchers.IO) { list(model, p, path) } } }.getOrNull()
                    if (inside == null || !FileArt.holdsMedia(inside)) return@launch
                    media = media + path
                }
                model.loadFileTitle(g)
            }
        }
    }
    val seasons = entries.orEmpty().filter { !it.isFolder }.mapNotNull { e ->
        val show = guesses[e.path]?.let(model::fileTitle)?.takeIf { it.isSeries } ?: return@mapNotNull null
        Release.episodeNumber(e.path)?.let { show.id to it.season }
    }.toSet()
    LaunchedEffect(seasons) { seasons.forEach { (id, season) -> launch { model.loadSeason(id, season) } } }

    val title = when {
        adding -> "Add Computer or NAS"
        place != null -> if (path.isEmpty()) place!!.name else path.substringAfterLast('/')
        else -> "Files"
    }
    val subtitle = place?.takeIf { path.isNotEmpty() }?.let { "${it.name} / ${VideoFiles.parent(path).replace("/", " / ")}".trimEnd(' ', '/') }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = gutter, end = gutter, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(Modifier.statusBarsPadding().padding(top = 14.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (place != null || adding) {
                        Box(
                            Modifier.padding(end = 10.dp).size(40.dp).clip(CircleShape).clickable { if (adding) adding = false else up() },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White) }
                    }
                    Text(title, fontSize = if (place == null && !adding) 32.sp else 24.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                subtitle?.let { Text(it, fontSize = 13.sp, color = Color.White.copy(alpha = 0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
            }
        }

        when {
            adding -> item { AddShare(model) { adding = false } }

            place == null -> {
                val pins = openablePins(model, volumes)
                if (pins.isNotEmpty()) {
                    item { Heading("Pinned") }
                    items(pins, key = { "p:" + it.first.id }) { (pin, at) ->
                        Row(pin.name, pinWhere(pin, at), Icons.Rounded.Star, chevron = true) { open(at, pin.path) }
                    }
                }
                item { Heading("On This Device") }
                when {
                    !granted -> item { Row("Allow Access to Videos", "To show the videos on this device and its drives", Icons.Rounded.Folder) { askPermission.launch(permission) } }
                    volumes == null -> item { Note("Looking for videos…") }
                    volumes!!.isEmpty() -> item { Note("No videos on this device or a drive.") }
                    else -> items(volumes!!, key = { "v:" + it.id }) { v -> Row(v.name, null, Icons.Rounded.Storage) { open(Place.Local(v)) } }
                }
                item { Heading("Network") }
                items(model.smbServers, key = { "s:" + it.id }) { s ->
                    Row(s.name, if (s.user.isBlank()) "Guest" else s.user, Icons.Rounded.Computer) { open(Place.Share(s)) }
                }
                item { Row("Add Computer or NAS", "Its shared folders (SMB), as in Finder or Explorer", Icons.Rounded.Add) { adding = true } }
            }

            error != null -> {
                pinCard(place, path, model)
                item { Note(error!!) }
                item { Row("Try Again", null, Icons.Rounded.Refresh) { reload++ } }
                forget(place, path, model) { place = null }
            }

            entries == null -> item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), color = Color.White.copy(alpha = 0.7f), strokeWidth = 2.dp) } }

            else -> {
                val list = entries!!
                pinCard(place, path, model)
                if (list.isEmpty()) item { Note("No videos or folders here.") }
                items(list, key = { it.path }) { e ->
                    val found = guesses[e.path]?.let(model::fileTitle)
                    val number = if (e.isFolder || found?.isSeries != true) null else Release.episodeNumber(e.path)
                    val still = if (number != null && found != null) model.tmdbEpisode(found.id, number.season, number.episode)?.stillUrl else null
                    val art = still ?: found?.backdropUrl ?: found?.posterUrl
                    if (e.isFolder) {
                        val about = found?.let { t -> listOfNotNull(t.title.takeIf { _ -> !sameName(t.title, e.name) }, t.year?.toString()).joinToString(" · ") }
                        Row(e.name, about, Icons.Rounded.Folder, art, chevron = true) { path = e.path }
                    } else {
                        Row(e.name, fileDetail(model, e), Icons.Rounded.Movie, art) {
                            val folder = if (path.isEmpty()) place!!.name else path.substringAfterLast('/')
                            onPlay(PlayRequest(MediaSource.Url(e.url!!), e.name, folder))
                        }
                    }
                }
                forget(place, path, model) { place = null }
            }
        }
    }
}

/** Above a folder's listing: pins it to the top of Files, or unpins it. */
private fun androidx.compose.foundation.lazy.LazyListScope.pinCard(place: Place?, path: String, model: AppModel) {
    if (place == null || path.isEmpty()) return
    val pin = place.pin(path)
    item(key = "pin") {
        val pinned = model.pinnedFolders.any { it.id == pin.id }
        Row(if (pinned) "Unpin This Folder" else "Pin This Folder", if (pinned) "Pinned to the top of Files" else null,
            Icons.Rounded.Star) { model.togglePin(pin) }
    }
    item(key = "library") {
        val inLibrary = model.libraryFolders.any { it.id == pin.id }
        Row(if (inLibrary) "Remove from Library" else "Add to Library",
            if (inLibrary) "Its films and shows are in the library" else "Films and shows found here join the library",
            Icons.Rounded.Add) { model.toggleLibraryFolder(pin) }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.forget(place: Place?, path: String, model: AppModel, done: () -> Unit) {
    val share = place as? Place.Share ?: return
    if (path.isNotEmpty()) return
    item { Spacer(Modifier.height(12.dp)) }
    item { Row("Remove ${share.server.name}", "Forgets it and its password on this device", Icons.Rounded.Delete) { model.removeSmbServer(share.server); done() } }
}

@Composable
private fun Heading(text: String) = Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))

@Composable
private fun Note(text: String) = Text(text, fontSize = 14.sp, color = Color.White.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 6.dp))

/** A place, folder or video: a card with its picture (from TMDB, when known) or an icon. */
@Composable
private fun Row(title: String, detail: String?, icon: ImageVector, art: String? = null, chevron: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 96.dp, height = 54.dp).takeIf { art != null }?.clip(RoundedCornerShape(8.dp)) ?: Modifier.size(54.dp), contentAlignment = Alignment.Center) {
            if (art != null) RemoteImage(art, Modifier.fillMaxSize()) else Icon(icon, contentDescription = null, tint = Color.White.copy(alpha = 0.75f), modifier = Modifier.size(26.dp))
        }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrEmpty()) Text(detail, fontSize = 13.sp, color = Color.White.copy(alpha = 0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        if (chevron) Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Color.White.copy(alpha = 0.35f))
    }
}

@Composable
private fun AddShare(model: AppModel, done: () -> Unit) {
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val colors = TextFieldDefaults.colors(
        focusedContainerColor = Card, unfocusedContainerColor = Card, errorContainerColor = Card,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Color.White,
        focusedLabelColor = Color.White.copy(alpha = 0.7f), unfocusedLabelColor = Color.White.copy(alpha = 0.5f),
        focusedPlaceholderColor = Color.White.copy(alpha = 0.3f), unfocusedPlaceholderColor = Color.White.copy(alpha = 0.3f),
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextField(host, { host = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Server") }, placeholder = { Text("192.168.1.20 or nas.local") },
            singleLine = true, shape = RoundedCornerShape(16.dp), colors = colors, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        TextField(user, { user = it.trim() }, Modifier.fillMaxWidth(), label = { Text("User name") }, placeholder = { Text("empty for a guest") },
            singleLine = true, shape = RoundedCornerShape(16.dp), colors = colors, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
        TextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true, shape = RoundedCornerShape(16.dp),
            colors = colors, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        problem?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 14.sp) }
        Button(
            onClick = {
                working = true; problem = null
                val server = SmbServer(host.removePrefix("smb://").trim('/', '\\'), user, password)
                scope.launch {
                    try { model.addSmbServer(server); done() }
                    catch (e: Exception) { if (e is CancellationException) throw e; problem = smbProblem(e) }
                    finally { working = false }
                }
            },
            enabled = host.isNotBlank() && !working, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black, disabledContainerColor = Color.White.copy(alpha = 0.18f), disabledContentColor = Color.White.copy(alpha = 0.5f)),
        ) { if (working) CircularProgressIndicator(Modifier.size(20.dp), color = Color.Black, strokeWidth = 2.dp) else Text("Connect", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
        Text("Windows, macOS, Linux (Samba) and most NAS boxes share folders over SMB. The password is encrypted and kept on this device only.",
            fontSize = 13.sp, color = Color.White.copy(alpha = 0.5f))
    }
}
