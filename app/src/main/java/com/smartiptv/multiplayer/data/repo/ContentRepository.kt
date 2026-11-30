package com.smartiptv.multiplayer.data.repo

import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.db.ChannelEntity
import com.smartiptv.multiplayer.data.db.EpisodeEntity
import com.smartiptv.multiplayer.data.db.FavoriteEntity
import com.smartiptv.multiplayer.data.db.MovieEntity
import com.smartiptv.multiplayer.data.db.PlaybackHistoryEntity
import com.smartiptv.multiplayer.data.db.RadioStationEntity
import com.smartiptv.multiplayer.data.db.SeriesEntity
import com.smartiptv.multiplayer.data.db.SourceType
import com.smartiptv.multiplayer.model.ChannelIds
import com.smartiptv.multiplayer.playlist.xtream.XtreamApi
import com.smartiptv.multiplayer.playlist.xtream.XtreamImporter
import com.smartiptv.multiplayer.playlist.xtream.XtreamUrls
import kotlinx.coroutines.flow.Flow

object ItemType {
    const val CHANNEL = "CHANNEL"
    const val MOVIE = "MOVIE"
    const val SERIES = "SERIES"
    const val EPISODE = "EPISODE"
    const val RADIO = "RADIO"
}

/** Read side for Live TV, Movies, Series, Radio, Favorites and History. */
class ContentRepository(private val db: AppDatabase, private val password: (Long) -> String?) {

    fun categories(kind: String): Flow<List<String>> = db.categories().observeNames(kind)
    fun channels(group: String, q: String): Flow<List<ChannelEntity>> = db.channels().observe(group, q.trim())
    suspend fun channel(uid: String) = db.channels().byUid(uid)
    suspend fun channelByNumber(n: Int) = db.channels().byNumber(n)

    suspend fun movies(cat: String, q: String, page: Int, size: Int = 60) = db.movies().page(cat, q.trim(), size, page * size)
    suspend fun movie(uid: String) = db.movies().byUid(uid)
    suspend fun series(cat: String, q: String, page: Int, size: Int = 60) = db.series().page(cat, q.trim(), size, page * size)
    suspend fun seriesByUid(uid: String) = db.series().byUid(uid)
    fun radio(cat: String, q: String): Flow<List<RadioStationEntity>> = db.radio().observe(cat, q.trim())
    suspend fun radioByUid(uid: String) = db.radio().byUid(uid)
    suspend fun episode(uid: String) = db.episodes().byUid(uid)

    /** Episodes; for Xtream series they are fetched on first open and cached. */
    suspend fun episodes(s: SeriesEntity): List<EpisodeEntity> {
        val cached = db.episodes().forSeries(s.id)
        if (cached.isNotEmpty() || s.providerId <= 0) return cached
        val p = db.playlists().get(s.playlistId) ?: return cached
        if (p.sourceType != SourceType.XTREAM) return cached
        val pass = password(p.id) ?: return cached
        return try {
            val eps = XtreamImporter(XtreamApi.create(p.sourceUri), p.xtreamUsername, pass).seriesEpisodes(s.providerId.toString())
            db.episodes().insertAll(eps.map { e ->
                val url = XtreamUrls.placeholder(p.id, "series", e.id, e.ext)
                EpisodeEntity(uid = ChannelIds.stableId(p.id, url, e.title), seriesId = s.id, season = e.season, episode = e.episode,
                    title = e.title.ifEmpty { "S${e.season}E${e.episode}" }, description = e.plot, streamUrl = url,
                    durationSec = e.durationSec, posterUrl = e.image)
            })
            db.episodes().forSeries(s.id)
        } catch (e: Exception) {
            DiagLog.e("series", "episodes for ${s.providerId} failed", e)
            cached
        }
    }

    /** Lazily completes Xtream movie details (plot, duration). */
    suspend fun movieDetails(m: MovieEntity): MovieEntity {
        if (m.providerId <= 0 || m.description.isNotEmpty()) return m
        val p = db.playlists().get(m.playlistId) ?: return m
        val pass = password(p.id) ?: return m
        return try {
            val (plot, dur) = XtreamImporter(XtreamApi.create(p.sourceUri), p.xtreamUsername, pass).vodInfo(m.providerId.toString())
            m.copy(description = plot, durationSec = if (dur > 0) dur else m.durationSec).also { db.movies().update(it) }
        } catch (_: Exception) { m }
    }

    // Favorites / history
    fun favorites(): Flow<List<FavoriteEntity>> = db.library().observeFavorites()
    fun favoriteKeys(type: String): Flow<List<String>> = db.library().observeFavoriteKeys(type)
    suspend fun isFavorite(type: String, key: String) = db.library().isFavorite(type, key)

    suspend fun toggleFavorite(type: String, key: String, title: String, image: String): Boolean {
        return if (db.library().isFavorite(type, key)) { db.library().deleteFavorite(type, key); false }
        else { db.library().upsertFavorite(FavoriteEntity(itemType = type, itemKey = key, title = title, imageUrl = image)); true }
    }

    fun history(limit: Int = 100): Flow<List<PlaybackHistoryEntity>> = db.library().observeHistory(limit)
    suspend fun historyFor(type: String, key: String) = db.library().history(type, key)
    suspend fun recordHistory(type: String, key: String, title: String, image: String, pos: Long, dur: Long) {
        val existing = db.library().history(type, key)
        db.library().upsertHistory(PlaybackHistoryEntity(id = existing?.id ?: 0, itemType = type, itemKey = key, title = title,
            imageUrl = image, positionMs = pos, durationMs = dur, playedAt = System.currentTimeMillis()))
    }
    suspend fun clearHistory() = db.library().clearHistory()
}
