package com.smartiptv.multiplayer

import android.content.Context
import com.smartiptv.multiplayer.core.SecureStore
import com.smartiptv.multiplayer.core.Settings
import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.repo.ContentRepository
import com.smartiptv.multiplayer.data.repo.PlaylistRepository
import com.smartiptv.multiplayer.epg.EpgRepository
import com.smartiptv.multiplayer.health.HealthRepository
import com.smartiptv.multiplayer.player.PlaybackResolver
import com.smartiptv.multiplayer.player.PlayerManager

/** Minimal manual dependency container (no DI framework keeps the APK small). */
object ServiceLocator {
    lateinit var app: Context
        private set

    val db: AppDatabase by lazy { AppDatabase.build(app) }
    val settings: Settings by lazy { Settings(app) }
    val secure: SecureStore by lazy { SecureStore(app) }
    private val password: (Long) -> String? = { id -> secure.get(SecureStore.xtreamPasswordKey(id)) }
    val playlists: PlaylistRepository by lazy { PlaylistRepository(app, db, secure) }
    val content: ContentRepository by lazy { ContentRepository(db, password) }
    val epg: EpgRepository by lazy { EpgRepository(app, db, password) }
    val resolver: PlaybackResolver by lazy { PlaybackResolver(db, password) }
    val player: PlayerManager by lazy { PlayerManager(app, settings).also { p -> health.attach(p) } }
    val health: HealthRepository by lazy { HealthRepository(db, resolver) }

    fun init(context: Context) {
        app = context.applicationContext
    }

    fun xtreamPassword(playlistId: Long) = password(playlistId)
}
