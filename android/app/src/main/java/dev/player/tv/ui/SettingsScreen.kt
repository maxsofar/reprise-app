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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.Color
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
import dev.player.tv.BuildConfig
import androidx.compose.runtime.withFrameNanos
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.AnimatedContent
import androidx.activity.compose.BackHandler

private sealed interface Status {
    data object Idle : Status
    data object Working : Status
    data class Ok(val text: String) : Status
    data class Failed(val text: String) : Status
    /** A plain remark, not good or bad news. */
    data class Note(val text: String) : Status
}

/** Where Settings is: the list, or one page of it. */
private sealed interface Route {
    data object Home : Route
    data object Server : Route
    data object Sync : Route
    data class SyncSetup(val kind: SyncKind) : Route
    data object Catalog : Route
    data object Languages : Route
    data object Audio : Route
    data object Content : Route
    data object Subtitles : Route
    data object About : Route

    /** What Back goes to. */
    val parent: Route get() = when (this) {
        is SyncSetup -> Sync
        Audio, Subtitles, Content -> Languages
        else -> Home
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalAnimationApi::class)
@Composable
fun SettingsScreen(model: AppModel, nav: NavSlot, active: Boolean = true) {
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

    var route by remember { mutableStateOf<Route>(Route.Home) }
    // The list row to come back to, so Back lands where you left.
    var lastHome by remember { mutableStateOf<Route>(Route.Server) }

    fun go(to: Route) {
        if (route == Route.Home) lastHome = to
        syncStatus = Status.Idle
        route = to
    }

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
            DiscoveredServer.Kind.Sync -> { syncAddress = server.address; saveSync() }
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
        // Nothing set up yet: look for the servers right away.
        if ((model.serverAddress.isEmpty() || model.syncAddress.isEmpty() || model.catalogAddress.isEmpty()) && !model.hasScanned) findServers()
    }

    // Back goes up a page; while signing in to Google it first cancels that.
    BackHandler(enabled = active && route != Route.Home) {
        if (driveJob != null) cancelDriveSignIn() else route = route.parent
    }

    val serverArt = RowArt(
        Tint.blue, "Your TorrServer: where the library's files come from.", icon = Icons.Rounded.Storage,
        status = when {
            model.serverVersion != null -> "Connected · ${model.serverVersion}"
            model.serverAddress.isEmpty() -> "Not set up"
            else -> model.serverAddress
        },
        good = model.serverVersion != null,
    )
    val catalogArt = RowArt(Tint.purple, "Find and watch titles online, through your Lampac.", icon = Icons.Rounded.Public,
        status = catalogOn(model), good = model.catalogClient != null)
    val syncArt = RowArt(
        Tint.green, "Share where you stopped with your other devices.", icon = Icons.Rounded.CloudUpload,
        status = when {
            !model.syncOn -> "Off"
            model.syncKind == SyncKind.Drive && model.driveEmail.isNotEmpty() -> "${model.driveEmail} · ${model.syncState.description}"
            else -> "${syncLabel(model.syncKind)} · ${model.syncState.description}"
        },
        good = model.syncOn,
    )
    val languagesArt = RowArt(Tint.orange, "Which audio and subtitle tracks to pick when a file has them.", icon = Icons.Rounded.Translate,
        status = "Audio ${model.audioLanguage?.let(Languages::name) ?: "automatic"} · Subtitles ${model.subtitleLanguage?.let(Languages::name) ?: "off"}")
    val audioArt = RowArt(Tint.orange, "Automatic plays the TV's language when the file has it, otherwise the file's default.", icon = Icons.Rounded.VolumeUp)
    val subtitleArt = RowArt(Tint.teal, "Shown when a file has subtitles in that language.", icon = Icons.Rounded.ClosedCaption)
    val aboutArt = RowArt(Tint.gray, "This TV and the app's version.", icon = Icons.Rounded.Info, status = "Version ${BuildConfig.VERSION_NAME}")

