package dev.player.tv

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import dev.player.tv.core.BuildConfig
import dev.player.tv.ui.ImageLoader
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.player.tv.data.DiscoveredServer
import dev.player.tv.data.MediaSource
import dev.player.tv.data.Openable
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.TmdbExtras
import dev.player.tv.data.TmdbTitle
import dev.player.tv.data.LocalizedTitle
import dev.player.tv.data.TmdbClient
import dev.player.tv.data.TmdbEpisode
import dev.player.tv.data.NextEpisode
import dev.player.tv.data.PlaybackProgress
import dev.player.tv.data.ProgressRepository
import dev.player.tv.data.ServerDiscovery
import dev.player.tv.data.SyncClient
import dev.player.tv.data.SyncTransport
import dev.player.tv.data.GoogleDriveTransport
import dev.player.tv.data.GoogleSignIn
import dev.player.tv.data.WebDavConfig
import dev.player.tv.data.WebDavTransport
import dev.player.tv.data.SyncServerConfig
import dev.player.tv.data.SyncState
import dev.player.tv.data.Torrent
import dev.player.tv.data.TorrServerClient
import dev.player.tv.data.UpNext
import dev.player.tv.data.UpNextItem
import dev.player.tv.data.TorrServerConfig
import dev.player.tv.data.TorrentFile
import dev.player.tv.data.CatalogClient
import dev.player.tv.data.LampacClient
import dev.player.tv.data.CatalogEntry
import dev.player.tv.data.CatalogEpisodes
import dev.player.tv.data.CatalogOption
import dev.player.tv.data.CatalogSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Optional
import kotlinx.coroutines.sync.withPermit
import java.util.UUID

/** What to play, passed from the library to the player. */
data class PlayRequest(
    val source: MediaSource,
    val fileName: String,
    val collectionTitle: String? = null,
    /** The episode after this one, saved with the progress so Continue Watching can offer it. */
    val next: NextEpisode? = null,
)

/**
 * App-wide state, shared by every screen (the Android counterpart of PlayerShared's AppModel).
 * Lives as long as the process; Compose reads its fields directly.
 */
class AppModel private constructor(context: Context) {
    companion object {
        const val DEFAULT_SYNC_PORT = 8095
        /** The content language that keeps whatever Lampa stored with each title. */
        /** Makes the intent that opens the player for a request; set by the app, which owns the player screen. */
        lateinit var playerIntent: (android.content.Context, PlayRequest) -> android.content.Intent

        const val CONTENT_LIBRARY = "library"

        @Volatile private var instance: AppModel? = null
        fun get(context: Context): AppModel =
            instance ?: synchronized(this) { instance ?: AppModel(context.applicationContext).also { instance = it } }
    }

    // Settings live in app-private storage. Android TV has no per-user keychain like Apple's;
    // the TorrServer password and sync token are only readable by this app.
    private val appContext: Context = context
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val scope = MainScope()

    /** Audio language to pick when a file has it (ISO 639-1); null: the TV's language, else the file's default. */
    var audioLanguage by mutableStateOf(prefs.getString("audioLanguage", null))
        private set

    // Files: the TV's own videos and USB drives, and SMB shares

    val localVideos = dev.player.tv.data.LocalVideos(context)

    /** The computers and NAS boxes added in Files (on this TV only; passwords encrypted when saved). */
    var smbServers by mutableStateOf(
        dev.player.tv.data.SmbServer.listFromJson(prefs.getString("smbServers", null))
            .map { it.copy(password = dev.player.tv.data.Secrets.decrypt(it.password) ?: "") }
            .also { dev.player.tv.data.SmbPool.servers = it }
    )
        private set

    /** Signs in to a server and lists its shares; once that works, it's added (or its details updated). */
    suspend fun addSmbServer(server: dev.player.tv.data.SmbServer) {
        withContext(Dispatchers.IO) { dev.player.tv.data.SmbPool.shares(server, fresh = true) }
        saveSmbServers(smbServers.filter { it.id != server.id } + server)
    }

    fun removeSmbServer(server: dev.player.tv.data.SmbServer) {
        dev.player.tv.data.SmbPool.forget(server)
        saveSmbServers(smbServers.filter { it.id != server.id })
        savePins(pinnedFolders.filterNot { it.network && it.place == server.id })
    }

    /** Folders pinned to the top of Files, in the order they were pinned. */
    var pinnedFolders by mutableStateOf(dev.player.tv.data.PinnedFolder.listFromJson(prefs.getString("pinnedFolders", null)))
        private set

    fun togglePin(pin: dev.player.tv.data.PinnedFolder) =
        savePins(if (pinnedFolders.any { it.id == pin.id }) pinnedFolders.filter { it.id != pin.id } else pinnedFolders + pin)

    /** Folders whose videos are matched to TMDB and added to the library. */
    var libraryFolders by mutableStateOf(dev.player.tv.data.PinnedFolder.listFromJson(prefs.getString("libraryFolders", null)))
        private set

    /** What the library folders held when last read; kept so the library is there while a share is offline. */
    private var libraryTitles: List<dev.player.tv.data.LibraryTitle> = run {
        val f = File(appContext.filesDir, "library-files.json")
        dev.player.tv.data.LibraryTitle.listFromJson(runCatching { f.readText() }.getOrNull())
    }
    /** The library folders that couldn't be read at the last scan. */
    var offlineFolders by mutableStateOf(emptySet<String>())
        private set

    fun toggleLibraryFolder(folder: dev.player.tv.data.PinnedFolder) {
        val on = libraryFolders.any { it.id == folder.id }
        libraryFolders = if (on) libraryFolders.filter { it.id != folder.id } else libraryFolders + folder
        prefs.edit().putString("libraryFolders", dev.player.tv.data.PinnedFolder.listToJson(libraryFolders)).apply()
        if (on) {
            libraryTitles = libraryTitles.filter { it.folder != folder.id }
            saveLibraryTitles()
            mergeLibrary()
        } else {
            scope.launch { scanLibraryFolders() }
        }
    }

    private val libraryWrite = kotlinx.coroutines.sync.Mutex()

    private fun saveLibraryTitles() {
        val text = dev.player.tv.data.LibraryTitle.listToJson(libraryTitles)
        // Written in order, off the main thread (a large library is a sizeable file).
        scope.launch { libraryWrite.withLock { withContext(Dispatchers.IO) { runCatching { File(appContext.filesDir, "library-files.json").writeText(text) } } } }
    }

    private var scanning: kotlinx.coroutines.Job? = null

    /** Reads every library folder again, matches the videos in them to TMDB, and updates the library. */
    fun scanLibraryFolders() {
        scanning?.cancel()
        scanning = scope.launch {
            val found = ArrayList<dev.player.tv.data.LibraryTitle>()
            val offline = HashSet<String>()
            for (folder in libraryFolders) {
                try {
                    found += scanFolder(folder)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    offline += folder.id
                    found += libraryTitles.filter { it.folder == folder.id }  // keep what was there
                }
            }
            libraryTitles = found
            offlineFolders = offline
            saveLibraryTitles()
            mergeLibrary()
            localizeLibrary()
        }
    }

