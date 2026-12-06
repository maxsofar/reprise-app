package dev.player.tv.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.player.tv.AppModel
import dev.player.tv.data.DiscoveredServer
import dev.player.tv.data.GoogleSignIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val STEPS = 5
private val Blue = Color(0xFF3880F2)
private val Green = Color(0xFF33AD6B)
private val Orange = Color(0xFFF28C33)
private val Purple = Color(0xFF8C80D9)
private val Dim = Color.White.copy(alpha = 0.65f)

/**
 * First run on a phone or tablet, the same five pages as the TV's: welcome, find the library, find Lampac to watch online,
 * sign in for sync, done. Each page is one idea with one button; the way back is the system back gesture.
 */
@Composable
fun PhoneOnboarding(model: AppModel) {
    var step by remember { mutableIntStateOf(model.onboardStep.coerceIn(0, STEPS - 1)) }
    var back by remember { mutableStateOf(false) }
    fun go(to: Int) { back = to < step; step = to; model.saveOnboardStep(to) }
    BackHandler(enabled = step > 0) { go(step - 1) }

    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                val dir = if (back) -1 else 1
                (fadeIn(tween(300)) + slideInHorizontally(tween(300)) { it / 8 * dir }) togetherWith
                    (fadeOut(tween(180)) + slideOutHorizontally(tween(300)) { -it / 8 * dir })
            },
            label = "step",
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            when (page) {
                0 -> Welcome { go(1) }
                1 -> FindLibrary(model) { go(2) }
                2 -> OnlineStep(model) { go(3) }
                3 -> SyncStep(model) { go(4) }
                else -> AllSet { model.finishOnboarding() }
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(STEPS) { n ->
                Box(Modifier.size(7.dp).clip(CircleShape).background(Color.White.copy(alpha = if (n == step) 1f else 0.3f)))
            }
        }
    }
}

/** One page: a coloured tile with an icon, a title, a line of text, then whatever the page needs. */
@Composable
private fun Page(
    tint: Color, icon: ImageVector, title: String, body: String,
    busy: Boolean = false, detail: String? = null, content: @Composable () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp).padding(top = 24.dp, bottom = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Column(Modifier.widthIn(max = 440.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(88.dp).clip(RoundedCornerShape(26.dp)).background(tint), contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(Modifier.size(36.dp), color = Color.White, strokeWidth = 3.dp)
                else Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(46.dp))
            }
            Spacer(Modifier.height(28.dp))
            Text(title, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            Text(body, fontSize = 17.sp, color = Dim, textAlign = TextAlign.Center)
            detail?.let { Text(it, fontSize = 14.sp, color = Color(0xFFFF6B6B), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp)) }
            Spacer(Modifier.height(32.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
        }
    }
}

@Composable
private fun Primary(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick, Modifier.fillMaxWidth().height(54.dp), enabled = enabled, shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White, contentColor = Color.Black,
            disabledContainerColor = Color.White.copy(alpha = 0.18f), disabledContentColor = Color.White.copy(alpha = 0.5f),
        ),
    ) { Text(label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun Secondary(label: String, onClick: () -> Unit) {
    Button(
        onClick, Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1C1C1E), contentColor = Color.White),
    ) { Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
}

@Composable
private fun ServerRow(address: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF1C1C1E)).clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Dns, contentDescription = null, tint = Color.White.copy(alpha = 0.7f))
        Text(address, fontSize = 17.sp, color = Color.White, modifier = Modifier.padding(start = 14.dp).weight(1f))
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Color.White.copy(alpha = 0.4f))
    }
}

@Composable
private fun Welcome(onNext: () -> Unit) {
    Page(
        Color(0xFF2A2A2E), Icons.Rounded.PlayArrow, "Welcome to Reprise",
        "Your own films and shows, in a beautiful library: pick up where you left off on any screen.",
    ) { Primary("Get Started", onClick = onNext) }
}

