package com.smartiptv.multiplayer.data.repo

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.core.Http
import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.db.CategoryEntity
import com.smartiptv.multiplayer.data.db.ChannelEntity
import com.smartiptv.multiplayer.data.db.EpisodeEntity
import com.smartiptv.multiplayer.data.db.MovieEntity
import com.smartiptv.multiplayer.data.db.PlaylistEntity
import com.smartiptv.multiplayer.data.db.RadioStationEntity
import com.smartiptv.multiplayer.data.db.SeriesEntity
import com.smartiptv.multiplayer.data.db.SourceType
import com.smartiptv.multiplayer.model.ChannelIds
import com.smartiptv.multiplayer.model.ContentKind
import com.smartiptv.multiplayer.model.StreamType
import com.smartiptv.multiplayer.model.UnifiedChannel
import com.smartiptv.multiplayer.playlist.parser.ChannelSink
import com.smartiptv.multiplayer.playlist.parser.FormatDetector
import com.smartiptv.multiplayer.playlist.parser.JsonPlaylistParser
import com.smartiptv.multiplayer.playlist.parser.M3uParser
import com.smartiptv.multiplayer.playlist.parser.ParseContext
import com.smartiptv.multiplayer.playlist.parser.ParseStats
import com.smartiptv.multiplayer.playlist.parser.PlaylistFormat
import com.smartiptv.multiplayer.playlist.parser.SimpleParsers
import com.smartiptv.multiplayer.playlist.xtream.XtreamApi
import com.smartiptv.multiplayer.playlist.xtream.XtreamImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream

data class ImportResult(
    val ok: Boolean,
    val message: String,
    val stats: ParseStats = ParseStats(),
    val live: Int = 0,
    val movies: Int = 0,
    val series: Int = 0,
    val radio: Int = 0,
    val crossPlaylistDuplicates: Int = 0,
)

/**
 * Downloads (streaming, to a temp file), detects the real format, parses and
 * stores a playlist. Existing rows of the playlist are replaced in one
 * transaction, so a failed refresh never leaves a half-empty playlist.
 */
