package dev.player.tv.ui

import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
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

class MainActivity : ComponentActivity() {
    private val model by lazy { AppModel.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The page colour is the window's own, painted once a frame. (A black window under a slate
        // Surface painted the whole screen twice, which the weaker TVs' GPUs feel while scrolling.)
        window.setBackgroundDrawable(ColorDrawable(AppColors.background.toArgb()))
        setContent {
            PlayerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = RectangleShape,
                    // White text everywhere: a transparent surface leaves the default to the device (black on some).
                    colors = SurfaceDefaults.colors(containerColor = Color.Transparent, contentColor = Color.White),
                ) {
                    Box {
                        if (model.onboarded) App(model, onPlay = ::play) else Onboarding(model)
                        LaunchSplash(model)
                    }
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
