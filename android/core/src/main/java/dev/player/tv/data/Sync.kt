package dev.player.tv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date

data class SyncServerConfig(val baseUrl: String, val token: String? = null)

class SyncException(message: String) : IOException(message)

/**
 * Where records are synced: the sync server or a WebDAV folder. Records are JSON objects with at
 * least "key" and "updatedAt"; for both, the newest copy of a key wins.
 */
interface SyncTransport {
    /** Which server or folder: a new one starts from scratch. */
    val id: String
    /** Whether [pull] can wait for changes (a long poll); otherwise changes are looked for now and then. */
    val waits: Boolean
    /** Throws, with a message for the viewer, when it can't be reached or rejects the sign-in. */
    suspend fun check()
    /** Sends records; false when the other side had newer copies of some (worth pulling). */
    suspend fun push(records: List<JSONObject>): Boolean
    /** Records changed after [since], and the position to ask from next time. */
    suspend fun pull(since: Int, wait: Int): Pair<Int, List<JSONObject>>
}

/** Client for `sync-server/player_sync.py`. */
class SyncClient(val config: SyncServerConfig) : SyncTransport {
    private val headers: Map<String, String>
        get() = config.token?.takeIf { it.isNotEmpty() }?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()

    override val id get() = config.baseUrl
    override val waits = true

    suspend fun health(): JSONObject = JSONObject(send("${config.baseUrl}/v1/health", timeoutMs = 10_000))

    /** A server with sync turned off (only the online catalog) isn't one to sync with. */
    override suspend fun check() {
        if (!health().optBoolean("sync", true)) throw SyncException("That server runs the online catalog only, not sync.")
    }

    override suspend fun push(records: List<JSONObject>): Boolean {
        val body = JSONObject().put("records", JSONArray(records)).toString()
        val reply = JSONObject(send("${config.baseUrl}/v1/progress", "PUT", body, 20_000))
        // The server keeps only what's newer than its own copy.
        return reply.getJSONArray("accepted").length() >= records.size
    }

    /** Records changed after `since`. With `wait` > 0 the server holds the request (long poll). */
    override suspend fun pull(since: Int, wait: Int): Pair<Int, List<JSONObject>> {
        val reply = JSONObject(send("${config.baseUrl}/v1/progress?since=$since&wait=$wait", timeoutMs = (wait + 15) * 1000))
        return reply.getInt("seq") to reply.getJSONArray("records").objects()
    }

    private suspend fun send(url: String, method: String = "GET", body: String? = null, timeoutMs: Int): String =
        try {
            Http.send(url, method, body, headers, timeoutMs)
        } catch (e: HttpException) {
            throw SyncException(
                if (e.code == 401) "The sync server rejected the access token."
                else "The sync server returned HTTP ${e.code}."
            )
        }
}

sealed class SyncState {
    data object Off : SyncState()
    data object Syncing : SyncState()
    data class Synced(val at: Long) : SyncState()
    data class Failed(val message: String) : SyncState()

    val description: String
        get() = when (this) {
            Off -> "Sync off: progress stays on this device"
            Syncing -> "Syncing…"
            is Synced -> "Synced ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))}"
            is Failed -> "Offline: $message"
        }
}

/**
 * Progress store that works offline and syncs with the sync server or a WebDAV folder, same
 * rules as the Apple apps: reads come from the local cache, writes land locally first and are
 * queued until the other side has them, and other devices' changes come in by a long poll (the
 * server) or a look every minute (a folder).
 *
 * Besides playback positions it keeps the other records that travel the same way, such as the
 * online titles saved to the library ([extras]).
 */
class ProgressRepository(dir: File) {
    private val recordsFile = File(dir, "progress.json")
    private val extrasFile = File(dir, "extras.json")
    private val stateFile = File(dir, "sync-state.json")
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val records = mutableMapOf<String, PlaybackProgress>()
    private val extras = mutableMapOf<String, JSONObject>()
    private var server: String? = null
    private var seq = 0
    private val pending = mutableSetOf<String>()
    private var transport: SyncTransport? = null
    private var liveJob: Job? = null
    /** A folder's file is written at most every [FOLDER_PUSH_GAP_MS]; this is the write waiting for its turn. */
    private var laterPush: Job? = null
    private var lastPush = 0L

    private val _syncState = MutableStateFlow<SyncState>(SyncState.Off)
    val syncState: StateFlow<SyncState> = _syncState

    /** Bumped whenever records arrive from another device. */
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes

