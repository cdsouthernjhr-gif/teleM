package com.smartiptv.multiplayer.player

import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.core.Http
import com.smartiptv.multiplayer.drm.DrmInspector
import com.smartiptv.multiplayer.drm.ManifestDrmInfo
import com.smartiptv.multiplayer.model.StreamType
import okhttp3.Request

/**
 * Detects the real stream type from Content-Type and the first bytes
 * (spec §4: never trust the extension alone). Fetches at most 64 KB.
 */
object StreamProbe {
    data class Result(
        val type: StreamType,
        val finalUrl: String,
        val contentType: String = "",
        val httpCode: Int = 0,
        val manifest: ManifestDrmInfo? = null,
        val error: String = "",
    )

    fun classify(contentType: String, head: ByteArray, text: String): StreamType {
        val ct = contentType.lowercase()
        val t = text.removePrefix("\uFEFF").trimStart()
        return when {
            t.startsWith("#EXTM3U") || ct.contains("mpegurl") -> StreamType.HLS
            t.startsWith("<?xml") && t.contains("<MPD") || t.startsWith("<MPD") || ct.contains("dash+xml") -> StreamType.DASH
            head.size > 188 && head[0] == 0x47.toByte() && head[188] == 0x47.toByte() -> StreamType.MPEG_TS
            ct.contains("mp2t") -> StreamType.MPEG_TS
            head.size > 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> StreamType.MP4
            head.size > 4 && (head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()) -> StreamType.MKV
            ct.startsWith("audio/") -> StreamType.AUDIO
            head.size > 3 && String(head, 0, 3, Charsets.ISO_8859_1) == "ID3" -> StreamType.AUDIO
            head.size > 1 && head[0] == 0xFF.toByte() && (head[1].toInt() and 0xE0) == 0xE0 -> StreamType.AUDIO
            ct.startsWith("video/mp4") -> StreamType.MP4
            ct.contains("matroska") || ct.contains("webm") -> StreamType.MKV
            else -> StreamType.UNKNOWN
        }
    }

    fun probe(url: String, headers: Map<String, String>, userAgent: String): Result {
        if (!url.startsWith("http")) return Result(StreamType.UNKNOWN, url, error = "not_http")
        return try {
            val req = Request.Builder().url(url).header("Range", "bytes=0-65535").apply {
                headers.forEach { (k, v) -> header(k, v) }
                if (userAgent.isNotBlank()) header("User-Agent", userAgent)
            }.build()
            Http.client().newCall(req).execute().use { resp ->
                val ct = resp.header("Content-Type").orEmpty()
                if (resp.code >= 400) return Result(StreamType.UNKNOWN, resp.request.url.toString(), ct, resp.code, error = "http_${resp.code}")
                val bytes = resp.body?.byteStream()?.use { s ->
                    val buf = ByteArray(65536); var total = 0
                    while (total < buf.size) { val n = s.read(buf, total, buf.size - total); if (n < 0) break; total += n }
                    buf.copyOf(total)
                } ?: ByteArray(0)
                val text = String(bytes, 0, minOf(bytes.size, 65536), Charsets.UTF_8)
                val type = classify(ct, bytes, text)
                val manifest = when (type) {
                    StreamType.HLS -> DrmInspector.inspectHls(text)
                    StreamType.DASH -> DrmInspector.inspectDash(text)
                    else -> null
                }
                Result(type, resp.request.url.toString(), ct, resp.code, manifest)
            }
        } catch (e: Exception) {
            DiagLog.w("probe", "probe failed: ${e.javaClass.simpleName}")
            Result(StreamType.UNKNOWN, url, error = e.javaClass.simpleName)
        }
    }
}
