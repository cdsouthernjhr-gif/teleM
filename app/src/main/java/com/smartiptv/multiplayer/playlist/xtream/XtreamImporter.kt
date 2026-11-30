package com.smartiptv.multiplayer.playlist.xtream

import com.smartiptv.multiplayer.model.CatchupInfo
import com.smartiptv.multiplayer.model.ChannelIds
import com.smartiptv.multiplayer.model.ContentKind
import com.smartiptv.multiplayer.model.StreamType
import com.smartiptv.multiplayer.model.UnifiedChannel
import com.smartiptv.multiplayer.playlist.parser.ChannelSink
import com.smartiptv.multiplayer.playlist.parser.ParseStats
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class XtreamAuthException(msg: String) : Exception(msg)

/** Imports live TV, movies and series (headers only; episodes load on demand). */
class XtreamImporter(private val api: XtreamApi, private val user: String, private val pass: String) {

    private fun base() = mapOf("username" to user, "password" to pass)

    /** Validates the account; returns a short status line (expiry etc.). */
    suspend fun authenticate(): String {
        val r = api.call(base()) as? JsonObject ?: throw XtreamAuthException("Unexpected server response")
        val info = r["user_info"] as? JsonObject ?: throw XtreamAuthException("Login failed")
        if (info.s("auth") != "1") throw XtreamAuthException("Login failed (wrong username or password)")
        val status = info.s("status").orEmpty()
        if (status.isNotEmpty() && !status.equals("Active", true)) throw XtreamAuthException("Account status: $status")
        val exp = info.s("exp_date")?.toLongOrNull()?.let {
            java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(it * 1000))
        }
        return "Active" + (exp?.let { ", expires $it" } ?: "")
    }

    private suspend fun categories(action: String): Map<String, String> =
        (api.call(base() + ("action" to action)) as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .associate { (it.s("category_id") ?: "") to (it.s("category_name") ?: "") }

    suspend fun import(playlistId: Long, sink: ChannelSink, now: Long = System.currentTimeMillis()): ParseStats {
        val stats = ParseStats()
        // Live
        val liveCats = categories("get_live_categories")
        var n = 0
        (api.call(base() + ("action" to "get_live_streams")) as? JsonArray).orEmpty().forEach { e ->
            val o = e as? JsonObject ?: return@forEach
            val id = o.s("stream_id") ?: return@forEach
            val name = o.s("name").orEmpty()
            val group = liveCats[o.s("category_id")].orEmpty()
            val url = XtreamUrls.placeholder(playlistId, "live", id, "ts")
            val archive = o.s("tv_archive") == "1"
            sink.accept(UnifiedChannel(
                id = ChannelIds.stableId(playlistId, url, name), playlistId = playlistId, channelName = name, streamUrl = url,
                logoUrl = o.s("stream_icon").orEmpty(), category = group, groupTitle = group.ifEmpty { "Live" },
                epgChannelId = o.s("epg_channel_id").orEmpty(), streamType = StreamType.MPEG_TS, lastUpdated = now,
                kind = if (o.s("stream_type") == "radio_streams") ContentKind.RADIO else ContentKind.LIVE,
                channelNumber = o.s("num")?.toIntOrNull() ?: ++n,
                catchupMetadata = if (archive) CatchupInfo("xc", o.s("tv_archive_duration")?.toIntOrNull() ?: 0, id) else null,
            ))
            stats.accepted++
        }
        // Movies
        val vodCats = categories("get_vod_categories")
        (api.call(base() + ("action" to "get_vod_streams")) as? JsonArray).orEmpty().forEach { e ->
            val o = e as? JsonObject ?: return@forEach
            val id = o.s("stream_id") ?: return@forEach
            val name = o.s("name").orEmpty()
            val ext = o.s("container_extension") ?: "mp4"
            val url = XtreamUrls.placeholder(playlistId, "movie", id, ext)
            sink.accept(UnifiedChannel(
                id = ChannelIds.stableId(playlistId, url, name), playlistId = playlistId, channelName = name, streamUrl = url,
                logoUrl = o.s("stream_icon").orEmpty(), category = vodCats[o.s("category_id")].orEmpty(),
                groupTitle = vodCats[o.s("category_id")].orEmpty().ifEmpty { "Movies" },
                streamType = if (ext == "mkv") StreamType.MKV else StreamType.MP4, lastUpdated = now, kind = ContentKind.MOVIE,
                year = o.s("year").orEmpty(), genre = o.s("genre").orEmpty(),
                description = "xtream_vod:$id",
            ))
            stats.accepted++
        }
        // Series (episodes are fetched when the user opens a series)
        val seriesCats = categories("get_series_categories")
        (api.call(base() + ("action" to "get_series")) as? JsonArray).orEmpty().forEach { e ->
            val o = e as? JsonObject ?: return@forEach
            val id = o.s("series_id") ?: return@forEach
            val name = o.s("name").orEmpty()
            sink.accept(UnifiedChannel(
                id = "$playlistId:series:$id", playlistId = playlistId, channelName = name,
                streamUrl = "xtream://$playlistId/series-info/$id", logoUrl = o.s("cover").orEmpty(),
                category = seriesCats[o.s("category_id")].orEmpty(),
                groupTitle = seriesCats[o.s("category_id")].orEmpty().ifEmpty { "Series" },
                kind = ContentKind.SERIES_EPISODE, seriesName = name, season = 0, episode = 0,
                description = o.s("plot").orEmpty(), year = o.s("releaseDate").orEmpty().take(4),
                genre = o.s("genre").orEmpty(), lastUpdated = now,
            ))
            stats.accepted++
        }
        return stats
    }

    data class EpisodeInfo(val id: String, val season: Int, val episode: Int, val title: String, val ext: String,
                           val plot: String, val durationSec: Long, val image: String)

    suspend fun seriesEpisodes(seriesId: String): List<EpisodeInfo> {
        val r = api.call(base() + ("action" to "get_series_info") + ("series_id" to seriesId)) as? JsonObject ?: return emptyList()
        val eps = r["episodes"] as? JsonObject ?: return emptyList()
        return eps.flatMap { (season, list) ->
            (list as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { ep ->
                val info = ep["info"] as? JsonObject
                EpisodeInfo(
                    ep.s("id").orEmpty(), season.toIntOrNull() ?: 0, ep.s("episode_num")?.toIntOrNull() ?: 0,
                    ep.s("title").orEmpty(), ep.s("container_extension") ?: "mp4", info?.s("plot").orEmpty(),
                    info?.s("duration_secs")?.toLongOrNull() ?: 0, info?.s("movie_image").orEmpty(),
                )
            }
        }.sortedWith(compareBy({ it.season }, { it.episode }))
    }

    /** Movie description/duration fetched lazily (get_vod_info). */
    suspend fun vodInfo(vodId: String): Pair<String, Long> {
        val r = api.call(base() + ("action" to "get_vod_info") + ("vod_id" to vodId)) as? JsonObject ?: return "" to 0L
        val info = r["info"] as? JsonObject
        return info?.s("plot").orEmpty() to (info?.s("duration_secs")?.toLongOrNull() ?: 0L)
    }

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    private fun JsonElement?.orEmpty(): List<JsonElement> = (this as? JsonArray) ?: emptyList()
}
