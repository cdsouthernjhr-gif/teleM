package com.smartiptv.multiplayer.playlist.parser

import com.smartiptv.multiplayer.model.CatchupInfo
import com.smartiptv.multiplayer.model.ChannelIds
import com.smartiptv.multiplayer.model.ContentKind
import com.smartiptv.multiplayer.model.DrmScheme
import com.smartiptv.multiplayer.model.UnifiedChannel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * JSON playlist parser. Accepted shapes:
 *  - `[ {name,url,...}, ... ]`
 *  - `{ "channels" | "items" | "streams" | "stations": [ ... ] }`
 *  - the MY ASEAN TV `channels.json` layout `{ "countries":[{name,channels:[...],radio:[...]}] }`
 *
 * Per-item keys: name|title, url|stream_url|link|src, logo|tvg-logo|icon,
 * group|category|group-title, epg_id|tvg-id, type (live|movie|series|radio),
 * user_agent, referer, headers{}, drm{scheme,license_url,headers},
 * catchup{type,days,source}, series/season/episode, description, year,
 * duration, genre. Raw DRM key sets are rejected.
 */
class JsonPlaylistParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String, ctx: ParseContext, sink: ChannelSink): ParseStats {
        val stats = ParseStats()
        val root = try { json.parseToJsonElement(text) } catch (e: Exception) {
            stats.warn("invalid JSON: ${e.message?.take(80)}")
            stats.skippedInvalid++
            return stats
        }
        var index = 0
        fun item(o: JsonElement, groupFallback: String) {
            if (o !is JsonObject) { stats.skippedInvalid++; return }
            val r = toChannel(o, ctx, groupFallback, index)
            when {
                r == RAW_KEY -> stats.rejectedRawDrmKeys++
                r == null -> stats.skippedInvalid++
                else -> { sink.accept(r); stats.accepted++; index++ }
            }
        }
        when (root) {
            is JsonArray -> root.forEach { item(it, "") }
            is JsonObject -> {
                root.str("epg_url", "epgUrl", "x-tvg-url")?.let { stats.epgUrl = it }
                val list = listOf("channels", "items", "streams", "stations", "playlist").firstNotNullOfOrNull { root[it] as? JsonArray }
                val countries = root["countries"] as? JsonArray
                when {
                    countries != null -> countries.forEach { g ->
                        if (g !is JsonObject) return@forEach
                        val gname = g.str("name", "code").orEmpty()
                        (g["channels"] as? JsonArray)?.forEach { c ->
                            // channels.json entries without a stream are platform links only.
                            if (c is JsonObject && c.str("stream_url", "url").isNullOrBlank()) return@forEach
                            item(c, gname)
                        }
                        // Built-in radio stations (type "radio") live beside the TV list.
                        (g["radio"] as? JsonArray)?.forEach { r ->
                            if (r is JsonObject && r.str("stream_url", "url").isNullOrBlank()) return@forEach
                            item(r, "Radio $gname")
                        }
                    }
                    list != null -> list.forEach { item(it, "") }
                    root.str("url", "stream_url") != null -> item(root, "")
                    else -> stats.warn("no channel list found")
                }
            }
            else -> stats.skippedInvalid++
        }
        return stats
    }

    private fun toChannel(o: JsonObject, ctx: ParseContext, groupFallback: String, index: Int): UnifiedChannel? {
        val url = ParserSupport.resolve(ctx.baseUrl, o.str("url", "stream_url", "link", "src", "stream").orEmpty().trim())
        if (!ParserSupport.validEntryUrl(url)) return null
        val name = o.str("name", "title", "channel", "tvg-name").orEmpty().ifBlank { ParserSupport.nameFromUrl(url) }
        val headers = LinkedHashMap<String, String>()
        (o["headers"] as? JsonObject)?.forEach { (k, v) -> v.prim()?.let { headers[ParserSupport.headerName(k)] = it } }
        o.str("referer", "referrer")?.let { headers["Referer"] = it }
        o.str("origin")?.let { headers["Origin"] = it }
        val ua = o.str("user_agent", "userAgent", "user-agent") ?: headers.remove("User-Agent").orEmpty()
        var drm = DrmScheme.NONE
        var licenseUrl = ""
        val licenseHeaders = LinkedHashMap<String, String>()
        val drmObj = o["drm"] as? JsonObject
        if (drmObj != null) {
            drm = ParserSupport.drmFromName(drmObj.str("scheme", "type", "system").orEmpty())
            val lic = drmObj.str("license_url", "licenseUrl", "license_server", "la_url").orEmpty()
            if (drmObj["keys"] != null || drmObj["clearkeys"] != null || (lic.isNotEmpty() && ParserSupport.isRawKeyMaterial(lic))) {
                return RAW_KEY
            }
            licenseUrl = lic
            (drmObj["headers"] as? JsonObject)?.forEach { (k, v) -> v.prim()?.let { licenseHeaders[k] = it } }
        }
        if (o["clearkey"] != null || o["license_key"]?.prim()?.let { ParserSupport.isRawKeyMaterial(it) } == true) return RAW_KEY
        val group = o.str("group", "group-title", "group_title", "category_name").orEmpty()
        val category = o.str("category").orEmpty()
        val type = ParserSupport.guessType(url, o.str("stream_type", "format").orEmpty())
        val kind = ParserSupport.classify(url, group, o.str("type", "kind").orEmpty(), o["radio"]?.prim() == "true", type)
        val catchup = (o["catchup"] as? JsonObject)?.let {
            CatchupInfo(it.str("type").orEmpty().ifEmpty { "default" }, it.str("days")?.toIntOrNull() ?: 0, it.str("source").orEmpty())
        }
        val ep = if (kind == ContentKind.SERIES_EPISODE) ParserSupport.parseEpisode(name) else null
        val displayGroup = group.ifEmpty { groupFallback }.ifEmpty { category }.ifEmpty { "Uncategorised" }
        return UnifiedChannel(
            id = ChannelIds.stableId(ctx.playlistId, url, name),
            playlistId = ctx.playlistId,
            channelName = name,
            streamUrl = url,
            logoUrl = o.str("logo", "tvg-logo", "icon", "poster", "image").orEmpty().let {
                if (it.isNotEmpty() && !it.contains("://")) ParserSupport.resolve(ctx.baseUrl, it) else it
            },
            category = category.ifEmpty { group },
            groupTitle = displayGroup,
            epgChannelId = o.str("epg_id", "tvg-id", "epgId", "tvg_id").orEmpty(),
            streamType = type,
            userAgent = ua,
            authorizedHeaders = headers,
            drmScheme = drm,
            licenseUrl = licenseUrl,
            licenseHeaders = licenseHeaders,
            catchupMetadata = catchup,
            enabled = o["enabled"]?.prim() != "false",
            lastUpdated = ctx.now,
            kind = kind,
            channelNumber = o.str("number", "chno", "channel_number")?.toIntOrNull() ?: (index + 1),
            seriesName = o.str("series", "series_name").orEmpty().ifEmpty { ep?.series.orEmpty() },
            season = o.str("season")?.toIntOrNull() ?: ep?.season ?: 0,
            episode = o.str("episode")?.toIntOrNull() ?: ep?.episode ?: 0,
            description = o.str("description", "plot", "desc").orEmpty(),
            year = o.str("year", "release_year").orEmpty(),
            durationSec = o.str("duration", "duration_secs")?.toLongOrNull() ?: 0,
            genre = o.str("genre").orEmpty(),
        )
    }

    private fun JsonElement.prim(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.str(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k -> this[k]?.prim()?.takeIf { it.isNotBlank() } }

    companion object {
        /** Sentinel for an entry rejected because it only carried raw keys. */
        private val RAW_KEY = UnifiedChannel(id = "", playlistId = -1, channelName = "", streamUrl = "")
    }
}
