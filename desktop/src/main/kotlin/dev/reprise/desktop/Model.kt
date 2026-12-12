package dev.reprise.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.player.tv.sortedNaturally
import dev.player.tv.data.GoogleDriveTransport
import dev.player.tv.data.GoogleSignIn
import dev.player.tv.data.MediaSource
import dev.player.tv.data.NextEpisode
import dev.player.tv.data.PlaybackProgress
import dev.player.tv.data.ProgressRepository
import dev.player.tv.data.SyncClient
import dev.player.tv.data.SyncServerConfig
import dev.player.tv.data.SyncState
import dev.player.tv.data.SyncTransport
import dev.player.tv.data.TorrServerClient
import dev.player.tv.data.TorrServerConfig
import dev.player.tv.data.Torrent
import dev.player.tv.data.TorrentFile
import dev.player.tv.data.UpNext
import dev.player.tv.data.UpNextItem
import dev.player.tv.data.WebDavConfig
import dev.player.tv.data.WebDavTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class Model(private val scope: CoroutineScope) {
    val settings = Settings()
    private val store = ProgressRepository(File(appDir, "progress"))
    val google = GoogleSignIn(Keys.googleClientId, Keys.googleClientSecret)

    var torrents by mutableStateOf<List<Torrent>>(emptyList())
        private set
    val details = mutableStateMapOf<String, Torrent>()
    var records by mutableStateOf<List<PlaybackProgress>>(emptyList())
        private set
    var upNext by mutableStateOf<List<UpNextItem>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var syncState by mutableStateOf<SyncState>(SyncState.Off)
        private set
    var playing by mutableStateOf<String?>(null)
        private set

    private var player: Process? = null

    val config: TorrServerConfig?
        get() = TorrServerConfig.normalizedUrl(settings["server"])
            ?.let { TorrServerConfig(it, settings["username"], settings["password"]) }
    private val client: TorrServerClient? get() = config?.let(::TorrServerClient)

    init {
        scope.launch { store.syncState.collect { syncState = it } }
        scope.launch { store.changes.collect { reloadProgress() } }
        scope.launch {
            applySync()
            refresh()
        }
    }

    // Library

    suspend fun refresh() {
        val client = client ?: return
        loading = true
        try {
            torrents = client.list().sortedByDescending { it.timestamp ?: 0 }
            message = null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            message = "Can't reach TorrServer: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            loading = false
        }
        reloadProgress()
    }

    /** Checks the server answers before saving it. */
    suspend fun setServer(address: String, username: String, password: String) {
        val url = TorrServerConfig.normalizedUrl(address) ?: throw IllegalArgumentException("Enter an address like 192.168.1.10:8090")
        TorrServerClient(TorrServerConfig(url, username, password)).echo()
        settings["server"] = address.trim()
        settings["username"] = username
        settings["password"] = password
        details.clear()
        refresh()
    }

    fun files(torrent: Torrent): List<TorrentFile> =
        (details[torrent.hash]?.files?.ifEmpty { null } ?: torrent.files).filter { it.isVideo }.sortedNaturally { it.path }

    /** A torrent TorrServer only has stored hasn't listed its files yet: ask for them. */
    suspend fun loadFiles(torrent: Torrent) {
        if (files(torrent).isNotEmpty()) return
        val client = client ?: return
        try {
            details[torrent.hash] = client.activate(torrent.hash)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            message = "Couldn't read the files: ${e.message}"
        }
    }

    // Progress

    private suspend fun reloadProgress() {
        records = store.recent(2000)
        val known = torrents.mapTo(HashSet()) { it.hash }
        // Only torrents: a Mac's or a TV's own files can't be opened from here.
        upNext = UpNext.items(records.filter { it.source is MediaSource.TorrentItem })
            .filter { known.isEmpty() || (it.source as MediaSource.TorrentItem).hash.lowercase() in known }
    }

    fun record(source: MediaSource): PlaybackProgress? = records.firstOrNull { it.key == source.key }

    fun torrentOf(item: UpNextItem): Torrent? =
        (item.source as? MediaSource.TorrentItem)?.let { s -> torrents.firstOrNull { it.hash == s.hash.lowercase() } }

    fun forget(item: UpNextItem) = scope.launch {
        item.keys.forEach { store.remove(it) }
        reloadProgress()
    }

    // Playing

    fun play(torrent: Torrent, file: TorrentFile) {
        val next = NextEpisode.after(file, files(torrent))
        play(MediaSource.TorrentItem(torrent.hash, file.id), file.name, torrent.info.title, next)
    }

    fun play(item: UpNextItem) {
        scope.launch {
            val source = item.source as? MediaSource.TorrentItem ?: return@launch
            val torrent = torrentOf(item)
            if (torrent != null) loadFiles(torrent)
            val file = torrent?.let { files(it) }?.firstOrNull { it.id == source.fileIndex }
            if (torrent != null && file != null) play(torrent, file)
            else play(source, item.fileName, item.record.collectionTitle, null)
        }
    }

    private fun play(source: MediaSource.TorrentItem, fileName: String, collection: String?, next: NextEpisode?) {
        val client = client ?: return
        val mpv = Mpv.find(settings["mpv"])
        if (mpv == null) {
            message = "mpv isn't installed. Install it from mpv.io, or choose mpv.exe in Settings."
            return
        }
        player?.destroy()
        scope.launch {
            val before = store.progress(source.key)
            val process = try {
                withContext(Dispatchers.IO) {
                    Mpv.start(
                        mpv, client.streamUrl(source.hash, source.fileIndex, fileName), fileName.substringBeforeLast('.'),
                        before?.takeIf { it.isResumable }?.resumePosition, client.streamHeaders,
                        settings["audioLanguage"], settings["subtitleLanguage"],
                    )
                }
            } catch (e: Exception) {
                message = "Couldn't start mpv: ${e.message}"
                return@launch
            }
            player = process
            playing = fileName
            var saved: Position? = null
            suspend fun save() {
                val now = Mpv.position() ?: return
                if (now == saved || now.duration <= 0) return
                // A few seconds of a new video isn't watching it; don't overwrite a real position with that.
                if (now.position < 30 && before?.isResumable == true && saved == null) return
                saved = now
                store.save(
                    PlaybackProgress(
                        source = source, title = fileName, collectionTitle = collection,
                        position = now.position, duration = now.duration,
                        deviceID = settings.deviceID, deviceName = settings.deviceName,
                        next = next ?: before?.next, audio = before?.audio, subtitles = before?.subtitles,
                    )
                )
                reloadProgress()
            }
            var ticks = 0
            while (isActive && process.isAlive) {
                delay(1_000)
                if (++ticks % 10 == 0) save()
            }
            save()
            if (player === process) {
                player = null
                playing = null
                if (process.exitValue() != 0 && saved == null) message = "mpv couldn't play it. Details: ${File(appDir, "mpv.log")}"
            }
        }
    }

    // Sync

    val syncKind: String get() = settings["syncKind"].ifEmpty { "off" }
    val syncOn: Boolean get() = transport() != null

    private fun transport(): SyncTransport? = when (syncKind) {
        "server" -> TorrServerConfig.normalizedUrl(settings["syncAddress"], 8095)
            ?.let { SyncClient(SyncServerConfig(it, settings["syncToken"].ifEmpty { null })) }
        "folder" -> WebDavConfig.normalizedUrl(settings["folderUrl"])
            ?.let { WebDavTransport(WebDavConfig(it, settings["folderUser"], settings["folderPassword"]), settings.deviceID, settings.deviceName) }
        "drive" -> drive(settings["driveRefresh"])
        else -> null
    }

    private fun drive(refreshToken: String): GoogleDriveTransport? =
        if (refreshToken.isEmpty() || !google.configured) null
        else GoogleDriveTransport(google, refreshToken, settings["driveEmail"].ifEmpty { "account" }, settings.deviceID, settings.deviceName)

    private suspend fun applySync() {
        store.configure(transport())
        store.startLive()
        reloadProgress()
    }

    suspend fun setSyncServer(address: String, token: String) {
        val url = TorrServerConfig.normalizedUrl(address, 8095) ?: throw IllegalArgumentException("Enter an address like 192.168.1.10:8095")
        SyncClient(SyncServerConfig(url, token.ifEmpty { null })).check()
        settings["syncAddress"] = address.trim()
        settings["syncToken"] = token
        settings["syncKind"] = "server"
        applySync()
    }

    suspend fun setSyncFolder(url: String, user: String, password: String) {
        val folder = WebDavConfig.normalizedUrl(url) ?: throw IllegalArgumentException("Enter the folder's address")
        WebDavTransport(WebDavConfig(folder, user.trim(), password), settings.deviceID, settings.deviceName).check()
        settings["folderUrl"] = url.trim()
        settings["folderUser"] = user.trim()
        settings["folderPassword"] = password
        settings["syncKind"] = "folder"
        applySync()
    }

    suspend fun finishDrive(code: GoogleSignIn.DeviceCode) {
        val account = google.finish(code)
        settings["driveEmail"] = account.email ?: ""
        drive(account.refreshToken)?.check()
        settings["driveRefresh"] = account.refreshToken
        settings["syncKind"] = "drive"
        applySync()
    }

    suspend fun stopSync() {
        settings["syncKind"] = "off"
        applySync()
    }

    fun close() {
        player?.destroy()
    }
}
