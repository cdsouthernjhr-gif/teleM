package com.smartiptv.multiplayer.core

import java.net.URI

/** URL validation, sanitisation and log redaction (spec §16). */
object UrlSafety {
    private val allowedSchemes = setOf("http", "https", "xtream")

    /** Returns null when usable, otherwise a short reason code. */
    fun problem(url: String): String? {
        val u = url.trim()
        if (u.isEmpty()) return "empty"
        if (u.any { it.isWhitespace() || it.code < 0x20 }) return "invalid_characters"
        val uri = try { URI(u) } catch (e: Exception) { return "malformed" }
        val scheme = uri.scheme?.lowercase() ?: return "malformed"
        if (scheme !in allowedSchemes) return "unsupported_scheme"
        if (scheme != "xtream" && uri.host.isNullOrEmpty()) return "malformed"
        return null
    }

    fun isValid(url: String) = problem(url) == null

    fun isHttps(url: String) = url.trim().lowercase().startsWith("https://")

    /** Removes control characters and trims user text input. */
    fun sanitizeText(s: String, max: Int = 512): String =
        s.filter { it == '\t' || it.code >= 0x20 }.trim().take(max)

    private val secretParam = Regex(
        "(?i)(password|passwd|pass|pwd|token|key|sig|signature|auth|session|hdnts|hdnea|username|user|u|p)=([^&\\s]+)"
    )
    private val xtreamPath = Regex("(?i)/(live|movie|series|timeshift)/([^/]+)/([^/]+)/")
    private val bearer = Regex("(?i)(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+")
    private val ipv4 = Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b")

    /** Redacts credentials, tokens and IPs so text can be logged. */
    fun redact(s: String): String = s
        .replace(secretParam) { "${it.groupValues[1]}=<redacted>" }
        .replace(xtreamPath) { "/${it.groupValues[1]}/<user>/<pass>/" }
        .replace(bearer) { "${it.groupValues[1]} <redacted>" }
        .replace(ipv4, "<ip>")

    /** Header names whose values must never be logged. */
    val sensitiveHeaders = setOf("authorization", "cookie", "x-api-key", "proxy-authorization")
}
