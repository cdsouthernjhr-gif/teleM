package com.smartiptv.multiplayer.playlist.parser

/**
 * Detects the real format from the first bytes and the Content-Type.
 * A URL ending in .m3u8 may be either a channel *list* (M3U) or a single
 * HLS *stream* - the tags decide, not the extension (spec §4).
 */
object FormatDetector {
    fun detect(head: String, contentType: String? = null): PlaylistFormat {
        val t = head.removePrefix("\uFEFF").trimStart()
        val ct = contentType?.lowercase().orEmpty()
        if (t.startsWith("#EXTM3U") || t.startsWith("#EXTINF")) {
            val isHlsStream = t.contains("#EXT-X-STREAM-INF") || t.contains("#EXT-X-TARGETDURATION") ||
                t.contains("#EXT-X-MEDIA-SEQUENCE") || t.contains("#EXT-X-INDEPENDENT-SEGMENTS")
            return if (isHlsStream && !t.contains("#EXTINF:-1")) PlaylistFormat.HLS_STREAM else PlaylistFormat.M3U
        }
        if (t.startsWith("<?xml") || t.startsWith("<")) {
            return when {
                t.contains("<MPD") -> PlaylistFormat.MPD
                t.contains("<playlist") && t.contains("trackList", ignoreCase = true) -> PlaylistFormat.XSPF
                t.contains("<tv") && t.contains("programme") -> PlaylistFormat.UNKNOWN // XMLTV, not a playlist
                else -> PlaylistFormat.UNKNOWN
            }
        }
        if (t.lowercase().startsWith("[playlist]")) return PlaylistFormat.PLS
        if (t.startsWith("{") || t.startsWith("[")) return PlaylistFormat.JSON
        if (ct.contains("dash+xml")) return PlaylistFormat.MPD
        if (ct.startsWith("video/") || ct.startsWith("audio/") || ct.contains("octet-stream") ||
            ct.contains("mp2t")) return PlaylistFormat.DIRECT_MEDIA
        if (t.isNotEmpty() && t[0] == 'G' && head.length > 188 && head[188] == 'G') return PlaylistFormat.DIRECT_MEDIA // MPEG-TS sync
        if (Regex("(?i)^(\\S+\\s*[,|]\\s*)?https?://").containsMatchIn(t)) return PlaylistFormat.M3U // plain URL list
        return PlaylistFormat.UNKNOWN
    }
}
