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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
private val Card = Color(0xFF1C1C1E)
private val Line = Color.White.copy(alpha = 0.08f)

/** A message under a button: good news, bad news, or neither. */
private data class Note(val text: String, val bad: Boolean = false)

/** Settings on a phone: one page of sections (the server, progress sync, languages, about). */
@Composable
fun PhoneSettings(model: AppModel, onBack: (() -> Unit)?) {
    if (onBack != null) BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var address by remember { mutableStateOf(model.serverAddress) }
    var username by remember { mutableStateOf(model.username) }
    var password by remember { mutableStateOf("") }
    var serverNote by remember { mutableStateOf<Note?>(null) }
    var connecting by remember { mutableStateOf(false) }

    var catalogAddress by remember { mutableStateOf(model.catalogAddress) }
    var catalogNote by remember { mutableStateOf<Note?>(null) }
    var catalogBusy by remember { mutableStateOf(false) }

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

    fun saveCatalog(value: String = catalogAddress) {
        catalogBusy = true
        catalogNote = null
        scope.launch {
            catalogNote = try {
                model.updateCatalog(value)
                Note(if (value.isBlank()) "Off" else "Connected")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Note(e.message ?: e.javaClass.simpleName, bad = true)
            }
            catalogBusy = false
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
            DiscoveredServer.Kind.Catalog -> { catalogAddress = server.address; saveCatalog(server.address) }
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

    // A tablet, like the iPad: the pages down the left, the chosen one on the right. A phone: one long page.
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    fun show(p: Int) = !wide || page == p
    Row(Modifier.fillMaxSize().safeDrawingPadding()) {
    if (wide) Column(Modifier.width(280.dp).fillMaxHeight().padding(start = 12.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Settings", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(start = 12.dp, top = 24.dp, bottom = 16.dp))
        listOf(
            Triple("Library", Icons.Rounded.Dns, Color(0xFF3880F2)),
            Triple("Sync", Icons.Rounded.Cloud, Color(0xFF33AD6B)),
            Triple("Languages", Icons.Rounded.Language, Color(0xFFF28C33)),
            Triple("About", Icons.Rounded.Info, Color(0xFF8C80D9)),
        ).forEachIndexed { i, (name, icon, tint) ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (page == i) Color(0xFF2A2A2E) else Color.Transparent)
                    .clickable { page = i }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(30.dp).clip(RoundedCornerShape(7.dp)).background(tint), contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                }
                Text(name, fontSize = 17.sp, color = Color.White, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onBack != null) Box(Modifier.padding(top = 8.dp).size(44.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
            } else Spacer(Modifier.height(16.dp))
            Text(if (wide) listOf("Library", "Sync", "Languages", "About")[page] else "Settings", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(start = 4.dp, top = 4.dp))

            if (show(0)) {
            Header("TorrServer")
            Group {
                Field("Address", address, { address = it }, "192.168.1.10:8090", keyboard = KeyboardType.Uri)
                Rule()
                Field("Username", username, { username = it }, "Optional")
                Rule()
                Field("Password", password, { password = it }, if (model.currentPassword().isEmpty()) "Optional" else "Unchanged if empty", secret = true)
            }
            Footer("Port 8090 is assumed when none is given. Username and password are only needed if the server runs with --httpauth.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Action(if (connecting) "Connecting…" else if (connectNeeded) "Connect" else "Reconnect", prominent = connectNeeded, enabled = !connecting && address.isNotBlank()) { connect() }
                val shown = serverNote ?: if (!connectNeeded) Note(model.serverVersion?.let { "Connected · $it" } ?: "Connected") else null
                shown?.let { Text(it.text, fontSize = 14.sp, color = if (it.bad) Color(0xFFFF6B6B) else Color(0xFF5BD68A), modifier = Modifier.padding(start = 12.dp).weight(1f), maxLines = 3) }
            }
            Finder(model, DiscoveredServer.Kind.TorrServer, ::pick)

            Header("Online catalog")
            Group {
                Field("Lampac address", catalogAddress, { catalogAddress = it }, "192.168.1.10:9118", keyboard = KeyboardType.Uri)
            }
            Footer("Optional. With a Lampac server you can watch titles that aren't in your library and add them to it. Port 9118 is assumed when none is given. Leave empty to turn it off.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                val changed = catalogAddress != model.catalogAddress
                Action(if (catalogBusy) "Checking…" else "Save", prominent = changed, enabled = !catalogBusy && changed) { saveCatalog() }
                val shown = catalogNote ?: if (model.catalogClient != null) Note("Connected") else Note("Off")
                Text(shown.text, fontSize = 14.sp, color = if (shown.bad) Color(0xFFFF6B6B) else if (model.catalogClient != null) Color(0xFF5BD68A) else Dim,
                    modifier = Modifier.padding(start = 12.dp).weight(1f), maxLines = 3)
            }
            Finder(model, DiscoveredServer.Kind.Catalog, ::pick)

            }
            if (show(1)) {
            Header("Progress sync")
            val kinds = listOf(SyncKind.Off to "Off", SyncKind.Server to "Server", SyncKind.Drive to "Drive", SyncKind.Folder to "WebDAV")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                kinds.forEachIndexed { i, (k, label) ->
                    SegmentedButton(
                        selected = kind == k,
                        onClick = { kind = k; syncNote = null; if (k == SyncKind.Off) scope.launch { model.turnSyncOff() } },
                        shape = SegmentedButtonDefaults.itemShape(i, kinds.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = Color.White, activeContentColor = Color.Black, activeBorderColor = Color.White,
                            inactiveContainerColor = Card, inactiveContentColor = Color.White, inactiveBorderColor = Line,
                        ),
                        icon = {},
                    ) { Text(label, fontSize = 14.sp, maxLines = 1) }
                }
            }
            when (kind) {
                SyncKind.Off -> Footer("Progress stays on this phone. To share it with your other devices, choose Google Drive, a sync server, or a folder in your cloud storage.")
                SyncKind.Server -> {
                    Group {
                        Field("Address", syncAddress, { syncAddress = it }, "192.168.1.10:8095", keyboard = KeyboardType.Uri)
                        Rule()
                        Field("Access token", syncToken, { syncToken = it }, "Optional", secret = true)
                    }
                    Finder(model, DiscoveredServer.Kind.Sync, ::pick)
                    Footer("The player-sync service from this project's sync-server folder. Port 8095 is assumed when none is given.")
                }
                SyncKind.Folder -> {
                    Group {
                        Field("Folder", folderUrl, { folderUrl = it }, "https://cloud.example.com/…/Player", keyboard = KeyboardType.Uri)
                        Rule()
                        Field("User name", folderUser, { folderUser = it }, "")
                        Rule()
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

            }
            if (show(2)) {
            Header("Languages")
            Group {
                Choice("Titles and descriptions", model.contentLanguage, "Automatic") { model.updateContentLanguage(it) }
                Rule()
                Choice("Audio", model.audioLanguage, "Automatic") { model.updateAudioLanguage(it) }
                Rule()
                Choice("Subtitles", model.subtitleLanguage, "Off") { model.updateSubtitleLanguage(it) }
            }
            Footer("Titles and descriptions come from TMDB in the language you choose (Automatic follows this phone). Audio and subtitles are used when a file has a track in that language.")

            }
            if (show(3)) {
            Header("About")
            Group {
                InfoRow("This device", model.deviceName)
                Rule()
                InfoRow("Version", BuildConfig.VERSION_NAME)
            }
            Footer("Artwork and descriptions come from TMDB; this product uses the TMDB API but is not endorsed or certified by TMDB.")
            }
            Spacer(Modifier.height(32.dp))
    }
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
    Text(text, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(start = 4.dp, top = 24.dp, bottom = 2.dp))
}

@Composable
private fun Footer(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = Dim, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 4.dp))
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).padding(horizontal = 16.dp, vertical = 4.dp), content = { content() })
}

@Composable
private fun Rule() = HorizontalDivider(color = Line)

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 16.sp, color = Color.White)
        Text(value, fontSize = 16.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.padding(start = 16.dp).weight(1f))
    }
}

