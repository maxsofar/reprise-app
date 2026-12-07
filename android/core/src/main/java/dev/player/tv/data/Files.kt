package dev.player.tv.data

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.storage.StorageManager
import android.provider.MediaStore
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.session.Session
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import dev.player.tv.sortedNaturally
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/*
 * The Files section: videos on the TV's own storage and USB drives (as Android's media index
 * lists them), and on SMB network shares. Either plays as a plain address: content://… for a
 * local file, smb://host/share/path for a shared one (SmbDataSource reads those).
 */

/** A folder or a video in a listing; [url] is what plays (or, for a folder, null). */
data class FileEntry(val name: String, val path: String, val isFolder: Boolean, val url: String? = null, val size: Long = 0)

object VideoFiles {
    private val extensions = setOf(
        "mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "mts", "wmv", "webm", "mpg", "mpeg", "flv", "vob", "3gp", "ogv",
    )

    fun isVideo(name: String) = name.substringAfterLast('.', "").lowercase() in extensions

    /** Folders first, then videos, each in natural order (Episode 2 before Episode 10). */
    fun sorted(entries: List<FileEntry>): List<FileEntry> =
        entries.filter { it.isFolder }.sortedNaturally { it.name } + entries.filter { !it.isFolder }.sortedNaturally { it.name }

    /** The video after [name] in a folder's listing, for Up Next. */
    fun after(name: String, entries: List<FileEntry>): FileEntry? {
        val videos = entries.filter { !it.isFolder }.sortedNaturally { it.name }
        val i = videos.indexOfFirst { it.name == name }
        return if (i >= 0) videos.getOrNull(i + 1) else null
    }

    fun parent(path: String) = path.trimEnd('/').substringBeforeLast('/', "")
    fun join(path: String, name: String) = if (path.isEmpty()) name else "$path/$name"
}

// Local storage

/** A storage volume Android's media index knows: the TV's own storage, or a USB drive. */
data class LocalVolume(val id: String, val name: String)

/** The videos Android has indexed on this TV and its USB drives, browsed as folders. */
class LocalVideos(private val context: Context) {
    private data class Video(val volume: String, val folder: String, val name: String, val url: String, val size: Long)

    @Volatile private var videos: List<Video>? = null

    /** Reads the index again (a drive plugged in, new files). */
    fun refresh() { videos = null }

    private fun all(): List<Video> = videos ?: scan().also { videos = it }

    fun volumes(): List<LocalVolume> {
        val names = volumeNames()
        return all().map { it.volume }.distinct().map { id -> LocalVolume(id, names[id] ?: fallbackName(id)) }
            .sortedBy { if (it.id == MediaStore.VOLUME_EXTERNAL_PRIMARY) 0 else 1 }
    }

    /** A folder of [volume] ("" for its top): the folders in it that hold videos, and its videos. */
    fun list(volume: String, path: String): List<FileEntry> {
        val here = all().filter { it.volume == volume }
        val prefix = if (path.isEmpty()) "" else "$path/"
        val folders = here.mapNotNull { v ->
            if (!v.folder.startsWith(prefix) || v.folder == path) null else v.folder.removePrefix(prefix).substringBefore('/')
        }.filter { it.isNotEmpty() }.distinct().map { FileEntry(it, prefix + it, isFolder = true) }
        val files = here.filter { it.folder == path }.map { FileEntry(it.name, prefix + it.name, false, it.url, it.size) }
        return VideoFiles.sorted(folders + files)
    }

    /** The video after the one at [url], in the same folder. */
    fun next(url: String): FileEntry? {
        val v = all().firstOrNull { it.url == url } ?: return null
        return VideoFiles.after(v.name, list(v.volume, v.folder))
    }

    private fun scan(): List<Video> {
        val out = ArrayList<Video>()
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val uri = if (modern) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val columns = if (modern) arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.RELATIVE_PATH, MediaStore.Video.Media.VOLUME_NAME,
        ) else arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.SIZE,
            @Suppress("DEPRECATION") MediaStore.Video.Media.DATA)
        context.contentResolver.query(uri, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1) ?: continue
                val size = c.getLong(2)
                val volume: String
                val folder: String
                if (modern) {
                    folder = (c.getString(3) ?: "").trim('/')
                    volume = c.getString(4) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
                } else {
                    // /storage/emulated/0/Movies/a.mkv or /storage/1234-5678/Movies/a.mkv
                    val parts = (c.getString(3) ?: continue).removePrefix("/storage/").split('/')
                    val emulated = parts.firstOrNull() == "emulated"
                    volume = if (emulated) "external_primary" else parts.firstOrNull() ?: continue
                    folder = parts.drop(if (emulated) 2 else 1).dropLast(1).joinToString("/")
                }
                val itemUri = if (modern) ContentUris.withAppendedId(MediaStore.Video.Media.getContentUri(volume), id)
                    else ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                out += Video(volume, folder, name, itemUri.toString(), size)
            }
        }
        return out
    }

    /** "Internal shared storage", "SanDisk USB drive"… as the TV names its volumes. */
    private fun volumeNames(): Map<String, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyMap()
        val storage = context.getSystemService(StorageManager::class.java) ?: return emptyMap()
        return storage.storageVolumes.mapNotNull { v -> v.mediaStoreVolumeName?.let { it to v.getDescription(context) } }.toMap()
    }

    private fun fallbackName(id: String) = if (id == MediaStore.VOLUME_EXTERNAL_PRIMARY) "This TV" else "USB Drive"
}

