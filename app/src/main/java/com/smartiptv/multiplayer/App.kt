package com.smartiptv.multiplayer

import android.app.Application
import androidx.work.Configuration
import com.smartiptv.multiplayer.core.DiagLog

class App : Application(), Configuration.Provider {
    override fun onCreate() {
        super.onCreate()
        ServiceLocator.init(this)
        com.smartiptv.multiplayer.core.Http.reconfigure(ServiceLocator.settings.networkTimeoutSec.toLong())
        DiagLog.enabled = ServiceLocator.settings.diagnostics
        DiagLog.i("app", "start v${BuildConfig.VERSION_NAME} api=${android.os.Build.VERSION.SDK_INT}")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Low memory on 2 GB boxes: drop image caches; release the player if nothing is playing.
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            com.smartiptv.multiplayer.ui.common.Images.loader(this).memoryCache?.clear()
            val pm = ServiceLocator.player
            if (pm.isCreated && !pm.player.isPlaying) pm.release()
        }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setMinimumLoggingLevel(android.util.Log.WARN).build()
}
