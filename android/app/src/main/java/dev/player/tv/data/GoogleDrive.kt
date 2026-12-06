package dev.player.tv.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Signing in to Google on a TV: the TV shows a short code, and the viewer enters it at
 * google.com/device on a phone or computer. Asks only for files the app makes itself
 * (drive.file: Google doesn't allow the hidden app folder, drive.appdata, in this kind of
 * sign-in), plus the account's email address, to show who is signed in.
 *
 * [clientId] and [clientSecret] are a "TVs and Limited Input devices" OAuth client from Google
 * Cloud. For an installed app the secret isn't secret; Google still asks for it.
 */
class GoogleSignIn(private val clientId: String, private val clientSecret: String) {
    /** What to show the viewer while they sign in on another device. */
    data class DeviceCode(val deviceCode: String, val userCode: String, val url: String, val expiresAtMs: Long, val intervalS: Int) {
        /** The link for the QR code: Google fills the code in, so the viewer only has to confirm it matches. */
        val qrUrl: String get() = "$url?user_code=${java.net.URLEncoder.encode(userCode, "UTF-8")}"
    }

    /** A finished sign-in: the long-lived refresh token, and the account's email (null if Google didn't say). */
    data class Account(val refreshToken: String, val email: String?)

    val configured: Boolean get() = clientId.isNotEmpty()

    suspend fun start(): DeviceCode {
        val r = post(DEVICE_URL, "client_id" to clientId, "scope" to SCOPES)
        val json = jsonOf(r) ?: throw SyncException("Google didn't answer the sign-in request (HTTP ${r.code}).")
        if (r.code !in 200..299) throw SyncException("Google refused the sign-in: ${errorOf(json)}")
        return DeviceCode(
            deviceCode = json.getString("device_code"),
            userCode = json.getString("user_code"),
            url = json.optString("verification_url").ifEmpty { json.optString("verification_uri", "https://www.google.com/device") },
            expiresAtMs = System.currentTimeMillis() + json.optLong("expires_in", 1800) * 1000,
            intervalS = json.optInt("interval", 5),
        )
    }

    /** Waits until the viewer has signed in on their other device. Throws when they decline or the code runs out. */
    suspend fun finish(code: DeviceCode): Account {
        var interval = code.intervalS.coerceAtLeast(1)
        while (System.currentTimeMillis() < code.expiresAtMs) {
            delay(interval * 1000L)
            val r = post(TOKEN_URL, "client_id" to clientId, "client_secret" to clientSecret,
                "device_code" to code.deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code")
            val json = jsonOf(r) ?: continue
            when (json.optString("error")) {
                "" -> {
                    // Google's consent page has a box per permission; without the Drive one, sync can't work.
                    if (!grantsDrive(json.optString("scope"))) {
                        runCatching { revoke(json.optString("refresh_token").ifEmpty { json.optString("access_token") }) }
                        throw SyncException(NO_DRIVE)
                    }
                    val refresh = json.optString("refresh_token").ifEmpty { throw SyncException("Google gave no lasting sign-in. Try again.") }
                    return Account(refresh, emailIn(json.optString("id_token")))
                }
                "authorization_pending" -> {}
                "slow_down" -> interval += 5
                "access_denied" -> throw SyncException("Sign-in was declined.")
                "expired_token" -> break
                else -> throw SyncException("Google refused the sign-in: ${errorOf(json)}")
            }
        }
        throw SyncException("The code ran out before sign-in finished. Try again.")
    }

    /** A fresh access token for [refreshToken], and how long it lasts. */
    suspend fun accessToken(refreshToken: String): Pair<String, Long> {
        val r = post(TOKEN_URL, "client_id" to clientId, "client_secret" to clientSecret,
            "refresh_token" to refreshToken, "grant_type" to "refresh_token")
        val json = jsonOf(r) ?: throw SyncException("Google didn't answer (HTTP ${r.code}).")
        if (json.optString("error") == "invalid_grant") throw SyncException(SIGNED_OUT)
        if (r.code !in 200..299) throw SyncException("Google refused: ${errorOf(json)}")
        return json.getString("access_token") to json.optLong("expires_in", 3600)
    }

    /** Signs this TV out at Google too, so the sign-in no longer shows in the account's settings. */
    suspend fun revoke(refreshToken: String) {
        runCatching { post(REVOKE_URL, "token" to refreshToken) }
    }

    private suspend fun post(url: String, vararg fields: Pair<String, String>): Fetch.Response =
        Fetch.call(url, "POST", mapOf("Content-Type" to "application/x-www-form-urlencoded"), form(*fields).toByteArray())

    companion object {
        private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val SCOPES = "openid email $DRIVE_SCOPE"
        const val SIGNED_OUT = "Google sign-in has ended. Sign in again in Settings."
        const val NO_DRIVE = "Google Drive access wasn't allowed. Sign in again, and tick the box for Google Drive files on Google's page."

        /** Whether a token's granted scopes include Drive. A missing list means Google didn't say: assume yes. */
        internal fun grantsDrive(scope: String) = scope.isBlank() || DRIVE_SCOPE in scope.split(' ')
        private const val DEVICE_URL = "https://oauth2.googleapis.com/device/code"
        private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        private const val REVOKE_URL = "https://oauth2.googleapis.com/revoke"

        internal fun form(vararg fields: Pair<String, String>) =
            fields.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }

        private fun jsonOf(r: Fetch.Response) = runCatching { JSONObject(String(r.body, Charsets.UTF_8)) }.getOrNull()

        internal fun errorOf(json: JSONObject): String {
            val e = json.opt("error")
            return (e as? JSONObject)?.optString("message")
                ?: json.optString("error_description").ifEmpty { e?.toString() ?: "unknown error" }
        }

        /** The email in an ID token's payload. The token came straight from Google over HTTPS, so its signature isn't checked. */
        internal fun emailIn(idToken: String): String? = runCatching {
            val payload = idToken.split('.')[1]
            JSONObject(String(java.util.Base64.getUrlDecoder().decode(payload.trimEnd('=')), Charsets.UTF_8))
                .optString("email").ifEmpty { null }
        }.getOrNull()
    }
}