    AnimatedContent(
        targetState = route,
        transitionSpec = {
            (fadeIn(tween(240, delayMillis = 60)) + slideInHorizontally(tween(280)) { it / 24 }) togetherWith fadeOut(tween(120))
        },
        label = "settings",
    ) { page ->
        // One focus target per page: the first thing on it.
        val first = remember { FocusRequester() }
        // Again once the menu has closed, which hands focus to the page's first thing, the pill.
        LaunchedEffect(active) {
            if (active) {
                withFrameNanos { }
                withFrameNanos { }
                runCatching { first.requestFocus() }
            }
        }
        val firstRow = Modifier.focusRequester(first)
        fun rowFocus(of: Route) = if (page == Route.Home && of == lastHome) firstRow else Modifier

        when (page) {
            Route.Home -> SettingsPage("Settings", nav, RowArt(Tint.gray, "Set up where your library comes from and how this TV behaves.", icon = Icons.Rounded.Settings)) {
                column {
                    SettingsRow(
                        "Library server", onClick = { go(Route.Server) }, modifier = rowFocus(Route.Server), art = serverArt,
                        value = when {
                            model.serverVersion != null -> "Connected"
                            model.serverAddress.isEmpty() -> "Not set up"
                            else -> model.serverAddress.removeSuffix(":8090")
                        },
                        tone = if (model.serverVersion != null) Tone.Ok else Tone.Plain,
                    )
                    SettingsRow(
                        "Online catalog", onClick = { go(Route.Catalog) }, modifier = rowFocus(Route.Catalog), art = catalogArt,
                        value = catalogOn(model),
                    )
                }
                gap()
                column {
                    SettingsRow(
                        "Progress sync", onClick = { go(Route.Sync) }, modifier = rowFocus(Route.Sync), art = syncArt,
                        value = syncLabel(model.syncKind),
                    )
                    SettingsRow(
                        "Languages", onClick = { go(Route.Languages) }, modifier = rowFocus(Route.Languages), art = languagesArt,
                        value = model.audioLanguage?.let(Languages::name) ?: "Automatic",
                    )
                }
                gap()
                column {
                    SettingsRow("About", onClick = { go(Route.About) }, modifier = rowFocus(Route.About), art = aboutArt, value = model.deviceName)
                }
            }

            Route.Server -> SettingsPage("Library server", nav, serverArt) {
                column {
                    TvTextField(address, { address = it }, "Address", "192.168.1.10:8090", firstRow, keyboardType = KeyboardType.Ascii)
                    TvTextField(username, { username = it }, "Username (optional)", "only if the server uses --httpauth")
                    TvTextField(password, { password = it }, "Password (optional)",
                        if (model.username.isNotEmpty()) "unchanged" else "", password = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = address.isNotBlank() && serverStatus != Status.Working, onClick = ::connect) { Text("Connect", fontSize = 20.sp) }
                        Spacer(Modifier.width(20.dp))
                        StatusText(serverStatus)
                    }
                }
                found(model, DiscoveredServer.Kind.TorrServer, address, { scope.launch { findServers() } }, ::pick)
                note("Port 8090 is assumed when none is given.")
            }

            Route.Sync -> SettingsPage("Progress sync", nav, syncArt) {
                column {
                    SYNC_ORDER.forEach { kind ->
                        SettingsRow(
                            syncLabel(kind), modifier = if (kind == model.syncKind) firstRow else Modifier,
                            caption = syncCaption(kind), art = RowArt(Tint.green, syncCaption(kind), icon = Icons.Rounded.CloudUpload),
                            checked = model.syncKind == kind, chevron = kind != SyncKind.Off,
                            onClick = { if (kind == SyncKind.Off) scope.launch { model.turnSyncOff() } else go(Route.SyncSetup(kind)) },
                        )
                    }
                }
                note("A ✓ marks what's in use now. Choosing another kind asks you to set it up first.")
            }

            is Route.SyncSetup -> when (page.kind) {
                SyncKind.Drive -> SettingsPage("Google Drive", nav, RowArt(Tint.green, "Sync through a folder in your own Google Drive.", icon = Icons.Rounded.CloudUpload)) {
                    column {
                        DriveSync(model, driveCode, syncStatus, driveFocus, ::signInToDrive, ::cancelDriveSignIn,
                            onUse = { scope.launch { model.useDrive() } },
                            onSignOut = { driveMoved = true; scope.launch { model.signOutOfDrive() } },
                            onSyncNow = { scope.launch { model.syncNow() } })
                    }
                }
                SyncKind.Server -> SettingsPage("Sync server", nav, RowArt(Tint.green, "The player-sync service on your network.", icon = Icons.Rounded.CloudUpload)) {
                    column {
                        TvTextField(syncAddress, { syncAddress = it }, "Address", "192.168.1.10:8095", firstRow, keyboardType = KeyboardType.Ascii)
                        TvTextField(syncToken, { syncToken = it }, "Access token (optional)", "unchanged if left empty", password = true)
                        SyncButtons(model, SyncKind.Server, syncStatus, ::saveSync, scope)
                    }
                    found(model, DiscoveredServer.Kind.Sync, syncAddress, { scope.launch { findServers() } }, ::pick)
                    note("Run the service from this project's sync-server folder. Port 8095 is assumed when none is given.")
                }
                SyncKind.Folder -> SettingsPage("WebDAV folder", nav, RowArt(Tint.green, "A folder in your own cloud storage.", icon = Icons.Rounded.CloudUpload)) {
                    column {
                        TvTextField(folderUrl, { folderUrl = it }, "Folder address", "https://cloud.example.com/remote.php/dav/files/me/Player",
                            firstRow, keyboardType = KeyboardType.Uri)
                        TvTextField(folderUser, { folderUser = it }, "User name", "", keyboardType = KeyboardType.Ascii)
                        TvTextField(folderPassword, { folderPassword = it }, "Password", "unchanged if left empty", password = true)
                        SyncButtons(model, SyncKind.Folder, syncStatus, ::saveFolder, scope)
                    }
                    note("Nextcloud, ownCloud, Yandex Disk, Koofr or a NAS, over WebDAV. The folder is made if it isn't there, " +
                        "and each device keeps one small file in it. Use an app password where the service offers them. " +
                        "Other devices' changes show up within a minute or so.")
                }
                SyncKind.Off -> {}
            }

            Route.Catalog -> SettingsPage("Online catalog", nav, catalogArt) {
                column {
                    TvTextField(catalogAddress, { catalogAddress = it }, "Address", "192.168.1.10:9118", firstRow, keyboardType = KeyboardType.Ascii)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = catalogStatus != Status.Working, onClick = ::saveCatalog) { Text("Save", fontSize = 20.sp) }
                        Spacer(Modifier.width(20.dp))
                        StatusText(if (catalogStatus != Status.Idle) catalogStatus else Status.Ok(catalogOn(model)))
                    }
                }
                found(model, DiscoveredServer.Kind.Catalog, catalogAddress, { scope.launch { findServers() } }, ::pick)
                note("Port 9118 is assumed when none is given. Leave it empty to turn watching online off.")
            }

            Route.Languages -> SettingsPage("Languages", nav, languagesArt) {
                column {
                    SettingsRow(
                        "Titles and descriptions", onClick = { go(Route.Content) }, modifier = firstRow, art = languagesArt,
                        value = when (val c = model.contentLanguage) { null -> "Automatic"; AppModel.CONTENT_LIBRARY -> "As added in Lampa"; else -> Languages.name(c) },
                    )
                    SettingsRow(
                        "Audio", onClick = { go(Route.Audio) }, art = audioArt,
                        value = model.audioLanguage?.let(Languages::name) ?: "Automatic",
                    )
                    SettingsRow(
                        "Subtitles", onClick = { go(Route.Subtitles) }, art = subtitleArt,
                        value = model.subtitleLanguage?.let(Languages::name) ?: "Off",
                    )
                }
            }

            Route.Content -> LanguagePage(
                "Titles and descriptions", "Automatic", model.contentLanguage, nav, firstRow, languagesArt,
                extra = listOf(AppModel.CONTENT_LIBRARY to "As added in Lampa"),
            ) { model.updateContentLanguage(it); route = Route.Languages }

            Route.Audio -> LanguagePage("Audio", "Automatic", model.audioLanguage, nav, firstRow, audioArt) {
                model.updateAudioLanguage(it); route = Route.Languages
            }

            Route.Subtitles -> LanguagePage("Subtitles", "Off", model.subtitleLanguage, nav, firstRow, subtitleArt) {
                model.updateSubtitleLanguage(it); route = Route.Languages
            }

            Route.About -> SettingsPage("About", nav, aboutArt) {
                column {
                    SettingsRow("This TV", onClick = {}, modifier = firstRow, value = model.deviceName, chevron = false)
                    SettingsRow("Version", onClick = {}, value = BuildConfig.VERSION_NAME, chevron = false)
                    SettingsRow("Welcome Tour", onClick = { model.replayOnboarding() })
                }
                item {
                    Column(Modifier.padding(start = 6.dp, top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Image(painterResource(R.drawable.tmdb_logo), contentDescription = "TMDB", modifier = Modifier.width(120.dp))
                        Text(
                            "This product uses the TMDB API but is not endorsed or certified by TMDB.",
                            style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText,
                        )
                    }
                }
            }
        }
    }
}

