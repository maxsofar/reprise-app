package dev.player.tv.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.BuildConfig
import dev.player.tv.SyncKind
import dev.player.tv.data.DiscoveredServer
import dev.player.tv.data.GoogleSignIn
import dev.player.tv.data.Languages
import dev.player.tv.ui.AppColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val Dim = Color.White.copy(alpha = 0.6f)
private val Card = Color.White.copy(alpha = 0.08f)

/** A message under a button: good news, bad news, or neither. */
private data class Note(val text: String, val bad: Boolean = false)

/** Settings on a phone: one page of sections (the server, progress sync, languages, about). */
@Composable
fun PhoneSettings(model: AppModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var address by remember { mutableStateOf(model.serverAddress) }
    var username by remember { mutableStateOf(model.username) }
    var password by remember { mutableStateOf("") }
    var serverNote by remember { mutableStateOf<Note?>(null) }
    var connecting by remember { mutableStateOf(false) }

    var kind by remember { mutableStateOf(model.syncKind) }
    var syncAddress by remember { mutableStateOf(model.syncAddress) }
    var syncToken by remember { mutableStateOf("") }
    var folderUrl by remember { mutableStateOf(model.folderUrl) }
    var folderUser by remember { mutableStateOf(model.folderUser) }
    var folderPassword by remember { mutableStateOf("") }
    var syncNote by remember { mutableStateOf<Note?>(null) }
    var syncBusy by remember { mutableStateOf(false) }
    var driveCode by remember { mutableStateOf<GoogleSignIn.DeviceCode?>(null) }
    var driveJob by remember { mutableStateOf<Job?>(null) }

    fun connect(value: String = address) {
        connecting = true
        serverNote = null
        scope.launch {
            serverNote = try {
                val version = model.updateServer(value, username, password.ifEmpty { model.currentPassword() })
                password = ""
                model.refresh()
                Note("Connected · $version")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Note(e.message ?: e.javaClass.simpleName, bad = true)
            }
            connecting = false
        }
    }

    fun saveSync() {
        syncBusy = true
        syncNote = null
        scope.launch {
            syncNote = try {
                if (kind == SyncKind.Folder) model.updateSyncFolder(folderUrl, folderUser, folderPassword.ifEmpty { model.currentFolderPassword() })
                else model.updateSync(syncAddress, syncToken.ifEmpty { model.currentSyncToken() })
                syncToken = ""; folderPassword = ""
                null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Note(e.message ?: e.javaClass.simpleName, bad = true)
            }
            syncBusy = false
        }
    }

    fun signIn() {
        syncBusy = true
        syncNote = null
        driveJob = scope.launch {
            try {
                val code = model.googleSignIn.start()
                driveCode = code
                model.finishDriveSignIn(code)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                syncNote = Note(e.message ?: e.javaClass.simpleName, bad = true)
            } finally {
                driveCode = null
                syncBusy = false
            }
        }
    }

    fun pick(server: DiscoveredServer) {
        when (server.kind) {
            DiscoveredServer.Kind.TorrServer -> { address = server.address; connect(server.address) }
            DiscoveredServer.Kind.Sync -> { kind = SyncKind.Server; syncAddress = server.address; saveSync() }
            else -> {}
        }
    }

    val connectNeeded = serverNote?.bad == true || model.errorMessage != null || address != model.serverAddress ||
        username != model.username || password.isNotEmpty()
    val syncChanged = kind != model.syncKind || when (kind) {
        SyncKind.Server -> syncAddress != model.syncAddress || syncToken.isNotEmpty()
        SyncKind.Folder -> folderUrl != model.folderUrl || folderUser != model.folderUser || folderPassword.isNotEmpty()
        else -> false
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text("Settings", fontSize = 28.sp, color = Color.White, modifier = Modifier.padding(start = 8.dp))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {

            Header("TorrServer")
            Group {
                Field("Address", address, { address = it }, "192.168.1.10:8090", keyboard = KeyboardType.Uri)
                Field("Username", username, { username = it }, "Optional")
                Field("Password", password, { password = it }, if (model.currentPassword().isEmpty()) "Optional" else "Unchanged if empty", secret = true)
            }
            Footer("Port 8090 is assumed when none is given. Username and password are only needed if the server runs with --httpauth.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Action(if (connecting) "Connecting…" else if (connectNeeded) "Connect" else "Reconnect", prominent = connectNeeded, enabled = !connecting && address.isNotBlank()) { connect() }
                val shown = serverNote ?: if (!connectNeeded) Note(model.serverVersion?.let { "Connected · $it" } ?: "Connected") else null
                shown?.let { Text(it.text, fontSize = 14.sp, color = if (it.bad) Color(0xFFFF6B6B) else Color(0xFF5BD68A), modifier = Modifier.padding(start = 12.dp).weight(1f), maxLines = 3) }
            }
            Finder(model, DiscoveredServer.Kind.TorrServer, ::pick)

            Header("Progress sync")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(SyncKind.Off to "Off", SyncKind.Server to "Server", SyncKind.Drive to "Drive", SyncKind.Folder to "WebDAV").forEach { (k, label) ->
                    val on = kind == k
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (on) Color.White else Card)
                            .clickable { kind = k; syncNote = null; if (k == SyncKind.Off) scope.launch { model.turnSyncOff() } }.padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(label, fontSize = 14.sp, color = if (on) Color.Black else Color.White) }
                }
            }
            when (kind) {
                SyncKind.Off -> Footer("Progress stays on this phone. To share it with your other devices, choose Google Drive, a sync server, or a folder in your cloud storage.")
                SyncKind.Server -> {
                    Group {
                        Field("Address", syncAddress, { syncAddress = it }, "192.168.1.10:8095", keyboard = KeyboardType.Uri)
                        Field("Access token", syncToken, { syncToken = it }, "Optional", secret = true)
                    }
                    Finder(model, DiscoveredServer.Kind.Sync, ::pick)
                    Footer("The player-sync service from this project's sync-server folder. Port 8095 is assumed when none is given.")
                }
                SyncKind.Folder -> {
                    Group {
                        Field("Folder", folderUrl, { folderUrl = it }, "https://cloud.example.com/…/Player", keyboard = KeyboardType.Uri)
                        Field("User name", folderUser, { folderUser = it }, "")
                        Field("Password", folderPassword, { folderPassword = it }, "Unchanged if empty", secret = true)
                    }
                    Footer("A folder in your own cloud storage, over WebDAV: Nextcloud, ownCloud, Yandex Disk, Koofr, a NAS. Use an app password where the service offers them.")
                }
                SyncKind.Drive -> DriveSection(
                    model, driveCode, syncBusy,
                    onSignIn = ::signIn,
                    onCancel = { driveJob?.cancel() },
                    onUse = { scope.launch { model.useDrive() } },
                    onSyncNow = { scope.launch { model.syncNow() } },
                    onSignOut = { scope.launch { model.signOutOfDrive() } },
                    context = context,
                )
            }
            if (kind == SyncKind.Server || kind == SyncKind.Folder) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (syncChanged) Action(if (syncBusy) "Saving…" else "Save", prominent = true, enabled = !syncBusy) { saveSync() }
                    else Action("Sync Now", prominent = false, enabled = model.syncKind == kind && model.syncOn) { scope.launch { model.syncNow() } }
                    val text = syncNote?.text ?: if (model.syncKind == kind) model.syncState.description else "Not in use yet"
                    Text(text, fontSize = 14.sp, color = if (syncNote?.bad == true) Color(0xFFFF6B6B) else Dim, modifier = Modifier.padding(start = 12.dp).weight(1f), maxLines = 3)
                }
            } else if (syncNote != null) Text(syncNote!!.text, fontSize = 14.sp, color = Color(0xFFFF6B6B))

            Header("Languages")
            Group {
                Choice("Titles and descriptions", model.contentLanguage, "Automatic") { model.updateContentLanguage(it) }
                Choice("Audio", model.audioLanguage, "Automatic") { model.updateAudioLanguage(it) }
                Choice("Subtitles", model.subtitleLanguage, "Off") { model.updateSubtitleLanguage(it) }
            }
            Footer("Titles and descriptions come from TMDB in the language you choose (Automatic follows this phone). Audio and subtitles are used when a file has a track in that language.")

            Header("About")
            Group {
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text("This device", fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
                    Text(model.deviceName, fontSize = 16.sp, color = Dim)
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text("Version", fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
                    Text(BuildConfig.VERSION_NAME, fontSize = 16.sp, color = Dim)
                }
            }
            Footer("Artwork and descriptions come from TMDB; this product uses the TMDB API but is not endorsed or certified by TMDB.")
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun DriveSection(
    model: AppModel, code: GoogleSignIn.DeviceCode?, busy: Boolean,
    onSignIn: () -> Unit, onCancel: () -> Unit, onUse: () -> Unit, onSyncNow: () -> Unit, onSignOut: () -> Unit, context: Context,
) {
    val inUse = model.syncKind == SyncKind.Drive
    when {
        !model.googleSignIn.configured -> Footer("Google Drive isn't available in this copy of the app: it was built without a Google client ID.")
        code != null -> Group {
            Text("Enter this code at Google", fontSize = 14.sp, color = Dim)
            Text(code.userCode, fontSize = 34.sp, fontWeight = FontWeight.SemiBold, color = Color.White, letterSpacing = 4.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                Action("Copy Code", prominent = false) {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Code", code.userCode))
                }
                Action("Open Sign-In Page", prominent = true) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            Text("Then choose your Google account and allow access. This app moves on by itself.", fontSize = 13.sp, color = Dim, modifier = Modifier.padding(top = 6.dp))
            Action("Cancel", prominent = false) { onCancel() }
        }
        model.driveSignedIn -> {
            Group {
                Text(if (model.driveEmail.isNotEmpty()) "Signed in as ${model.driveEmail}" else "Signed in to Google", fontSize = 16.sp, color = Color.White)
                Text(if (inUse) model.syncState.description else "Not in use", fontSize = 13.sp, color = Dim)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (inUse) Action("Sync Now", prominent = false) { onSyncNow() } else Action("Use Google Drive", prominent = true) { onUse() }
                Action("Sign Out", prominent = false) { onSignOut() }
            }
        }
        else -> Action(if (busy) "Starting…" else "Sign In with Google", prominent = true, enabled = !busy) { onSignIn() }
    }
    if (model.googleSignIn.configured) Footer(
        "Progress is kept in a \"Reprise Sync\" folder in your Google Drive. The app sees only what it made there, not the rest of your Drive. Sign in with the same account on your other devices.",
    )
}

@Composable
private fun Header(text: String) {
    Text(text.uppercase(), fontSize = 13.sp, color = Dim, letterSpacing = 1.sp, modifier = Modifier.padding(top = 22.dp, bottom = 2.dp))
}

@Composable
private fun Footer(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = Dim, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).padding(horizontal = 14.dp, vertical = 6.dp), content = { content() })
}