/**
 * A "Reprise Sync" folder (or an older install's "Player Sync") in the viewer's Google Drive, made by the app: the same small files as
 * in a WebDAV folder, synced the same way. The app sees only what it made (and so does any other
 * app of the same Google Cloud project); the rest of the Drive stays out of its reach.
 */
class GoogleDriveFolder(private val signIn: GoogleSignIn, private val refreshToken: String) : SyncFolder {
    private val lock = Mutex()
    private var token: String? = null
    private var expiresAtMs = 0L
    /** Each file's Drive id, by name, from the last listing. */
    private val ids = HashMap<String, String>()
    private var folderId: String? = null

    /** The sync folder's id: the oldest the app made (under either name, so the old one wins), so two devices that made one at once agree; or a new one. */
    private suspend fun folder(): String {
        folderId?.let { return it }
        val r = send("$FILES_URL?q=" + query(FOLDER_QUERY) + "&orderBy=createdTime&pageSize=10&fields=files(id%2Cname)", "GET")
        check(r, "find the Drive folder")
        parseList(String(r.body, Charsets.UTF_8)).firstOrNull()?.let { folderId = it.id; return it.id }
        val meta = JSONObject().put("name", FOLDER_NAME).put("mimeType", FOLDER_TYPE)
        val made = send("$FILES_URL?fields=id", "POST", meta.toString().toByteArray(), "application/json; charset=utf-8")
        check(made, "make the Drive folder")
        return JSONObject(String(made.body, Charsets.UTF_8)).getString("id").also { folderId = it }
    }

    override suspend fun list(): List<SyncFolder.Entry> {
        val parent = folder()
        val r = send("$FILES_URL?q=" + query("'$parent' in parents and trashed = false") + LIST_PARAMS, "GET")
        if (r.code == 404) { folderId = null; ids.clear(); return emptyList() } // folder removed meanwhile
        check(r, "read the Drive folder")
        val files = parseList(String(r.body, Charsets.UTF_8))
        ids.clear()
        files.forEach { ids[it.name] = it.id }
        return files.map { SyncFolder.Entry(it.name, it.tag) }
    }

    override suspend fun get(name: String): String? {
        val id = ids[name] ?: run { list(); ids[name] } ?: return null
        val r = send("$FILES_URL/$id?alt=media", "GET")
        if (r.code == 404) { ids.remove(name); return null }
        check(r, "read $name")
        return String(r.body, Charsets.UTF_8)
    }

