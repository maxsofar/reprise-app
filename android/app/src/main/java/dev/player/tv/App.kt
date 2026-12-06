package dev.player.tv

import android.app.Application
import dev.player.tv.ui.PlayerActivity

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppModel.playerIntent = { context, request -> PlayerActivity.intent(context, request) }
    }
}