    private suspend fun scanFolder(folder: dev.player.tv.data.PinnedFolder): List<dev.player.tv.data.LibraryTitle> {
        val server = if (folder.network) smbServers.firstOrNull { it.id == folder.place } else null
        if (folder.network && server == null) throw IllegalStateException("server removed")
        fun list(path: String) =
            if (server != null) dev.player.tv.data.SmbPool.list(server, path) else localVideos.list(folder.place, path)
        val videos = ArrayList<dev.player.tv.data.FileEntry>()
        withContext(Dispatchers.IO) {
            suspend fun walk(path: String, depth: Int) {
                for (e in list(path)) {
                    if (videos.size >= 3000) return
                    if (e.isFolder) { if (depth < 5) walk(e.path, depth + 1) } else if (e.url != null) videos += e
                }
            }
            walk(folder.path, 0)
        }
        val guessed = videos.mapNotNull { v ->
            dev.player.tv.data.FileArt.guessPath(v.path, true)?.let { it to v }
        }
        kotlinx.coroutines.coroutineScope { guessed.map { it.first }.distinct().map { g -> launch { loadFileTitle(g) } }.forEach { it.join() } }
        val earlier = libraryTitles.filter { it.folder == folder.id }.associate { (it.tmdbId to it.isSeries) to it.addedAt }
        val now = System.currentTimeMillis() / 1000
        return guessed.mapNotNull { (g, v) -> fileTitle(g)?.let { it to v } }
            .groupBy { (t, _) -> t.id to t.isSeries }
            .map { (key, group) ->
                val t = group.first().first
                dev.player.tv.data.LibraryTitle(
                    folder = folder.id, tmdbId = t.id, isSeries = t.isSeries, title = t.title, originalTitle = t.originalTitle,
                    year = t.year, overview = t.overview, posterUrl = t.posterUrl, backdropUrl = t.backdropUrl,
                    addedAt = earlier[key] ?: now,
                    files = group.map { (_, v) -> dev.player.tv.data.LibraryFile(dev.player.tv.data.LibraryFile.idOf(v.url!!), v.path, v.url!!, v.size) },
                )
            }
    }

    /** The address of a library file, for the player. Null when no folder has it now. */
    fun libraryFileUrl(hash: String, fileId: Int): String? =
        libraryTitles.firstOrNull { it.hash == hash && it.files.any { f -> f.id == fileId } }
            ?.files?.firstOrNull { it.id == fileId }?.url

    /** Whether every folder holding this library title was unreadable at the last scan. */
    fun isOffline(torrent: Torrent): Boolean {
        val folders = libraryTitles.filter { it.hash == torrent.hash }.map { it.folder }
        return folders.isNotEmpty() && folders.all { it in offlineFolders }
    }

    private fun savePins(pins: List<dev.player.tv.data.PinnedFolder>) {
        pinnedFolders = pins
        prefs.edit().putString("pinnedFolders", dev.player.tv.data.PinnedFolder.listToJson(pins)).apply()
    }

    private fun saveSmbServers(list: List<dev.player.tv.data.SmbServer>) {
        smbServers = list
        dev.player.tv.data.SmbPool.servers = list
        val sealed = list.map { it.copy(password = dev.player.tv.data.Secrets.encrypt(it.password)) }
        prefs.edit().putString("smbServers", dev.player.tv.data.SmbServer.listToJson(sealed)).apply()
    }

    /** The video after [url] in its folder (a local or shared file), for Up Next. */
    suspend fun folderNext(url: String): dev.player.tv.data.FileEntry? = withContext(Dispatchers.IO) {
        runCatching {
            when {
                url.startsWith("smb://", ignoreCase = true) -> dev.player.tv.data.SmbPool.next(url)
                url.startsWith("content://") -> localVideos.next(url)
                else -> null
            }
        }.getOrNull()
    }
    /** Subtitles to show when a file has them (ISO 639-1); null: none, apart from forced ones. */
    var subtitleLanguage by mutableStateOf(prefs.getString("subtitleLanguage", null))
        private set