/** Drive first: it needs nothing but a Google account. */
private val SYNC_ORDER = listOf(SyncKind.Drive, SyncKind.Server, SyncKind.Folder, SyncKind.Off)

private fun syncLabel(kind: SyncKind) = when (kind) {
    SyncKind.Off -> "Off"
    SyncKind.Drive -> "Google Drive"
    SyncKind.Server -> "Sync server"
    SyncKind.Folder -> "WebDAV folder"
}

private fun syncCaption(kind: SyncKind) = when (kind) {
    SyncKind.Off -> "Progress stays on this TV."
    SyncKind.Drive -> "Sign in with your Google account."
    SyncKind.Server -> "player-sync, running on your network."
    SyncKind.Folder -> "Nextcloud, Yandex Disk, a NAS and the like."
}

/** A list of languages, the first being "none chosen"; choosing one saves it and goes back. */
@Composable
private fun LanguagePage(
    title: String,
    noneLabel: String,
    selected: String?,
    nav: NavSlot,
    firstRow: Modifier,
    art: RowArt,
    extra: List<Pair<String, String>> = emptyList(),
    onChoose: (String?) -> Unit,
) {
    SettingsPage(title, nav, art) {
        val options = listOf<String?>(null) + extra.map { it.first } + Languages.codes
        column {
            options.forEachIndexed { i, code ->
                SettingsRow(
                    code?.let { c -> extra.firstOrNull { it.first == c }?.second ?: Languages.name(c) } ?: noneLabel,
                    onClick = { onChoose(code) },
                    modifier = if (selected == code || (selected == null && i == 0)) firstRow else Modifier,
                    checked = selected == code, chevron = false,
                )
            }
        }
    }
}