@Composable
private fun FindLibrary(model: AppModel, next: () -> Unit) {
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var connecting by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }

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

    when {
        connected != null -> Page(
            Green, Icons.Rounded.Check, "Connected",
            "Found your TorrServer${connected?.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""}. Your library is on its way.",
        ) { Primary("Continue", onClick = next) }

        connecting || (model.isScanning && !manual) -> Page(
            Blue, Icons.Rounded.Dns, if (connecting) "Connecting" else "Looking for your library",
            "Searching this network for TorrServer.", busy = true,
        ) { Secondary("Skip", next) }

        manual -> Page(
            Blue, Icons.Rounded.Dns, "Enter the address", "Where is your TorrServer running? Port 8090 is assumed when none is given.", detail = failure,
        ) {
            TextField(
                typed, { typed = it }, Modifier.fillMaxWidth(),
                placeholder = { Text("192.168.1.10:8090") }, singleLine = true, shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (typed.isNotBlank()) connect(typed.trim()) }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFF1C1C1E), unfocusedContainerColor = Color(0xFF1C1C1E),
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Color.White,
                    focusedPlaceholderColor = Color.White.copy(alpha = 0.3f), unfocusedPlaceholderColor = Color.White.copy(alpha = 0.3f),
                ),
            )
            Primary("Connect", enabled = typed.isNotBlank()) { connect(typed.trim()) }
            Secondary("Search Again") { manual = false; search() }
        }

        servers.isNotEmpty() -> Page(Blue, Icons.Rounded.Dns, "Found TorrServer", "Is this your library?", detail = failure) {
            servers.take(3).forEach { ServerRow(it.address) { connect(it.address) } }
            Secondary("Enter Manually") { manual = true }
            Secondary("Skip", next)
        }

        else -> Page(
            Orange, Icons.Rounded.Warning, "No TorrServer found",
            "Make sure it's running and this device is on the same network, or type its address yourself.", detail = failure,
        ) {
            Primary("Search Again") { search() }
            Secondary("Enter Manually") { manual = true }
            Secondary("Skip", next)
        }
    }
}

@Composable
private fun OnlineStep(model: AppModel, next: () -> Unit) {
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

    when {
        model.catalogClient != null -> Page(
            Purple, Icons.Rounded.Check, "Watching online is on",
            "Connected to Lampac. Search for a title and stream it right from here.",
        ) { Primary("Continue", onClick = next) }

        connecting || model.isScanning -> Page(
            Purple, Icons.Rounded.Search, if (connecting) "Connecting" else "Looking for Lampac",
            "Searching this network for Lampac, to watch titles online.", busy = true,
        ) { Secondary("Skip", next) }

        found.isNotEmpty() -> Page(Purple, Icons.Rounded.Search, "Found Lampac", "Watch titles online through it?", detail = failure) {
            found.take(3).forEach { ServerRow(it.address) { connect(it.address) } }
            Secondary("Not Now", next)
        }

        else -> Page(
            Purple, Icons.Rounded.Search, "Watch online",
            "No Lampac found on this network. It's optional: you can add its address later in Settings, under Online catalog.", detail = failure,
        ) {
            Primary("Search Again") { search() }
            Secondary("Not Now", next)
        }
    }
}

@Composable
private fun SyncStep(model: AppModel, next: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var code by remember { mutableStateOf<GoogleSignIn.DeviceCode?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }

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
        model.driveSignedIn -> Page(
            Green, Icons.Rounded.Check, "Sync is on",
            "Signed in${model.driveEmail.takeIf { it.isNotEmpty() }?.let { " as $it" } ?: ""}. Where you stop is kept for all your devices.",
        ) { Primary("Continue", onClick = next) }

        code != null -> Page(
            Green, Icons.Rounded.Cloud, code!!.userCode, "Open the sign-in page, enter this code, then choose your Google account. This page moves on by itself.",
        ) {
            Primary("Open Sign-In Page") { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code!!.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            Secondary("Copy Code") {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Code", code!!.userCode))
            }
            Secondary("Cancel") { job?.cancel() }
        }

        else -> Page(
            Green, Icons.Rounded.Cloud, "Keep your place everywhere",
            if (model.googleSignIn.configured)
                "Sign in with Google and your progress follows you between this device, your TV, Mac and iPad. Only a small \"Reprise Sync\" folder is used."
            else "Sync through Google Drive isn't available in this build. You can set up another way in Settings later.",
            detail = failure,
        ) {
            if (model.googleSignIn.configured) {
                Primary("Sign In with Google") { signIn() }
                Secondary("Not Now", next)
            } else Primary("Continue", onClick = next)
        }
    }
}

@Composable
private fun AllSet(onDone: () -> Unit) {
    Page(
        Purple, Icons.Rounded.Check, "You're all set",
        "Add films and shows through Lampa or TorrServer and they appear in your library.",
    ) { Primary("Start Watching", onClick = onDone) }
}