    init {
        dir.mkdirs()
        runCatching {
            JSONArray(recordsFile.readText()).objects().mapNotNull(PlaybackProgress::fromJson).forEach {
                records[it.key] = PlaybackProgress.newest(records[it.key], it)!!
            }
        }
        val hadExtras = extrasFile.exists()
        runCatching { JSONArray(extrasFile.readText()).objects().forEach { mergeExtra(it) } }
        runCatching {
            val s = JSONObject(stateFile.readText())
            server = s.optStringOrNull("server")
            seq = s.optInt("seq")
            s.optJSONArray("pending")?.let { a -> (0 until a.length()).forEach { pending += a.getString(it) } }
        }
        // Before this kept extras it dropped them: read everything from the start once, to fetch them.
        if (!hadExtras) {
            seq = 0
            writeAtomically(extrasFile, "[]")
        }
    }

    // Reads

    suspend fun progress(key: String): PlaybackProgress? = mutex.withLock { records[key]?.takeUnless { it.deleted } }

    suspend fun recent(limit: Int): List<PlaybackProgress> = withContext(Dispatchers.Default) {
        mutex.withLock { records.values.filter { !it.deleted }.sortedByDescending { it.updatedAt }.take(limit) }
    }

    /** The other records whose key starts with [prefix], removed ones included (tombstones). */
    suspend fun extras(prefix: String): List<JSONObject> = mutex.withLock { extras.filterKeys { it.startsWith(prefix) }.values.toList() }

    // Writes

    // Each write below serialises and writes whole files, so it runs on IO: the app model calls
    // from the main thread, and the player saves every ten seconds. (The push bookkeeping stays
    // on the caller's thread, as before.)

    private var lastPersist = 0L

    /**
     * [urgent] false for the saves every ten seconds while a video plays: the record is updated in memory and synced
     * at once, but the file (all records, up to 2,000) is rewritten at most once a minute. A save on pause or
     * leaving is urgent, so a kill mid-film loses a minute of position at worst.
     */
    suspend fun save(progress: PlaybackProgress, urgent: Boolean = true) {
        locked {
            records[progress.key] = PlaybackProgress.newest(records[progress.key], progress)!!
            val now = System.currentTimeMillis()
            if (urgent || now - lastPersist >= 60_000) { persistRecords(); lastPersist = now }
            enqueue(progress.key)
        }
        pushSoon()
    }

    suspend fun remove(key: String) {
        val removed = locked {
            val r = records[key]?.takeUnless { it.deleted } ?: return@locked false
            records[key] = r.copy(deleted = true, updatedAt = System.currentTimeMillis())
            persistRecords()
            enqueue(key)
            true
        }
        if (!removed) return
        pushSoon()
    }

    /** Saves another kind of record ("key" and "updatedAt" required); newest wins, as for progress. */
    suspend fun saveExtra(record: JSONObject) {
        val merged = locked {
            if (!mergeExtra(record)) return@locked false
            persistExtras()
            enqueue(record.getString("key"))
            true
        }
        if (!merged) return
        pushSoon()
    }

    // Sync

    /** Switches servers or folders, or turns sync off with null. A new one starts from scratch. */
    suspend fun configure(transport: SyncTransport?) {
        stopLive()
        laterPush?.cancel()
        locked {
            this.transport = transport
            val id = transport?.id
            if (id != server) {
                server = id
                seq = 0
                pending.clear()
                if (id != null) pending += records.keys + extras.keys
                persistState()
            }
        }
        _syncState.value = if (transport == null) SyncState.Off else SyncState.Syncing
    }

    /** Push queued changes, then pull everything new. */
    suspend fun syncNow(): SyncState {
        if (transport == null) return SyncState.Off
        laterPush?.cancel()
        pushPending()
        pull(wait = 0)
        return _syncState.value
    }

    /**
     * Keeps looking for other devices' changes until [stopLive] or [configure]: a long poll to the
     * server, or a look at the folder every minute. Retries with backoff when offline.
     */
    fun startLive() {
        val transport = transport ?: return
        if (liveJob?.isActive == true) return
        liveJob = scope.launch {
            var backoff = 2L
            while (isActive) {
                if (pull(wait = if (transport.waits) 25 else 0)) {
                    backoff = 2
                    pushPending()
                    if (!transport.waits) delay(FOLDER_LOOK_EVERY_MS)
                } else {
                    delay(backoff * 1000)
                    backoff = minOf(backoff * 2, 60)
                }
            }
        }
    }

