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

/** Client for `sync-server/player_sync.py`. */
class SyncClient(val config: SyncServerConfig) {
    private val headers: Map<String, String>
        get() = config.token?.takeIf { it.isNotEmpty() }?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()

    suspend fun health(): Int = JSONObject(send("${config.baseUrl}/v1/health", timeoutMs = 10_000)).getInt("seq")

    /** Returns the server's sequence number and the keys it kept (it drops older copies). */
    suspend fun push(records: List<PlaybackProgress>): Pair<Int, Set<String>> {
        val body = JSONObject().put("records", JSONArray(records.map { it.toJson() })).toString()
        val reply = JSONObject(send("${config.baseUrl}/v1/progress", "PUT", body, 20_000))
        val accepted = reply.getJSONArray("accepted").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        return reply.getInt("seq") to accepted
    }

    /** Records changed after `since`. With `wait` > 0 the server holds the request (long poll). */
    suspend fun pull(since: Int, wait: Int = 0): Pair<Int, List<PlaybackProgress>> {
        val reply = JSONObject(send("${config.baseUrl}/v1/progress?since=$since&wait=$wait", timeoutMs = (wait + 15) * 1000))
        // One bad record (e.g. from a newer client) mustn't block sync.
        val records = reply.getJSONArray("records").objects().mapNotNull(PlaybackProgress::fromJson)
        return reply.getInt("seq") to records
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
 * Progress store that works offline and syncs with the self-hosted server, same rules as the
 * Apple apps: reads come from the local cache, writes land locally first and are queued until
 * the server accepts them, and a long poll brings other devices' changes in within a second.
 */
class ProgressRepository(dir: File) {
    private val recordsFile = File(dir, "progress.json")
    private val stateFile = File(dir, "sync-state.json")
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val records = mutableMapOf<String, PlaybackProgress>()
    private var server: String? = null
    private var seq = 0
    private val pending = mutableSetOf<String>()
    private var client: SyncClient? = null
    private var liveJob: Job? = null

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
        runCatching {
            val s = JSONObject(stateFile.readText())
            server = s.optStringOrNull("server")
            seq = s.optInt("seq")
            s.optJSONArray("pending")?.let { a -> (0 until a.length()).forEach { pending += a.getString(it) } }
        }
    }

    // Reads

    suspend fun progress(key: String): PlaybackProgress? = mutex.withLock { records[key]?.takeUnless { it.deleted } }

    suspend fun recent(limit: Int): List<PlaybackProgress> = mutex.withLock {
        records.values.filter { !it.deleted }.sortedByDescending { it.updatedAt }.take(limit)
    }

    // Writes

    suspend fun save(progress: PlaybackProgress) {
        mutex.withLock {
            records[progress.key] = PlaybackProgress.newest(records[progress.key], progress)!!
            persistRecords()
            enqueue(progress.key)
        }
        pushPending()
    }

    suspend fun remove(key: String) {
        mutex.withLock {
            val r = records[key]?.takeUnless { it.deleted } ?: return
            records[key] = r.copy(deleted = true, updatedAt = System.currentTimeMillis())
            persistRecords()
            enqueue(key)
        }
        pushPending()
    }

    // Sync

    /** Switches servers, or turns sync off with null. A new server starts from scratch. */
    suspend fun configure(config: SyncServerConfig?) {
        stopLive()
        mutex.withLock {
            client = config?.let(::SyncClient)
            val id = config?.baseUrl
            if (id != server) {
                server = id
                seq = 0
                pending.clear()
                if (id != null) pending += records.keys
                persistState()
            }
        }
        _syncState.value = if (config == null) SyncState.Off else SyncState.Syncing
    }

    /** Push queued changes, then pull everything new. */
    suspend fun syncNow(): SyncState {
        if (client == null) return SyncState.Off
        pushPending()
        pull(wait = 0)
        return _syncState.value
    }

    /** Keeps a long poll open until [stopLive] or [configure]; retries with backoff when offline. */
    fun startLive() {
        if (client == null || liveJob?.isActive == true) return
        liveJob = scope.launch {
            var backoff = 2L
            while (isActive) {
                if (pull(wait = 25)) {
                    backoff = 2
                    pushPending()
                } else {
                    delay(backoff * 1000)
                    backoff = minOf(backoff * 2, 60)
                }
            }
        }
    }

    fun stopLive() {
        liveJob?.cancel()
        liveJob = null
    }

    private fun enqueue(key: String) {
        if (client == null && server == null) return
        pending += key
        persistState()
    }

    private suspend fun pushPending() {
        val client = client ?: return
        val batch = mutex.withLock { pending.mapNotNull { records[it] } }
        if (batch.isEmpty()) return
        try {
            val (_, accepted) = client.push(batch)
            mutex.withLock {
                // Records re-saved while the push was in flight stay queued.
                batch.filter { records[it.key]?.updatedAt == it.updatedAt }.forEach { pending -= it.key }
                persistState()
            }
            if (accepted.size < batch.size) pull(wait = 0) // the server had newer copies
            else _syncState.value = SyncState.Synced(System.currentTimeMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _syncState.value = SyncState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun pull(wait: Int): Boolean {
        val client = client ?: return false
        val since = mutex.withLock { seq }
        val requestedServer = client.config.baseUrl
        return try {
            val (newSeq, incoming) = client.pull(since, wait)
            var changed = false
            mutex.withLock {
                if (requestedServer != server) return false // switched servers meanwhile
                for (r in incoming) {
                    val winner = PlaybackProgress.newest(records[r.key], r)
                    if (winner != records[r.key]) {
                        records[r.key] = winner!!
                        changed = true
                    }
                }
                if (changed) persistRecords()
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

    private fun persistRecords() {
        val text = JSONArray(records.values.map { it.toJson() }).toString()
        writeAtomically(recordsFile, text)
    }

    private fun persistState() {
        val text = JSONObject().put("server", server ?: JSONObject.NULL).put("seq", seq)
            .put("pending", JSONArray(pending.toList())).toString()
        writeAtomically(stateFile, text)
    }

    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(file)
    }

    /** For tests and shutdown. */
    suspend fun flush() = withContext(Dispatchers.IO) { mutex.withLock { persistRecords(); persistState() } }
}