/** Servers of one kind found on the network, as rows, with one to look again. */
private fun LazyListScope.found(
    model: AppModel,
    kind: DiscoveredServer.Kind,
    current: String,
    onScan: () -> Unit,
    onPick: (DiscoveredServer) -> Unit,
) {
    groupLabel("On your network")
    column {
        val servers = model.discovered.filter { it.kind == kind }
        servers.forEach { server ->
            val chosen = server.address == current.trim()
            SettingsRow(server.address, onClick = { if (!chosen) onPick(server) }, caption = server.detail,
                checked = chosen, chevron = false)
        }
        when {
            model.isScanning -> Text("Searching the network…", color = AppColors.secondaryText, modifier = Modifier.padding(start = 8.dp))
            else -> {
                if (model.hasScanned && servers.isEmpty()) {
                    Text(
                        when (kind) {
                            DiscoveredServer.Kind.TorrServer -> "No TorrServer found on port 8090."
                            DiscoveredServer.Kind.Sync -> "No sync server found on port 8095."
                            DiscoveredServer.Kind.Catalog -> "No Lampac (port 9118) found."
                        },
                        color = AppColors.secondaryText, modifier = Modifier.padding(start = 8.dp),
                    )
                }
                SettingsRow("Search again", onClick = onScan, chevron = false)
            }
        }
    }
}

