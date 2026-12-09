package dev.player.tv.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.data.FileArt
import dev.player.tv.data.FileEntry
import dev.player.tv.data.LocalVolume
import dev.player.tv.data.MediaSource
import dev.player.tv.data.Release
import dev.player.tv.data.PinnedFolder
import dev.player.tv.data.SmbPool
import dev.player.tv.data.SmbServer
import dev.player.tv.data.VideoFiles
import dev.player.tv.data.formatBytes
import dev.player.tv.data.formatTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Where Files is browsing: one of the TV's volumes, or a network share. */
internal sealed interface Place {
    val name: String

    data class Local(val volume: LocalVolume) : Place {
        override val name get() = volume.name
    }

    data class Share(val server: SmbServer) : Place {
        override val name get() = server.name
    }
}

/**
 * Files: videos on the TV's own storage and USB drives, and on network (SMB) shares, browsed
 * folder by folder. Back goes up a folder, then out to the list of places.
 */
@Composable
fun FilesPage(model: AppModel, active: Boolean, nav: NavSlot, onPlay: (PlayRequest) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember { mutableStateOf(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }

    var place by remember { mutableStateOf<Place?>(null) }
    var path by remember { mutableStateOf("") }
    /** Where this visit started: "" from a place's row, the folder itself from a pin. Back goes out from there. */
    var base by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf<List<FileEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var volumes by remember { mutableStateOf<List<LocalVolume>?>(null) }
    /** The row to land on: the folder just come back out of, else the first. */
    var focusPath by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }

    fun open(p: Place, at: String = "") { focusPath = null; place = p; path = at; base = at }
    fun up() {
        focusPath = when {
            path.isEmpty() -> (place as? Place.Share)?.server?.id ?: (place as? Place.Local)?.volume?.id
            path == base -> place?.pin(path)?.id
            else -> path
        }
        if (path != base) path = VideoFiles.parent(path) else place = null
    }

    BackHandler(enabled = active && (place != null || adding)) {
        if (adding) { adding = false; focusPath = "add" } else up()
    }

    // The TV's volumes, read again each visit to the top (a drive plugged in since).
    LaunchedEffect(granted, place == null, reload) {
        if (granted && place == null) volumes = withContext(Dispatchers.IO) {
            model.localVideos.refresh()
            runCatching { model.localVideos.volumes() }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(place, path, reload) {
        val p = place ?: run { entries = null; error = null; return@LaunchedEffect }
        entries = null
        error = null
        try {
            entries = withContext(Dispatchers.IO) { list(model, p, path) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            error = smbProblem(e)
        }
    }

    // Focus a row once there's something to show.
    LaunchedEffect(place, path, adding, entries, volumes, model.smbServers.size, active) {
        if (!active) return@LaunchedEffect
        // After the menu closing hands focus to the page (its pill), on the frame after.
        withFrameNanos { }
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }

    // What each name in the listing is on TMDB, looked up in the background; rows get pictures as
    // answers come. A folder with a plain name ("Music", "Games") is looked up only once it's seen
    // to hold videos: TMDB has a film called nearly everything.
    val named = remember(entries) { entries.orEmpty().associate { it.path to FileArt.guessPath(it.path, !it.isFolder) } }
    var media by remember(entries) { mutableStateOf(emptySet<String>()) }
    val guesses = named.mapValues { (p, g) -> g?.takeIf { it.isRelease || p in media } }
    LaunchedEffect(named) {
        val p = place ?: return@LaunchedEffect
        val looks = kotlinx.coroutines.sync.Semaphore(3)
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
    val wide = guesses.values.any { g -> g != null && model.fileTitle(g) != null }
    // Episodes' own pictures: each season a listing's videos are in, once their show is known.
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
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Gutter, end = Gutter, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Column(Modifier.padding(bottom = 12.dp)) {
                nav(Modifier.padding(top = 24.dp).offset(x = 34.dp - Gutter))
                subtitle?.let {
                    Text(it, color = AppColors.secondaryText, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 18.dp))
                }
                Text(title, fontSize = 34.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = if (subtitle == null) 18.dp else 2.dp))
            }
        }

        when {
            adding -> item {
                AddShareForm(model, Modifier.focusRequester(focus)) { server ->
                    adding = false
                    focusPath = server.id
                }
            }

            place == null -> {
                // The row to land on: the place just come back out of, else the first one.
                val vols = volumes.orEmpty()
                val pins = openablePins(model, volumes)
                val target = focusPath ?: when {
                    pins.isNotEmpty() -> pins.first().first.id
                    !granted -> "allow"
                    vols.isNotEmpty() -> vols.first().id
                    model.smbServers.isNotEmpty() -> model.smbServers.first().id
                    else -> "add"
                }
                fun mark(id: String) = if (id == target) Modifier.focusRequester(focus) else Modifier
                if (pins.isNotEmpty()) {
                    item { Heading("Pinned") }
                    items(pins, key = { "p:" + it.first.id }) { (pin, p) ->
                        FileRow(Icons.Filled.Star, pin.name, pinWhere(pin, p), mark(pin.id)) { open(p, pin.path) }
                    }
                }
                item { Heading("On This TV") }
                when {
                    !granted -> item {
                        FileRow(Glyphs.Folder, "Allow Access to Videos", "To show the videos on this TV and its USB drives",
                            mark("allow")) { askPermission.launch(permission) }
                    }
                    volumes == null -> item { Note("Looking for videos…") }
                    volumes!!.isEmpty() -> item { Note("No videos on this TV or a USB drive. Plug a drive in, then come back here.") }
                    else -> items(vols, key = { "v:" + it.id }) { v ->
                        FileRow(Glyphs.Storage, v.name, null, mark(v.id)) { open(Place.Local(v)) }
                    }
                }
                item { Heading("Network") }
                items(model.smbServers, key = { "s:" + it.id }) { s ->
                    FileRow(Glyphs.Computer, s.name, if (s.user.isBlank()) "Guest" else s.user, mark(s.id)) { open(Place.Share(s)) }
                }
                item {
                    FileRow(Icons.Filled.Add, "Add Computer or NAS", "Its shared folders (SMB), as in Finder or Explorer",
                        mark("add")) { adding = true }
                }
            }

            error != null -> {
                pinRow(place, path, model)
                item { Note(error!!) }
                item { FileRow(Glyphs.Replay, "Try Again", null, Modifier.focusRequester(focus)) { reload++ } }
                forgetRow(place, path, model) { place = null; focusPath = "add" }
            }

            entries == null -> item { Note("Loading…") }

            else -> {
                val list = entries!!
                pinRow(place, path, model)
                if (list.isEmpty()) item { Note("No videos or folders here.") }
                val target = focusPath?.takeIf { f -> list.any { it.path == f } } ?: list.firstOrNull()?.path
                items(list, key = { it.path }) { e ->
                    val mod = if (e.path == target) Modifier.focusRequester(focus) else Modifier
                    val found = guesses[e.path]?.let(model::fileTitle)
                    val number = if (e.isFolder || found?.isSeries != true) null else Release.episodeNumber(e.path)
                    val still = if (number != null && found != null) model.tmdbEpisode(found.id, number.season, number.episode)?.stillUrl else null
                    val art = still ?: found?.backdropUrl ?: found?.posterUrl
                    if (e.isFolder) {
                        val about = found?.let { t -> listOfNotNull(t.title.takeIf { _ -> !sameName(t.title, e.name) }, t.year?.toString()).joinToString(" · ") }
                        FileRow(Glyphs.Folder, e.name, about, mod, art = art, wide = wide) { focusPath = null; path = e.path }
                    } else {
                        FileRow(Glyphs.Movie, e.name, fileDetail(model, e), mod, art = art, wide = wide) {
                            val folder = if (path.isEmpty()) place!!.name else path.substringAfterLast('/')
                            onPlay(PlayRequest(MediaSource.Url(e.url!!), e.name, folder))
                        }
                    }
                }
                if (list.isEmpty()) item { FileRow(Glyphs.Replay, "Refresh", null, Modifier.focusRequester(focus)) { reload++ } }
                forgetRow(place, path, model) { place = null; focusPath = "add" }
            }
        }
    }
}

