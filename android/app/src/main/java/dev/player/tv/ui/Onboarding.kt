package dev.player.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.data.DiscoveredServer
import dev.player.tv.data.GoogleSignIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val STEPS = 5

/**
 * First run: welcome, find the library on the network, optionally find Lampac for watching online, sign in for sync, done. Each page
 * is an [EmptyState] in its own colour; the way forward is always under the remote already.
 */
@Composable
fun Onboarding(model: AppModel) {
    var step by remember { mutableIntStateOf(model.onboardStep.coerceIn(0, STEPS - 1)) }
    var back by remember { mutableStateOf(false) }
    fun go(to: Int) { back = to < step; step = to; model.saveOnboardStep(to) }
    BackHandler(enabled = step > 0) { go(step - 1) }

    Box(Modifier.fillMaxSize().background(AppColors.background)) {
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                val dir = if (back) -1 else 1
                (fadeIn(tween(320)) + slideInHorizontally(tween(320)) { it / 10 * dir }) togetherWith
                    (fadeOut(tween(200)) + slideOutHorizontally(tween(320)) { -it / 10 * dir })
            },
            label = "step",
        ) { page ->
            when (page) {
                0 -> Welcome { go(1) }
                1 -> FindLibrary(model, next = { go(2) }, manual = { model.finishOnboarding(settings = true) }, skip = { go(2) })
                2 -> OnlineStep(model, next = { go(3) })
                3 -> SyncStep(model, next = { go(4) })
                else -> AllSet { model.finishOnboarding() }
            }
        }
        PageDots(STEPS, step, Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp))
    }
}

@Composable
private fun Welcome(onNext: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    EmptyState(
        Tint.purple, Icons.Filled.PlayArrow, "Welcome to Reprise",
        "Your own films and shows, in a beautiful library: pick up where you left off on any screen.",
        mark = dev.player.tv.R.drawable.icon_mark,
    ) { PillButton("Get Started", onNext, Modifier.focusRequester(first), primary = true) }
}

@Composable
private fun FindLibrary(model: AppModel, next: () -> Unit, manual: () -> Unit, skip: () -> Unit) {
    val first = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var connecting by remember { mutableStateOf(false) }

    fun connect(address: String) {
        connecting = true; failure = null
        scope.launch {
            try { connected = model.updateServer(address, "", "") }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = e.message ?: e.javaClass.simpleName }
            connecting = false
        }
    }
    fun search() {
        failure = null
        scope.launch {
            val found = model.scanNetwork().filter { it.kind == DiscoveredServer.Kind.TorrServer }
            if (found.size == 1) connect(found.single().address)
        }
    }
    LaunchedEffect(Unit) { if (!model.isConfigured) search() else connected = model.serverVersion ?: "" }
    val servers = model.discovered.filter { it.kind == DiscoveredServer.Kind.TorrServer }
    LaunchedEffect(connected, model.isScanning, connecting, servers.size, failure) { runCatching { first.requestFocus() } }

    when {
        connected != null -> EmptyState(
            Tint.green, Icons.Filled.Check, "Connected",
            "Found your TorrServer${connected?.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""}. Your library is on its way.",
        ) { PillButton("Continue", next, Modifier.focusRequester(first), primary = true) }

        model.isScanning || connecting -> EmptyState(
            Tint.blue, Icons.AutoMirrored.Filled.List, if (connecting) "Connecting" else "Looking for your library",
            "Searching this network for TorrServer.", busy = true,
        ) { PillButton("Skip", skip, Modifier.focusRequester(first)) }

        servers.isNotEmpty() -> EmptyState(
            Tint.blue, Icons.AutoMirrored.Filled.List, "Found TorrServer",
            "Is this your library?", detail = failure,
        ) {
            servers.take(3).forEachIndexed { i, s ->
                PillButton(s.address, { connect(s.address) }, if (i == 0) Modifier.focusRequester(first) else Modifier, primary = i == 0)
            }
            PillButton("Enter Manually", manual)
            PillButton("Skip", skip)
        }

        else -> EmptyState(
            Tint.orange, Icons.Filled.Warning, "No TorrServer found",
            "Make sure it's running and this TV is on the same network, or type its address yourself.", detail = failure,
        ) {
            PillButton("Search Again", { search() }, Modifier.focusRequester(first), primary = true, icon = Icons.Filled.Refresh)
            PillButton("Enter Manually", manual)
            PillButton("Skip", skip)
        }
    }
}