    /**
     * The audio and subtitle languages found in a release's files, by torrent hash ("English",
     * "Russian"): only the player can see a file's tracks, so a release shows them once played.
     */
    private val releaseLanguages = mutableStateMapOf<String, ReleaseLanguages>().apply {
        prefs.all.forEach { (k, v) ->
            if (k.startsWith("langs:") && v is String) runCatching {
                val o = JSONObject(v)
                fun list(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                put(k.removePrefix("langs:"), ReleaseLanguages(list("audio"), list("subtitles")))
            }
        }
    }

    fun languages(hash: String): ReleaseLanguages? = releaseLanguages[hash.lowercase()]

    /** What the player found in one of the release's files, added to what the others had. */
    fun noteLanguages(hash: String, audio: List<String>, subtitles: List<String>) {
        val key = hash.lowercase()
        val old = releaseLanguages[key]
        val merged = ReleaseLanguages(
            (old?.audio.orEmpty() + audio).distinct(),
            (old?.subtitles.orEmpty() + subtitles).distinct(),
        )
        if (merged == old || (merged.audio.isEmpty() && merged.subtitles.isEmpty())) return
        releaseLanguages[key] = merged
        val json = JSONObject().put("audio", org.json.JSONArray(merged.audio)).put("subtitles", org.json.JSONArray(merged.subtitles))
        prefs.edit().putString("langs:$key", json.toString()).apply()
    }

    /** The library's copy of a TMDB title, if there is one. */
    fun torrentFor(tmdbId: Int, isSeries: Boolean): Torrent? = torrents.firstOrNull { it.info.tmdbId == tmdbId && it.info.isSeries == isSeries }

    fun updateAudioLanguage(code: String?) {
        audioLanguage = code
        prefs.edit().putString("audioLanguage", code).apply()
    }

    /**
     * The language titles and descriptions are shown in: null is Automatic (the TV's), else an ISO 639-1 code. Changing it asks TMDB again for everything shown.
     */
    var contentLanguage by mutableStateOf(prefs.getString("contentLanguage", null))

    /** The TMDB language to ask for. "library" was an earlier "as added in Lampa" choice; it now means Automatic. */
    private fun tmdbLanguage(): String = when (val c = contentLanguage) {
        null, CONTENT_LIBRARY -> java.util.Locale.getDefault().language.ifEmpty { "en" }
        else -> c
    }

    fun updateContentLanguage(code: String?) {
        if (code == contentLanguage) return
        contentLanguage = code
        prefs.edit().putString("contentLanguage", code).apply()
        tmdb?.language = tmdbLanguage()
        tmdbExtras.clear(); tmdbAsked.clear(); fileTitles.clear(); fileTitlesAsked.clear(); tmdbSeasons.clear(); seasonsAsked.clear()
        localizedTitles.clear()
        mergeLibrary()
        scope.launch { localizeLibrary() }
    }

    fun updateSubtitleLanguage(code: String?) {
        subtitleLanguage = code
        prefs.edit().putString("subtitleLanguage", code).apply()
    }

    var serverAddress by mutableStateOf(prefs.getString("serverAddress", "") ?: "")
        private set

    /**
     * Whether the welcome tour has been through. A TV that already had a server before the tour
     * existed never needs it; one that left the tour part way (it saves its page) goes back to it.
     */
    var onboarded by mutableStateOf(
        prefs.getBoolean("onboarded", false) || (serverAddress.isNotEmpty() && !prefs.contains("onboardStep"))
    )
        private set
    /** The tour's page, kept so leaving the app part way resumes there. */
    var onboardStep by mutableIntStateOf(prefs.getInt("onboardStep", 0))
        private set
    /** Set when the tour hands over to Settings to type an address by hand. */
    var openSettingsFirst = false

    fun saveOnboardStep(step: Int) {
        onboardStep = step
        prefs.edit().putInt("onboardStep", step).apply()
    }

    /** Shows the tour again (Settings > About) from its first page; nothing is forgotten. */
    fun replayOnboarding() {
        onboardStep = 0
        onboarded = false
    }

    fun finishOnboarding(settings: Boolean = false) {
        openSettingsFirst = settings
        onboarded = true
        prefs.edit().putBoolean("onboarded", true).remove("onboardStep").apply()
    }
    var username by mutableStateOf(prefs.getString("username", "") ?: "")
        private set
    // The TorrServer password and the sync token are kept encrypted (Secrets: a key in the
    // Android Keystore), like the shares' passwords; one saved in the clear before is sealed now.
    private var password = secret("password")

    var torrents by mutableStateOf<List<Torrent>>(emptyList())
        private set
    val details = mutableStateMapOf<String, Torrent>()
    var loadingDetails by mutableStateOf<Set<String>>(emptySet())
        private set
    var isRefreshing by mutableStateOf(false)
        private set
    /** True once the first look at the server has finished, however it ended: the splash waits for it. */
    var hasLoaded by mutableStateOf(false)
        private set
    var errorMessage by mutableStateOf<String?>(null)
    var serverVersion by mutableStateOf<String?>(null)
        private set
    /** Every file in progress, for the progress shown next to files on a torrent's page. */
    var continueWatching by mutableStateOf<List<PlaybackProgress>>(emptyList())
    private var allUpNext by mutableStateOf<List<UpNextItem>>(emptyList())
    /**
     * Continue Watching cards: one per show or film, moving on to the next episode. A torrent no
     * longer on the server (removed here, from Lampa or from TorrServer's page) has no card; its
     * progress is kept, so adding it back brings the card back.
     */
    val upNext: List<UpNextItem> by derivedStateOf {
        val all = allUpNext
        if (torrents.isEmpty()) return@derivedStateOf all // not loaded yet (or none): nothing to judge by
        val onServer = torrents.mapTo(HashSet()) { it.hash.lowercase() }
        all.filter { item -> (item.source as? MediaSource.TorrentItem)?.let { it.hash.lowercase() in onServer } ?: true }
    }
    /** Every saved position: for the tracks chosen earlier in a show. */
    var progressRecords: List<PlaybackProgress> = emptyList()
        private set(value) {
            field = value
            val all = HashMap<String, PlaybackProgress>(value.size * 2)
            val live = HashMap<String, PlaybackProgress>(value.size * 2)
            for (r in value) {
                val k = r.key
                all.putIfAbsent(k, r)
                if (!r.deleted) live.putIfAbsent(k, r)
            }
            recordsByKey = all
            liveRecordsByKey = live
        }
    // Looked up for every episode card on every redraw of a page: a scan of up to 2,000 records
    // each time held a slow TV up for hundreds of milliseconds.
    private var recordsByKey: Map<String, PlaybackProgress> = emptyMap()
    private var liveRecordsByKey: Map<String, PlaybackProgress> = emptyMap()

    /** The saved position of [source] that hasn't been deleted. */
    fun liveRecord(source: MediaSource): PlaybackProgress? = liveRecordsByKey[source.key]

    private val memos = HashMap<String, Pair<Any, Any?>>()

    /**
     * [compute]'s answer, worked out again only when [source] is a different object: sorting a
     * release's files and reading their names is too slow to redo on every redraw of a page.
     */
    @Suppress("UNCHECKED_CAST")
    internal fun <T> memo(key: String, source: Any, compute: () -> T): T {
        synchronized(memos) { memos[key]?.takeIf { it.first === source }?.let { return it.second as T } }
        val value = compute()
        synchronized(memos) { memos[key] = source to value }
        return value
    }

    /**
     * A setting saved with [Secrets]: read back, and sealed if it was saved before encryption.
     * Empty when it can't be read (the Keystore's key gone, as after restoring onto another TV):
     * it's asked for again.
     */
    private fun secret(key: String): String {
        val saved = prefs.getString(key, "") ?: ""
        if (saved.isEmpty()) return ""
        val text = dev.player.tv.data.Secrets.decrypt(saved) ?: return ""
        if (!dev.player.tv.data.Secrets.isSealed(saved)) prefs.edit().putString(key, dev.player.tv.data.Secrets.encrypt(text)).apply()
        return text
    }

    val store = ProgressRepository(File(context.filesDir, "progress"))
    var syncAddress by mutableStateOf(prefs.getString("syncAddress", "") ?: "")
        private set
    private var syncToken = secret("syncToken")
    /** How progress syncs: through the sync server, a WebDAV folder, or not at all. */
    var syncKind by mutableStateOf(
        prefs.getString("syncKind", null)?.let { k -> SyncKind.entries.firstOrNull { it.name == k } }
            ?: if (syncAddress.isNotEmpty()) SyncKind.Server else SyncKind.Off
    )
        private set
    var folderUrl by mutableStateOf(prefs.getString("folderUrl", "") ?: "")
        private set
    var folderUser by mutableStateOf(prefs.getString("folderUser", "") ?: "")
        private set
    private var folderPassword = secret("folderPassword")
    val googleSignIn = GoogleSignIn(BuildConfig.GOOGLE_CLIENT_ID, BuildConfig.GOOGLE_CLIENT_SECRET)
    /** The Google account progress syncs through, when signed in; empty if Google didn't say. */
    var driveEmail by mutableStateOf(prefs.getString("driveEmail", "") ?: "")
        private set
    private var driveRefresh by mutableStateOf(secret("driveRefresh"))
    val driveSignedIn: Boolean get() = driveRefresh.isNotEmpty()
    var syncState by mutableStateOf<SyncState>(SyncState.Off)
        private set

    // The online catalog: Lampac, asked directly; a setting of its own, apart from sync. A TV that
    // used player-sync's catalog proxy (since removed) has nothing there any more: it's cleared.
    init {
        if (prefs.getString("catalogKind", null) == "server") {
            prefs.edit().remove("catalogAddress").remove("catalogToken").remove("catalogKind").apply()
        }
    }
    var catalogAddress by mutableStateOf(prefs.getString("catalogAddress", "") ?: "")
        private set

    val catalogClient: CatalogClient?
        get() = lampacOrigin(catalogAddress, LampacClient.DEFAULT_PORT)?.let(::LampacClient)

    /** Scheme, host and port of an address as typed: Lampac's own address, whatever path was pasted with it. */
    private fun lampacOrigin(address: String, port: Int): String? =
        TorrServerConfig.normalizedUrl(address, port)?.let { runCatching { java.net.URI(it) }.getOrNull() }
            ?.let { u -> "${u.scheme}://${u.host}${if (u.port > 0) ":${u.port}" else ""}" }

    /**
     * Checks Lampac answers at [address] (port 9118 when none is given) before saving. An empty
     * address turns watching online off (titles saved earlier stay in the library).
     */
    suspend fun updateCatalog(address: String) {
        val trimmed = address.trim()
        if (trimmed.isNotEmpty()) {
            val origin = lampacOrigin(trimmed, LampacClient.DEFAULT_PORT)
                ?: throw IllegalArgumentException("Enter an address like 192.168.1.10:9118")
            if (!LampacClient.check(origin)) throw IllegalStateException("That isn't Lampac: it doesn't list online providers.")
        }
        catalogAddress = trimmed
        prefs.edit().putString("catalogAddress", trimmed).putString("catalogKind", "lampac").apply()
        catalogRefs.clear()
    }

    /** Set once the store knows the sync server; the activity starts syncing before then on a cold start. */
    private val storeReady = CompletableDeferred<Unit>()
    private var liveWanted = false

    val deviceID: String = prefs.getString("deviceID", null)
        ?: UUID.randomUUID().toString().uppercase().also { prefs.edit().putString("deviceID", it).apply() }
    val deviceName: String = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    init {
        scope.launch { store.syncState.collect { syncState = it } }
        scope.launch {
            store.changes.collect {
                refreshContinueWatching()
                reloadCatalog()
            }
        }
        scope.launch {
            store.configure(syncTransport())
            storeReady.complete(Unit)
            refreshContinueWatching()
        }
        // The TV home screen's "Continue watching" follows ours. Only once the library has
        // loaded (until then the cards would lack names and pictures, and a server out of reach
        // would empty the row); at most every few seconds, as the player saves while it plays.
        scope.launch {
            snapshotFlow { if (torrents.isEmpty()) null else upNext.take(12).map(::watchNextCard) }
                .filterNotNull()
                .distinctUntilChanged()
                .conflate()
                .collect { cards ->
                    withContext(Dispatchers.IO) { dev.player.tv.data.WatchNext.publish(appContext, cards) }
                    delay(5_000)
                }
        }
    }

    private fun watchNextCard(item: UpNextItem): dev.player.tv.data.WatchNext.Card {
        val r = item.record
        val info = titleInfo(r)
        val name = item.fileName
        val episode = dev.player.tv.data.Release.episodeNumber(name)
        return dev.player.tv.data.WatchNext.Card(
            id = item.group,
            title = info?.title ?: r.collectionTitle ?: name.substringBeforeLast('.'),
            episodeTitle = episode?.let { name.substringBeforeLast('.') },
            episode = episode,
            isNext = item.isNextEpisode,
            positionMs = if (item.isNextEpisode) 0 else (r.position * 1000).toLong(),
            durationMs = if (item.isNextEpisode) 0 else (r.duration * 1000).toLong(),
            watchedAt = r.updatedAt,
            pictureUrl = continueArt(item),
            intentUri = playerIntent(appContext, playRequest(item))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                .toUri(android.content.Intent.URI_INTENT_SCHEME),
        )
    }

    // Finding servers

    /** Servers found by the last network scan, in the order they answered. */
    var discovered by mutableStateOf<List<DiscoveredServer>>(emptyList())
        private set
    var isScanning by mutableStateOf(false)
        private set
    /** A scan has finished since launch, so "nothing found" can be told apart from "not looked". */
    var hasScanned by mutableStateOf(false)
        private set

    /** Looks for TorrServer and player-sync on the TV's network; returns what it found. */
    suspend fun scanNetwork(): List<DiscoveredServer> {
        if (isScanning) return discovered
        isScanning = true
        discovered = emptyList()
        try {
            ServerDiscovery.scan().collect { if (it !in discovered) discovered = discovered + it }
        } finally {
            isScanning = false
            hasScanned = true
        }
        return discovered
    }

    // TorrServer

    val config: TorrServerConfig?
        get() = TorrServerConfig.normalizedUrl(serverAddress)?.let { TorrServerConfig(it, username, password) }

    /** For the settings screen: an empty password field keeps the saved one. */
    fun currentPassword(): String = password

    val client: TorrServerClient? get() = config?.let(::TorrServerClient)

    val isConfigured: Boolean get() = config != null

    /** Tests the connection first; only saves settings that work. Returns the server version. */
    suspend fun updateServer(address: String, username: String, password: String): String {
        val url = TorrServerConfig.normalizedUrl(address)
            ?: throw IllegalArgumentException("Enter an address like 192.168.1.10:8090")
        val version = TorrServerClient(TorrServerConfig(url, username, password)).echo()
        serverAddress = address.trim()
        this.username = username
        this.password = password
        prefs.edit().putString("serverAddress", serverAddress).putString("username", username)
            .putString("password", dev.player.tv.data.Secrets.encrypt(password)).apply()
        serverVersion = version
        details.clear()
        refresh()
        return version
    }

    suspend fun refresh() {
        val client = client
        isRefreshing = true
        try {
            refreshCatalog()
            if (client != null) {
                if (serverVersion == null) serverVersion = runCatching { client.echo() }.getOrNull()
                serverTorrents = client.list()
                errorMessage = null
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            errorMessage = "Can't reach TorrServer: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            isRefreshing = false
            mergeLibrary()
        }
        if (libraryFolders.isNotEmpty()) scanLibraryFolders()
        refreshContinueWatching()
        localizeLibrary()
        // The first screen is what the splash waits for: the logos and details of what the banner and
        // first rows show, so they don't pop in a moment after it lifts.
        val first = if (hasLoaded) emptyList() else
            (upNext.take(5).mapNotNull { (it.source as? MediaSource.TorrentItem)?.let { s -> torrent(s.hash) } } + torrents.take(12)).map { it.info }
        val firstIds = first.mapNotNullTo(HashSet()) { it.tmdbId }
        prefetchExtras(torrents.map { it.info }.filter { it.tmdbId !in firstIds })
        if (!hasLoaded) {
            kotlinx.coroutines.withTimeoutOrNull(3500) {
                kotlinx.coroutines.coroutineScope { first.map { info -> launch { loadExtras(info) } }.forEach { it.join() } }
            }
            hasLoaded = true
        }
    }

    // The library is TorrServer's torrents and the catalog titles saved to it, newest first.

    private var serverTorrents: List<Torrent> = emptyList()

    private fun mergeLibrary() {
        // An online version of a title TorrServer has too belongs to that torrent, not a card of its own.
        val onServer = serverTorrents.mapNotNullTo(HashSet()) { t -> t.info.tmdbId?.let { it to t.info.isSeries } }
        val catalog = catalogEntries.values
            .filter { !it.deleted && (it.tmdbId to it.isSeries) !in onServer }
            .map { it.torrent() }
        val files = dev.player.tv.data.asTorrentsOf(libraryTitles).filter { it.info.tmdbId to it.info.isSeries !in onServer }
        files.forEach { details[it.hash] = it }
        torrents = (serverTorrents + catalog + files).sortedByDescending { it.timestamp ?: 0 }.map { t ->
            localized(t)
        }
    }

    private var mergeLater: kotlinx.coroutines.Job? = null

    /**
     * [mergeLibrary] a moment from now. TMDB's answers come in a burst (a first run, a new content
     * language): rebuilding the library and redrawing every row for each one made the home screen
     * stutter as it appeared; this makes one rebuild of a burst.
     */
    private fun mergeLibrarySoon() {
        if (mergeLater?.isActive == true) return
        mergeLater = scope.launch {
            delay(250)
            mergeLibrary()
        }
    }

    /** [t] with its title and description in the content language, once TMDB's words for it are known. */
    private fun localized(t: Torrent): Torrent {
        val found = t.info.tmdbId?.let { localizedTitles[localizedKey(it, t.info.isSeries)] }
        return if (found != null) t.copy(info = t.info.localized(found)) else t
    }

    // Titles in the content language: TMDB's words for each library title, kept on disk a month.

    private val localizedTitles = HashMap<String, LocalizedTitle>()
    private fun localizedKey(id: Int, isSeries: Boolean) = "${tmdbLanguage()}-${if (isSeries) "tv" else "movie"}-$id"
    private var localizing: kotlinx.coroutines.Job? = null

    /** Reads what's kept, then asks TMDB for the rest, a few at a time; the library updates as answers come. */
    private suspend fun localizeLibrary() {
        localizing?.cancel()
        val client = tmdb ?: return
        val language = tmdbLanguage()
        val titles = torrents.map { it.info }.filter { it.tmdbId != null }.distinctBy { it.tmdbId to it.isSeries }
        localizing = scope.launch {
            val dir = File(tmdbDir.parentFile, "tmdb-titles").apply { mkdirs() }
            val missing = ArrayList<TitleInfo>()
            withContext(Dispatchers.IO) {
                for (info in titles) {
                    val key = localizedKey(info.tmdbId!!, info.isSeries)
                    val file = File(dir, "$key.json")
                    val kept = file.takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < 30L * 24 * 3600 * 1000 }
                        ?.readText()?.let(LocalizedTitle::fromJson)
                    if (kept != null) localizedTitles[key] = kept else missing += info
                }
            }
            mergeLibrary()
            for (info in missing) {
                scope.launch {
                    val key = localizedKey(info.tmdbId!!, info.isSeries)
                    try {
                        val found = tmdbLimit.withPermit {
                            LocalizedTitle.parse(client.detailsJson(info.tmdbId, info.isSeries, language), info.isSeries)
                        } ?: return@launch
                        if (language != tmdbLanguage()) return@launch  // the language changed meanwhile
                        withContext(Dispatchers.IO) { runCatching { File(dir, "$key.json").writeText(found.toJson()) } }
                        localizedTitles[key] = found
                        mergeLibrarySoon()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        android.util.Log.w("Tmdb", "localizing ${info.tmdbId} failed", e)
                    }
                }
            }
        }
    }

    // Online versions of library titles

    /** The online version of [torrent]: itself for an online-only title, else the one saved for the same TMDB title. */
    fun onlineFor(torrent: Torrent): CatalogEntry? {
        catalogEntry(torrent.hash)?.let { return it }
        val id = torrent.info.tmdbId ?: return null
        return catalogEntries.values.firstOrNull { !it.deleted && it.tmdbId == id && it.isSeries == torrent.info.isSeries }
    }

    /** Torrents set to play online, by hash; kept on this device. */
    private val playOnline = mutableStateMapOf<String, Boolean>().apply {
        prefs.getStringSet("playOnline", emptySet())?.forEach { put(it, true) }
    }

    /** Whether [torrent] plays from its online version: always for an online-only title. */
    fun usesOnline(torrent: Torrent): Boolean =
        CatalogEntry.isCatalogHash(torrent.hash) || (playOnline[torrent.hash] == true && onlineFor(torrent) != null)

    fun setUsesOnline(torrent: Torrent, online: Boolean) {
        if (online) playOnline[torrent.hash] = true else playOnline.remove(torrent.hash)
        prefs.edit().putStringSet("playOnline", playOnline.keys.toSet()).apply()
    }

    /** The TMDB title a library title is, for looking it up in the catalog. */
    fun tmdbTitle(torrent: Torrent): TmdbTitle? {
        val info = torrent.info
        return TmdbTitle(
            id = info.tmdbId ?: return null, title = info.title, isSeries = info.isSeries, year = info.year,
            overview = info.overview, backdropUrl = info.backdropUrl, posterUrl = info.posterUrl,
            originalTitle = info.originalTitle,
        )
    }

    /**
     * The online stream for one of a torrent's files: the same episode (by its season and episode
     * numbers) from its online version, or the film. Progress stays under the torrent's file.
     */
    suspend fun onlineStream(torrent: Torrent, fileName: String, fileIndex: Int): CatalogStream {
        val entry = onlineFor(torrent) ?: throw IllegalStateException("This title has no online version.")
        if (entry.hash == torrent.hash) return catalogStream(entry.hash, fileIndex)
        val id = if (!entry.isSeries) CatalogEpisodes.movieFile.id else {
            // The file's whole path: some releases number the season only in a folder's name. A
            // torrent TorrServer only has stored hasn't listed its files yet: they're fetched first.
            if (files(torrent).none { it.id == fileIndex }) loadDetails(torrent.hash)
            val path = files(torrent).firstOrNull { it.id == fileIndex }?.path ?: fileName
            val n = dev.player.tv.data.Release.episodeNumber(path)
                ?: throw IllegalStateException("Can't tell which episode this is, to find it online.")
            CatalogEpisodes.fileId(n.season, n.episode)
        }
        return catalogStream(entry.hash, id)
    }

    // Catalog titles

    /** Saved catalog titles by record key, removed ones included (so an older copy can't bring one back). */
    private val catalogEntries = mutableStateMapOf<String, CatalogEntry>()


    /** An episode's (or a film's) catalog address, by title hash and file id. */
    private val catalogRefs = HashMap<String, Map<Int, String>>()

    private suspend fun refreshCatalog() = reloadCatalog()

    /**
     * The library's online titles, from the progress store: they sync with progress (the server
     * or the folder), and stay on this TV without it. Ones kept in the settings before move there.
     */
    private suspend fun reloadCatalog() {
        storeReady.await()
        prefs.getString("catalogLibrary", null)?.let { raw ->
            runCatching {
                val a = org.json.JSONArray(raw)
                CatalogEntry.latest((0 until a.length()).mapNotNull { a.optJSONObject(it) }).values.forEach { store.saveExtra(it.toJson()) }
            }
            prefs.edit().remove("catalogLibrary").apply()
        }
        val saved = CatalogEntry.latest(store.extras(CatalogEntry.KEY_PREFIX))
        if (saved == catalogEntries.toMap()) return
        saved.keys.filter { catalogEntries[it] != saved[it] }.forEach { k ->
            catalogEntries[k]?.hash?.let { catalogRefs.remove(it); details.remove(it) }
        }
        catalogEntries.clear()
        catalogEntries.putAll(saved)
        mergeLibrary()
    }

    fun catalogEntry(hash: String): CatalogEntry? =
        if (!CatalogEntry.isCatalogHash(hash)) null else catalogEntries.values.firstOrNull { it.hash == hash && !it.deleted }

    /** The catalog's providers to look in for [title], as Lampa lists them. Throws when it can't be reached. */
    suspend fun catalogSources(title: TmdbTitle): List<CatalogSource> {
        val client = catalogClient ?: throw IllegalStateException("Set the online catalog in Settings to watch online.")
        return try {
            client.sources(title.title, title.year, title.originalTitle, title.isSeries, title.id)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // A sync server from before providers: just its own, which is Rezka.
            if ((e as? dev.player.tv.data.HttpException)?.code == 404) listOf(CatalogSource("rezka", "Rezka")) else throw e
        }
    }

    /**
     * What one provider ([source]; null: the server's own) has for [title]: its voices, to choose
     * one to save. Throws when it can't be reached.
     */
    suspend fun catalogVoices(title: TmdbTitle, source: CatalogSource? = null): CatalogMatch {
        val client = catalogClient ?: throw IllegalStateException("Set the online catalog in Settings to watch online.")
        val search = SearchRef(title.title, title.year, source?.id, title.originalTitle, title.isSeries)
        var r = search.run(client)
        // Where the answer came from: a show with one unnamed voice is saved by this, to find all its seasons again.
        var address = search.encode()
        if (r.kind == "list") {
            // An ambiguous name: the one from the same year, else the first.
            val pick = r.items.firstOrNull { it.year == title.year && it.title.contains(title.title, ignoreCase = true) }
                ?: r.items.firstOrNull { it.year == title.year } ?: r.items.firstOrNull()
                ?: return CatalogMatch(emptyList(), title.isSeries, r.message, source)
            r = client.item(pick.ref)
            address = pick.ref
        }
        return when (r.kind) {
            "movie" -> CatalogMatch(r.variants.distinctBy { it.name }, isSeries = false, source = source)
            "series" -> CatalogMatch(r.voices.ifEmpty {
                // One voice, unnamed: the seasons are its own, and the address that listed them is its address.
                if (r.seasons.isEmpty() && r.episodes.isEmpty()) emptyList()
                else listOf(CatalogOption(address, OnlyVoice, true))
            }, isSeries = true, source = source)
            else -> CatalogMatch(emptyList(), title.isSeries, r.message, source)
        }
    }

    /** Saves [title] with [voice] to the library; returns its hash, to open its page. */
    suspend fun addToLibrary(title: TmdbTitle, voice: CatalogOption, isSeries: Boolean, source: CatalogSource? = null): String {
        val now = System.currentTimeMillis()
        val entry = CatalogEntry(
            tmdbId = title.id, isSeries = isSeries, title = title.title, year = title.year, overview = title.overview,
            posterUrl = title.posterUrl, backdropUrl = title.backdropUrl, voice = voice.name, ref = voice.ref, addedAt = now,
            source = source?.id, sourceName = source?.name, originalTitle = title.originalTitle,
        )
        // Kept on this TV; with sync set up it goes to the other devices too (once they can be reached).
        store.saveExtra(entry.toJson())
        catalogEntries[entry.key] = entry
        catalogRefs.remove(entry.hash)
        details.remove(entry.hash)
        mergeLibrary()
        return entry.hash
    }

    /** Drops a torrent's online version (to choose another voice, say); the torrent plays from TorrServer again. */
    suspend fun removeOnline(torrent: Torrent) {
        val entry = onlineFor(torrent)?.takeIf { it.hash != torrent.hash } ?: return
        try { removeCatalog(entry) } catch (e: Exception) { errorMessage = "Couldn't remove the online version: ${e.message}" }
        setUsesOnline(torrent, false)
    }

    private suspend fun removeCatalog(entry: CatalogEntry) {
        val gone = entry.copy(deleted = true, updatedAt = System.currentTimeMillis())
        store.saveExtra(gone.toJson())
        catalogEntries[gone.key] = gone
        details.remove(entry.hash)
        mergeLibrary()
    }

    /** A catalog title's episodes, as files: one per episode of its voice, or the one film. */
    private suspend fun loadCatalogFiles(entry: CatalogEntry) {
        val client = catalogClient ?: return
        val refs = HashMap<Int, String>()
        if (!entry.isSeries) {
            refs[CatalogEpisodes.movieFile.id] = entry.ref
        } else {
            val top = SearchRef.decode(entry.ref)?.run(client) ?: client.item(entry.ref)
            fun take(episodes: List<CatalogOption>, season: Int?) = episodes.forEach { e ->
                val s = e.season ?: season ?: 1
                val n = e.episode ?: return@forEach
                refs[CatalogEpisodes.fileId(s, n)] = e.ref
            }
            take(top.episodes, null)
            for (season in top.seasons) {
                val number = SeasonNumber.find(season.name)?.value?.toIntOrNull()
                take(client.item(season.ref).episodes, number)
            }
        }
        catalogRefs[entry.hash] = refs
        val files = refs.keys.sorted().map { id ->
            if (!entry.isSeries) CatalogEpisodes.movieFile else CatalogEpisodes.file(id / 1000, id % 1000)
        }
        details[entry.hash] = entry.torrent(files)
    }

    /** The stream to play for a catalog title's file, with the headers it needs. */
    suspend fun catalogStream(hash: String, fileId: Int): CatalogStream {
        val client = catalogClient ?: throw IllegalStateException("Set the online catalog in Settings to watch online.")
        val entry = catalogEntry(hash) ?: throw IllegalStateException("This title is no longer in the library.")
        if (catalogRefs[hash] == null) loadCatalogFiles(entry)
        val ref = catalogRefs[hash]?.get(fileId) ?: throw IllegalStateException("The catalog doesn't have this episode now.")
        val r = client.item(ref)
        val best = r.best ?: throw IllegalStateException(r.message ?: "The catalog has no stream for this now.")
        val url = client.resolve(best.url)
        return CatalogStream(url, client.headersFor(url), best.isHls)
    }

    suspend fun loadDetails(hash: String) {
        if (dev.player.tv.data.LibraryTitle.isHash(hash)) return
        catalogEntry(hash)?.let { entry ->
            if (hash in loadingDetails) return
            loadingDetails = loadingDetails + hash
            scope.launch {
                try {
                    loadCatalogFiles(entry)
                } catch (e: Exception) {
                    if (e !is CancellationException) errorMessage = "Couldn't load episodes: ${e.message}"
                } finally {
                    loadingDetails = loadingDetails - hash
                }
            }.join()
            return
        }
        val client = client ?: return
        if (hash in loadingDetails) return
        loadingDetails = loadingDetails + hash
        // Run for the app, not the page that asked: flicking past a card before its files came
        // cancelled the request and showed that as an error. Now it finishes, ready for next time.
        scope.launch {
            try {
                // Stored-only torrents need waking before the server knows their files.
                details[hash] = client.activate(hash)
            } catch (e: Exception) {
                if (e !is CancellationException) errorMessage = "Couldn't load files: ${e.message}"
            } finally {
                loadingDetails = loadingDetails - hash
            }
        }.join()
    }

    // TMDB: age rating, genres and cast. A token in local.properties goes to TMDB directly; none, through the proxy.
    private val tmdb: TmdbClient? = TmdbClient(BuildConfig.TMDB_TOKEN, tmdbLanguage())
    private val tmdbExtras = mutableStateMapOf<Int, TmdbExtras>()
    private val tmdbAsked = HashSet<Int>()

    /** What TMDB adds to [info], once [loadExtras] has fetched it. */
    fun extras(info: TitleInfo): TmdbExtras? = info.tmdbId?.let { tmdbExtras[it] }

    // TMDB's answers, kept a week: a title's logo, rating and genres are there at once, not a
    // second or two after it comes on screen. (Versioned: a change to what's asked starts afresh.)
    private val tmdbDir by lazy { File(context.cacheDir, "tmdb-v4").apply { mkdirs() } }

    /**
     * Fetches [info]'s age rating, genres, cast, logo and trailers, once a run (a failure is tried
     * again next time), from the copy on disk when it's under a week old. Starts loading the logo too.
     */
    suspend fun loadExtras(info: TitleInfo) {
        val client = tmdb ?: return
        val id = info.tmdbId ?: return
        if (!tmdbAsked.add(id)) return
        val language = tmdbLanguage()
        val file = File(tmdbDir, "$language-${if (info.isSeries) "tv" else "movie"}-$id.json")
        try {
            val kept = withContext(Dispatchers.IO) {
                file.takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < 7L * 24 * 3600 * 1000 }?.readText()
            }
            val body = kept ?: client.extrasJson(id, info.isSeries).also { fresh ->
                withContext(Dispatchers.IO) { runCatching { file.writeText(fresh) } }
            }
            val extras = withContext(Dispatchers.Default) { TmdbClient.parse(JSONObject(body), info.isSeries, language) }
            if (language != tmdbLanguage()) return  // the language changed meanwhile
            tmdbExtras[id] = extras
            extras.logo?.let { ImageLoader.prefetch(appContext, it.url) }
        } catch (e: Exception) {
            // Left (or failed) before the answer came: ask again next time.
            tmdbAsked.remove(id)
            if (e is CancellationException) throw e
            android.util.Log.w("Tmdb", "extras $id failed", e)
        }
    }

