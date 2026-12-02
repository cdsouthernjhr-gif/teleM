package com.smartiptv.multiplayer.player

import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.db.ChannelEntity
import com.smartiptv.multiplayer.data.db.EpisodeEntity
import com.smartiptv.multiplayer.data.db.MovieEntity
import com.smartiptv.multiplayer.data.db.RadioStationEntity
import com.smartiptv.multiplayer.data.repo.HeaderJson
import com.smartiptv.multiplayer.data.repo.ItemType
import com.smartiptv.multiplayer.model.DrmScheme
import com.smartiptv.multiplayer.model.StreamType
import com.smartiptv.multiplayer.playlist.xtream.XtreamUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Turns stored entries into a ready [PlayItem] (credentials resolved at the last moment). */
class PlaybackResolver(private val db: AppDatabase, private val password: (Long) -> String?) {

    class ResolveException(msg: String) : Exception(msg)

    /** Resolves `xtream://` placeholders to the real URL (password from SecureStore). */
    suspend fun realUrl(url: String): String {
        val parts = XtreamUrls.parse(url) ?: return url
        val p = db.playlists().get(parts.playlistId) ?: throw ResolveException("Playlist no longer exists.")
        val pass = password(p.id) ?: throw ResolveException("Xtream password missing. Edit the playlist to enter it.")
        return XtreamUrls.resolve(url, p.sourceUri, p.xtreamUsername, pass)
    }

    /**
     * Confirms the real stream type when the playlist did not declare it.
     * Always plays the ORIGINAL url: load balancers (Triton, Revma, Xtream) redirect
     * to short-lived tokenised URLs, so every (re)connect must follow the redirect again.
     */
    private suspend fun confirmType(url: String, declared: StreamType, headers: Map<String, String>, ua: String): Pair<StreamType, String> =
        withContext(Dispatchers.IO) {
            if (declared == StreamType.DASH || declared == StreamType.HLS) return@withContext declared to url
            val r = StreamProbe.probe(url, headers, ua)
            (if (r.type != StreamType.UNKNOWN) r.type else declared) to url
        }

    suspend fun channel(c: ChannelEntity): PlayItem {
        val url = realUrl(c.streamUrl)
        val headers = HeaderJson.decode(c.headersJson)
        val (type, finalUrl) = confirmType(url, StreamType.valueOf(c.streamType), headers, c.userAgent)
        return PlayItem(c.uid, ItemType.CHANNEL, c.name, finalUrl, type, c.userAgent, headers,
            DrmScheme.valueOf(c.drmScheme), c.licenseUrl, HeaderJson.decode(c.licenseHeadersJson), isLive = true,
            artworkUrl = c.logoUrl, subtitle = c.groupTitle)
    }

    suspend fun catchup(c: ChannelEntity, url: String, title: String): PlayItem {
        val headers = HeaderJson.decode(c.headersJson)
        val (type, finalUrl) = confirmType(url, StreamType.UNKNOWN, headers, c.userAgent)
        return PlayItem("${c.uid}#catchup", "CATCHUP", title, finalUrl, type, c.userAgent, headers,
            DrmScheme.valueOf(c.drmScheme), c.licenseUrl, HeaderJson.decode(c.licenseHeadersJson), isLive = false,
            artworkUrl = c.logoUrl, subtitle = c.name)
    }

    suspend fun movie(m: MovieEntity, resumeMs: Long): PlayItem {
        val url = realUrl(m.streamUrl)
        val headers = HeaderJson.decode(m.headersJson)
        val (type, finalUrl) = confirmType(url, StreamType.UNKNOWN, headers, m.userAgent)
        return PlayItem(m.uid, ItemType.MOVIE, m.name, finalUrl, type, m.userAgent, headers, DrmScheme.valueOf(m.drmScheme),
            m.licenseUrl, HeaderJson.decode(m.licenseHeadersJson), isLive = false, startPositionMs = resumeMs, artworkUrl = m.posterUrl,
            subtitle = listOf(m.year, m.genre).filter { it.isNotBlank() }.joinToString(" · "))
    }

    suspend fun episode(e: EpisodeEntity, seriesName: String, resumeMs: Long): PlayItem {
        val url = realUrl(e.streamUrl)
        val headers = HeaderJson.decode(e.headersJson)
        val (type, finalUrl) = confirmType(url, StreamType.UNKNOWN, headers, e.userAgent)
        return PlayItem(e.uid, ItemType.EPISODE, "$seriesName · S${e.season}E${e.episode} ${e.title}".trim(), finalUrl, type,
            e.userAgent, headers, isLive = false, startPositionMs = resumeMs, artworkUrl = e.posterUrl)
    }

    suspend fun radio(r: RadioStationEntity): PlayItem {
        val url = realUrl(r.streamUrl)
        val headers = HeaderJson.decode(r.headersJson)
        val (type, finalUrl) = confirmType(url, StreamType.UNKNOWN, headers, r.userAgent)
        return PlayItem(r.uid, ItemType.RADIO, r.name, finalUrl, type, r.userAgent, headers, isLive = true,
            artworkUrl = r.logoUrl, subtitle = r.category)
    }
}
