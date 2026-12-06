package dev.player.tv.phone

import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.ui.AppColors
import dev.player.tv.ui.PlayerActivity
import dev.player.tv.ui.PlayerTheme
import kotlinx.coroutines.launch

/** The phone and tablet interface: touch, portrait or landscape. The TV's is [dev.player.tv.ui.MainActivity]. */
class PhoneActivity : ComponentActivity() {
    private val model by lazy { AppModel.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // True black: the pixels are off on an AMOLED screen.
        window.setBackgroundDrawable(ColorDrawable(Color.Black.toArgb()))
        setContent {
            PlayerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = RectangleShape,
                    colors = SurfaceDefaults.colors(containerColor = Color.Transparent, contentColor = Color.White),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        var open by rememberSaveable { mutableStateOf<String?>(null) }
                        var settings by rememberSaveable { mutableStateOf(false) }
                        when {
                            !model.isConfigured -> PhoneSetup(model)
                            settings -> PhoneSettings(model, onBack = { settings = false })
                            open != null -> PhoneTitle(model, open!!, onBack = { open = null }, onPlay = ::play, onOpen = { open = it })
                            else -> PhoneLibrary(model, onPlay = ::play, onOpen = { open = it }, onSettings = { settings = true })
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
