package dev.player.tv

import android.app.Application
import android.content.ComponentCallbacks2
import dev.player.tv.ui.ImageLoader
import dev.player.tv.ui.PlayerActivity

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppModel.playerIntent = { context, request -> PlayerActivity.intent(context, request) }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Since Android 14 only these two arrive: every screen of the app is hidden, or it's in the background.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) ImageLoader.clear()
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        ImageLoader.clear()
    }
}
