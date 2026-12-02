package com.smartiptv.multiplayer.core

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager

/** Typed access to the preferences edited in Settings (spec §18). */
class Settings(context: Context) {
    val prefs: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

    private fun int(k: String, d: Int) = prefs.getString(k, null)?.toIntOrNull() ?: d
    private fun str(k: String, d: String) = prefs.getString(k, d) ?: d
    private fun bool(k: String, d: Boolean) = prefs.getBoolean(k, d)

    val defaultPlaylistId: Long get() = prefs.getString(K_DEFAULT_PLAYLIST, "0")?.toLongOrNull() ?: 0
    val playlistRefreshHours get() = int(K_PLAYLIST_REFRESH, 24)
    val epgRefreshHours get() = int(K_EPG_REFRESH, 12)
    /** media3 | external */
    val playerChoice get() = str(K_PLAYER, "media3")
    /** low | normal | high */
    val bufferProfile get() = str(K_BUFFER, "normal")
    /** hardware | prefer_software */
    val decoderMode get() = str(K_DECODER, "hardware")
    val audioLanguage get() = str(K_AUDIO_LANG, "")
    val subtitleLanguage get() = str(K_SUB_LANG, "")
    /** fit | fill | zoom | 16_9 | 4_3 */
    val aspectRatio get() = str(K_ASPECT, "fit")
    val autoPlay get() = bool(K_AUTOPLAY, true)
    val zapWrap get() = bool(K_ZAP_WRAP, true)
    val zapNumberEntry get() = bool(K_ZAP_NUMBER, true)
    val networkTimeoutSec get() = int(K_TIMEOUT, 20)
    /** dark | black */
    val theme get() = str(K_THEME, "dark")
    val diagnostics get() = bool(K_DIAG, true)
    /** Hide channels/stations whose last check said OFFLINE. */
    val hideOffline get() = bool(K_HIDE_OFFLINE, false)
    /** Daily background online/offline check (unmetered network, battery not low). */
    val healthDaily get() = bool(K_HEALTH_DAILY, false)

    companion object {
        const val K_DEFAULT_PLAYLIST = "default_playlist"
        const val K_PLAYLIST_REFRESH = "playlist_refresh_hours"
        const val K_EPG_REFRESH = "epg_refresh_hours"
        const val K_PLAYER = "player_choice"
        const val K_BUFFER = "buffer_profile"
        const val K_DECODER = "decoder_mode"
        const val K_AUDIO_LANG = "audio_language"
        const val K_SUB_LANG = "subtitle_language"
        const val K_ASPECT = "aspect_ratio"
        const val K_AUTOPLAY = "auto_play"
        const val K_ZAP_WRAP = "zap_wrap"
        const val K_ZAP_NUMBER = "zap_number_entry"
        const val K_TIMEOUT = "network_timeout"
        const val K_THEME = "ui_theme"
        const val K_DIAG = "diagnostic_logs"
        const val K_HIDE_OFFLINE = "hide_offline"
        const val K_HEALTH_DAILY = "health_daily"
    }
}
