package com.smartiptv.multiplayer.model

/** What kind of item a playlist entry is. Decides which module shows it. */
enum class ContentKind { LIVE, MOVIE, SERIES_EPISODE, RADIO }

/**
 * Stream container/manifest type. Values are first guessed from playlist
 * metadata or the URL, and confirmed by [com.smartiptv.multiplayer.player.StreamProbe]
 * from the real response (Content-Type + first bytes) before playback.
 */
enum class StreamType { HLS, DASH, MPEG_TS, MP4, MKV, AUDIO, UNKNOWN }

/** DRM systems the playlist can declare. FairPlay cannot play on Android. */
enum class DrmScheme { NONE, WIDEVINE, PLAYREADY, CLEARKEY, FAIRPLAY, UNKNOWN }

/** Catch-up (replay) metadata supplied by the provider. */
data class CatchupInfo(
    /** default | append | shift | flussonic | xc (Xtream timeshift) */
    val type: String,
    val days: Int = 0,
    /** Template with placeholders such as {utc}, {start}, {duration}. */
    val source: String = "",
)

/**
 * The single model every parser returns (spec §4). Persisted as one of the
 * Room entities depending on [kind].
 */
data class UnifiedChannel(
    val id: String,
    val playlistId: Long,
    val channelName: String,
    val streamUrl: String,
    val logoUrl: String = "",
    val category: String = "",
    val groupTitle: String = "",
    val epgChannelId: String = "",
    val streamType: StreamType = StreamType.UNKNOWN,
    val userAgent: String = "",
    /** Headers declared by the playlist (Referer, Origin, Cookie, ...). */
    val authorizedHeaders: Map<String, String> = emptyMap(),
    val drmScheme: DrmScheme = DrmScheme.NONE,
    /** Provider licence server. Raw keys are never accepted (see parsers). */
    val licenseUrl: String = "",
    val licenseHeaders: Map<String, String> = emptyMap(),
    val catchupMetadata: CatchupInfo? = null,
    val enabled: Boolean = true,
    val lastUpdated: Long = System.currentTimeMillis(),
    val kind: ContentKind = ContentKind.LIVE,
    val channelNumber: Int? = null,
    // VOD metadata (movies / series episodes)
    val seriesName: String = "",
    val season: Int = 0,
    val episode: Int = 0,
    val description: String = "",
    val year: String = "",
    val durationSec: Long = 0,
    val genre: String = "",
)

object ChannelIds {
    /** Stable id from playlist + URL so favourites survive a refresh. */
    fun stableId(playlistId: Long, url: String, name: String = ""): String =
        "$playlistId:" + fnv1a64(url.trim() + "\u0000" + name.trim()).toString(36)

    fun urlHash(url: String): String = fnv1a64(normalizeUrl(url)).toString(36)

    /** Normalises a URL for duplicate detection (case of scheme/host, trailing slash). */
    fun normalizeUrl(url: String): String {
        val u = url.trim()
        val i = u.indexOf("://")
        if (i < 0) return u
        val rest = u.substring(i + 3)
        val slash = rest.indexOf('/')
        val host = if (slash < 0) rest else rest.substring(0, slash)
        val path = if (slash < 0) "" else rest.substring(slash)
        return u.substring(0, i).lowercase() + "://" + host.lowercase() + path.trimEnd('/')
    }

    private fun fnv1a64(s: String): Long {
        var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (c in s) {
            h = h xor c.code.toLong()
            h *= 0x100000001b3L
        }
        return h and Long.MAX_VALUE
    }
}
