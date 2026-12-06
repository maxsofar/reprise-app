package dev.player.tv.data

import org.json.JSONArray
import org.json.JSONObject

/** A folder of small text files somewhere online: what folder sync needs from a WebDAV folder or Google Drive. */
interface SyncFolder {
    /** A file in the folder: its name and a tag that changes whenever its contents do. */
    data class Entry(val name: String, val tag: String)

    /** The files in the folder. Creates the folder when it isn't there. */
    suspend fun list(): List<Entry>
    /** A file's text, or null when there's no such file. */
    suspend fun get(name: String): String?
    suspend fun put(name: String, text: String)
}

/**
 * Sync through a folder. Each device writes one file of its own, `progress-<device>.json`, with
 * every record it has saved, so two devices never write the same file; each reads the others'
 * files when they change and keeps the newest copy of every record, the same rule as the sync
 * server's. Nothing waits for changes: they're looked for every minute or so while the app is
 * open, and before playing.
 */
open class FolderSyncTransport(
    private val folder: SyncFolder,
    override val id: String,
    private val deviceID: String,
    private val deviceName: String,
) : SyncTransport {
    private val ownName = "$PREFIX$deviceID.json"

    /** What this device's file holds; read from the folder before the first write. */
    private var own: MutableMap<String, JSONObject>? = null
    /** Each file's tag when it was last read, so a file is read again only once it has changed. */
    private val seen = HashMap<String, String>()

    override val waits = false

    override suspend fun check() {
        folder.list()
    }

    override suspend fun push(records: List<JSONObject>): Boolean {
        val own = own ?: (folder.get(ownName)?.let(::recordsOf) ?: emptyList())
            .associateByTo(HashMap()) { it.getString("key") }.also { own = it }
        for (r in records) {
            val key = r.optString("key")
            if (key.isNotEmpty() && newer(r, own[key])) own[key] = r
        }
        val file = JSONObject()
            .put("version", 1)
            .put("deviceID", deviceID)
            .put("deviceName", deviceName)
            .put("records", JSONArray(own.values.toList()))
        folder.put(ownName, file.toString())
        return true
    }

    override suspend fun pull(since: Int, wait: Int): Pair<Int, List<JSONObject>> {
        val out = ArrayList<JSONObject>()
        for (entry in folder.list()) {
            if (!entry.name.startsWith(PREFIX) || !entry.name.endsWith(".json")) continue
            // This device's own file is read once, before it has written; after that it holds nothing new.
            if (seen[entry.name] == entry.tag || (entry.name == ownName && own != null)) continue
            val text = folder.get(entry.name) ?: continue
            val records = recordsOf(text) ?: continue // half-written or from a newer app: skipped until it changes
            if (entry.name == ownName && own == null) own = records.associateByTo(HashMap()) { it.getString("key") }
            out += records
            seen[entry.name] = entry.tag
        }
        return 0 to out
    }

    companion object {
        const val PREFIX = "progress-"

        private fun recordsOf(text: String): List<JSONObject>? = runCatching {
            JSONObject(text).getJSONArray("records").objects().filter { it.optString("key").isNotEmpty() }
        }.getOrNull()

        private fun newer(a: JSONObject, b: JSONObject?) = b == null || a.optDouble("updatedAt", 0.0) >= b.optDouble("updatedAt", 0.0)
    }
}
