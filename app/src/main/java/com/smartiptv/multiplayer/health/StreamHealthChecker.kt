package com.smartiptv.multiplayer.health

import com.smartiptv.multiplayer.core.Http
import com.smartiptv.multiplayer.core.RetryInterceptor
import com.smartiptv.multiplayer.model.StreamType
import com.smartiptv.multiplayer.player.StreamProbe
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Result of checking one stream. */
enum class HealthStatus {
    /** Real media data arrived (HLS: newest segment loaded; audio/TS/MP4: bytes received). */
    ONLINE,
    /** Not found, server error, empty playlist, DNS/TLS failure, web page instead of a stream. */
    OFFLINE,
    /** HTTP 403/451: forbidden, usually geo-blocked or protected. */
    BLOCKED,
    /** HTTP 401 or missing credentials. */
    AUTH,
    /** Manifest reachable but encrypted with DRM: a licence is needed, playback not verified. */
    DRM,
    /** No answer in time. */
    TIMEOUT,
    /** Protocol or content that cannot be verified (rtmp, udp, unknown bytes). */
    UNKNOWN;

    companion object {
        fun of(s: String?): HealthStatus? = entries.firstOrNull { it.name == s }
    }
}

/**
 * Checks whether a stream really delivers media, the same way the player would load it.
 * A plain HTTP 200 is never enough: HLS must load the newest segment, progressive and
 * audio streams must deliver data. Reads at most a few hundred KB per stream.
 */