    /** Every title's TMDB details and logo, fetched in the background so they're ready before they're shown. */
    private fun prefetchExtras(infos: List<TitleInfo>) {
        infos.forEach { info -> scope.launch { loadExtras(info) } }
    }

    /** TMDB's films and shows for [query]; empty with no TMDB token. Throws when TMDB can't be reached. */
    suspend fun searchTmdb(query: String): List<TmdbTitle> = tmdb?.search(query).orEmpty()

    // Files' artwork: what TMDB answered for each name, kept on disk a month (a name's answer
    // rarely changes). A name TMDB doesn't know is kept too, as "none", so it isn't asked again.
    private val fileTitles = mutableStateMapOf<dev.player.tv.data.NameGuess, Optional<TmdbTitle>>()
    private val fileTitlesAsked = HashSet<dev.player.tv.data.NameGuess>()
    private val tmdbLimit = kotlinx.coroutines.sync.Semaphore(4)

    /** The TMDB title a file or folder name was matched to, once [loadFileTitle] has looked. */
    fun fileTitle(guess: dev.player.tv.data.NameGuess): TmdbTitle? = fileTitles[guess]?.orElse(null)

    suspend fun loadFileTitle(guess: dev.player.tv.data.NameGuess) {
        val client = tmdb ?: return
        if (!fileTitlesAsked.add(guess)) return
        val file = File(tmdbDir, "name-" + tmdbLanguage() + "-" + guess.toString().hashCode().toUInt().toString(16) + "-" + guess.title.length + ".json")
        try {
            val kept = withContext(Dispatchers.IO) {
                file.takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < 30L * 24 * 3600 * 1000 }?.readText()
            }
            val body = kept ?: tmdbLimit.withPermit { client.searchJson(guess.title) }.also { fresh ->
                withContext(Dispatchers.IO) { runCatching { file.writeText(fresh) } }
            }
            val results = withContext(Dispatchers.Default) { TmdbClient.parseSearch(JSONObject(body)) }
            fileTitles[guess] = Optional.ofNullable(dev.player.tv.data.FileArt.pick(guess, results))
        } catch (e: Exception) {
            fileTitlesAsked.remove(guess)
            if (e is CancellationException) throw e
            android.util.Log.w("Tmdb", "search for a file name failed", e)
        }
    }

    /** TMDB's [episode] of [season] of the show with TMDB [id], once [loadSeason] has fetched it. */
    fun tmdbEpisode(id: Int, season: Int, episode: Int): TmdbEpisode? = tmdbSeasons["$id:$season"]?.get(episode)

    /** [loadSeason] by the show's TMDB id. */
    suspend fun loadSeason(id: Int, season: Int) {
        val client = tmdb ?: return
        val key = "$id:$season"
        if (!seasonsAsked.add(key)) return
        try { tmdbSeasons[key] = tmdbLimit.withPermit { client.season(id, season) } } catch (e: Exception) { seasonsAsked.remove(key); if (e is CancellationException) throw e; android.util.Log.w("Tmdb", "season $key failed", e) }
    }

    private val tmdbSeasons = mutableStateMapOf<String, Map<Int, TmdbEpisode>>()
    private val seasonsAsked = HashSet<String>()

    /** TMDB's [episode] of [season], once [loadSeason] has fetched that season. */
    fun tmdbEpisode(info: TitleInfo, season: Int, episode: Int): TmdbEpisode? =
        info.tmdbId?.let { tmdbSeasons["$it:$season"]?.get(episode) }

    /** Fetches a season's episode names, pictures, overviews and dates, once a run. */
    suspend fun loadSeason(info: TitleInfo, season: Int) {
        val client = tmdb ?: return
        val id = info.tmdbId?.takeIf { info.isSeries } ?: return
        val key = "$id:$season"
        if (!seasonsAsked.add(key)) return
        try { tmdbSeasons[key] = client.season(id, season) } catch (e: Exception) { seasonsAsked.remove(key); if (e is CancellationException) throw e; android.util.Log.w("Tmdb", "season $key failed", e) }
    }

    fun files(torrent: Torrent): List<TorrentFile> {
        val source = details[torrent.hash]?.files ?: torrent.files
        return memo("files:${torrent.hash}", source) { source.sortedNaturally { it.path } }
    }

    /** Artwork and title for a Continue Watching item: from its torrent, or for a file from Files what TMDB says its name is. */
    fun titleInfo(progress: PlaybackProgress): dev.player.tv.data.TitleInfo? =
        (progress.source as? MediaSource.TorrentItem)?.let { src -> torrents.firstOrNull { it.hash == src.hash }?.info }
            ?: fileInfo(progress.source, progress.title, progress.collectionTitle)

    /** The season and episode a Continue Watching card is on: from its file's path in the torrent, else its name. */
    private fun episodeOf(item: UpNextItem): dev.player.tv.data.EpisodeNumber? {
        val src = item.source as? MediaSource.TorrentItem
        val path = src?.let { s -> torrent(s.hash)?.let { files(it) }?.firstOrNull { it.id == s.fileIndex }?.path }
        return dev.player.tv.data.Release.episodeNumber(path ?: item.fileName)
    }

    /** The picture for a Continue Watching card: the title's own artwork. */
    fun continueArt(item: UpNextItem): String? {
        val info = titleInfo(item.record) ?: return null
        return info.backdropUrl?.replace("/w1280/", "/w780/") ?: info.posterUrl
    }

    /** "S1 · E3 · 32 min left" or "Up Next · S1 · E4": the episode read from the file's path in its torrent when the name alone has none. */
    fun cardLine(item: UpNextItem): String {
        val episode = episodeOf(item)?.let { "S${it.season} · E${it.episode}" }
        if (item.isNextEpisode) return listOfNotNull("Up Next", episode).joinToString(" · ")
        return listOfNotNull(episode, dev.player.tv.data.Release.timeLeft(item.record.duration - item.record.position)).joinToString(" · ")
    }

    /** Loads the files of a card's torrent, which name its episode when the saved name doesn't. */
    suspend fun loadCardFiles(item: UpNextItem) {
        val src = item.source as? MediaSource.TorrentItem ?: return
        if (details[src.hash] == null && torrents.any { it.hash == src.hash && it.files.isEmpty() }) loadDetails(src.hash)
    }

    /** The name to look a video from Files up by: a share's whole path, else the file in its folder. Null for anything else. */
    private fun fileGuess(source: MediaSource, fileName: String, folder: String?): dev.player.tv.data.NameGuess? {
        val url = (source as? MediaSource.Url)?.url ?: return null
        val path = dev.player.tv.data.SmbAddress.parse(url)?.browsePath
            ?: if (url.startsWith("content://")) listOfNotNull(folder, fileName).joinToString("/") else return null
        return dev.player.tv.data.FileArt.guessPath(path, true)
    }

    /** A file's film or show, once [loadFileInfo] has looked. */
    fun fileInfo(source: MediaSource, fileName: String, folder: String?): dev.player.tv.data.TitleInfo? =
        fileGuess(source, fileName, folder)?.let(::fileTitle)?.let {
            dev.player.tv.data.TitleInfo(title = it.title, year = it.year, overview = it.overview, posterUrl = it.posterUrl,
                backdropUrl = it.backdropUrl, isSeries = it.isSeries, tmdbId = it.id)
        }

    suspend fun loadFileInfo(source: MediaSource, fileName: String, folder: String?) {
        fileGuess(source, fileName, folder)?.let { loadFileTitle(it) }
    }

    fun torrent(hash: String): Torrent? {
        val library = torrents.firstOrNull { it.hash == hash }  // read first: it changes when titles are localized
        return details[hash]?.let(::localized) ?: library
    }

    suspend fun remove(torrent: Torrent) {
        if (dev.player.tv.data.LibraryTitle.isHash(torrent.hash)) {
            errorMessage = "This title comes from a library folder: take the folder out of the library in Files."
            return
        }
        catalogEntry(torrent.hash)?.let { entry ->
            try { removeCatalog(entry) } catch (e: Exception) { errorMessage = "Couldn't remove: ${e.message}" }
            return
        }
        val client = client ?: return
        try {
            client.remove(torrent.hash)
            refresh()
        } catch (e: Exception) {
            errorMessage = "Couldn't remove torrent: ${e.message}"
        }
    }

    // Progress sync

    val syncConfig: SyncServerConfig?
        get() = TorrServerConfig.normalizedUrl(syncAddress, DEFAULT_SYNC_PORT)
            ?.let { SyncServerConfig(it, syncToken.ifEmpty { null }) }

    val folderConfig: WebDavConfig?
        get() = WebDavConfig.normalizedUrl(folderUrl)?.let { WebDavConfig(it, folderUser, folderPassword) }

    /** Where progress syncs now, or null: it stays on this TV. */
    private fun syncTransport(): SyncTransport? = when (syncKind) {
        SyncKind.Off -> null
        SyncKind.Server -> syncConfig?.let(::SyncClient)
        SyncKind.Folder -> folderConfig?.let { WebDavTransport(it, deviceID, deviceName) }
        SyncKind.Drive -> driveTransport(driveRefresh, driveEmail)
    }

    private fun driveTransport(refreshToken: String, email: String) =
        if (refreshToken.isEmpty() || !googleSignIn.configured) null
        else GoogleDriveTransport(googleSignIn, refreshToken, email.ifEmpty { "account" }, deviceID, deviceName)

    val syncOn: Boolean get() = syncTransport() != null

    /** Checks the server answers before saving, and syncs through it. An empty address turns sync off. */
    suspend fun updateSync(address: String, token: String) {
        val trimmed = address.trim()
        if (trimmed.isNotEmpty()) {
            val url = TorrServerConfig.normalizedUrl(trimmed, DEFAULT_SYNC_PORT)
                ?: throw IllegalArgumentException("Enter an address like 192.168.1.10:8095")
            SyncClient(SyncServerConfig(url, token.ifEmpty { null })).check()
        }
        syncAddress = trimmed
        syncToken = token
        prefs.edit().putString("syncAddress", trimmed).putString("syncToken", dev.player.tv.data.Secrets.encrypt(token)).apply()
        applySync(if (trimmed.isEmpty()) SyncKind.Off else SyncKind.Server)
    }

    /** Checks the folder can be read (making it when it isn't there) before saving, and syncs through it. */
    suspend fun updateSyncFolder(url: String, user: String, password: String) {
        val trimmed = url.trim()
        if (trimmed.isNotEmpty()) {
            val folder = WebDavConfig.normalizedUrl(trimmed)
                ?: throw IllegalArgumentException("Enter the folder's address, like https://cloud.example.com/remote.php/dav/files/me/Player")
            WebDavTransport(WebDavConfig(folder, user.trim(), password), deviceID, deviceName).check()
        }
        folderUrl = trimmed
        folderUser = user.trim()
        folderPassword = password
        prefs.edit().putString("folderUrl", trimmed).putString("folderUser", folderUser)
            .putString("folderPassword", dev.player.tv.data.Secrets.encrypt(password)).apply()
        applySync(if (trimmed.isEmpty()) SyncKind.Off else SyncKind.Folder)
    }

    /**
     * Waits for the viewer to enter [code] at Google, checks the Drive folder can be read, and
     * syncs through it.
     */
    suspend fun finishDriveSignIn(code: GoogleSignIn.DeviceCode) {
        val account = googleSignIn.finish(code)
        driveTransport(account.refreshToken, account.email ?: "")?.check()
        val previous = driveRefresh
        driveRefresh = account.refreshToken
        driveEmail = account.email ?: ""
        prefs.edit().putString("driveRefresh", dev.player.tv.data.Secrets.encrypt(driveRefresh))
            .putString("driveEmail", driveEmail).apply()
        if (previous.isNotEmpty() && previous != driveRefresh) googleSignIn.revoke(previous)
        applySync(SyncKind.Drive)
    }

    /** Syncs through Google Drive again, signed in as before. */
    suspend fun useDrive() = applySync(SyncKind.Drive)

    /** Forgets the Google account here and at Google; sync turns off if it went through Drive. */
    suspend fun signOutOfDrive() {
        val token = driveRefresh
        driveRefresh = ""
        driveEmail = ""
        prefs.edit().remove("driveRefresh").remove("driveEmail").apply()
        if (syncKind == SyncKind.Drive) applySync(SyncKind.Off)
        if (token.isNotEmpty()) googleSignIn.revoke(token)
    }

    /** Keeps progress on this TV only; the server's and the folder's settings stay, to turn back on. */
    suspend fun turnSyncOff() = applySync(SyncKind.Off)

    private suspend fun applySync(kind: SyncKind) {
        syncKind = kind
        prefs.edit().putString("syncKind", kind.name).apply()
        store.configure(syncTransport())
        if (kind != SyncKind.Off) {
            if (liveWanted) store.startLive()
            syncNow()
        }
    }

    fun currentFolderPassword(): String = folderPassword

    fun currentSyncToken(): String = syncToken

    fun startLiveSync() {
        liveWanted = true
        scope.launch {
            storeReady.await()
            if (liveWanted) store.startLive()
        }
    }

    fun stopLiveSync() {
        liveWanted = false
        store.stopLive()
    }

    suspend fun syncNow() {
        storeReady.await()
        syncState = store.syncNow()
        refreshContinueWatching()
    }

    /** Fetch the latest position from other devices, but never hold up playback for long. */
    suspend fun syncBeforePlay() {
        if (!syncOn) return
        withTimeoutOrNull(2_500) { storeReady.await(); store.syncNow() }
    }

    /** Called by the player. Runs in the app scope so a save made while the player closes still lands. */
    fun saveProgress(progress: PlaybackProgress) {
        scope.launch {
            store.save(progress)
            refreshContinueWatching()
        }
    }

    suspend fun refreshContinueWatching() {
        val records = store.recent(2000)
        progressRecords = records
        // Leaving out what this TV can't open: a Mac's or iPad's files, another TV's storage.
        val hosts = smbServers.map { it.id }.toSet()
        // Up to 2,000 records sorted and grouped: off the main thread, which the player and the
        // focus animations share (it runs after every save while a video plays).
        val (openable, resumable, items) = withContext(Dispatchers.Default) {
            val openable = records.filter { Openable.check(it, deviceID, hosts) }
            Triple(openable, openable.filter { it.isResumable }, UpNext.items(openable))
        }
        continueWatching = resumable
        allUpNext = items
        // Names and pictures for the files among them; the cards fill in as TMDB answers.
        openable.take(30).forEach { scope.launch { loadFileInfo(it.source, it.title, it.collectionTitle) } }
    }

    fun progress(source: MediaSource): PlaybackProgress? = continueWatching.firstOrNull { it.key == source.key }

    /** The saved position of [source], watched to the end or not: it knows the video's length. */
    fun record(source: MediaSource): PlaybackProgress? = recordsByKey[source.key]

    suspend fun forget(progress: PlaybackProgress) {
        store.remove(progress.key)
        refreshContinueWatching()
    }

    /** Removes a whole show (every episode's progress) from Continue Watching. */
    suspend fun forget(item: UpNextItem) {
        item.keys.forEach { store.remove(it) }
        refreshContinueWatching()
    }

    fun playRequest(torrent: Torrent, file: TorrentFile): PlayRequest {
        val files = files(torrent)
        val next = memo("next:${torrent.hash}:${file.id}", files) { NextEpisode.after(file, files) }
        return PlayRequest(MediaSource.TorrentItem(torrent.hash, file.id), file.name, torrent.info.title, next)
    }

    /** The player looks up the episode after a next episode itself, once it's playing. */
    fun playRequest(item: UpNextItem) =
        PlayRequest(item.source, item.fileName, titleInfo(item.record)?.title ?: item.record.collectionTitle,
            if (item.isNextEpisode) null else item.record.next)

    /** The episode after `fileIndex`, fetching the torrent's files if needed. */
    suspend fun nextEpisode(hash: String, fileIndex: Int): NextEpisode? {
        if (details[hash] == null) loadDetails(hash)
        val torrent = details[hash] ?: return null
        val files = files(torrent)
        return files.firstOrNull { it.id == fileIndex }?.let { NextEpisode.after(it, files) }
    }
}