@Composable
private fun Action(label: String, prominent: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(12.dp))
            .background(if (prominent) AppColors.accent.copy(alpha = if (enabled) 1f else 0.4f) else Color.White.copy(alpha = if (enabled) 0.14f else 0.07f))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 18.dp, vertical = 11.dp),
    ) { Text(label, fontSize = 15.sp, color = Color.White) }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, hint: String, secret: Boolean = false, keyboard: KeyboardType = KeyboardType.Text) {
    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Text(label, fontSize = 12.sp, color = Dim)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 17.sp),
            cursorBrush = SolidColor(Color.White),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard),
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            decorationBox = { inner ->
                Box { if (value.isEmpty()) Text(hint, fontSize = 17.sp, color = Color.White.copy(alpha = 0.3f)); inner() }
            },
        )
    }
}

/** A row that opens a list of languages. */
@Composable
private fun Choice(label: String, current: String?, none: String, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
        Text(current?.let { Languages.name(it) } ?: none, fontSize = 16.sp, color = Dim)
    }
    if (open) Dialog(onDismissRequest = { open = false }) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xFF3A3F4A)).padding(vertical = 8.dp)) {
            Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
            val options = listOf<String?>(null) + Languages.codes
            LazyColumn(Modifier.height(380.dp)) {
                items(options) { code ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(code); open = false }.padding(horizontal = 20.dp, vertical = 13.dp)) {
                        Text(code?.let { Languages.name(it) } ?: none, fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
                        if (code == current) Text("✓", fontSize = 16.sp, color = Color.White)
                    }
                }
            }
        }
    }
}

/** "Find on Network": servers answering on this network, to pick instead of typing. */
@Composable
private fun Finder(model: AppModel, kind: DiscoveredServer.Kind, onPick: (DiscoveredServer) -> Unit) {
    val scope = rememberCoroutineScope()
    val found = model.discovered.filter { it.kind == kind }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Action(if (model.isScanning) "Looking…" else "Find on Network", prominent = false, enabled = !model.isScanning) { scope.launch { model.scanNetwork() } }
    }
    found.forEach { s ->
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).clickable { onPick(s) }.padding(14.dp)) {
            Text(s.address, fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
            Text(s.detail, fontSize = 13.sp, color = Dim, maxLines = 1)
        }
    }
}