    override suspend fun put(name: String, text: String) {
        val id = ids[name] ?: run { list(); ids[name] }
        if (id != null) {
            val r = send("$UPLOAD_URL/$id?uploadType=media", "PATCH", text.toByteArray(), "application/json; charset=utf-8")
            if (r.code != 404) return check(r, "save $name")
            ids.remove(name) // removed meanwhile: made anew below
        }
        val (body, type) = multipart(name, text, folder())
        val r = send("$UPLOAD_URL?uploadType=multipart&fields=id", "POST", body, type)
        check(r, "save $name")
        runCatching { JSONObject(String(r.body, Charsets.UTF_8)).getString("id") }.getOrNull()?.let { ids[name] = it }
    }

    private suspend fun accessToken(renew: Boolean): String = lock.withLock {
        val now = System.currentTimeMillis()
        token?.takeIf { !renew && now < expiresAtMs }?.let { return it }
        val (fresh, lasts) = signIn.accessToken(refreshToken)
        token = fresh
        expiresAtMs = now + (lasts - 60).coerceAtLeast(30) * 1000
        fresh
    }

    /** Sends with the access token, getting a new one once if Google says it has run out. */
    private suspend fun send(url: String, method: String, body: ByteArray? = null, type: String? = null): Fetch.Response {
        var renew = false
        while (true) {
            val headers = buildMap {
                put("Authorization", "Bearer " + accessToken(renew))
                if (type != null) put("Content-Type", type)
            }
            val r = Fetch.call(url, method, headers, body)
            if (r.code != 401 || renew) return r
            renew = true
        }
    }

    private fun check(r: Fetch.Response, doing: String) {
        if (r.code in 200..299) return
        val why = runCatching { GoogleSignIn.errorOf(JSONObject(String(r.body, Charsets.UTF_8))) }.getOrNull()
        throw SyncException(
            when {
                r.code == 401 -> GoogleSignIn.SIGNED_OUT
                r.code == 403 && why?.contains("insufficient authentication scopes", ignoreCase = true) == true -> GoogleSignIn.NO_DRIVE
                r.code == 403 -> "Google Drive won't let this app $doing" + (why?.let { ": $it" } ?: ".")
                else -> "Couldn't $doing: Google Drive returned HTTP ${r.code}" + (why?.let { " ($it)" } ?: "") + "."
            }
        )
    }

    internal data class DriveFile(val id: String, val name: String, val tag: String)

    companion object {
        private const val FILES_URL = "https://www.googleapis.com/drive/v3/files"
        private const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
        const val FOLDER_NAME = "Reprise Sync"
        /** What installs before the rename called it: still found and used, so their progress stays. */
        const val LEGACY_FOLDER_NAME = "Player Sync"
        private const val FOLDER_TYPE = "application/vnd.google-apps.folder"
        private const val FOLDER_QUERY = "(name = '$FOLDER_NAME' or name = '$LEGACY_FOLDER_NAME') and mimeType = '$FOLDER_TYPE' and trashed = false"
        // Newest first, so when two files share a name (two first writes at once) the newer one is used.
        private const val LIST_PARAMS = "&pageSize=1000&orderBy=modifiedTime%20desc" +
            "&fields=files(id%2Cname%2Cmd5Checksum%2CmodifiedTime%2Csize)"

        private fun query(q: String) = java.net.URLEncoder.encode(q, "UTF-8").replace("+", "%20")

        internal fun parseList(json: String): List<DriveFile> {
            val seen = HashSet<String>()
            return JSONObject(json).optJSONArray("files")?.objects().orEmpty().mapNotNull { f ->
                val name = f.optString("name")
                if (name.isEmpty() || !seen.add(name)) return@mapNotNull null
                val tag = f.optString("md5Checksum").ifEmpty { f.optString("modifiedTime") + "/" + f.optString("size") }
                DriveFile(f.getString("id"), name, tag)
            }
        }

        /** A new file's name and place (the sync folder) and its text, in one upload. */
        internal fun multipart(name: String, text: String, parent: String): Pair<ByteArray, String> {
            val boundary = "player-" + java.util.UUID.randomUUID().toString()
            val meta = JSONObject().put("name", name).put("parents", org.json.JSONArray().put(parent))
            val body = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
                "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$text\r\n--$boundary--\r\n"
            return body.toByteArray() to "multipart/related; boundary=$boundary"
        }
    }
}

/** Sync through the app's sync folder in Google Drive: see [FolderSyncTransport]. */
class GoogleDriveTransport(signIn: GoogleSignIn, refreshToken: String, account: String, deviceID: String, deviceName: String) :
    FolderSyncTransport(GoogleDriveFolder(signIn, refreshToken), "gdrive:$account", deviceID, deviceName)