/** "Episode 2" before "Episode 10", like Finder's sort. */
fun naturalCompare(a: String, b: String): Int = compareNaturalParts(naturalParts(a), naturalParts(b))

private val naturalPattern = Regex("\\d+|\\D+")

/** "S01E10.mkv" → "s", "01", "e", "10", ".mkv": what [naturalCompare] compares, worked out once per name. */
internal fun naturalParts(s: String): List<String> = naturalPattern.findAll(s.lowercase()).map { it.value }.toList()

/** Sorted as [naturalCompare] would, splitting each name once instead of on every comparison. */
fun <T> List<T>.sortedNaturally(name: (T) -> String): List<T> =
    map { it to naturalParts(name(it)) }.sortedWith { x, y -> compareNaturalParts(x.second, y.second) }.map { it.first }

internal fun compareNaturalParts(pa: List<String>, pb: List<String>): Int {
    for (i in 0 until minOf(pa.size, pb.size)) {
        val x = pa[i]
        val y = pb[i]
        val c = if (x[0].isDigit() && y[0].isDigit()) {
            x.trimStart('0').length.compareTo(y.trimStart('0').length).takeIf { it != 0 } ?: x.trimStart('0').compareTo(y.trimStart('0'))
        } else x.compareTo(y)
        if (c != 0) return c
    }
    return pa.size.compareTo(pb.size)
}

