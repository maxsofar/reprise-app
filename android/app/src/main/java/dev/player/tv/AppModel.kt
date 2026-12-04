package dev.player.tv

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import dev.player.tv.ui.ImageLoader
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.player.tv.data.DiscoveredServer
import dev.player.tv.data.MediaSource
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.TmdbExtras
import dev.player.tv.data.TmdbClient
import dev.player.tv.data.TmdbEpisode
import dev.player.tv.data.NextEpisode
import dev.player.tv.data.PlaybackProgress
import dev.player.tv.data.ProgressRepository
import dev.player.tv.data.ServerDiscovery
import dev.player.tv.data.SyncClient
import dev.player.tv.data.SyncServerConfig
import dev.player.tv.data.SyncState
import dev.player.tv.data.Torrent
import dev.player.tv.data.TorrServerClient
import dev.player.tv.data.UpNext
import dev.player.tv.data.UpNextItem
import dev.player.tv.data.TorrServerConfig
import dev.player.tv.data.TorrentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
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

    fun updateSubtitleLanguage(code: String?) {
        subtitleLanguage = code
        prefs.edit().putString("subtitleLanguage", code).apply()
    }

    var serverAddress by mutableStateOf(prefs.getString("serverAddress", "") ?: "")
        private set
    var username by mutableStateOf(prefs.getString("username", "") ?: "")
        private set
    private var password = prefs.getString("password", "") ?: ""

    var torrents by mutableStateOf<List<Torrent>>(emptyList())
        private set
    val details = mutableStateMapOf<String, Torrent>()
    var loadingDetails by mutableStateOf<Set<String>>(emptySet())
        private set
    var isRefreshing by mutableStateOf(false)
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

    val store = ProgressRepository(File(context.filesDir, "progress"))
    var syncAddress by mutableStateOf(prefs.getString("syncAddress", "") ?: "")
        private set
    private var syncToken = prefs.getString("syncToken", "") ?: ""
    var syncState by mutableStateOf<SyncState>(SyncState.Off)
        private set

    /** Set once the store knows the sync server; the activity starts syncing before then on a cold start. */
    private val storeReady = CompletableDeferred<Unit>()
    private var liveWanted = false

    val deviceID: String = prefs.getString("deviceID", null)
        ?: UUID.randomUUID().toString().uppercase().also { prefs.edit().putString("deviceID", it).apply() }
    val deviceName: String = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    init {
        scope.launch { store.syncState.collect { syncState = it } }
        scope.launch { store.changes.collect { refreshContinueWatching() } }
        scope.launch {
            store.configure(syncConfig)
            storeReady.complete(Unit)
            refreshContinueWatching()
        }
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
            .putString("password", password).apply()
        serverVersion = version
        details.clear()
        refresh()
        return version
    }

    suspend fun refresh() {
        val client = client ?: return
        isRefreshing = true
        try {
            if (serverVersion == null) serverVersion = runCatching { client.echo() }.getOrNull()
            torrents = client.list().sortedByDescending { it.timestamp ?: 0 }
            prefetchExtras(torrents.map { it.info })
            errorMessage = null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            errorMessage = "Can't reach TorrServer: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            isRefreshing = false
        }
        refreshContinueWatching()
    }

    suspend fun loadDetails(hash: String) {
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

    // TMDB: age rating, genres and cast (with the token from local.properties; none, none fetched).
    private val tmdb = BuildConfig.TMDB_TOKEN.takeIf { it.isNotBlank() }?.let { TmdbClient(it) }
    private val tmdbExtras = mutableStateMapOf<Int, TmdbExtras>()
    private val tmdbAsked = HashSet<Int>()

    /** What TMDB adds to [info], once [loadExtras] has fetched it. */
    fun extras(info: TitleInfo): TmdbExtras? = info.tmdbId?.let { tmdbExtras[it] }

    // TMDB's answers, kept a week: a title's logo, rating and genres are there at once, not a
    // second or two after it comes on screen. (Versioned: a change to what's asked starts afresh.)
    private val tmdbDir by lazy { File(context.cacheDir, "tmdb-v3").apply { mkdirs() } }

    /**
     * Fetches [info]'s age rating, genres, cast, logo and trailers, once a run (a failure is tried
     * again next time), from the copy on disk when it's under a week old. Starts loading the logo too.
     */
    suspend fun loadExtras(info: TitleInfo) {
        val client = tmdb ?: return
        val id = info.tmdbId ?: return
        if (!tmdbAsked.add(id)) return
        val file = File(tmdbDir, "${if (info.isSeries) "tv" else "movie"}-$id.json")
        try {
            val kept = withContext(Dispatchers.IO) {
                file.takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < 7L * 24 * 3600 * 1000 }?.readText()
            }
            val body = kept ?: client.extrasJson(id, info.isSeries).also { fresh ->
                withContext(Dispatchers.IO) { runCatching { file.writeText(fresh) } }
            }
            val extras = withContext(Dispatchers.Default) { TmdbClient.parse(JSONObject(body), info.isSeries) }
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

    /** Artwork and title for a Continue Watching item, from the torrent it belongs to. */
    fun titleInfo(progress: PlaybackProgress): dev.player.tv.data.TitleInfo? =
        (progress.source as? MediaSource.TorrentItem)?.let { src -> torrents.firstOrNull { it.hash == src.hash }?.info }

    fun torrent(hash: String): Torrent? = details[hash] ?: torrents.firstOrNull { it.hash == hash }

    suspend fun remove(torrent: Torrent) {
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

    /** Checks the server answers before saving. An empty address turns sync off. */
    suspend fun updateSync(address: String, token: String) {
        val trimmed = address.trim()
        if (trimmed.isNotEmpty()) {
            val url = TorrServerConfig.normalizedUrl(trimmed, DEFAULT_SYNC_PORT)
                ?: throw IllegalArgumentException("Enter an address like 192.168.1.10:8095")
            SyncClient(SyncServerConfig(url, token.ifEmpty { null })).health()
        }
        syncAddress = trimmed
        syncToken = token
        prefs.edit().putString("syncAddress", trimmed).putString("syncToken", token).apply()
        store.configure(syncConfig)
        store.startLive()
        syncNow()
    }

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
        if (syncConfig == null) return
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
        continueWatching = records.filter { it.isResumable }
        allUpNext = UpNext.items(records)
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