// SMB shares

/**
 * A computer or NAS added in Files, its shares shown as its top folders. Kept on this TV only;
 * AppModel encrypts the password before saving it.
 */
data class SmbServer(val host: String, val user: String = "", val password: String = "", val domain: String = "") {
    val id get() = host.lowercase()
    val name get() = host

    fun url(path: String): String {
        val share = path.substringBefore('/')
        return SmbAddress(host, share, path.substringAfter('/', "")).url
    }

    fun toJson(): JSONObject = JSONObject().put("host", host).put("user", user).put("password", password).put("domain", domain)

    companion object {
        fun fromJson(o: JSONObject): SmbServer? = runCatching {
            SmbServer(o.getString("host"), o.optString("user"), o.optString("password"), o.optString("domain"))
        }.getOrNull()

        fun listFromJson(text: String?): List<SmbServer> = runCatching {
            val a = JSONArray(text ?: return emptyList())
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }.distinctBy { it.id }
        }.getOrDefault(emptyList())

        fun listToJson(servers: List<SmbServer>): String = JSONArray().apply { servers.forEach { put(it.toJson()) } }.toString()
    }
}

/**
 * A folder pinned to the top of Files: [path] within the server ([network]) or storage volume
 * whose id is [place].
 */
data class PinnedFolder(val place: String, val path: String, val network: Boolean) {
    val id get() = (if (network) "smb:" else "local:") + place + "/" + path
    val name get() = path.substringAfterLast('/')

    companion object {
        fun listFromJson(text: String?): List<PinnedFolder> = runCatching {
            val a = JSONArray(text ?: return emptyList())
            (0 until a.length()).mapNotNull { i ->
                a.optJSONObject(i)?.let { PinnedFolder(it.getString("place"), it.getString("path"), it.getBoolean("network")) }
            }.distinctBy { it.id }
        }.getOrDefault(emptyList())

        fun listToJson(pins: List<PinnedFolder>): String = JSONArray().apply {
            pins.forEach { put(JSONObject().put("place", it.place).put("path", it.path).put("network", it.network)) }
        }.toString()
    }
}

/** smb://host/share/folder/file.mkv, each part percent-encoded. */
data class SmbAddress(val host: String, val share: String, val path: String) {
    val url: String
        get() = "smb://$host/" + (listOf(share) + path.split('/').filter { it.isNotEmpty() }).joinToString("/") { encode(it) }

    val name get() = path.substringAfterLast('/')

    /** As Files lists it: the share, then the folders in it. */
    val browsePath get() = if (path.isEmpty()) share else "$share/$path"

    companion object {
        fun parse(url: String): SmbAddress? {
            if (!url.startsWith("smb://", ignoreCase = true)) return null
            val parts = url.substring(6).split('/').filter { it.isNotEmpty() }
            if (parts.size < 2) return null
            return SmbAddress(parts[0], decode(parts[1]), parts.drop(2).joinToString("/") { decode(it) })
        }

        private fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        private fun decode(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    }
}

/** Connections to the servers, kept open between listings and reads; reconnects when one drops. */
object SmbPool {
    /** The servers added in Files, for their passwords (set by AppModel). */
    @Volatile var servers: List<SmbServer> = emptyList()

    private val client by lazy {
        SMBClient(SmbConfig.builder().withTimeout(30, TimeUnit.SECONDS).withSoTimeout(60, TimeUnit.SECONDS).build())
    }
    private val sessions = HashMap<String, Session>()
    private val shares = HashMap<String, DiskShare>()

    private fun serverFor(host: String) = servers.firstOrNull { it.id == host.lowercase() } ?: SmbServer(host)