class PlaylistImporter(
    private val context: Context,
    private val db: AppDatabase,
    private val credentials: (Long) -> String?,
) {
    companion object {
        const val MAX_PLAYLIST_BYTES = 200L * 1024 * 1024
        const val MAX_JSON_BYTES = 40L * 1024 * 1024
        private const val BATCH = 500
    }

    suspend fun refresh(p: PlaylistEntity): ImportResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val result = try {
            when (p.sourceType) {
                SourceType.XTREAM -> importXtream(p)
                SourceType.TEXT, SourceType.FILE -> {
                    val input = context.contentResolver.openInputStream(Uri.parse(p.sourceUri))
                        ?: throw IOException("Cannot open the selected file (permission lost?)")
                    importFile(p, writeTemp(input), "", null)
                }
                SourceType.BUILTIN -> importBuiltin(p)
                else -> importUrl(p)
            }
        } catch (e: Exception) {
            DiagLog.e("import", "playlist ${p.id} failed", e)
            ImportResult(false, friendly(e))
        }
        val status = when { !result.ok -> "ERROR"; result.stats.accepted == 0 -> "EMPTY"; else -> "OK" }
        val fresh = db.playlists().get(p.id) ?: return@withContext result
        db.playlists().update(
            fresh.copy(
                lastRefresh = System.currentTimeMillis(), lastStatus = status, lastMessage = result.message.take(300),
                channelCount = if (result.ok) result.live else fresh.channelCount,
                movieCount = if (result.ok) result.movies else fresh.movieCount,
                seriesCount = if (result.ok) result.series else fresh.seriesCount,
                radioCount = if (result.ok) result.radio else fresh.radioCount,
                epgUrl = fresh.epgUrl.ifEmpty { result.stats.epgUrl },
            )
        )
        DiagLog.i("import", "playlist ${p.id} $status in ${System.currentTimeMillis() - started}ms: ${result.stats}")
        result
    }

    private fun friendly(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "Server not found (check the URL or internet connection)."
        is java.net.SocketTimeoutException -> "The server did not respond in time."
        is javax.net.ssl.SSLException -> "Secure connection failed (certificate problem)."
        is com.smartiptv.multiplayer.playlist.xtream.XtreamAuthException -> e.message ?: "Login failed"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun writeTemp(input: InputStream): File {
        val f = File.createTempFile("playlist", ".tmp", context.cacheDir)
        input.use { src ->
            f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_PLAYLIST_BYTES) throw IOException("Playlist is larger than 200 MB")
                    out.write(buf, 0, n)
                }
            }
        }
        return f
    }

    /**
     * Built-in channel list: the GitHub copy and the copy inside the APK are compared by
     * their "version" field and the newer one is imported, so an older remote file can
     * never hide stations that this APK already ships. Offline -> bundled copy.
     */
    private suspend fun importBuiltin(p: PlaylistEntity): ImportResult {
        val bundled = writeTemp(context.assets.open("channels.json"))
        val remote = try {
            val req = Request.Builder().url(p.sourceUri).build()
            Http.client().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                writeTemp(resp.body?.byteStream() ?: throw IOException("Empty response"))
            }
        } catch (e: Exception) {
            DiagLog.w("import", "built-in remote failed (${e.javaClass.simpleName}); using bundled copy")
            null
        }
        val use = if (remote != null && dbVersion(remote) >= dbVersion(bundled)) remote else bundled
        if (use !== remote) remote?.delete() else bundled.delete()
        return importFile(p, use, p.sourceUri, "application/json")
    }

    private fun dbVersion(f: File): Int = try {
        f.inputStream().use { input ->
            val head = ByteArray(512).let { b -> String(b, 0, input.read(b).coerceAtLeast(0)) }
            Regex("\"version\"\\s*:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
        }
    } catch (_: Exception) { 0 }

    private suspend fun importUrl(p: PlaylistEntity): ImportResult {
        val req = Request.Builder().url(p.sourceUri).apply {
            if (p.userAgent.isNotBlank()) header("User-Agent", p.userAgent)
        }.build()
        Http.client().newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} from the playlist server")
            val body = resp.body ?: throw IOException("Empty response")
            val file = writeTemp(body.byteStream())
            return importFile(p, file, resp.request.url.toString(), resp.header("Content-Type"))
        }
    }

    private suspend fun importXtream(p: PlaylistEntity): ImportResult {
        val pass = credentials(p.id) ?: return ImportResult(false, "Password missing: edit the playlist and enter it again.")
        val imp = XtreamImporter(XtreamApi.create(p.sourceUri), p.xtreamUsername, pass)
        val status = imp.authenticate()
        val buffer = ArrayList<UnifiedChannel>()
        val stats = imp.import(p.id, ChannelSink { buffer += it })
        val queue = Channel<UnifiedChannel>(Channel.UNLIMITED)
        buffer.forEach { queue.trySend(it) }
        queue.close()
        buffer.clear()
        return store(p, queue, { stats }, "Xtream: $status")
    }

    private suspend fun importFile(p: PlaylistEntity, file: File, baseUrl: String, contentType: String?): ImportResult {
        try {
            val head = file.inputStream().use { s -> val b = ByteArray(8192); val n = s.read(b); if (n <= 0) "" else String(b, 0, n, Charsets.UTF_8) }
            val format = FormatDetector.detect(head, contentType)
            if (format == PlaylistFormat.UNKNOWN) return ImportResult(false, "Unrecognised playlist format.")
            if (format == PlaylistFormat.JSON && file.length() > MAX_JSON_BYTES) throw IOException("JSON playlist larger than 40 MB")
            val ctx = ParseContext(p.id, baseUrl)
            // Producer/consumer: the parser streams entries into a bounded channel
            // while the consumer inserts them in batches - memory stays flat.
            val queue = Channel<UnifiedChannel>(capacity = 1000)
            var stats = ParseStats()
            return coroutineScope {
                val producer = launch(Dispatchers.IO) {
                    try {
                        val sink = ChannelSink { c -> if (queue.trySendBlocking(c).isFailure) throw CancellationException("consumer stopped") }
                        stats = when (format) {
                            PlaylistFormat.M3U -> file.bufferedReader().use { M3uParser().parse(it, ctx, sink) }
                            PlaylistFormat.JSON -> JsonPlaylistParser().parse(file.readText(), ctx, sink)
                            PlaylistFormat.PLS -> SimpleParsers.parsePls(file.readText(), ctx, sink)
                            PlaylistFormat.XSPF -> SimpleParsers.parseXspf(file.readText(), ctx, sink)
                            PlaylistFormat.MPD -> SimpleParsers.parseMpd(file.readText(), baseUrl, ctx, sink)
                            PlaylistFormat.HLS_STREAM -> SimpleParsers.parseDirect(baseUrl, p.name, StreamType.HLS, ctx, sink)
                            else -> SimpleParsers.parseDirect(baseUrl, p.name, StreamType.UNKNOWN, ctx, sink)
                        }
                    } finally {
                        queue.close()
                    }
                }
                try {
                    store(p, queue, { stats }, format.name)
                } catch (e: Exception) {
                    queue.cancel()
                    producer.cancel()
                    throw e
                }
            }
        } finally {
            file.delete()
        }
    }

    /** Replaces the playlist's rows in a single transaction, in batches. */
    private suspend fun store(p: PlaylistEntity, items: ReceiveChannel<UnifiedChannel>, statsOf: () -> ParseStats, label: String): ImportResult {
        val stats = ParseStats()
        val otherHashes = HashSet(db.channels().hashesExcept(p.id))
        var live = 0; var movies = 0; var radio = 0; var crossDup = 0
        val seriesIds = HashMap<String, Long>()
        db.withTransaction {
            db.channels().deleteFor(p.id); db.movies().deleteFor(p.id); db.series().deleteFor(p.id)
            db.radio().deleteFor(p.id); db.categories().deleteFor(p.id)
            val seen = HashSet<String>()
            val cats = LinkedHashMap<Pair<String, String>, Int>()
            val chBuf = ArrayList<ChannelEntity>(BATCH); val mvBuf = ArrayList<MovieEntity>(BATCH)
            val rdBuf = ArrayList<RadioStationEntity>(BATCH); val epBuf = ArrayList<EpisodeEntity>(BATCH)
            suspend fun flush(force: Boolean) {
                if (force || chBuf.size >= BATCH) { db.channels().insertAll(chBuf); chBuf.clear() }
                if (force || mvBuf.size >= BATCH) { db.movies().insertAll(mvBuf); mvBuf.clear() }
                if (force || rdBuf.size >= BATCH) { db.radio().insertAll(rdBuf); rdBuf.clear() }
                if (force || epBuf.size >= BATCH) { db.episodes().insertAll(epBuf); epBuf.clear() }
            }
            var idx = 0
            for (c in items) {
                val hash = ChannelIds.urlHash(c.streamUrl)
                // Duplicate detection: the same stream URL twice in one playlist.
                if (!seen.add(c.kind.name + hash)) { stats.skippedDuplicate++; continue }
                if (hash in otherHashes) crossDup++
                val kindKey = when (c.kind) { ContentKind.LIVE -> "LIVE"; ContentKind.MOVIE -> "MOVIE"; ContentKind.SERIES_EPISODE -> "SERIES"; ContentKind.RADIO -> "RADIO" }
                val catKey = kindKey to c.groupTitle
                if (catKey !in cats) cats[catKey] = cats.size // putIfAbsent needs API 24
                val headers = HeaderJson.encode(c.authorizedHeaders)
                when (c.kind) {
                    ContentKind.LIVE -> { live++; chBuf += ChannelEntity(
                        uid = c.id, playlistId = p.id, name = c.channelName, number = c.channelNumber ?: (idx + 1),
                        streamUrl = c.streamUrl, logoUrl = c.logoUrl, category = c.category, groupTitle = c.groupTitle,
                        epgChannelId = c.epgChannelId, streamType = c.streamType.name, userAgent = c.userAgent.ifEmpty { p.userAgent },
                        headersJson = headers, drmScheme = c.drmScheme.name, licenseUrl = c.licenseUrl,
                        licenseHeadersJson = HeaderJson.encode(c.licenseHeaders), catchupType = c.catchupMetadata?.type.orEmpty(),
                        catchupDays = c.catchupMetadata?.days ?: 0, catchupSource = c.catchupMetadata?.source.orEmpty(),
                        enabled = c.enabled, lastUpdated = c.lastUpdated, urlHash = hash, sortIndex = idx) }
                    ContentKind.MOVIE -> { movies++; mvBuf += MovieEntity(
                        uid = c.id, playlistId = p.id, name = c.channelName, streamUrl = c.streamUrl, posterUrl = c.logoUrl,
                        description = c.description.takeUnless { it.startsWith("xtream_vod:") }.orEmpty(), genre = c.genre,
                        year = c.year, durationSec = c.durationSec, category = c.groupTitle, userAgent = c.userAgent.ifEmpty { p.userAgent },
                        headersJson = headers, drmScheme = c.drmScheme.name, licenseUrl = c.licenseUrl,
                        licenseHeadersJson = HeaderJson.encode(c.licenseHeaders),
                        providerId = c.description.removePrefix("xtream_vod:").toLongOrNull()?.takeIf { c.description.startsWith("xtream_vod:") } ?: 0,
                        lastUpdated = c.lastUpdated) }
                    ContentKind.RADIO -> { radio++; rdBuf += RadioStationEntity(
                        uid = c.id, playlistId = p.id, name = c.channelName, streamUrl = c.streamUrl, logoUrl = c.logoUrl,
                        category = c.groupTitle, userAgent = c.userAgent.ifEmpty { p.userAgent }, headersJson = headers, lastUpdated = c.lastUpdated) }
                    ContentKind.SERIES_EPISODE -> {
                        val sName = c.seriesName.ifEmpty { c.channelName }
                        val sid = seriesIds.getOrPut(sName) {
                            val providerId = if (c.season == 0 && c.streamUrl.contains("/series-info/")) c.streamUrl.substringAfterLast('/').toLongOrNull() ?: 0 else 0
                            db.series().insert(SeriesEntity(uid = "${p.id}:s:${sName.lowercase()}", playlistId = p.id, name = sName,
                                posterUrl = c.logoUrl, description = c.description, genre = c.genre, year = c.year,
                                category = c.groupTitle, providerId = providerId, lastUpdated = c.lastUpdated))
                        }
                        if (c.season > 0 || c.episode > 0 || !c.streamUrl.contains("/series-info/")) {
                            epBuf += EpisodeEntity(uid = c.id, seriesId = sid, season = c.season, episode = c.episode,
                                title = c.channelName, description = c.description, streamUrl = c.streamUrl,
                                durationSec = c.durationSec, posterUrl = c.logoUrl, userAgent = c.userAgent.ifEmpty { p.userAgent }, headersJson = headers)
                        }
                    }
                }
                idx++
                flush(false)
            }
            flush(true)
            val parsed = statsOf()
            stats.accepted = parsed.accepted; stats.skippedInvalid = parsed.skippedInvalid
            stats.rejectedRawDrmKeys = parsed.rejectedRawDrmKeys; stats.epgUrl = parsed.epgUrl
            stats.skippedDuplicate += parsed.skippedDuplicate
            db.categories().insertAll(cats.entries.map { (k, i) -> CategoryEntity(playlistId = p.id, kind = k.first, name = k.second, sortIndex = i) })
        }
        val parts = buildList {
            add("$label: $live live, $movies movies, ${seriesIds.size} series, $radio radio")
            if (stats.skippedDuplicate > 0) add("${stats.skippedDuplicate} duplicates skipped")
            if (stats.skippedInvalid > 0) add("${stats.skippedInvalid} invalid entries skipped")
            if (stats.rejectedRawDrmKeys > 0) add("${stats.rejectedRawDrmKeys} entries with raw DRM keys rejected")
            if (crossDup > 0) add("$crossDup also in other playlists")
        }
        return ImportResult(true, parts.joinToString(" · "), stats, live, movies, seriesIds.size, radio, crossDup)
    }
}