/** The pin for the folder at [path] of this place. */
internal fun Place.pin(path: String) = when (this) {
    is Place.Local -> PinnedFolder(volume.id, path, network = false)
    is Place.Share -> PinnedFolder(server.id, path, network = true)
}

/** The pins that can be opened now (their server still added, their drive plugged in), each with its place. */
internal fun openablePins(model: AppModel, volumes: List<LocalVolume>?): List<Pair<PinnedFolder, Place>> =
    model.pinnedFolders.mapNotNull { pin ->
        val place = if (pin.network) model.smbServers.firstOrNull { it.id == pin.place }?.let { Place.Share(it) }
            else volumes?.firstOrNull { it.id == pin.place }?.let { Place.Local(it) }
        place?.let { pin to it }
    }

/** "nas.local / Videos": where a pinned folder is. */
internal fun pinWhere(pin: PinnedFolder, place: Place) =
    "${place.name} / ${VideoFiles.parent(pin.path).replace("/", " / ")}".trimEnd(' ', '/')

/** What's in [path] at [place]: its folders and videos. */
internal fun list(model: AppModel, place: Place, path: String): List<FileEntry> = when (place) {
    is Place.Local -> model.localVideos.list(place.volume.id, path)
    is Place.Share -> SmbPool.list(place.server, path)
}