    /** Stops looking for changes; a write still waiting for its turn goes now (the app is being left). */
    fun stopLive() {
        liveJob?.cancel()
        liveJob = null
        if (laterPush?.isActive == true) {
            laterPush?.cancel()
            scope.launch { pushPending() }
        }
    }

    private fun enqueue(key: String) {
        if (transport == null && server == null) return
        pending += key
        persistState()
    }

    /**
     * The server takes every save straight away. A folder's file is a whole file to upload each
     * time, so while a video plays (a save every ten seconds) it's written at most every half minute.
     */
    private suspend fun pushSoon() {
        val transport = transport ?: return
        if (transport.waits) return pushPending()
        if (laterPush?.isActive == true) return
        val wait = lastPush + FOLDER_PUSH_GAP_MS - System.currentTimeMillis()
        if (wait <= 0) return pushPending()
        laterPush = scope.launch {
            delay(wait)
            pushPending()
        }
    }

    // Both write the sync state (and pull the records) to disk: on IO, whoever calls.
    private suspend fun pushPending() = withContext(Dispatchers.IO) { pushPendingNow() }
    private suspend fun pull(wait: Int): Boolean = withContext(Dispatchers.IO) { pullNow(wait) }

    private suspend fun pushPendingNow() {
        val transport = transport ?: return
        val batch = mutex.withLock { pending.mapNotNull { records[it]?.toJson() ?: extras[it] } }
        if (batch.isEmpty()) return
        lastPush = System.currentTimeMillis()
        try {
            val allTaken = transport.push(batch)
            mutex.withLock {
                // Records re-saved while the push was in flight stay queued.
                batch.filter { stamp(currentJson(it.getString("key"))) == stamp(it) }.forEach { pending -= it.getString("key") }
                persistState()
            }
            if (!allTaken) pull(wait = 0) // the other side had newer copies
            else _syncState.value = SyncState.Synced(System.currentTimeMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _syncState.value = SyncState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun pullNow(wait: Int): Boolean {
        val transport = transport ?: return false
        val since = mutex.withLock { seq }
        return try {
            val (newSeq, incoming) = transport.pull(since, wait)
            var changed = false
            mutex.withLock {
                if (transport.id != server) return false // switched meanwhile
                var extrasChanged = false
                for (o in incoming) {
                    val r = PlaybackProgress.fromJson(o)
                    if (r == null) {
                        // Not a playback position: kept as it is (the library's online titles, say).
                        if (o.optString("key").isNotEmpty() && o.has("updatedAt") && mergeExtra(o)) extrasChanged = true
                        continue
                    }
                    val winner = PlaybackProgress.newest(records[r.key], r)
                    if (winner != records[r.key]) {
                        records[r.key] = winner!!
                        changed = true
                    }
                }
                if (changed) persistRecords()
                if (extrasChanged) persistExtras()
                changed = changed || extrasChanged
                seq = maxOf(seq, newSeq)
                persistState()
            }
            _syncState.value = SyncState.Synced(System.currentTimeMillis())
            if (changed) _changes.value++
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _syncState.value = SyncState.Failed(e.message ?: e.javaClass.simpleName)
            false
        }
    }

    /** Keeps [record] when it's newer than the copy here; whether it was. */
    private fun mergeExtra(record: JSONObject): Boolean {
        val key = record.optString("key").ifEmpty { return false }
        val had = extras[key]
        if (had != null && stamp(had) > stamp(record)) return false
        if (had != null && had.toString() == record.toString()) return false
        extras[key] = record
        return true
    }

    private fun currentJson(key: String): JSONObject? = records[key]?.toJson() ?: extras[key]

    private fun stamp(o: JSONObject?) = o?.optDouble("updatedAt", 0.0) ?: -1.0

    private fun persistRecords() {
        val text = JSONArray(records.values.map { it.toJson() }).toString()
        writeAtomically(recordsFile, text)
    }

    private fun persistExtras() = writeAtomically(extrasFile, JSONArray(extras.values.toList()).toString())

    private fun persistState() {
        val text = JSONObject().put("server", server ?: JSONObject.NULL).put("seq", seq)
            .put("pending", JSONArray(pending.toList())).toString()
        writeAtomically(stateFile, text)
    }

    /** [block] under the lock, on IO: it may write files. */
    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(file)
    }

    /** For tests and shutdown. */
    suspend fun flush() = withContext(Dispatchers.IO) { mutex.withLock { persistRecords(); persistExtras(); persistState() } }

    private companion object {
        const val FOLDER_PUSH_GAP_MS = 30_000L
        const val FOLDER_LOOK_EVERY_MS = 60_000L
    }
}
