package com.smartiptv.multiplayer.epg

import android.content.Context
import android.net.Uri
import android.util.Xml
import androidx.room.withTransaction
import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.core.Http
import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.db.EpgChannelEntity
import com.smartiptv.multiplayer.data.db.EpgProgramEntity
import com.smartiptv.multiplayer.data.db.PlaylistEntity
import com.smartiptv.multiplayer.data.db.SourceType
import com.smartiptv.multiplayer.playlist.xtream.XtreamApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** EPG import, caching in Room, channel mapping and queries (spec §9). */
class EpgRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val password: (Long) -> String?,
) {
    data class Result(val ok: Boolean, val message: String, val channels: Int = 0, val programmes: Int = 0, val mapped: Int = 0)

    private fun epgUrlFor(p: PlaylistEntity): String? = when {
        p.epgUrl.startsWith("xtream-epg") && p.sourceType == SourceType.XTREAM -> password(p.id)?.let { pass ->
            val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8") }
            "${XtreamApi.normalizeServer(p.sourceUri)}/xmltv.php?username=${enc(p.xtreamUsername)}&password=${enc(pass)}"
        }
        p.epgUrl.isNotBlank() -> p.epgUrl
        else -> null
    }

    private fun open(url: String): InputStream {
        if (url.startsWith("content://") || url.startsWith("file://")) {
            return context.contentResolver.openInputStream(Uri.parse(url)) ?: throw IOException("Cannot open EPG file")
        }
        val resp = Http.client().newCall(Request.Builder().url(url).build()).execute()
        if (!resp.isSuccessful) { resp.close(); throw IOException("HTTP ${resp.code} from EPG server") }
        return resp.body!!.byteStream()
    }

    /** Wraps gzip transparently (.xml.gz is common for XMLTV). */
    private fun maybeGunzip(input: InputStream): InputStream {
        val b = BufferedInputStream(input, 64 * 1024)
        b.mark(2)
        val m1 = b.read(); val m2 = b.read()
        b.reset()
        return if (m1 == 0x1f && m2 == 0x8b) GZIPInputStream(b, 64 * 1024) else b
    }

    suspend fun refresh(p: PlaylistEntity, pastDays: Int = 7, futureDays: Int = 7): Result = withContext(Dispatchers.IO) {
        val url = epgUrlFor(p) ?: return@withContext Result(false, "No EPG source set for this playlist.")
        val now = System.currentTimeMillis()
        val window = (now - pastDays * 86_400_000L)..(now + futureDays * 86_400_000L)
        try {
            // Parser runs on an IO coroutine and streams into a bounded channel;
            // the consumer inserts batches inside one transaction (no deadlock,
            // no whole-file buffering).
            val queue = Channel<Any>(capacity = 2000)
            var counts = 0 to 0
            coroutineScope {
                val producer = launch(Dispatchers.IO) {
                    try {
                        val sink = object : EpgSink {
                            override fun channel(c: EpgChannel) { if (queue.trySendBlocking(c).isFailure) throw CancellationException() }
                            override fun programme(p: EpgProgramme) { if (queue.trySendBlocking(p).isFailure) throw CancellationException() }
                        }
                        open(url).use { raw ->
                            val reader = maybeGunzip(raw).bufferedReader()
                            reader.mark(4096)
                            val head = CharArray(512).let { val n = reader.read(it); if (n > 0) String(it, 0, n) else "" }
                            reader.reset()
                            counts = if (head.trimStart().startsWith("{")) JsonEpgParser.parse(reader.readText(), window, sink)
                            else XmltvParser { Xml.newPullParser() }.parse(reader, window, sink)
                        }
                    } finally { queue.close() }
                }
                try {
                    db.withTransaction {
                        db.epg().deletePrograms(p.id); db.epg().deleteChannels(p.id)
                        val chBuf = ArrayList<EpgChannelEntity>(); val prBuf = ArrayList<EpgProgramEntity>(1000)
                        for (item in queue) {
                            when (item) {
                                is EpgChannel -> chBuf += EpgChannelEntity(playlistId = p.id, xmltvId = item.id,
                                    displayName = item.names.firstOrNull().orEmpty(),
                                    normalizedName = EpgNames.normalize(item.names.firstOrNull() ?: item.id), iconUrl = item.icon)
                                is EpgProgramme -> {
                                    prBuf += EpgProgramEntity(playlistId = p.id, xmltvId = item.channelId, startMs = item.start,
                                        stopMs = item.stop, title = item.title.take(300), description = item.description.take(2000),
                                        category = item.category.take(100))
                                    if (prBuf.size >= 1000) { db.epg().insertPrograms(prBuf); prBuf.clear() }
                                }
                            }
                        }
                        db.epg().insertChannels(chBuf)
                        if (prBuf.isNotEmpty()) db.epg().insertPrograms(prBuf)
                    }
                } catch (e: Exception) { queue.cancel(); producer.cancel(); throw e }
                producer.join()
            }
            val mapped = mapChannels(p.id)
            val msg = "EPG: ${counts.first} channels, ${counts.second} programmes, $mapped channels mapped"
            DiagLog.i("epg", "playlist ${p.id} $msg")
            Result(true, msg, counts.first, counts.second, mapped)
        } catch (e: Exception) {
            DiagLog.e("epg", "playlist ${p.id} EPG failed", e)
            Result(false, e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Channel-to-EPG matching: keeps exact tvg-id matches, otherwise matches
     * by normalised display name. Returns number of channels with EPG.
     */
    suspend fun mapChannels(playlistId: Long): Int {
        val epgChannels = db.epg().channels(playlistId)
        if (epgChannels.isEmpty()) return 0
        val ids = epgChannels.map { it.xmltvId }.toHashSet()
        val byName = epgChannels.groupBy { it.normalizedName }.mapValues { it.value.first().xmltvId }
        var mapped = 0
        for (ch in db.channels().allFor(playlistId)) {
            if (ch.epgChannelId in ids) { mapped++; continue }
            val guess = byName[EpgNames.normalize(ch.name)] ?: byName[EpgNames.normalize(ch.epgChannelId)]
            if (guess != null) { db.channels().setEpgId(ch.id, guess); mapped++ }
        }
        return mapped
    }

    suspend fun nowNext(playlistId: Long, epgId: String, now: Long = System.currentTimeMillis()) =
        if (epgId.isEmpty()) emptyList() else db.epg().upcoming(playlistId, epgId, now, 2)

    suspend fun day(playlistId: Long, epgId: String, from: Long, to: Long) = db.epg().range(playlistId, epgId, from, to)
    suspend fun search(q: String) = db.epg().search(q.trim(), System.currentTimeMillis())
    suspend fun purgeOld(days: Int = 8) = db.epg().purgeOlderThan(System.currentTimeMillis() - days * 86_400_000L)
}
