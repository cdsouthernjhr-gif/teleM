package com.smartiptv.multiplayer.drm

import android.media.MediaCodecList
import android.media.MediaDrm
import android.os.Build
import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.model.DrmScheme
import java.util.UUID

/** Reads DRM and codec capabilities through official Android APIs only. */
object DeviceDrmProbe {
    private val WIDEVINE = UUID.fromString(DrmInspector.WIDEVINE_UUID)
    private val PLAYREADY = UUID.fromString(DrmInspector.PLAYREADY_UUID)
    private val CLEARKEY = UUID.fromString(DrmInspector.CLEARKEY_UUID)

    @Volatile private var cached: DeviceDrmInfo? = null

    fun info(): DeviceDrmInfo = cached ?: collect().also { cached = it }

    private fun supported(uuid: UUID) = try { MediaDrm.isCryptoSchemeSupported(uuid) } catch (_: Throwable) { false }

    private fun collect(): DeviceDrmInfo {
        val schemes = mutableSetOf<DrmScheme>()
        if (supported(WIDEVINE)) schemes += DrmScheme.WIDEVINE
        if (supported(PLAYREADY)) schemes += DrmScheme.PLAYREADY
        if (supported(CLEARKEY)) schemes += DrmScheme.CLEARKEY
        var level = ""
        var version = ""
        var hdcp = ""
        if (DrmScheme.WIDEVINE in schemes) {
            var drm: MediaDrm? = null
            try {
                drm = MediaDrm(WIDEVINE)
                level = runCatching { drm.getPropertyString("securityLevel") }.getOrDefault("")
                version = runCatching { drm.getPropertyString(MediaDrm.PROPERTY_VERSION) }.getOrDefault("")
                hdcp = runCatching { drm.getPropertyString("maxHdcpLevel") }.getOrDefault("")
            } catch (t: Throwable) {
                DiagLog.w("drm", "Widevine properties unavailable: ${t.javaClass.simpleName}")
            } finally {
                try { if (Build.VERSION.SDK_INT >= 28) drm?.close() else @Suppress("DEPRECATION") drm?.release() } catch (_: Throwable) {}
            }
        }
        val decoders = mutableSetOf<String>()
        val secure = mutableSetOf<String>()
        try {
            for (ci in MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos) {
                if (ci.isEncoder) continue
                for (t in ci.supportedTypes) {
                    val fam = when (t.lowercase()) {
                        "video/avc" -> "avc"; "video/hevc" -> "hevc"; "video/x-vnd.on2.vp9" -> "vp9"
                        "video/av01" -> "av1"; "audio/mp4a-latm" -> "aac"; "audio/eac3" -> "ec-3"; "audio/ac3" -> "ac-3"
                        else -> null
                    } ?: continue
                    decoders += fam
                    val caps = runCatching { ci.getCapabilitiesForType(t) }.getOrNull()
                    if (caps?.isFeatureSupported(android.media.MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback) == true ||
                        ci.name.endsWith(".secure")) secure += fam
                }
            }
        } catch (t: Throwable) {
            DiagLog.w("drm", "codec list unavailable: ${t.javaClass.simpleName}")
        }
        return DeviceDrmInfo(Build.VERSION.SDK_INT, schemes, level, version, hdcp, decoders, secure)
    }
}