data class ReleaseLanguages(val audio: List<String>, val subtitles: List<String>)

/** The catalog's voices for a title; empty when it hasn't got it, with its [message] if any. */
data class CatalogMatch(
    val voices: List<CatalogOption>, val isSeries: Boolean, val message: String? = null, val source: CatalogSource? = null,
)

/** A stream to play, the headers it needs, and whether it's HLS (its address may not say). */
data class CatalogStream(val url: String, val headers: Map<String, String>, val hls: Boolean)

/** How a saved online version is named: its voice, or its provider when that has just the one. */
val CatalogEntry.label: String
    get() = if (isOnlyVoice(voice)) sourceName ?: "Rezka" else voice

/** Whether a voice is a provider's one unnamed voice, by its name now or as earlier versions saved it. */
fun isOnlyVoice(name: String) = name == OnlyVoice || name == "Only Voice Available" || name == "Default"

/** The number in a season's name ("2 сезон"). */
private val SeasonNumber = Regex("[0-9]+")

/** The name for a show's one voice when the catalog doesn't name it. */
const val OnlyVoice = "Only Voice"

/** A catalog search, kept as an address (for a show with one unnamed voice, which has no address of its own). */
data class SearchRef(
    val query: String,
    val year: Int?,
    val source: String? = null,
    val original: String? = null,
    val serial: Boolean? = null,
) {
    suspend fun run(client: CatalogClient) = client.search(query, year, source, original, serial)

    fun encode(): String = PREFIX + JSONObject().put("q", query).putOpt("year", year).putOpt("source", source)
        .putOpt("original", original).putOpt("serial", serial)

    companion object {
        private const val PREFIX = "search:"

        fun decode(ref: String): SearchRef? {
            if (!ref.startsWith(PREFIX)) return null
            return runCatching {
                val o = JSONObject(ref.removePrefix(PREFIX))
                SearchRef(
                    query = o.getString("q"),
                    year = if (o.has("year")) o.getInt("year") else null,
                    source = o.optString("source").ifEmpty { null },
                    original = o.optString("original").ifEmpty { null },
                    serial = if (o.has("serial")) o.getBoolean("serial") else null,
                )
            }.getOrNull()
        }
    }
}

enum class SyncKind { Off, Server, Folder, Drive }
