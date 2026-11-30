package com.smartiptv.multiplayer.playlist.parser

import com.smartiptv.multiplayer.model.CatchupInfo
import com.smartiptv.multiplayer.model.ChannelIds
import com.smartiptv.multiplayer.model.ContentKind
import com.smartiptv.multiplayer.model.DrmScheme
import com.smartiptv.multiplayer.model.StreamType
import com.smartiptv.multiplayer.model.UnifiedChannel
import java.io.BufferedReader

/**
 * Streaming M3U / M3U8 channel-list parser (also accepts plain "name,url"
 * text lists). Reads line by line, so 100k-entry lists never sit in memory.
 *
 * Understands #EXTM3U (x-tvg-url, catchup defaults), #EXTINF attributes
 * (tvg-id, tvg-name, tvg-logo, group-title, tvg-chno, catchup*, radio,
 * tvg-type), #EXTGRP, #EXTVLCOPT http-*, #EXTHTTP JSON, Kodi pipe headers
 * and #KODIPROP DRM licence declarations. Raw licence keys are rejected.
 */
class M3uParser {
    private val attrRx = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")

    fun parse(reader: BufferedReader, ctx: ParseContext, sink: ChannelSink): ParseStats {
        val stats = ParseStats()
        var defaults = emptyMap<String, String>()
        var info: String? = null
        var attrs = emptyMap<String, String>()
        var title = ""
        var group = ""
        val headers = LinkedHashMap<String, String>()
        var drm = DrmScheme.NONE
        var licenseUrl = ""
        val licenseHeaders = LinkedHashMap<String, String>()
        var rawKey = false
        var manifestType = ""
        var index = 0

        fun reset() {
            info = null; attrs = emptyMap(); title = ""; group = ""; headers.clear()
            drm = DrmScheme.NONE; licenseUrl = ""; licenseHeaders.clear(); rawKey = false; manifestType = ""
        }

        reader.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEach
            when {
                line.startsWith("#EXTM3U") -> {
                    defaults = attrRx.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    stats.epgUrl = (defaults["x-tvg-url"] ?: defaults["url-tvg"] ?: "").split(',').first().trim()
                }
                line.startsWith("#EXTINF") -> {
                    reset()
                    info = line
                    attrs = attrRx.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    title = titleOf(line)
                    group = attrs["group-title"].orEmpty().split(';').first().trim()
                    attrs["user-agent"]?.let { headers["User-Agent"] = it }
                    attrs["http-referrer"]?.let { headers["Referer"] = it }
                }
                line.startsWith("#EXTGRP:") -> group = line.substring(8).trim()
                line.startsWith("#EXTVLCOPT:") -> {
                    val opt = line.substring(11)
                    val i = opt.indexOf('=')
                    if (i > 0) {
                        val k = opt.substring(0, i).trim().lowercase()
                        if (k.startsWith("http-")) headers[ParserSupport.headerName(k)] = opt.substring(i + 1).trim()
                    }
                }
                line.startsWith("#EXTHTTP:") -> try {
                    val obj = kotlinx.serialization.json.Json.parseToJsonElement(line.substring(9))
                    if (obj is kotlinx.serialization.json.JsonObject) obj.forEach { (k, v) ->
                        headers[ParserSupport.headerName(k)] = v.toString().trim('"')
                    }
                } catch (_: Exception) { stats.warn("bad #EXTHTTP") }
                line.startsWith("#KODIPROP:") -> {
                    val prop = line.substring(10)
                    val i = prop.indexOf('=')
                    if (i > 0) {
                        val k = prop.substring(0, i).trim().lowercase()
                        val v = prop.substring(i + 1).trim()
                        when {
                            k.endsWith("license_type") -> drm = ParserSupport.drmFromName(v)
                            k.endsWith("license_key") -> {
                                if (ParserSupport.isRawKeyMaterial(v)) rawKey = true else {
                                    // url|header=value&...|R{SSM}|  (Kodi syntax)
                                    val parts = v.split('|')
                                    licenseUrl = parts[0]
                                    if (parts.size > 1) licenseHeaders.putAll(ParserSupport.pipeHeaders(parts[1]))
                                }
                            }
                            k.endsWith("manifest_type") -> manifestType = v
                            k.endsWith("stream_headers") -> headers.putAll(ParserSupport.pipeHeaders(v))
                        }
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    var url = line
                    // Plain list line: "Name, https://..." or "Name | https://..."
                    if (info == null) {
                        val m = Regex("(?i)(https?://\\S+)").find(line)
                        if (m != null && m.range.first > 0) {
                            title = line.substring(0, m.range.first).trim().trimEnd(',', '|', ';', '-').trim()
                            url = line.substring(m.range.first)
                        }
                    }
                    val pipe = url.indexOf('|')
                    if (pipe > 0) {
                        headers.putAll(ParserSupport.pipeHeaders(url.substring(pipe + 1)))
                        url = url.substring(0, pipe)
                    }
                    url = ParserSupport.resolve(ctx.baseUrl, url.trim())
                    if (rawKey) {
                        stats.rejectedRawDrmKeys++
                    } else if (!ParserSupport.validEntryUrl(url)) {
                        stats.skippedInvalid++
                    } else {
                        sink.accept(build(ctx, url, defaults, attrs, title, group, headers, drm, licenseUrl,
                            licenseHeaders, manifestType, index++))
                        stats.accepted++
                    }
                    reset()
                }
            }
        }
        return stats
    }

