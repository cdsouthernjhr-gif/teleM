package com.smartiptv.multiplayer.epg

import java.util.Calendar
import java.util.TimeZone

/**
 * Time parsing that works on API 23 (no java.time, and SimpleDateFormat 'X'
 * needs API 24). All results are UTC epoch milliseconds.
 */
object EpgTime {
    private val xmltv = Regex("^(\\d{4})(\\d{2})(\\d{2})(\\d{2})(\\d{2})(\\d{2})?\\s*([+-]\\d{2}:?\\d{2}|Z)?")
    private val iso = Regex("^(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2})(?::(\\d{2})(?:\\.\\d+)?)?\\s*([+-]\\d{2}:?\\d{2}|Z)?$")

    /** "20261130203000 +0800" (XMLTV). Missing offset = UTC. */
    fun parseXmltv(s: String): Long? = xmltv.find(s.trim())?.let { build(it.groupValues) }

    /** "2026-11-30T20:30:00+08:00", "2026-11-30 20:30", or epoch seconds/millis. */
    fun parseFlexible(s: String): Long? {
        val t = s.trim()
        t.toLongOrNull()?.let { return if (it < 10_000_000_000L) it * 1000 else it }
        iso.find(t)?.let { return build(it.groupValues) }
        return parseXmltv(t)
    }

    private fun build(g: List<String>): Long? {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(g[1].toInt(), g[2].toInt() - 1, g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt())
        return cal.timeInMillis - offsetMs(g[7])
    }

    fun offsetMs(o: String): Long {
        if (o.isEmpty() || o == "Z") return 0
        val sign = if (o[0] == '-') -1 else 1
        val digits = o.substring(1).replace(":", "")
        val h = digits.take(2).toIntOrNull() ?: 0
        val m = digits.drop(2).take(2).toIntOrNull() ?: 0
        return sign * (h * 3_600_000L + m * 60_000L)
    }
}
