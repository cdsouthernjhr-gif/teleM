package com.smartiptv.multiplayer.drm

import com.smartiptv.multiplayer.model.DrmScheme

/** Device facts used by the evaluator (collected by [DeviceDrmProbe] on Android). */
data class DeviceDrmInfo(
    val apiLevel: Int,
    val supportedSchemes: Set<DrmScheme>,
    /** Widevine security level as reported by MediaDrm: L1 | L2 | L3 | "" */
    val widevineSecurityLevel: String = "",
    val widevineVersion: String = "",
    val hdcpLevel: String = "",
    /** Codec families with a decoder (avc1, hvc1/hev1, vp09, av01, mp4a, ec-3 ...). */
    val decoders: Set<String> = emptySet(),
    val secureDecoders: Set<String> = emptySet(),
)

enum class CheckStatus { OK, WARN, FAIL, INFO }

data class Check(val title: String, val status: CheckStatus, val message: String)

data class CompatibilityReport(val checks: List<Check>, val eligible: Boolean) {
    val firstProblem: Check? get() = checks.firstOrNull { it.status == CheckStatus.FAIL }
}

/**
 * Evaluates whether protected content can play on this device using only
 * official Android MediaDrm / Media3 paths (spec §7, §8). Never reports
 * success it cannot back up: unknown facts produce WARN, not OK.
 */
object DrmCompatibility {

    fun codecFamily(c: String): String = when (c.lowercase()) {
        "avc1", "avc3" -> "avc"
        "hvc1", "hev1" -> "hevc"
        "vp09", "vp9" -> "vp9"
        "av01" -> "av1"
        "mp4a" -> "aac"
        "ec-3", "ac-3" -> c.lowercase()
        else -> c.lowercase()
    }

    fun evaluate(
        manifest: ManifestDrmInfo?,
        declaredScheme: DrmScheme,
        licenseUrl: String,
        device: DeviceDrmInfo,
        licenseReachable: Boolean? = null,
        requiredSecurityLevel: String = "",
    ): CompatibilityReport {
        val checks = mutableListOf<Check>()
        val schemes = (manifest?.schemes.orEmpty() + listOfNotNull(declaredScheme.takeIf { it != DrmScheme.NONE })).distinct()
        val protected = (manifest?.isProtected == true) || declaredScheme != DrmScheme.NONE

        if (!protected) {
            checks += Check("DRM detected", CheckStatus.OK, "No DRM: the stream is not protected.")
            return CompatibilityReport(checks + codecChecks(manifest, device, false), checks.none { it.status == CheckStatus.FAIL })
        }
        checks += Check("DRM detected", CheckStatus.INFO, "Protected content: ${schemes.joinToString { it.name }}")

        // Choose the best scheme the device has.
        val usable = schemes.firstOrNull { it in device.supportedSchemes && it != DrmScheme.FAIRPLAY && it != DrmScheme.UNKNOWN }
        when {
            schemes.all { it == DrmScheme.FAIRPLAY } ->
                checks += Check("DRM scheme", CheckStatus.FAIL, "Unsupported encryption scheme: FairPlay is Apple-only.")
            usable == null ->
                checks += Check("Device support", CheckStatus.FAIL, "DRM scheme not supported by this device.")
            else -> checks += Check("Device support", CheckStatus.OK, "${usable.name} is available on this device.")
        }

        // Encryption scheme vs API level.
        when (manifest?.encryption.orEmpty()) {
            "cbcs", "sample-aes" -> if (device.apiLevel < 25) checks += Check("Encryption scheme", CheckStatus.FAIL,
                "Unsupported encryption scheme: cbcs needs Android 7.1 (API 25) or later; this device is API ${device.apiLevel}.")
            else checks += Check("Encryption scheme", CheckStatus.OK, "cbcs supported on API ${device.apiLevel}.")
            "cenc", "sample-aes-ctr" -> checks += Check("Encryption scheme", CheckStatus.OK, "CENC (AES-CTR) is supported.")
            "cbc1", "cens" -> checks += Check("Encryption scheme", CheckStatus.FAIL, "Unsupported encryption scheme: ${manifest?.encryption}.")
            "" -> checks += Check("Encryption scheme", CheckStatus.WARN, "Encryption scheme not declared in the manifest.")
        }
        if (manifest?.container == "ts" && manifest.encryption.startsWith("sample-aes")) {
            checks += Check("Manifest compatibility", CheckStatus.FAIL,
                "Unsupported encryption scheme: SAMPLE-AES DRM in MPEG-TS segments is not supported by Media3.")
        }

        // Security level.
        if (usable == DrmScheme.WIDEVINE) {
            val lvl = device.widevineSecurityLevel
            checks += when {
                requiredSecurityLevel.isNotEmpty() && lvl.isNotEmpty() && levelRank(lvl) > levelRank(requiredSecurityLevel) ->
                    Check("Security level", CheckStatus.FAIL,
                        "Required Widevine security level unavailable (needs $requiredSecurityLevel, device has $lvl).")
                lvl.isEmpty() -> Check("Security level", CheckStatus.WARN, "Widevine security level could not be read.")
                lvl == "L3" -> Check("Security level", CheckStatus.WARN,
                    "Widevine L3 (software). Providers often limit L3 devices to SD or refuse playback.")
                else -> Check("Security level", CheckStatus.OK, "Widevine $lvl.")
            }
        }

        // Licence server.
        checks += when {
            licenseUrl.isBlank() && manifest?.licenseUrl.isNullOrBlank() ->
                Check("License server", CheckStatus.FAIL, "No licence server URL was provided by the playlist or manifest.")
            licenseReachable == false -> Check("License server", CheckStatus.FAIL, "License server unavailable.")
            licenseReachable == true -> Check("License server", CheckStatus.OK, "License server responded.")
            else -> Check("License server", CheckStatus.WARN, "License server not tested yet.")
        }

        checks += codecChecks(manifest, device, usable == DrmScheme.WIDEVINE && device.widevineSecurityLevel == "L1")
        return CompatibilityReport(checks, checks.none { it.status == CheckStatus.FAIL })
    }

    private fun codecChecks(manifest: ManifestDrmInfo?, device: DeviceDrmInfo, needSecure: Boolean): List<Check> {
        val codecs = manifest?.codecs.orEmpty().map(::codecFamily).filter { it in setOf("avc", "hevc", "vp9", "av1") }.toSet()
        if (codecs.isEmpty()) return listOf(Check("Codec compatibility", CheckStatus.WARN, "Video codec not declared; checked at playback."))
        val missing = codecs.filter { it !in device.decoders }
        return if (missing.isEmpty()) {
            val secureMissing = if (needSecure) codecs.filter { it !in device.secureDecoders } else emptyList()
            if (secureMissing.isEmpty()) listOf(Check("Codec compatibility", CheckStatus.OK, "Decoders available: ${codecs.joinToString()}."))
            else listOf(Check("Codec compatibility", CheckStatus.WARN, "No secure decoder for ${secureMissing.joinToString()}."))
        } else if (missing.size < codecs.size) {
            listOf(Check("Codec compatibility", CheckStatus.WARN, "Some renditions unsupported (${missing.joinToString()}); others can play."))
        } else listOf(Check("Codec compatibility", CheckStatus.FAIL, "Video codec not supported (${missing.joinToString()})."))
    }

    private fun levelRank(l: String) = when (l.uppercase()) { "L1" -> 1; "L2" -> 2; "L3" -> 3; else -> 4 }
}