/** Above a folder's listing (one press up from its first row): pins it to the top of Files, or unpins it. */
private fun androidx.compose.foundation.lazy.LazyListScope.pinRow(place: Place?, path: String, model: AppModel) {
    if (place == null || path.isEmpty()) return
    val pin = place.pin(path)
    item(key = "pin") {
        val pinned = model.pinnedFolders.any { it.id == pin.id }
        FileRow(Icons.Filled.Star, if (pinned) "Unpin This Folder" else "Pin This Folder",
            if (pinned) "Pinned to the top of Files" else null, Modifier) { model.togglePin(pin) }
    }
    item(key = "library") {
        val inLibrary = model.libraryFolders.any { it.id == pin.id }
        FileRow(Icons.Filled.Add, if (inLibrary) "Remove from Library" else "Add to Library",
            if (inLibrary) "Its films and shows are in the library" else "Films and shows found here join the library", Modifier) { model.toggleLibraryFolder(pin) }
    }
}

/** At the top of a share: a way to remove it. */
private fun androidx.compose.foundation.lazy.LazyListScope.forgetRow(place: Place?, path: String, model: AppModel, done: () -> Unit) {
    val share = place as? Place.Share ?: return
    if (path.isNotEmpty()) return
    item { Spacer(Modifier.size(12.dp)) }
    item {
        FileRow(Icons.Filled.Delete, "Remove ${share.server.name}", "Forgets it and its password on this TV", Modifier) {
            model.removeSmbServer(share.server)
            done()
        }
    }
}

/** "1.4 GB · 23 min left", "1.4 GB · Watched". */
internal fun fileDetail(model: AppModel, e: FileEntry): String {
    val size = e.size.takeIf { it > 0 }?.let(::formatBytes)
    val record = model.progressRecords.firstOrNull { it.key == "url:${e.url}" && !it.deleted }
    val state = when {
        record == null -> null
        record.isFinished -> "Watched"
        record.isResumable -> "${formatTime(record.duration - record.position)} left"
        else -> null
    }
    return listOfNotNull(size, state).joinToString(" · ")
}