class StreamHealthChecker(
    private val client: OkHttpClient = Http.client().newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS)
        // The checker retries transient failures itself; the shared client's retries would multiply the wait.
        .apply { interceptors().removeAll { it is RetryInterceptor } }
        .build(),
) {
    data class Result(val status: HealthStatus, val detail: String, val httpCode: Int = 0, val latencyMs: Long = 0)

    private class Fetched(val code: Int, val finalUrl: String, val contentType: String, val bytes: ByteArray, val truncated: Boolean) {
        val text: String get() = String(bytes, Charsets.UTF_8)
    }

    fun check(url: String, headers: Map<String, String> = emptyMap(), userAgent: String = "", declaredDrm: Boolean = false): Result {
        val start = System.currentTimeMillis()
        val u = url.trim()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) {
            return Result(HealthStatus.UNKNOWN, "Protocol ${u.substringBefore(':')} cannot be checked", latencyMs = 0)
        }
        if (u.toHttpUrlOrNull() == null) return Result(HealthStatus.OFFLINE, "Invalid URL")
        var result = Result(HealthStatus.UNKNOWN, "")
        for (attempt in 0..1) {
            result = try { checkOnce(u, headers, userAgent, declaredDrm) } catch (e: Exception) { fromException(e) }
            // One more try only for transient network failures.
            val transient = result.status == HealthStatus.TIMEOUT || (result.status == HealthStatus.OFFLINE && result.httpCode == 0 && result.detail.startsWith("Network"))
            if (!transient) break
        }
        return result.copy(latencyMs = System.currentTimeMillis() - start)
    }

    private fun fromException(e: Exception): Result = when (e) {
        is UnknownHostException -> Result(HealthStatus.OFFLINE, "Server not found (DNS)")
        is SSLException -> Result(HealthStatus.OFFLINE, "Secure connection failed (TLS)")
        is InterruptedIOException -> Result(HealthStatus.TIMEOUT, "No response in time")
        is IOException -> Result(HealthStatus.OFFLINE, "Network error: ${e.javaClass.simpleName}")
        else -> Result(HealthStatus.UNKNOWN, "Check failed: ${e.javaClass.simpleName}")
    }

    private fun httpProblem(code: Int): Result? = when {
        code == 401 -> Result(HealthStatus.AUTH, "Login required (HTTP 401)", code)
        code == 403 || code == 451 -> Result(HealthStatus.BLOCKED, "Access denied (HTTP $code), often geo-blocked", code)
        code == 404 || code == 410 -> Result(HealthStatus.OFFLINE, "Stream not found (HTTP $code)", code)
        code >= 400 -> Result(HealthStatus.OFFLINE, "Server error (HTTP $code)", code)
        else -> null
    }

    /**
     * Reads the start of a response. Text (playlists/manifests) up to [textLimit];
     * binary media only up to 16 KB, so slow live audio does not stall the check.
     */
    private fun fetch(url: String, headers: Map<String, String>, ua: String, range: String? = null, textLimit: Int = 65536): Fetched {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> runCatching { header(k, v) } }
            if (ua.isNotBlank()) header("User-Agent", ua)
            if (range != null) header("Range", range)
        }.build()
        client.newCall(req).execute().use { resp ->
            val ct = resp.header("Content-Type").orEmpty()
            val src = resp.body?.byteStream() ?: return Fetched(resp.code, resp.request.url.toString(), ct, ByteArray(0), false)
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var limit = textLimit
            var decided = false
            var truncated = false
            if (resp.code < 400) while (true) {
                val n = src.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (!decided && out.size() >= 16) {
                    decided = true
                    val head = out.toByteArray()
                    val first = head.firstOrNull { it.toInt().toChar() !in " \r\n\t\uFEFF" && it != 0xEF.toByte() && it != 0xBB.toByte() && it != 0xBF.toByte() }
                    val textual = first == '#'.code.toByte() || first == '<'.code.toByte() || ct.contains("mpegurl", true) || ct.contains("xml", true) || ct.startsWith("text", true)
                    if (!textual) limit = 16384
                }
                if (out.size() >= limit) { truncated = true; break }
            }
            return Fetched(resp.code, resp.request.url.toString(), ct, out.toByteArray(), truncated)
        }
    }

    private fun checkOnce(url: String, headers: Map<String, String>, ua: String, declaredDrm: Boolean): Result {
        val f = fetch(url, headers, ua)
        httpProblem(f.code)?.let { return it }
        val type = StreamProbe.classify(f.contentType, f.bytes, f.text)
        return when (type) {
            StreamType.HLS -> checkHls(f, headers, ua, declaredDrm, 0)
            StreamType.DASH -> checkDash(f.text, declaredDrm)
            StreamType.MPEG_TS, StreamType.MP4, StreamType.MKV, StreamType.AUDIO ->
                if (f.bytes.size >= 2048) Result(HealthStatus.ONLINE, "${label(type)} data received", f.code)
                else Result(HealthStatus.OFFLINE, "Stream ended after ${f.bytes.size} bytes", f.code)
            StreamType.UNKNOWN -> when {
                f.contentType.contains("html", true) || f.text.trimStart().startsWith("<!DOCTYPE", true) || f.text.trimStart().startsWith("<html", true) ->
                    Result(HealthStatus.OFFLINE, "Got a web page, not a stream", f.code)
                f.bytes.isEmpty() -> Result(HealthStatus.OFFLINE, "Empty response", f.code)
                (f.contentType.startsWith("video/", true) || f.contentType.contains("octet-stream", true)) && f.bytes.size >= 2048 ->
                    Result(HealthStatus.ONLINE, "Media data received", f.code)
                else -> Result(HealthStatus.UNKNOWN, "Unrecognised content ${f.contentType.ifEmpty { "(no type)" }}", f.code)
            }
        }
    }

    private fun label(t: StreamType) = when (t) {
        StreamType.AUDIO -> "Audio"; StreamType.MPEG_TS -> "MPEG-TS"; StreamType.MP4 -> "MP4"; StreamType.MKV -> "MKV"; else -> t.name
    }

    private fun checkDash(text: String, declaredDrm: Boolean): Result {
        if (!text.contains("<Representation") && !text.contains("<AdaptationSet")) return Result(HealthStatus.OFFLINE, "DASH manifest has no streams")
        if (text.contains("ContentProtection") || declaredDrm) return Result(HealthStatus.DRM, "DASH manifest OK, DRM-encrypted (needs a licence)")
        return Result(HealthStatus.ONLINE, "DASH manifest OK")
    }

    private fun checkHls(first: Fetched, headers: Map<String, String>, ua: String, declaredDrm: Boolean, depth: Int): Result {
        var f = first
        if (f.truncated) f = fetch(f.finalUrl, headers, ua, textLimit = 2 * 1024 * 1024)
        httpProblem(f.code)?.let { return it }
        val lines = f.text.lines().map { it.trim() }
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            if (depth >= 2) return Result(HealthStatus.UNKNOWN, "Nested HLS master playlists")
            val idx = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
            val variant = lines.drop(idx + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?: return Result(HealthStatus.OFFLINE, "HLS master playlist without variants", f.code)
            val v = resolve(f.finalUrl, variant) ?: return Result(HealthStatus.OFFLINE, "Bad variant URL")
            val vf = fetch(v, headers, ua)
            httpProblem(vf.code)?.let { return it.copy(detail = "Variant: " + it.detail) }
            if (!vf.text.trimStart('\uFEFF', ' ', '\n', '\r').startsWith("#EXTM3U")) return Result(HealthStatus.OFFLINE, "Variant is not an HLS playlist", vf.code)
            return checkHls(vf, headers, ua, declaredDrm, depth + 1)
        }
        val segments = lines.filter { it.isNotEmpty() && !it.startsWith("#") }
        if (segments.isEmpty()) return Result(HealthStatus.OFFLINE, "HLS playlist has no segments", f.code)
        val drmKey = lines.any { it.startsWith("#EXT-X-KEY") && (it.contains("SAMPLE-AES") || it.contains("KEYFORMAT=\"urn:uuid", true) || it.contains("com.apple.streamingkeydelivery")) }
        if (drmKey || declaredDrm) return Result(HealthStatus.DRM, "HLS playlist OK, DRM-encrypted (needs a licence)", f.code)
        val seg = resolve(f.finalUrl, segments.last()) ?: return Result(HealthStatus.OFFLINE, "Bad segment URL")
        val sf = fetch(seg, headers, ua, range = "bytes=0-4095", textLimit = 4096)
        httpProblem(sf.code)?.let { return it.copy(detail = "Segment: " + it.detail) }
        return if (sf.bytes.isNotEmpty()) Result(HealthStatus.ONLINE, "Playlist + newest segment OK", sf.code)
        else Result(HealthStatus.OFFLINE, "Newest segment is empty", sf.code)
    }

    private fun resolve(base: String, ref: String): String? = base.toHttpUrlOrNull()?.resolve(ref)?.toString()
}
