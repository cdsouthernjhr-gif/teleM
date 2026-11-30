package com.smartiptv.multiplayer.drm

import com.smartiptv.multiplayer.model.DrmScheme

/** What a manifest says about its protection. Pure Kotlin (unit-tested). */
data class ManifestDrmInfo(
    val isProtected: Boolean,
    val schemes: List<DrmScheme>,
    /** cenc | cbcs | cbc1 | cens | aes-128 | sample-aes | sample-aes-ctr | "" */
    val encryption: String = "",
    val licenseUrl: String = "",
    val codecs: Set<String> = emptySet(),
    /** HLS media segment container: ts | fmp4 | "" (unknown). */
    val container: String = "",
)

object DrmInspector {
    const val WIDEVINE_UUID = "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"
    const val PLAYREADY_UUID = "9a04f079-9840-4286-ab92-e65be0885f95"
    const val CLEARKEY_UUID = "e2719d58-a985-b3c9-781a-b030af78d30e"
    const val CLEARKEY_DASHIF_UUID = "1077efec-c0b2-4d02-ace3-3c1e52e2fb4b"

    fun schemeForUuid(uuid: String): DrmScheme = when (uuid.lowercase().removePrefix("urn:uuid:")) {
        WIDEVINE_UUID -> DrmScheme.WIDEVINE
        PLAYREADY_UUID -> DrmScheme.PLAYREADY
        CLEARKEY_UUID, CLEARKEY_DASHIF_UUID -> DrmScheme.CLEARKEY
        else -> DrmScheme.UNKNOWN
    }

    /** Detects ContentProtection, encryption scheme, licence URL and codecs in an MPD. */
    fun inspectDash(mpd: String): ManifestDrmInfo {
        val cps = Regex("(?is)<ContentProtection\\b([^>]*?)(/>|>(.*?)</ContentProtection>)").findAll(mpd).toList()
        val schemes = LinkedHashSet<DrmScheme>()
        var encryption = ""
        var license = ""
        for (cp in cps) {
            val attrs = cp.groupValues[1]
            val id = Regex("(?i)schemeIdUri=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1).orEmpty()
            if (id.equals("urn:mpeg:dash:mp4protection:2011", true)) {
                encryption = Regex("(?i)value=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1)?.lowercase().orEmpty()
            } else if (id.startsWith("urn:uuid:", true)) {
                val s = schemeForUuid(id)
                schemes += s
                val body = cp.groupValues.getOrNull(3).orEmpty()
                Regex("(?is)<(?:\\w+:)?(?:laurl|Laurl|LA_URL)[^>]*?(?:licenseUrl=\"([^\"]+)\")?[^>]*>(.*?)</").find(body)?.let {
                    license = it.groupValues[1].ifEmpty { it.groupValues[2].trim() }
                }
                if (license.isEmpty()) Regex("(?i)(?:licenseUrl|laurl)=\"([^\"]+)\"").find(cp.value)?.let { license = it.groupValues[1] }
            }
        }
        val codecs = Regex("(?i)codecs=\"([^\"]+)\"").findAll(mpd).flatMap { it.groupValues[1].split(',') }
            .map { it.trim().substringBefore('.').lowercase() }.filter { it.isNotEmpty() }.toSet()
        return ManifestDrmInfo(cps.isNotEmpty(), schemes.toList(), encryption, license, codecs, "fmp4")
    }

    /** Detects #EXT-X-KEY / #EXT-X-SESSION-KEY in an HLS playlist. */
    fun inspectHls(m3u8: String): ManifestDrmInfo {
        val schemes = LinkedHashSet<DrmScheme>()
        var encryption = ""
        var license = ""
        Regex("(?m)^#EXT-X-(?:SESSION-)?KEY:(.*)$").findAll(m3u8).forEach { m ->
            val a = m.groupValues[1]
            val method = Regex("(?i)METHOD=([A-Z0-9-]+)").find(a)?.groupValues?.get(1)?.uppercase().orEmpty()
            if (method == "NONE" || method.isEmpty()) return@forEach
            val fmt = Regex("(?i)KEYFORMAT=\"([^\"]+)\"").find(a)?.groupValues?.get(1).orEmpty()
            val uri = Regex("(?i)URI=\"([^\"]+)\"").find(a)?.groupValues?.get(1).orEmpty()
            encryption = method.lowercase()
            when {
                method == "AES-128" -> Unit // standard HLS encryption, not DRM
                fmt.contains("streamingkeydelivery", true) -> schemes += DrmScheme.FAIRPLAY
                fmt.startsWith("urn:uuid:", true) -> schemes += schemeForUuid(fmt)
                fmt.contains("playready", true) -> schemes += DrmScheme.PLAYREADY
                fmt.isEmpty() || fmt == "identity" -> Unit
                else -> schemes += DrmScheme.UNKNOWN
            }
            if (uri.startsWith("http")) license = uri
        }
        val container = when {
            Regex("(?m)^#EXT-X-MAP:").containsMatchIn(m3u8) || Regex("(?im)^[^#].*\\.(m4s|mp4)(\\?|$)").containsMatchIn(m3u8) -> "fmp4"
            Regex("(?im)^[^#].*\\.ts(\\?|$)").containsMatchIn(m3u8) -> "ts"
            else -> ""
        }
        val codecs = Regex("(?i)CODECS=\"([^\"]+)\"").findAll(m3u8).flatMap { it.groupValues[1].split(',') }
            .map { it.trim().substringBefore('.').lowercase() }.toSet()
        val isProtected = schemes.isNotEmpty()
        return ManifestDrmInfo(isProtected, schemes.toList(), encryption, if (isProtected) license else "", codecs, container)
    }
}