    private fun titleOf(extinf: String): String {
        var inQuote = false
        for (i in extinf.indices) {
            val c = extinf[i]
            if (c == '"') inQuote = !inQuote
            if (c == ',' && !inQuote) return extinf.substring(i + 1).trim()
        }
        return ""
    }

    private fun build(
        ctx: ParseContext, url: String, defaults: Map<String, String>, attrs: Map<String, String>,
        title: String, group: String, headers: Map<String, String>, drm: DrmScheme, licenseUrl: String,
        licenseHeaders: Map<String, String>, manifestType: String, index: Int,
    ): UnifiedChannel {
        val name = title.ifEmpty { attrs["tvg-name"].orEmpty() }.ifEmpty { ParserSupport.nameFromUrl(url) }
        val type = ParserSupport.guessType(url, manifestType)
        val kind = ParserSupport.classify(url, group, attrs["tvg-type"].orEmpty(),
            attrs["radio"].equals("true", true), type)
        val ep = if (kind == ContentKind.SERIES_EPISODE) ParserSupport.parseEpisode(name) else null
        val catchupType = attrs["catchup"] ?: attrs["catchup-type"] ?: defaults["catchup"] ?: defaults["catchup-type"]
        val catchup = catchupType?.takeIf { it.isNotBlank() }?.let {
            CatchupInfo(
                type = it.lowercase(),
                days = (attrs["catchup-days"] ?: attrs["timeshift"] ?: defaults["catchup-days"] ?: "0").toIntOrNull() ?: 0,
                source = attrs["catchup-source"] ?: defaults["catchup-source"] ?: "",
            )
        } ?: attrs["timeshift"]?.toIntOrNull()?.takeIf { it > 0 }?.let { CatchupInfo("shift", it) }
        val ua = headers["User-Agent"].orEmpty()
        return UnifiedChannel(
            id = ChannelIds.stableId(ctx.playlistId, url, name),
            playlistId = ctx.playlistId,
            channelName = name,
            streamUrl = url,
            logoUrl = attrs["tvg-logo"].orEmpty(),
            category = group,
            groupTitle = group.ifEmpty { "Uncategorised" },
            epgChannelId = attrs["tvg-id"].orEmpty(),
            streamType = type,
            userAgent = ua,
            authorizedHeaders = headers.filterKeys { it != "User-Agent" },
            drmScheme = drm,
            licenseUrl = licenseUrl,
            licenseHeaders = licenseHeaders.toMap(),
            catchupMetadata = catchup,
            lastUpdated = ctx.now,
            kind = kind,
            channelNumber = (attrs["tvg-chno"] ?: attrs["channel-number"] ?: attrs["ch-number"])?.trim()?.toIntOrNull()
                ?: (index + 1),
            seriesName = ep?.series.orEmpty(),
            season = ep?.season ?: 0,
            episode = ep?.episode ?: 0,
        )
    }
}
