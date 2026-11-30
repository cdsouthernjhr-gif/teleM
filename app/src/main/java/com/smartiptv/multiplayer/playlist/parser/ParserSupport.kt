package com.smartiptv.multiplayer.playlist.parser

import com.smartiptv.multiplayer.core.UrlSafety
import com.smartiptv.multiplayer.model.ContentKind
import com.smartiptv.multiplayer.model.DrmScheme
import com.smartiptv.multiplayer.model.StreamType
import com.smartiptv.multiplayer.model.UnifiedChannel

enum class PlaylistFormat { M3U, JSON, MPD, PLS, XSPF, HLS_STREAM, DIRECT_MEDIA, UNKNOWN }

data class ParseContext(
    val playlistId: Long,
    /** URL the playlist came from, used to resolve relative entry URLs. */
    val baseUrl: String = "",
    val now: Long = System.currentTimeMillis(),
)

/** Counters reported to the user after an import (spec: graceful errors). */
class ParseStats {
    var accepted = 0
    var skippedInvalid = 0
    var skippedDuplicate = 0
    /** Entries that only carried raw DRM keys (never accepted). */
    var rejectedRawDrmKeys = 0
    var epgUrl: String = ""
    val warnings = mutableListOf<String>()

    fun warn(w: String) { if (warnings.size < 50) warnings += w }
    override fun toString() =
        "accepted=$accepted invalid=$skippedInvalid duplicate=$skippedDuplicate rawDrmKeys=$rejectedRawDrmKeys"
}

/** A parser streams entries into [sink] so huge playlists never sit in memory. */
fun interface ChannelSink { fun accept(c: UnifiedChannel) }

object ParserSupport {
    private val episodeRx = Regex("(?i)^(.*?)[\\s._-]*S(\\d{1,2})[\\s._-]*E(\\d{1,3})\\b")

    /** Guess from URL only; the real type is confirmed by StreamProbe. */
    fun guessType(url: String, hint: String = ""): StreamType {
        when (hint.lowercase()) {
            "hls", "m3u8", "application/x-mpegurl" -> return StreamType.HLS
            "dash", "mpd", "application/dash+xml" -> return StreamType.DASH
            "ts", "mpegts" -> return StreamType.MPEG_TS
            "mp4" -> return StreamType.MP4
            "mkv" -> return StreamType.MKV
            "audio", "mp3", "aac" -> return StreamType.AUDIO
        }
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") -> StreamType.HLS
            path.endsWith(".mpd") -> StreamType.DASH
            path.endsWith(".ts") -> StreamType.MPEG_TS
            path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov") -> StreamType.MP4
            path.endsWith(".mkv") -> StreamType.MKV
            path.endsWith(".mp3") || path.endsWith(".aac") || path.endsWith(".m4a") ||
                path.endsWith(".ogg") || path.endsWith(".opus") || path.endsWith(".flac") -> StreamType.AUDIO
            else -> StreamType.UNKNOWN
        }
    }

    fun drmFromName(s: String): DrmScheme {
        val v = s.lowercase()
        return when {
            v.contains("widevine") || v.contains("edef8ba9") -> DrmScheme.WIDEVINE
            v.contains("playready") || v.contains("9a04f079") -> DrmScheme.PLAYREADY
            v.contains("clearkey") || v.contains("e2719d58") || v.contains("1077efec") -> DrmScheme.CLEARKEY
            v.contains("fairplay") || v.contains("streamingkeydelivery") -> DrmScheme.FAIRPLAY
            v.isBlank() -> DrmScheme.NONE
            else -> DrmScheme.UNKNOWN
        }
    }

    /**
     * True when a "licence key" is actually raw key material
     * (kid:key hex pairs or an inline JSON key set) instead of a licence URL.
     * Raw keys are never accepted (spec §7D).
     */
    fun isRawKeyMaterial(v: String): Boolean {
        val t = v.trim()
        if (t.isEmpty()) return false
        if (t.startsWith("{") || t.startsWith("[")) return true
        if (Regex("(?i)^[0-9a-f]{32}:[0-9a-f]{32}([,;][0-9a-f]{32}:[0-9a-f]{32})*$").matches(t)) return true
        if (!t.contains("://")) return true
        return false
    }

    fun classify(url: String, group: String, type: String, radioAttr: Boolean, mediaType: StreamType): ContentKind {
        val t = type.lowercase()
        when (t) {
            "movie", "movies", "vod" -> return ContentKind.MOVIE
            "series", "episode" -> return ContentKind.SERIES_EPISODE
            "radio" -> return ContentKind.RADIO
            "live", "tv" -> return ContentKind.LIVE
        }
        if (radioAttr || mediaType == StreamType.AUDIO) return ContentKind.RADIO
        val path = url.lowercase()
        if (path.contains("/movie/")) return ContentKind.MOVIE
        if (path.contains("/series/")) return ContentKind.SERIES_EPISODE
        val g = group.lowercase()
        if (g.contains("radio")) return ContentKind.RADIO
        return ContentKind.LIVE
    }

    data class Episode(val series: String, val season: Int, val episode: Int)

    fun parseEpisode(name: String): Episode? {
        val m = episodeRx.find(name) ?: return null
        val series = m.groupValues[1].trim().trimEnd('-', ':', '|').trim()
        return Episode(series.ifEmpty { name }, m.groupValues[2].toInt(), m.groupValues[3].toInt())
    }

    fun headerName(k: String): String = when (k.lowercase().replace('_', '-').removePrefix("http-")) {
        "referer", "referrer" -> "Referer"
        "user-agent", "useragent" -> "User-Agent"
        "origin" -> "Origin"
        "cookie" -> "Cookie"
        else -> k
    }

    /** "Referer=a&User-Agent=b" (Kodi pipe suffix). */
    fun pipeHeaders(s: String): Map<String, String> = s.split('&').mapNotNull { part ->
        val i = part.indexOf('=')
        if (i <= 0) null else headerName(part.substring(0, i).trim()) to
            java.net.URLDecoder.decode(part.substring(i + 1).trim(), "UTF-8")
    }.toMap()

    fun resolve(base: String, url: String): String {
        if (base.isEmpty() || url.contains("://")) return url
        return try { java.net.URI(base).resolve(url).toString() } catch (_: Exception) { url }
    }

    fun nameFromUrl(url: String): String {
        val path = url.substringBefore('?').trimEnd('/')
        val last = path.substringAfterLast('/')
            .replace(Regex("(?i)\\.(m3u8?|mpd|mp4|ts|mkv|mp3|aac)$"), "")
        return if (last.isEmpty() || last in setOf("index", "playlist", "master", "manifest", "stream"))
            path.substringBeforeLast('/').substringAfterLast('/').ifEmpty { url } else last
    }

    fun validEntryUrl(url: String) = UrlSafety.isValid(url)
}
