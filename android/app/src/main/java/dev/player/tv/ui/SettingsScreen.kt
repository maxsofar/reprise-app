package dev.player.tv.ui

import androidx.compose.foundation.layout.Arrangement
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
import dev.player.tv.data.DiscoveredServer
import dev.player.tv.data.Languages
import kotlinx.coroutines.launch

private sealed interface Status {
    data object Idle : Status
    data object Working : Status
    data class Ok(val text: String) : Status
    data class Failed(val text: String) : Status
}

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
    var catalogAddress by remember { mutableStateOf(model.catalogAddress) }
    var catalogToken by remember { mutableStateOf("") }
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

    fun saveCatalog() {
        catalogStatus = Status.Working
        scope.launch {
            catalogStatus = try {
                model.updateCatalog(catalogAddress, catalogToken.ifEmpty { model.currentCatalogToken() })
                if (catalogAddress.isBlank()) Status.Ok("Off") else Status.Ok("Connected")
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
            ?.takeIf { syncAddress.isBlank() }?.let(::pick)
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
                TvTextField(syncAddress, { syncAddress = it }, "Address", "192.168.1.10:8095", keyboardType = KeyboardType.Ascii)
                TvTextField(syncToken, { syncToken = it }, "Access token (optional)", "unchanged if left empty", password = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = syncStatus != Status.Working,
                        onClick = ::saveSync,
                    ) { Text("Save") }
                    // Disabled TV buttons still take focus, so show this only when it can work.
                    if (model.syncConfig != null) {
                        Spacer(Modifier.width(12.dp))
                        OutlinedButton(onClick = { scope.launch { model.syncNow() } }) { Text("Sync Now") }
                    }
                    Spacer(Modifier.width(20.dp))
                    StatusText(if (syncStatus == Status.Idle) Status.Ok(model.syncState.description) else syncStatus)
                }
                FinderRow(model, DiscoveredServer.Kind.Sync, syncAddress, { scope.launch { findServers() } }, ::pick)
                Text(
                    "The player-sync service from this project's sync-server folder. Port 8095 is assumed when none is given. " +
                        "Leave the address empty to keep progress on this TV only.",
                    color = AppColors.secondaryText, style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item { Text("Online catalog", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp)) }
        item {
            Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TvTextField(catalogAddress, { catalogAddress = it }, "Address", "192.168.1.10:8095", keyboardType = KeyboardType.Ascii)
                TvTextField(catalogToken, { catalogToken = it }, "Access token (optional)", "unchanged if left empty", password = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = catalogStatus != Status.Working,
                        onClick = ::saveCatalog,
                    ) { Text("Save") }
                    Spacer(Modifier.width(20.dp))
                    StatusText(
                        if (catalogStatus != Status.Idle) catalogStatus
                        else Status.Ok(if (model.catalogConfig != null) "On" else "Off")
                    )
                }
                FinderRow(model, DiscoveredServer.Kind.Catalog, catalogAddress, { scope.launch { findServers() } }, ::pick)
                Text(
                    "To find and watch titles online: the same player-sync service, started with --catalog-upstream " +
                        "(it can be another server than sync's). Port 8095 is assumed when none is given. " +
                        "Leave the address empty to turn watching online off.",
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
    }
}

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
                    DiscoveredServer.Kind.Catalog -> "No online catalog found on port 8095."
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
    }
}
