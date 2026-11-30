package com.smartiptv.multiplayer.core

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * In-memory diagnostic log (ring buffer) shown in Settings. Every message
 * is passed through [UrlSafety.redact] - no passwords, tokens or IPs.
 */
object DiagLog {
    private const val CAPACITY = 400
    private val buf = ArrayDeque<String>(CAPACITY)
    @Volatile var enabled = true
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Synchronized
    private fun add(level: Char, tag: String, msg: String) {
        val line = "${fmt.format(Date())} $level/$tag: ${UrlSafety.redact(msg)}"
        if (buf.size >= CAPACITY) buf.removeFirst()
        buf.addLast(line)
        try {
            if (level == 'E') Log.e("SmartIPTV", "$tag: ${UrlSafety.redact(msg)}")
        } catch (_: Throwable) { /* JVM unit tests */ }
    }

    fun i(tag: String, msg: String) { if (enabled) add('I', tag, msg) }
    fun w(tag: String, msg: String) { if (enabled) add('W', tag, msg) }
    fun e(tag: String, msg: String, t: Throwable? = null) =
        add('E', tag, msg + (t?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: ""))

    @Synchronized fun lines(): List<String> = buf.toList().asReversed()
    @Synchronized fun clear() = buf.clear()
}
