package com.smartiptv.multiplayer

import android.content.Context
import com.smartiptv.multiplayer.caption.CaptionConfig
import com.smartiptv.multiplayer.caption.CaptionEngine
import com.smartiptv.multiplayer.caption.CaptionModel
import com.smartiptv.multiplayer.caption.CaptionModels
import com.smartiptv.multiplayer.caption.T5Translator
import com.smartiptv.multiplayer.caption.TranslationPack
import com.smartiptv.multiplayer.caption.TranslatorFiles
import com.smartiptv.multiplayer.caption.WhisperNative
import com.smartiptv.multiplayer.core.SecureStore
import com.smartiptv.multiplayer.core.Settings
import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.repo.ContentRepository
import com.smartiptv.multiplayer.data.repo.PlaylistRepository
import com.smartiptv.multiplayer.epg.EpgRepository
import com.smartiptv.multiplayer.health.HealthRepository
import com.smartiptv.multiplayer.player.PlaybackResolver
import com.smartiptv.multiplayer.player.PlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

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
    val player: PlayerManager by lazy { PlayerManager(app, settings, captions.tap).also { p -> health.attach(p) } }
    /** Work that must outlive a screen (model downloads). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val captionModels: CaptionModels by lazy { CaptionModels(app, appScope) }
    val captions: CaptionEngine by lazy {
        CaptionEngine(
            config = {
                val want = CaptionModel.of(settings.captionModel)
                val model = want.takeIf(captionModels::isInstalled) ?: captionModels.installed().firstOrNull()
                CaptionConfig(model?.let(captionModels::file), settings.captionAudioLang, settings.captionThreads)
            },
            openTranscriber = { f -> WhisperNative.open(app, f) },
            translator = T5Translator({
                if (!captionModels.isInstalled(TranslationPack)) null
                else TranslatorFiles(captionModels.file(TranslationPack.ENCODER), captionModels.file(TranslationPack.DECODER),
                    captionModels.file(TranslationPack.VOCAB))
            }),
        )
    }
    val health: HealthRepository by lazy { HealthRepository(db, resolver) }

    fun init(context: Context) {
        app = context.applicationContext
    }

    fun xtreamPassword(playlistId: Long) = password(playlistId)
}
