package dev.player.tv.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Home : Screen
    data class TorrentFiles(val hash: String) : Screen
    data object Settings : Screen
}

class MainActivity : ComponentActivity() {
    private val model by lazy { AppModel.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PlayerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = RectangleShape,
                    colors = SurfaceDefaults.colors(containerColor = AppColors.background),
                ) {
                    App(model, onPlay = ::play)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Coming back from the player or from the home screen: pick up other devices' progress.
        model.startLiveSync()
        lifecycleScope.launch {
            model.syncNow()
            model.refresh()
        }
    }

    override fun onStop() {
        super.onStop()
        model.stopLiveSync()
    }

    private fun play(request: PlayRequest) {
        startActivity(PlayerActivity.intent(this, request))
    }
}

@Composable
private fun App(model: AppModel, onPlay: (PlayRequest) -> Unit) {
    var stack by remember { mutableStateOf(listOf<Screen>(if (model.isConfigured) Screen.Home else Screen.Settings)) }
    val screen = stack.last()
    fun push(s: Screen) { stack = stack + s }
    fun pop() { stack = if (stack.size > 1) stack.dropLast(1) else listOf(Screen.Home) }

    BackHandler(enabled = stack.size > 1 || screen != Screen.Home) { pop() }

    LaunchedEffect(Unit) { if (model.isConfigured) model.refresh() }

    when (screen) {
        Screen.Home -> HomeScreen(
            model = model,
            onOpenTorrent = { push(Screen.TorrentFiles(it.hash)) },
            onOpenSettings = { push(Screen.Settings) },
            onPlay = onPlay,
        )
        is Screen.TorrentFiles -> TorrentScreen(model, screen.hash, onPlay = onPlay)
        Screen.Settings -> SettingsScreen(model, onDone = { pop() })
    }
}