/** Save, Sync Now, and how sync is doing: for the kind in use, or "not in use" for one being set up. */
@Composable
private fun SyncButtons(model: AppModel, shown: SyncKind, status: Status, onSave: () -> Unit, scope: kotlinx.coroutines.CoroutineScope) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(enabled = status != Status.Working, onClick = onSave) { Text("Save", fontSize = 20.sp) }
        // Disabled TV buttons still take focus, so show this only when it can work.
        if (model.syncKind == shown && model.syncOn) {
            Spacer(Modifier.width(12.dp))
            OutlinedButton(onClick = { scope.launch { model.syncNow() } }) { Text("Sync Now", fontSize = 20.sp) }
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

/** Google Drive: sign in with a code on another device, then sync through a "Reprise Sync" folder in Drive. */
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
                Modifier.bringIntoViewRequester(panel).fillMaxWidth().background(Color(0x1AFFFFFF), RoundedCornerShape(20.dp)).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Scanning opens the page, so only the code needs typing.
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    QrImage(code.url, 130.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Scan with your phone,", fontSize = 18.sp, color = AppColors.secondaryText)
                        Text("or go to", fontSize = 18.sp, color = AppColors.secondaryText)
                        Text(code.url.removePrefix("https://").removePrefix("www."), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("and enter this code", fontSize = 18.sp, color = AppColors.secondaryText)
                    Text(code.userCode, fontSize = 42.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 5.sp)
                }
                Text("Then choose your Google account and allow access. This TV moves on by itself.",
                    fontSize = 16.sp, lineHeight = 22.sp, color = AppColors.secondaryText)
            }
            OutlinedButton(onClick = onCancel, modifier = Modifier.focusRequester(focus)) { Text("Cancel", fontSize = 20.sp) }
        }
        model.driveSignedIn -> {
            Text(
                if (model.driveEmail.isNotEmpty()) "Signed in as ${model.driveEmail}" else "Signed in to Google",
                fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (inUse) {
                    Button(onClick = onSyncNow, modifier = Modifier.focusRequester(focus)) { Text("Sync Now", fontSize = 20.sp) }
                } else {
                    Button(onClick = onUse, modifier = Modifier.focusRequester(focus)) { Text("Use Google Drive", fontSize = 20.sp) }
                }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = onSignOut) { Text("Sign Out", fontSize = 20.sp) }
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
                Text("Sign In with Google", fontSize = 20.sp)
            }
            Spacer(Modifier.width(20.dp))
            StatusText(status)
        }
    }
    if (model.googleSignIn.configured) Text(
        "Progress is kept in a \"Reprise Sync\" folder in your Google Drive. The app sees only what it made there, " +
            "not the rest of your Drive. Sign in with the same account on your other devices.",
        fontSize = 16.sp, lineHeight = 22.sp, color = AppColors.secondaryText,
    )
}

private fun catalogOn(model: AppModel) = if (model.catalogClient == null) "Off" else "On · Lampac"

@Composable
private fun StatusText(status: Status) {
    when (status) {
        Status.Idle -> {}
        Status.Working -> Text("Checking…", fontSize = 18.sp, color = AppColors.secondaryText)
        is Status.Ok -> Text(status.text, fontSize = 18.sp, color = AppColors.ok, maxLines = 2)
        is Status.Failed -> Text(status.text, fontSize = 18.sp, color = AppColors.danger, maxLines = 3)
        is Status.Note -> Text(status.text, fontSize = 18.sp, color = AppColors.secondaryText, maxLines = 2)
    }
}
