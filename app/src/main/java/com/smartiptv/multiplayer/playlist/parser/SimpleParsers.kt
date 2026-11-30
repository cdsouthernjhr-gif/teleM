package com.smartiptv.multiplayer.playlist.parser

import com.smartiptv.multiplayer.drm.DrmInspector
import com.smartiptv.multiplayer.model.ChannelIds
import com.smartiptv.multiplayer.model.StreamType
import com.smartiptv.multiplayer.model.UnifiedChannel

/** PLS, XSPF, MPD-as-playlist and direct stream URL parsers. */
object SimpleParsers {

    fun parsePls(text: String, ctx: ParseContext, sink: ChannelSink): ParseStats {
        val stats = ParseStats()
        val files = sortedMapOf<Int, String>()
        val titles = HashMap<Int, String>()
        val rx = Regex("(?i)^(File|Title)(\\d+)\\s*=\\s*(.*)$")
        text.lineSequence().forEach { l ->
            val m = rx.find(l.trim()) ?: return@forEach
            val n = m.groupValues[2].toInt()
            if (m.groupValues[1].equals("file", true)) files[n] = m.groupValues[3].trim() else titles[n] = m.groupValues[3].trim()
        }
        files.forEach { (n, url) -> emit(url, titles[n].orEmpty(), ctx, stats, sink, StreamType.UNKNOWN, n) }
        return stats
    }

    fun parseXspf(text: String, ctx: ParseContext, sink: ChannelSink): ParseStats {
        val stats = ParseStats()
        Regex("(?is)<track>(.*?)</track>").findAll(text).forEachIndexed { i, m ->
            val b = m.groupValues[1]
            emit(tag(b, "location"), tag(b, "title"), ctx, stats, sink, StreamType.UNKNOWN, i, logo = tag(b, "image"),
                group = tag(b, "album"))
        }
        return stats
    }

    /** An MPD URL imported as a playlist becomes one DASH entry (+ DRM metadata). */
    fun parseMpd(text: String, sourceUrl: String, ctx: ParseContext, sink: ChannelSink): ParseStats {
        val stats = ParseStats()
        val info = DrmInspector.inspectDash(text)
        val title = tag(text, "Title").ifEmpty { ParserSupport.nameFromUrl(sourceUrl) }
        if (!ParserSupport.validEntryUrl(sourceUrl)) { stats.skippedInvalid++; return stats }
        sink.accept(
            UnifiedChannel(
                id = ChannelIds.stableId(ctx.playlistId, sourceUrl, title), playlistId = ctx.playlistId,
                channelName = title, streamUrl = sourceUrl, groupTitle = "DASH", streamType = StreamType.DASH,
                drmScheme = info.schemes.firstOrNull() ?: com.smartiptv.multiplayer.model.DrmScheme.NONE,
                licenseUrl = info.licenseUrl, lastUpdated = ctx.now, channelNumber = 1,
            )
        )
        stats.accepted++
        return stats
    }

    /** A single stream URL (HLS stream, TS, MP4, audio...). */
    fun parseDirect(url: String, name: String, type: StreamType, ctx: ParseContext, sink: ChannelSink): ParseStats {
        val stats = ParseStats()
        emit(url, name, ctx, stats, sink, type, 0)
        return stats
    }

    private fun emit(
        url0: String, title: String, ctx: ParseContext, stats: ParseStats, sink: ChannelSink,
        type: StreamType, index: Int, logo: String = "", group: String = "",
    ) {
        val url = ParserSupport.resolve(ctx.baseUrl, url0.trim())
        if (!ParserSupport.validEntryUrl(url)) { stats.skippedInvalid++; return }
        val name = title.ifBlank { ParserSupport.nameFromUrl(url) }
        val t = if (type == StreamType.UNKNOWN) ParserSupport.guessType(url) else type
        val kind = ParserSupport.classify(url, group, "", false, t)
        sink.accept(
            UnifiedChannel(
                id = ChannelIds.stableId(ctx.playlistId, url, name), playlistId = ctx.playlistId, channelName = name,
                streamUrl = url, logoUrl = logo, groupTitle = group.ifEmpty { "Uncategorised" }, category = group,
                streamType = t, lastUpdated = ctx.now, kind = kind, channelNumber = index + 1,
            )
        )
        stats.accepted++
    }

    private fun tag(block: String, t: String): String =
        Regex("(?is)<$t[^>]*>(.*?)</$t>").find(block)?.groupValues?.get(1)?.let(::unescape)?.trim().orEmpty()

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")
}