/** What went wrong reaching a server, in words (and in the log, in full). */
internal fun smbProblem(e: Exception): String {
    android.util.Log.w("Files", "SMB failed", e)
    val status = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<com.hierynomus.mssmb2.SMBApiException>().firstOrNull()?.status
    val text = generateSequence<Throwable>(e) { it.cause }.mapNotNull { it.message }.joinToString(" ")
    return when (status?.name) {
        "STATUS_LOGON_FAILURE" -> "The server didn't accept that user name and password. For a Microsoft account, " +
            "use its email address and the account's password, not the PIN."
        "STATUS_ACCOUNT_DISABLED" -> "The server doesn't let guests in. Enter a user name and password."
        "STATUS_ACCESS_DENIED" -> "This account isn't allowed in there."
        "STATUS_PASSWORD_EXPIRED", "STATUS_PASSWORD_MUST_CHANGE" -> "The account's password has to be changed on the server first."
        "STATUS_BAD_NETWORK_NAME" -> "The server has no share with that name."
        "STATUS_OBJECT_NAME_NOT_FOUND", "STATUS_OBJECT_PATH_NOT_FOUND" -> "That folder isn't there any more."
        null -> when {
            e is java.net.UnknownHostException || "UnknownHost" in text -> "No server with that name on the network."
            "connect" in text.lowercase() || "timed out" in text.lowercase() || "timeout" in text.lowercase() ->
                "The server didn't answer. Is it on, and sharing folders?"
            else -> e.message ?: e.javaClass.simpleName
        }
        else -> "The server said ${status.name.removePrefix("STATUS_").lowercase().replace('_', ' ')}."
    }
}

@Composable
private fun AddShareForm(model: AppModel, firstField: Modifier, added: (SmbServer) -> Unit) {
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TvTextField(host, { host = it.trim() }, "Server", "192.168.1.20 or nas.local", firstField, keyboardType = KeyboardType.Ascii)
        TvTextField(user, { user = it.trim() }, "User name", "as you sign in to it; empty for a guest", keyboardType = KeyboardType.Ascii)
        TvTextField(password, { password = it }, "Password", "", password = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = host.isNotBlank() && !working, onClick = {
                working = true
                problem = null
                val server = SmbServer(host.removePrefix("smb://").trim('/', '\\'), user, password)
                scope.launch {
                    try {
                        model.addSmbServer(server)
                        added(server)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        problem = smbProblem(e)
                    } finally {
                        working = false
                    }
                }
            }) { Text(if (working) "Connecting…" else "Connect") }
            Spacer(Modifier.width(20.dp))
            problem?.let { Text(it, color = Color(0xFFFF8A80), modifier = Modifier.weight(1f)) }
        }
        Text(
            "Windows, macOS, Linux (Samba) and most NAS boxes share folders over SMB; its shared folders are listed once it connects. " +
                "The password is encrypted and kept on this TV only.",
            color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
}

@Composable
private fun Note(text: String) {
    Text(text, color = AppColors.secondaryText, modifier = Modifier.padding(start = 18.dp, top = 6.dp, bottom = 6.dp))
}

/** Whether a folder's name already says the title TMDB matched ("The White Lotus" for "The.White.Lotus.S02…"). */
internal fun sameName(title: String, name: String): Boolean {
    fun norm(s: String) = s.lowercase().filter(Char::isLetterOrDigit)
    return norm(name).startsWith(norm(title))
}

/**
 * A place, folder or video. With [wide], the rows of a listing where TMDB knew some names: a
 * 16:9 picture ([art], else the icon in its place) leads each row, as in the Apple TV app's lists.
 */
@Composable
private fun FileRow(
    icon: ImageVector, title: String, detail: String?, modifier: Modifier,
    art: String? = null, wide: Boolean = false, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier.widthIn(max = 1000.dp).fillMaxWidth().onFocusChanged { focused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color(0x14FFFFFF), contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(Modifier.padding(horizontal = if (wide) 10.dp else 18.dp, vertical = if (wide) 8.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (wide) {
                Box(Modifier.size(width = 112.dp, height = 63.dp).clip(RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                    if (art != null) {
                        RemoteImage(art, Modifier.fillMaxSize())
                    } else {
                        Box(Modifier.fillMaxSize().background(if (focused) Color(0x1A000000) else Color(0x14FFFFFF)))
                        Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
                    }
                }
                Spacer(Modifier.width(18.dp))
            } else {
                Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(16.dp))
            }
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            if (!detail.isNullOrEmpty()) {
                Spacer(Modifier.width(16.dp))
                Text(detail, fontSize = 14.sp, maxLines = 1, color = if (focused) Color(0x99000000) else Color(0x99FFFFFF))
            }
        }
    }
}
