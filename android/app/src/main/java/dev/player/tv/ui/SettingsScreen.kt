package dev.player.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChip
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.SyncKind
import dev.player.tv.data.DiscoveredServer
import dev.player.tv.data.GoogleSignIn
import dev.player.tv.data.Languages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import dev.player.tv.R

private sealed interface Status {
    data object Idle : Status
    data object Working : Status
    data class Ok(val text: String) : Status
    data class Failed(val text: String) : Status
    /** A plain remark, not good or bad news. */
    data class Note(val text: String) : Status
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SettingsScreen(model: AppModel, nav: NavSlot) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(model.serverAddress) }
    var username by remember { mutableStateOf(model.username) }
    var password by remember { mutableStateOf("") }
    var serverStatus by remember {
        mutableStateOf<Status>(model.serverVersion?.let { Status.Ok("Connected · $it") } ?: Status.Idle)
    }
    var syncAddress by remember { mutableStateOf(model.syncAddress) }
    var syncToken by remember { mutableStateOf("") }
    var syncStatus by remember { mutableStateOf<Status>(Status.Idle) }
    // The kind whose settings are showing; it's in use once saved.
    var syncKind by remember { mutableStateOf(model.syncKind) }
    var folderUrl by remember { mutableStateOf(model.folderUrl) }
    var folderUser by remember { mutableStateOf(model.folderUser) }
    var folderPassword by remember { mutableStateOf("") }
    // While signing in to Google: the code to enter on another device.
    var driveCode by remember { mutableStateOf<GoogleSignIn.DeviceCode?>(null) }
    var driveJob by remember { mutableStateOf<Job?>(null) }
    val driveFocus = remember { FocusRequester() }
    var driveMoved by remember { mutableStateOf(false) }
    var catalogAddress by remember { mutableStateOf(model.catalogAddress) }
    var catalogStatus by remember { mutableStateOf<Status>(Status.Idle) }
    val firstFocus = remember { FocusRequester() }

    fun connect() {
        serverStatus = Status.Working
        scope.launch {
            serverStatus = try {
                // An empty field keeps the saved password.
                val pw = password.ifEmpty { model.currentPassword() }
                Status.Ok("Connected · " + model.updateServer(address, username, pw))
            } catch (e: Exception) {
                Status.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun saveSync() {
        syncStatus = Status.Working
        scope.launch {
            syncStatus = try {
                model.updateSync(syncAddress, syncToken.ifEmpty { model.currentSyncToken() })
                Status.Idle
            } catch (e: Exception) {
                Status.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun saveFolder() {
        syncStatus = Status.Working
        scope.launch {
            syncStatus = try {
                model.updateSyncFolder(folderUrl, folderUser, folderPassword.ifEmpty { model.currentFolderPassword() })
                Status.Idle
            } catch (e: Exception) {
                Status.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun signInToDrive() {
        syncStatus = Status.Working
        driveMoved = true
        driveJob = scope.launch {
            try {
                val code = model.googleSignIn.start()
                driveCode = code
                model.finishDriveSignIn(code)
                syncStatus = Status.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                syncStatus = Status.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                driveCode = null
                driveJob = null
            }
        }
    }

    fun cancelDriveSignIn() {
        driveJob?.cancel()
        syncStatus = Status.Idle
    }

    // The buttons change as sign-in goes on; keep focus on the one that's there.
    LaunchedEffect(driveCode, model.driveSignedIn, syncStatus is Status.Working) {
        if (driveMoved) runCatching { driveFocus.requestFocus() }
    }

    fun chooseSync(kind: SyncKind) {
        if (driveJob != null) cancelDriveSignIn()
        syncKind = kind
        syncStatus = Status.Idle
        if (kind == SyncKind.Off) scope.launch { model.turnSyncOff() }
    }

    fun saveCatalog() {
        catalogStatus = Status.Working
        scope.launch {
            catalogStatus = try {
                model.updateCatalog(catalogAddress)
                Status.Ok(catalogOn(model))
            } catch (e: Exception) {
                Status.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun pick(server: DiscoveredServer) {
        when (server.kind) {
            DiscoveredServer.Kind.TorrServer -> { address = server.address; connect() }
            DiscoveredServer.Kind.Sync -> { syncKind = SyncKind.Server; syncAddress = server.address; saveSync() }
            DiscoveredServer.Kind.Catalog -> { catalogAddress = server.address; saveCatalog() }
        }
    }

    /** Scans, then fills any empty address that has exactly one match and connects to it. */
    suspend fun findServers() {
        val found = model.scanNetwork()
        found.filter { it.kind == DiscoveredServer.Kind.TorrServer }.singleOrNull()
            ?.takeIf { address.isBlank() }?.let(::pick)
        found.filter { it.kind == DiscoveredServer.Kind.Sync }.singleOrNull()
            ?.takeIf { syncAddress.isBlank() && model.syncKind == SyncKind.Off }?.let(::pick)
        found.filter { it.kind == DiscoveredServer.Kind.Catalog }.singleOrNull()
            ?.takeIf { catalogAddress.isBlank() }?.let(::pick)
    }

    LaunchedEffect(Unit) {
        runCatching { firstFocus.requestFocus() }
        // Nothing set up yet: look for the servers right away.
        if ((model.serverAddress.isEmpty() || model.syncAddress.isEmpty() || model.catalogAddress.isEmpty()) && !model.hasScanned) findServers()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Gutter, end = Gutter, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column {
                nav(Modifier.padding(top = 24.dp).offset(x = 34.dp - Gutter))
                Text("Settings", fontSize = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
            }
        }

        item { Text("TorrServer", style = MaterialTheme.typography.titleLarge) }
        item {
            Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TvTextField(address, { address = it }, "Address", "192.168.1.10:8090",
                    Modifier.focusRequester(firstFocus), keyboardType = KeyboardType.Ascii)
                TvTextField(username, { username = it }, "Username (optional)", "only if the server uses --httpauth")
                TvTextField(password, { password = it }, "Password (optional)",
                    if (model.username.isNotEmpty()) "unchanged" else "", password = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = address.isNotBlank() && serverStatus != Status.Working,
                        onClick = ::connect,
                    ) { Text("Connect") }
                    Spacer(Modifier.width(20.dp))
                    StatusText(serverStatus)
                }
                FinderRow(model, DiscoveredServer.Kind.TorrServer, address, { scope.launch { findServers() } }, ::pick)
                Text("Port 8090 is assumed when none is given.", color = AppColors.secondaryText,
                    style = MaterialTheme.typography.bodySmall)
            }
        }

        item { Text("Progress sync", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp)) }
        item {
            Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(selected = syncKind == SyncKind.Off, onClick = { chooseSync(SyncKind.Off) }) { Text("Off") }
                    FilterChip(selected = syncKind == SyncKind.Server, onClick = { chooseSync(SyncKind.Server) }) { Text("Sync server") }
                    FilterChip(selected = syncKind == SyncKind.Drive, onClick = { chooseSync(SyncKind.Drive) }) { Text("Google Drive") }
                    FilterChip(selected = syncKind == SyncKind.Folder, onClick = { chooseSync(SyncKind.Folder) }) { Text("WebDAV folder") }
                }
                when (syncKind) {
                    SyncKind.Off -> Text(
                        "Progress stays on this TV. To share it with your other devices, choose Google Drive, a sync server, or a folder in your cloud storage.",
                        color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall,
                    )
                    SyncKind.Server -> {
                        TvTextField(syncAddress, { syncAddress = it }, "Address", "192.168.1.10:8095", keyboardType = KeyboardType.Ascii)
                        TvTextField(syncToken, { syncToken = it }, "Access token (optional)", "unchanged if left empty", password = true)
                        SyncButtons(model, syncKind, syncStatus, ::saveSync, scope)
                        FinderRow(model, DiscoveredServer.Kind.Sync, syncAddress, { scope.launch { findServers() } }, ::pick)
                        Text(
                            "The player-sync service from this project's sync-server folder. Port 8095 is assumed when none is given.",
                            color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    SyncKind.Drive -> DriveSync(model, driveCode, syncStatus, driveFocus, ::signInToDrive, ::cancelDriveSignIn,
                        onUse = { scope.launch { model.useDrive() } },
                        onSignOut = { driveMoved = true; scope.launch { model.signOutOfDrive() } },
                        onSyncNow = { scope.launch { model.syncNow() } })
                    SyncKind.Folder -> {
                        TvTextField(folderUrl, { folderUrl = it }, "Folder address", "https://cloud.example.com/remote.php/dav/files/me/Player",
                            keyboardType = KeyboardType.Uri)
                        TvTextField(folderUser, { folderUser = it }, "User name", "", keyboardType = KeyboardType.Ascii)
                        TvTextField(folderPassword, { folderPassword = it }, "Password", "unchanged if left empty", password = true)
                        SyncButtons(model, syncKind, syncStatus, ::saveFolder, scope)
                        Text(
                            "A folder in your own cloud storage, over WebDAV: Nextcloud, ownCloud, Yandex Disk, Koofr, a NAS. " +
                                "It's made if it isn't there, and each device keeps one small file in it. Use an app password " +
                                "where the service offers them. Other devices' changes show up within a minute or so.",
                            color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        item { Text("Online catalog", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp)) }
        item {
            Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TvTextField(catalogAddress, { catalogAddress = it }, "Address", "192.168.1.10:9118", keyboardType = KeyboardType.Ascii)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = catalogStatus != Status.Working,
                        onClick = ::saveCatalog,
                    ) { Text("Save") }
                    Spacer(Modifier.width(20.dp))
                    StatusText(
                        if (catalogStatus != Status.Idle) catalogStatus
                        else Status.Ok(catalogOn(model))
                    )
                }
                FinderRow(model, DiscoveredServer.Kind.Catalog, catalogAddress, { scope.launch { findServers() } }, ::pick)
                Text(
                    "To find and watch titles online: your Lampac's address (port 9118 is assumed when none is given). " +
                        "Leave it empty to turn watching online off.",
                    color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item { Text("Languages", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp)) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LanguageRow("Audio", "Automatic", model.audioLanguage, model::updateAudioLanguage)
                LanguageRow("Subtitles", "Off", model.subtitleLanguage, model::updateSubtitleLanguage)
                Text(
                    "Used when a file has a track in that language. Automatic plays the TV's language when the file has it, " +
                        "otherwise the file's default.",
                    color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item { Text("This device: ${model.deviceName}", color = AppColors.secondaryText, modifier = Modifier.padding(top = 12.dp)) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Image(painterResource(R.drawable.tmdb_logo), contentDescription = "TMDB", modifier = Modifier.width(120.dp))
                Text(
                    "This product uses the TMDB API but is not endorsed or certified by TMDB.",
                    style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText,
                )
            }
        }
    }
}

/** Save, Sync Now, and how sync is doing: for the kind in use, or "not in use" for one being set up. */
@Composable
private fun SyncButtons(model: AppModel, shown: SyncKind, status: Status, onSave: () -> Unit, scope: kotlinx.coroutines.CoroutineScope) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(enabled = status != Status.Working, onClick = onSave) { Text("Save") }
        // Disabled TV buttons still take focus, so show this only when it can work.
        if (model.syncKind == shown && model.syncOn) {
            Spacer(Modifier.width(12.dp))
            OutlinedButton(onClick = { scope.launch { model.syncNow() } }) { Text("Sync Now") }
        }
        Spacer(Modifier.width(20.dp))
        StatusText(
            when {
                status != Status.Idle -> status
                model.syncKind == shown -> Status.Ok(model.syncState.description)
                else -> Status.Note("Not in use yet: Save to switch to it")
            }
        )
    }
}

/** Google Drive: sign in with a code on another device, then sync through a "Player Sync" folder in Drive. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DriveSync(
    model: AppModel,
    code: GoogleSignIn.DeviceCode?,
    status: Status,
    focus: FocusRequester,
    onSignIn: () -> Unit,
    onCancel: () -> Unit,
    onUse: () -> Unit,
    onSignOut: () -> Unit,
    onSyncNow: () -> Unit,
) {
    val inUse = model.syncKind == SyncKind.Drive
    when {
        !model.googleSignIn.configured -> Text(
            "Google Drive isn't available in this copy of the app: it was built without a Google client ID.",
            color = AppColors.secondaryText, style = MaterialTheme.typography.bodyMedium,
        )
        code != null -> {
            // Focus goes to Cancel, below; scroll back up so the whole code shows.
            val panel = remember { BringIntoViewRequester() }
            LaunchedEffect(code) {
                delay(300)
                panel.bringIntoView()
            }
            Column(
                Modifier.bringIntoViewRequester(panel).background(AppColors.field, RoundedCornerShape(16.dp)).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("On your phone or computer, go to", color = AppColors.secondaryText)
                        Text(code.url.removePrefix("https://").removePrefix("www."), style = MaterialTheme.typography.headlineSmall)
                        Text("and enter this code:", color = AppColors.secondaryText)
                        Text(code.userCode, style = MaterialTheme.typography.displaySmall, letterSpacing = 4.sp)
                    }
                    // Scanning it opens the page, so only the code needs typing.
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        QrImage(code.url, 150.dp)
                        Text("Scan to open the page", color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Then choose your Google account and allow access. This TV moves on by itself.",
                    color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(onClick = onCancel, modifier = Modifier.focusRequester(focus)) { Text("Cancel") }
        }
        model.driveSignedIn -> {
            Text(
                if (model.driveEmail.isNotEmpty()) "Signed in as ${model.driveEmail}" else "Signed in to Google",
                style = MaterialTheme.typography.bodyLarge,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (inUse) {
                    Button(onClick = onSyncNow, modifier = Modifier.focusRequester(focus)) { Text("Sync Now") }
                } else {
                    Button(onClick = onUse, modifier = Modifier.focusRequester(focus)) { Text("Use Google Drive") }
                }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = onSignOut) { Text("Sign Out") }
                Spacer(Modifier.width(20.dp))
                StatusText(
                    when {
                        status != Status.Idle -> status
                        inUse -> Status.Ok(model.syncState.description)
                        else -> Status.Note("Not in use")
                    }
                )
            }
        }
        else -> Row(verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = status != Status.Working, onClick = onSignIn, modifier = Modifier.focusRequester(focus)) {
                Text("Sign In with Google")
            }
            Spacer(Modifier.width(20.dp))
            StatusText(status)
        }
    }
    if (model.googleSignIn.configured) Text(
        "Progress is kept in a \"Player Sync\" folder in your Google Drive; no server needed. The app can see only " +
            "what it made there, not the rest of your Drive. Sign in with the same account on your other devices. " +
            "Their changes show up within a minute or so.",
        color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall,
    )
}

private fun catalogOn(model: AppModel) = if (model.catalogClient == null) "Off" else "On · Lampac"

/** A row of language chips; the first one means "none chosen". */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LanguageRow(label: String, noneLabel: String, selected: String?, onSelect: (String?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = AppColors.secondaryText)
        LazyRow(Modifier.keepsSidewaysFocus(), horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
            item {
                FilterChip(selected = selected == null, onClick = { onSelect(null) }) { Text(noneLabel) }
            }
            items(Languages.codes) { code ->
                FilterChip(selected = selected == code, onClick = { onSelect(code) }) { Text(Languages.name(code)) }
            }
        }
    }
}

/** Servers of one kind found on the network, plus a button to look again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FinderRow(
    model: AppModel,
    kind: DiscoveredServer.Kind,
    current: String,
    onScan: () -> Unit,
    onPick: (DiscoveredServer) -> Unit,
) {
    val found = model.discovered.filter { it.kind == kind }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        found.forEach { server ->
            val chosen = server.address == current.trim()
            OutlinedButton(onClick = { if (!chosen) onPick(server) }) {
                Text((if (chosen) "✓ " else "") + "${server.address} · ${server.detail}")
            }
        }
        // Hidden while scanning: disabled TV buttons would still take focus.
        if (!model.isScanning) OutlinedButton(onClick = onScan) { Text("Find on network") }
        when {
            model.isScanning -> Text("Searching the network…", color = AppColors.secondaryText)
            model.hasScanned && found.isEmpty() -> Text(
                when (kind) {
                    DiscoveredServer.Kind.TorrServer -> "No TorrServer found on port 8090."
                    DiscoveredServer.Kind.Sync -> "No sync server found on port 8095."
                    DiscoveredServer.Kind.Catalog -> "No Lampac (port 9118) found."
                },
                color = AppColors.secondaryText,
            )
        }
    }
}

@Composable
private fun StatusText(status: Status) {
    when (status) {
        Status.Idle -> {}
        Status.Working -> Text("Checking…", color = AppColors.secondaryText)
        is Status.Ok -> Text(status.text, color = AppColors.ok, maxLines = 2)
        is Status.Failed -> Text(status.text, color = AppColors.danger, maxLines = 3)
        is Status.Note -> Text(status.text, color = AppColors.secondaryText, maxLines = 2)
    }
}