@Composable
private fun OnlineStep(model: AppModel, next: () -> Unit) {
    val first = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var connecting by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    fun connect(address: String) {
        connecting = true; failure = null
        scope.launch {
            try { model.updateCatalog(address) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = e.message ?: e.javaClass.simpleName }
            connecting = false
        }
    }
    fun search() { failure = null; scope.launch { model.scanNetwork() } }
    // The library page's scan already looked for Lampac too; look again only if it hasn't run.
    LaunchedEffect(Unit) { if (!model.hasScanned && model.catalogClient == null) search() }
    val found = model.discovered.filter { it.kind == DiscoveredServer.Kind.Catalog }
    LaunchedEffect(model.catalogClient, model.isScanning, connecting, found.size, failure) { runCatching { first.requestFocus() } }

    when {
        model.catalogClient != null -> EmptyState(
            Tint.purple, Icons.Filled.Check, "Watching online is on",
            "Connected to Lampac. Search for a title and stream it right from the TV.",
        ) { PillButton("Continue", next, Modifier.focusRequester(first), primary = true) }

        model.isScanning || connecting -> EmptyState(
            Tint.purple, Icons.Filled.Search, if (connecting) "Connecting" else "Looking for Lampac",
            "Searching this network for Lampac, to watch titles online.", busy = true,
        ) { PillButton("Skip", next, Modifier.focusRequester(first)) }

        found.isNotEmpty() -> EmptyState(
            Tint.purple, Icons.Filled.Search, "Found Lampac",
            "Watch titles online through it?", detail = failure,
        ) {
            found.take(3).forEachIndexed { i, s ->
                PillButton(s.address, { connect(s.address) }, if (i == 0) Modifier.focusRequester(first) else Modifier, primary = i == 0)
            }
            PillButton("Not Now", next)
        }

        else -> EmptyState(
            Tint.purple, Icons.Filled.Search, "Watch online",
            "No Lampac found on this network. It's optional: you can add its address later in Settings → Online catalog.", detail = failure,
        ) {
            PillButton("Search Again", { search() }, Modifier.focusRequester(first), primary = true, icon = Icons.Filled.Refresh)
            PillButton("Not Now", next)
        }
    }
}

@Composable
private fun SyncStep(model: AppModel, next: () -> Unit) {
    val first = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<GoogleSignIn.DeviceCode?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(code, model.driveSignedIn, failure) { runCatching { first.requestFocus() } }

    fun signIn() {
        failure = null
        job = scope.launch {
            try {
                val c = model.googleSignIn.start()
                code = c
                model.finishDriveSignIn(c)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = e.message ?: e.javaClass.simpleName }
            finally { code = null; job = null }
        }
    }

    when {
        model.driveSignedIn -> EmptyState(
            Tint.green, Icons.Filled.Check, "Sync is on",
            "Signed in${model.driveEmail.takeIf { it.isNotEmpty() }?.let { " as $it" } ?: ""}. Where you stop is kept for all your devices.",
        ) { PillButton("Continue", next, Modifier.focusRequester(first), primary = true) }

        code != null -> EmptyState(
            Tint.green, Icons.Filled.Refresh, "Sign in with your phone",
            body = "Scan the code, or go to ${code!!.url.removePrefix("https://").removePrefix("www.")} and enter:",
            compact = true,
            extra = {
                Row(horizontalArrangement = spacedBy(26.dp), verticalAlignment = Alignment.CenterVertically) {
                    QrImage(code!!.url, 130.dp)
                    Text(code!!.userCode, fontSize = 44.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 5.sp)
                }
            },
        ) { PillButton("Cancel", { job?.cancel() }, Modifier.focusRequester(first)) }

        else -> EmptyState(
            Tint.green, Icons.Filled.Refresh, "Keep your place everywhere",
            if (model.googleSignIn.configured)
                "Sign in with Google and your progress follows you between this TV, your Mac and iPad. Only a small \"Reprise Sync\" folder is used."
            else "Sync through Google Drive isn't available in this build. You can set up another way in Settings later.",
            detail = failure,
        ) {
            if (model.googleSignIn.configured) {
                PillButton("Sign In with Google", { signIn() }, Modifier.focusRequester(first), primary = true)
                PillButton("Not Now", next)
            } else PillButton("Continue", next, Modifier.focusRequester(first), primary = true)
        }
    }
}

@Composable
private fun AllSet(onDone: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    EmptyState(
        Tint.purple, Icons.Filled.Check, "You're all set",
        "Add films and shows through Lampa or TorrServer and they appear in your library.",
    ) { PillButton("Start Watching", onDone, Modifier.focusRequester(first), primary = true) }
}