    /** Signed in to [server] with the details given; [fresh] signs in again even when connected. */
    @Synchronized
    private fun session(server: SmbServer, fresh: Boolean = false): Session {
        if (!fresh) sessions[server.id]?.takeIf { it.connection.isConnected }?.let { return it }
        drop(server.id)
        val (name, port) = server.host.substringBefore(':') to (server.host.substringAfter(':', "").toIntOrNull() ?: 445)
        // Each attempt on a new connection: after a failed sign-in, the client's cached one has no
        // credits left ("Not enough credits (0 available)…") and every later request on it fails.
        fun signIn(auth: AuthenticationContext): Session {
            val connection = client.connect(name, port)
            try {
                return connection.authenticate(auth)
            } catch (e: Exception) {
                runCatching { connection.close(true) }
                throw e
            }
        }
        val session = if (server.user.isBlank()) signIn(AuthenticationContext.guest())
        else try {
            signIn(AuthenticationContext(server.user, server.password.toCharArray(), server.domain.ifBlank { null }))
        } catch (e: SMBApiException) {
            // A Microsoft account (an email) that Windows only takes as MicrosoftAccount\you@….
            if (e.status != NtStatus.STATUS_LOGON_FAILURE || '@' !in server.user || server.domain.isNotBlank()) throw e
            signIn(AuthenticationContext(server.user, server.password.toCharArray(), "MicrosoftAccount"))
        }
        sessions[server.id] = session
        return session
    }

    @Synchronized
    private fun share(host: String, share: String): DiskShare {
        val key = "${host.lowercase()}/${share.lowercase()}"
        shares[key]?.takeIf { it.isConnected }?.let { return it }
        shares.remove(key)?.let { runCatching { it.close() } }
        val disk = session(serverFor(host)).connectShare(share) as? DiskShare
            ?: throw IllegalStateException("$share isn't a shared folder")
        shares[key] = disk
        return disk
    }

    @Synchronized
    private fun drop(id: String) {
        shares.keys.filter { it.startsWith("$id/") }.forEach { k -> shares.remove(k)?.let { runCatching { it.close() } } }
        sessions.remove(id)?.let { s -> runCatching { s.close() }; runCatching { s.connection.close(true) } }
    }

    /** Forgets a server's connection (removed, or its password changed). */
    fun forget(server: SmbServer) = drop(server.id)

    /** Signs in with [server]'s details and lists its shares: the check before it's added. */
    fun shares(server: SmbServer, fresh: Boolean = false): List<FileEntry> {
        val session = session(server, fresh)
        val list = ServerService(SMBTransportFactories.SRVSVC.getTransport(session)).shares1
        // Folders only (type 0), not the hidden admin ones (C$, IPC$).
        return list.filter { it.type and 0xFFFF == 0 && !it.netName.endsWith("$") }
            .map { FileEntry(it.netName, it.netName, isFolder = true) }
            .sortedNaturally { it.name }
    }

    /** A folder of [server]: "" lists its shares, "Share/Folder" what's in that folder. */
    fun list(server: SmbServer, path: String): List<FileEntry> {
        if (path.isEmpty()) return shares(server)
        val share = path.substringBefore('/')
        val inside = path.substringAfter('/', "")
        val disk = share(server.host, share)
        val entries = disk.list(inside.replace('/', '\\')).mapNotNull { f ->
            val name = f.fileName
            if (name == "." || name == ".." || name.startsWith(".")) return@mapNotNull null
            val attributes = f.fileAttributes
            if (attributes and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value != 0L) return@mapNotNull null
            if (attributes and FileAttributes.FILE_ATTRIBUTE_SYSTEM.value != 0L) return@mapNotNull null
            val folder = attributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
            if (!folder && !VideoFiles.isVideo(name)) return@mapNotNull null
            val p = VideoFiles.join(path, name)
            FileEntry(name, p, folder, if (folder) null else server.url(p), f.endOfFile)
        }
        return VideoFiles.sorted(entries)
    }

    /** The video after the one at [url], in the same folder. */
    fun next(url: String): FileEntry? {
        val a = SmbAddress.parse(url) ?: return null
        return VideoFiles.after(a.name, list(serverFor(a.host), VideoFiles.parent(a.browsePath)))
    }

    /** Opens a file for reading (SmbDataSource). */
    fun open(a: SmbAddress): com.hierynomus.smbj.share.File {
        fun attempt() = share(a.host, a.share).openFile(
            a.path.replace('/', '\\'), EnumSet.of(AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
        )
        return try {
            attempt()
        } catch (e: Exception) {
            // A connection that dropped while idle: once more on a fresh one.
            drop(a.host.lowercase())
            attempt()
        }
    }
}

/**
 * Whether Continue Watching should offer a saved video on this TV: streams, its own storage, and
 * shares on computers added here. A Mac's or iPad's files (file://) and another TV's storage aren't.
 */
object Openable {
    fun check(record: PlaybackProgress, thisDevice: String, smbHosts: Set<String>): Boolean {
        val url = (record.source as? MediaSource.Url)?.url ?: return true
        return when (url.substringBefore(':').lowercase()) {
            "http", "https" -> true
            "content" -> record.deviceID == thisDevice
            "smb" -> SmbAddress.parse(url)?.host?.lowercase() in smbHosts
            else -> false
        }
    }
}
