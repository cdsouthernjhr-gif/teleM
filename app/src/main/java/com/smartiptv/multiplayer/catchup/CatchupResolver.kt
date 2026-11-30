package com.smartiptv.multiplayer.catchup

import com.smartiptv.multiplayer.playlist.xtream.XtreamUrls
import java.util.Calendar
import java.util.TimeZone

/**
 * Builds replay URLs only from provider-supplied catch-up metadata (spec §10).
 * EPG data alone never enables replay.
 */
object CatchupResolver {
    data class Xtream(val server: String, val user: String, val pass: String)

    sealed class Result {
        data class Ok(val url: String) : Result()
        data class Unavailable(val reason: String) : Result()
    }

    fun isAvailable(type: String, days: Int, startMs: Long, endMs: Long, now: Long): String? = when {
        type.isBlank() -> "This channel does not provide catch-up."
        days <= 0 -> "The provider did not declare a catch-up period."
        startMs >= now -> "Programme has not started yet."
        now - startMs > days * 86_400_000L -> "Programme is older than the $days-day catch-up window."
        endMs <= startMs -> "Invalid programme times."
        else -> null
    }

    fun resolve(
        streamUrl: String, type: String, days: Int, source: String,
        startMs: Long, endMs: Long, now: Long = System.currentTimeMillis(), xtream: Xtream? = null,
    ): Result {
        isAvailable(type, days, startMs, endMs, now)?.let { return Result.Unavailable(it) }
        val end = minOf(endMs, now)
        return when (type.lowercase()) {
            "default" -> if (source.contains("://")) Result.Ok(fill(source, startMs, end, now))
                else Result.Unavailable("Catch-up template missing.")
            "append" -> Result.Ok(streamUrl + fill(source, startMs, end, now))
            "shift", "timeshift" -> Result.Ok(streamUrl + (if (streamUrl.contains('?')) "&" else "?") +
                "utc=${startMs / 1000}&lutc=${now / 1000}")
            "flussonic", "fs", "flussonic-hls", "flussonic-ts" -> flussonic(streamUrl, startMs, end)
            "xc" -> xtream?.let {
                Result.Ok(XtreamUrls.timeshift(it.server, it.user, it.pass, source, startMs, ((end - startMs) / 60_000L).toInt().coerceAtLeast(1)))
            } ?: Result.Unavailable("Xtream credentials unavailable.")
            else -> Result.Unavailable("Unsupported catch-up type \"$type\".")
        }
    }

    private fun flussonic(url: String, start: Long, end: Long): Result {
        val dur = (end - start) / 1000
        val s = start / 1000
        val q = url.substringAfter('?', "")
        val base = url.substringBefore('?')
        val file = base.substringAfterLast('/')
        val dir = base.substringBeforeLast('/')
        val replaced = when {
            file.endsWith(".m3u8") -> "$dir/${file.removeSuffix(".m3u8").let { if (it == "mono" || it == "video") it else "index" }}-$s-$dur.m3u8"
            file.endsWith(".ts") -> "$dir/timeshift_abs-$s.ts"
            else -> return Result.Unavailable("Unrecognised Flussonic URL.")
        }
        return Result.Ok(if (q.isEmpty()) replaced else "$replaced?$q")
    }

    /** Placeholders used by common IPTV catch-up templates. */
    fun fill(template: String, start: Long, end: Long, now: Long): String {
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = start }
        fun two(n: Int) = n.toString().padStart(2, '0')
        val dur = (end - start) / 1000
        return template
            .replace("\${start}", (start / 1000).toString())
            .replace("{utc}", (start / 1000).toString()).replace("{start}", (start / 1000).toString())
            .replace("{utcend}", (end / 1000).toString()).replace("{end}", (end / 1000).toString())
            .replace("{lutc}", (now / 1000).toString()).replace("{now}", (now / 1000).toString())
            .replace("{timestamp}", (now / 1000).toString())
            .replace("{duration}", dur.toString()).replace("{duration:60}", (dur / 60).toString())
            .replace("{offset}", ((now - start) / 1000).toString())
            .replace("{Y}", c.get(Calendar.YEAR).toString()).replace("{m}", two(c.get(Calendar.MONTH) + 1))
            .replace("{d}", two(c.get(Calendar.DAY_OF_MONTH))).replace("{H}", two(c.get(Calendar.HOUR_OF_DAY)))
            .replace("{M}", two(c.get(Calendar.MINUTE))).replace("{S}", two(c.get(Calendar.SECOND)))
    }
}
