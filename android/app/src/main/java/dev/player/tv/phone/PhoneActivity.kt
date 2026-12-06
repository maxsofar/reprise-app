package dev.player.tv.phone

import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.ui.PlayerActivity
import dev.player.tv.ui.PlayerTheme
import kotlinx.coroutines.launch

private sealed interface Screen {
    data object Onboarding : Screen
    data object Setup : Screen
    data object Settings : Screen
    data class Title(val hash: String) : Screen
    data object Shell : Screen
}

/** The phone and tablet interface: touch, portrait or landscape. The TV's is [dev.player.tv.ui.MainActivity]. */
class PhoneActivity : ComponentActivity() {
    private val model by lazy { AppModel.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // True black: the pixels are off on an AMOLED screen.
        window.setBackgroundDrawable(ColorDrawable(Color.Black.toArgb()))
        setContent {
            // PlayerTheme still serves the TV-made parts (logo, meta line) the phone reuses.
            PlayerTheme {
                PhoneTheme {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        var open by rememberSaveable { mutableStateOf<String?>(null) }
                        var settings by rememberSaveable { mutableStateOf(false) }
                        // Rendered from the target, not the live state, so the outgoing screen keeps its own title while it fades.
                        val screen = when {
                            !model.onboarded -> Screen.Onboarding
                            !model.isConfigured -> Screen.Setup
                            settings -> Screen.Settings
                            open != null -> Screen.Title(open!!)
                            else -> Screen.Shell
                        }
                        AnimatedContent(
                            screen,
                            transitionSpec = {
                                if (targetState is Screen.Title) (fadeIn(tween(260)) + scaleIn(tween(260), initialScale = 0.94f)) togetherWith fadeOut(tween(160))
                                else fadeIn(tween(220)) togetherWith (fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.96f))
                            },
                            label = "screen",
                        ) { s ->
                            when (s) {
                                Screen.Onboarding -> PhoneOnboarding(model)
                                Screen.Setup -> PhoneSetup(model)
                                Screen.Settings -> PhoneSettings(model, onBack = { settings = false })
                                is Screen.Title -> PhoneTitle(model, s.hash, onBack = { open = null }, onPlay = ::play, onOpen = { open = it })
                                Screen.Shell -> PhoneShell(model, onPlay = ::play, onOpen = { open = it }, onSettingsScreen = { settings = true })
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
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
        startActivity(PlayerActivity.intent(this, request).putExtra("touch", true))
    }
}
