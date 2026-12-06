package dev.player.tv.ui

import dev.player.tv.AppModel
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.launch

/**
 * A page with nothing on it yet, in Settings' own language: a big coloured tile on a glow of its
 * colour, a headline, a sentence, and the way forward. [busy] swaps the tile's icon for a spinner.
 */
@Composable
fun EmptyState(
    tint: Color,
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    /** For a page with more on it (a code and its QR): a smaller tile, and room kept at the foot for the page dots. */
    compact: Boolean = false,
    detail: String? = null,
    /** A drawable shown in place of the coloured tile (the app icon, on the welcome page). */
    mark: Int? = null,
    extra: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
) {
    val glow by animateColorAsState(tint.copy(alpha = 0.28f), tween(500), label = "glow")
    Box(
        modifier.fillMaxSize().background(
            Brush.radialGradient(0f to glow, 1f to Color.Transparent, center = Offset(960f, 470f), radius = 1000f)
        ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(horizontal = Gutter).padding(bottom = if (compact) 36.dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = spacedBy(if (compact) 12.dp else 18.dp),
        ) {
            val tile = if (compact) 88.dp else 150.dp
            if (mark != null) {
                androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(mark), contentDescription = null, modifier = Modifier.size(tile * 1.2f))
            } else Box(Modifier.size(tile).clip(RoundedCornerShape(tile * 0.24f)).background(tint), contentAlignment = Alignment.Center) {
                if (busy) Spinner(Modifier.size(tile * 0.43f))
                else Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(tile * 0.56f))
            }
            Text(title, fontSize = if (compact) 30.sp else 34.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
            Text(body, fontSize = 21.sp, lineHeight = 30.sp, color = Color(0xFFC5CBD6), textAlign = TextAlign.Center, modifier = Modifier.width(560.dp))
            if (detail != null) {
                Text(detail, fontSize = 17.sp, color = AppColors.secondaryText, textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.width(560.dp))
            }
            extra()
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = spacedBy(14.dp)) { actions() }
        }
    }
}

/**
 * Nothing to show because nothing is connected, or can't be reached, or is loading, or is simply
 * empty. [noun] ("Shows", "Movies") narrows the last case to one tab; null means the whole library.
 */
@Composable
fun EmptyLibrary(model: AppModel, onSettings: () -> Unit, modifier: Modifier = Modifier, noun: String? = null) {
    val first = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val settings = if (model.isConfigured) "Settings" else "Set Up TorrServer"
    // Whatever the state, the way forward is under the remote already; focus follows it if the button changes.
    LaunchedEffect(model.isConfigured, model.isRefreshing, model.errorMessage) { runCatching { first.requestFocus() } }
    when {
        !model.isConfigured -> EmptyState(
            Tint.blue, Icons.AutoMirrored.Filled.List, "Connect your library",
            "Player plays what's on your TorrServer. Set it up once and your shows and movies appear here.",
            modifier,
        ) { PillButton("Set Up TorrServer", onSettings, Modifier.focusRequester(first), primary = true, icon = Icons.Filled.Settings) }

        model.isRefreshing -> EmptyState(Tint.blue, Icons.Filled.Refresh, "Loading your library", "Asking your TorrServer what's there.", modifier, busy = true)

        model.errorMessage != null -> EmptyState(
            Tint.orange, Icons.Filled.Warning, "Can't reach TorrServer",
            "Check that it's running and this TV is on the same network.",
            modifier, detail = model.errorMessage?.removePrefix("Can't reach TorrServer: "),
        ) {
            PillButton("Try Again", { scope.launch { model.refresh() } }, Modifier.focusRequester(first), primary = true, icon = Icons.Filled.Refresh)
            PillButton("Settings", onSettings, icon = Icons.Filled.Settings)
        }

        else -> EmptyState(
            Tint.green, Icons.Filled.Add,
            if (noun == null) "Your library is empty" else "No ${noun.lowercase()} yet",
            if (noun == null) "Add something from Lampa or TorrServer's web page and it shows up here."
            else "${noun} you add to TorrServer show up here.",
            modifier,
        ) {
            PillButton("Refresh", { scope.launch { model.refresh() } }, Modifier.focusRequester(first), primary = true, icon = Icons.Filled.Refresh)
            PillButton("Settings", onSettings, icon = Icons.Filled.Settings)
        }
    }
}

/**
 * Shown over the app from launch until the first look at the server has finished (or a few
 * seconds have passed), so the screen never opens on a blank page. Afterwards, while the library
 * refreshes behind content, a small spinner turns in the corner.
 */
@Composable
fun LaunchSplash(model: AppModel) {
    var timedOut by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(6000); timedOut = true }
    val showing = model.onboarded && model.isConfigured && !model.hasLoaded && !timedOut
    androidx.compose.animation.AnimatedVisibility(showing, enter = androidx.compose.animation.fadeIn(tween(0)), exit = androidx.compose.animation.fadeOut(tween(450))) {
        Box(
            Modifier.fillMaxSize().background(AppColors.background).background(
                Brush.radialGradient(0f to Tint.purple.copy(alpha = 0.30f), 1f to Color.Transparent, center = Offset(960f, 470f), radius = 900f)
            ),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = spacedBy(22.dp)) {
                androidx.compose.foundation.Image(
                    androidx.compose.ui.res.painterResource(dev.player.tv.R.drawable.icon_mark), contentDescription = null,
                    modifier = Modifier.size(220.dp),
                )
                Text("Reprise", fontSize = 40.sp, fontWeight = FontWeight.Bold)
                Spinner(Modifier.size(34.dp))
            }
        }
    }
    val quiet = model.hasLoaded && model.isRefreshing && model.torrents.isNotEmpty()
    androidx.compose.animation.AnimatedVisibility(quiet, enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
        Box(Modifier.fillMaxSize().padding(top = 34.dp, end = Gutter), contentAlignment = Alignment.TopEnd) {
            Spinner(Modifier.size(28.dp))
        }
    }
}
