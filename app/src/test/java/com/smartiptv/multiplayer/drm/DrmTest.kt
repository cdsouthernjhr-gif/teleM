package com.smartiptv.multiplayer.drm

import com.smartiptv.multiplayer.model.DrmScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrmTest {
    private val cencMpd = """<MPD>
        <AdaptationSet><ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc" cenc:default_KID="x"/>
        <ContentProtection schemeIdUri="urn:uuid:EDEF8BA9-79D6-4ACE-A3C8-27DCD51D21ED"><cenc:pssh>AAA</cenc:pssh><dashif:Laurl>https://lic.example.com/wv</dashif:Laurl></ContentProtection>
        <ContentProtection schemeIdUri="urn:uuid:9a04f079-9840-4286-ab92-e65be0885f95"/>
        <Representation codecs="avc1.64001f" /><Representation codecs="hev1.1.6.L93.B0" /></AdaptationSet></MPD>"""

    private val l1Device = DeviceDrmInfo(30, setOf(DrmScheme.WIDEVINE, DrmScheme.CLEARKEY), "L1", "16", "HDCP-2.2",
        setOf("avc", "hevc"), setOf("avc", "hevc"))

    @Test fun `detects DASH DRM schemes, encryption, licence and codecs`() {
        val i = DrmInspector.inspectDash(cencMpd)
        assertTrue(i.isProtected)
        assertEquals(listOf(DrmScheme.WIDEVINE, DrmScheme.PLAYREADY), i.schemes)
        assertEquals("cenc", i.encryption)
        assertEquals("https://lic.example.com/wv", i.licenseUrl)
        assertTrue(i.codecs.containsAll(setOf("avc1", "hev1")))
    }

    @Test fun `detects HLS keys`() {
        val fair = DrmInspector.inspectHls("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://k\",KEYFORMAT=\"com.apple.streamingkeydelivery\"\n#EXTINF:6,\nseg.ts")
        assertEquals(listOf(DrmScheme.FAIRPLAY), fair.schemes)
        assertEquals("ts", fair.container)
        val aes = DrmInspector.inspectHls("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://k.example.com/key\"\n#EXTINF:6,\nseg.ts")
        assertFalse(aes.isProtected) // standard AES-128 is not DRM
        val wv = DrmInspector.inspectHls("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"data:x\",KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"\n#EXTINF:6,\nseg.m4s")
        assertEquals(listOf(DrmScheme.WIDEVINE), wv.schemes)
        assertEquals("fmp4", wv.container)
    }

    @Test fun `eligible Widevine CENC on L1 device`() {
        val r = DrmCompatibility.evaluate(DrmInspector.inspectDash(cencMpd), DrmScheme.NONE, "", l1Device, licenseReachable = true)
        assertTrue(r.checks.joinToString { it.message }, r.eligible)
    }

    @Test fun `cbcs is rejected on Android 6 (API 23)`() {
        val m = DrmInspector.inspectDash(cencMpd.replace("value=\"cenc\"", "value=\"cbcs\""))
        val r = DrmCompatibility.evaluate(m, DrmScheme.NONE, "", l1Device.copy(apiLevel = 23), true)
        assertFalse(r.eligible)
        assertTrue(r.firstProblem!!.message.contains("API 25"))
        assertTrue(DrmCompatibility.evaluate(m, DrmScheme.NONE, "", l1Device.copy(apiLevel = 25), true).eligible)
    }

    @Test fun `unsupported scheme, FairPlay, missing licence, unreachable server, security level and codec`() {
        val m = DrmInspector.inspectDash(cencMpd)
        assertEquals("DRM scheme not supported by this device.",
            DrmCompatibility.evaluate(m, DrmScheme.NONE, "", l1Device.copy(supportedSchemes = setOf(DrmScheme.CLEARKEY)), true).firstProblem!!.message)
        val fair = ManifestDrmInfo(true, listOf(DrmScheme.FAIRPLAY), "sample-aes", "", emptySet(), "ts")
        assertFalse(DrmCompatibility.evaluate(fair, DrmScheme.NONE, "", l1Device, null).eligible)
        val noLic = m.copy(licenseUrl = "")
        assertTrue(DrmCompatibility.evaluate(noLic, DrmScheme.NONE, "", l1Device, null).firstProblem!!.message.contains("licence"))
        assertEquals("License server unavailable.", DrmCompatibility.evaluate(m, DrmScheme.NONE, "", l1Device, false).firstProblem!!.message)
        val l3 = l1Device.copy(widevineSecurityLevel = "L3")
        assertTrue(DrmCompatibility.evaluate(m, DrmScheme.NONE, "", l3, true, requiredSecurityLevel = "L1").firstProblem!!.message
            .startsWith("Required Widevine security level unavailable"))
        val noCodec = l1Device.copy(decoders = setOf("vp9"))
        assertTrue(DrmCompatibility.evaluate(m, DrmScheme.NONE, "", noCodec, true).firstProblem!!.message.startsWith("Video codec not supported"))
    }

    @Test fun `never reports success for unknown facts`() {
        val r = DrmCompatibility.evaluate(null, DrmScheme.WIDEVINE, "https://lic.example.com", l1Device.copy(widevineSecurityLevel = ""), null)
        assertTrue(r.checks.any { it.status == CheckStatus.WARN })
    }
}