@Composable
private fun Action(label: String, prominent: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (prominent) Color.White else Color.White.copy(alpha = 0.14f), contentColor = if (prominent) Color.Black else Color.White,
            disabledContainerColor = Color.White.copy(alpha = 0.08f), disabledContentColor = Color.White.copy(alpha = 0.4f),
        ),
    ) { Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, hint: String, secret: Boolean = false, keyboard: KeyboardType = KeyboardType.Text) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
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
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
        Text(current?.let { Languages.name(it) } ?: none, fontSize = 16.sp, color = Dim)
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Color.White.copy(alpha = 0.3f), modifier = Modifier.padding(start = 4.dp))
    }
    if (open) Dialog(onDismissRequest = { open = false }) {
        Column(Modifier.clip(RoundedCornerShape(28.dp)).background(Color(0xFF232326)).padding(vertical = 12.dp)) {
            Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
            val options = listOf<String?>(null) + Languages.codes
            LazyColumn(Modifier.height(380.dp)) {
                items(options) { code ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(code); open = false }.padding(horizontal = 20.dp, vertical = 13.dp)) {
                        Text(code?.let { Languages.name(it) } ?: none, fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
                        if (code == current) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = Color.White)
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
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).clickable { onPick(s) }.padding(16.dp)) {
            Text(s.address, fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
            Text(s.detail, fontSize = 13.sp, color = Dim, maxLines = 1)
        }
    }
}
