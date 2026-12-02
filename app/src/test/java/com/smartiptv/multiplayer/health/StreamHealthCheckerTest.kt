package com.smartiptv.multiplayer.health

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class StreamHealthCheckerTest {
    private val server = MockWebServer()
    private val requests = java.util.Collections.synchronizedList(ArrayList<String>())
    private lateinit var checker: StreamHealthChecker

    private fun audio(n: Int) = Buffer().write(ByteArray(n) { if (it % 2 == 0) 0xFF.toByte() else 0xF1.toByte() })

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                requests += p
                return when (p) {
                    "/master.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow/index.m3u8\n")
                    "/low/index.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nseg1.ts\n#EXTINF:6,\nseg2.ts\n")
                    "/low/seg2.ts" -> MockResponse().setResponseCode(206).setBody(Buffer().write(ByteArray(4096) { 0x47 }))
                    "/dead-seg.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXTINF:6,\ngone.ts\n")
                    "/empty.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:6\n")
                    "/drm.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\"\n#EXTINF:6,\ns.ts\n")
                    "/aes.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:6,\na.ts\n")
                    "/a.ts" -> MockResponse().setBody(Buffer().write(ByteArray(1024) { 0x47 }))
                    "/radio" -> MockResponse().setHeader("Content-Type", "audio/aacp").setBody(audio(40000))
                    "/short" -> MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(audio(100))
                    "/page" -> MockResponse().setHeader("Content-Type", "text/html").setBody("<!DOCTYPE html><html>Channel moved</html>")
                    "/forbidden" -> MockResponse().setResponseCode(403)
                    "/login" -> MockResponse().setResponseCode(401)
                    "/plain.mpd" -> MockResponse().setBody("<?xml version=\"1.0\"?><MPD><Period><AdaptationSet><Representation id=\"v\"/></AdaptationSet></Period></MPD>")
                    "/drm.mpd" -> MockResponse().setBody("<?xml version=\"1.0\"?><MPD><Period><AdaptationSet><ContentProtection schemeIdUri=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"/><Representation id=\"v\"/></AdaptationSet></Period></MPD>")
                    "/hang" -> MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    "/redirect" -> MockResponse().setResponseCode(302).setHeader("Location", "/radio?tok=abc")
                    "/radio?tok=abc" -> MockResponse().setHeader("Content-Type", "audio/aacp").setBody(audio(40000))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        checker = StreamHealthChecker(OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).callTimeout(2, TimeUnit.SECONDS).build())
    }

    @After fun tearDown() = server.shutdown()

    private fun check(path: String, drm: Boolean = false) = checker.check(server.url(path).toString(), declaredDrm = drm)

    @Test fun `HLS master - variant - newest segment is ONLINE`() {
        val r = check("/master.m3u8")
        assertEquals(r.detail, HealthStatus.ONLINE, r.status)
        assertTrue("must load the NEWEST segment", requests.contains("/low/seg2.ts"))
        assertTrue(!requests.contains("/low/seg1.ts"))
    }

    @Test fun `playlist reachable but segment missing is OFFLINE`() {
        val r = check("/dead-seg.m3u8")
        assertEquals(HealthStatus.OFFLINE, r.status)
        assertEquals(404, r.httpCode)
    }

    @Test fun `empty playlist, 404, html page are OFFLINE`() {
        assertEquals(HealthStatus.OFFLINE, check("/empty.m3u8").status)
        assertEquals(HealthStatus.OFFLINE, check("/missing.m3u8").status)
        assertEquals(HealthStatus.OFFLINE, check("/page").status)
        assertEquals(HealthStatus.OFFLINE, check("/short").status)
    }

    @Test fun `403 is BLOCKED and 401 is AUTH`() {
        assertEquals(HealthStatus.BLOCKED, check("/forbidden").status)
        assertEquals(HealthStatus.AUTH, check("/login").status)
    }

    @Test fun `audio stream and redirect to tokenised url are ONLINE`() {
        assertEquals(HealthStatus.ONLINE, check("/radio").status)
        assertEquals(HealthStatus.ONLINE, check("/redirect").status)
    }

    @Test fun `DRM is reported separately, AES-128 is normal`() {
        assertEquals(HealthStatus.DRM, check("/drm.m3u8").status)
        assertEquals(HealthStatus.DRM, check("/drm.mpd").status)
        assertEquals(HealthStatus.DRM, check("/plain.mpd", drm = true).status)
        assertEquals(HealthStatus.ONLINE, check("/plain.mpd").status)
        assertEquals(HealthStatus.ONLINE, check("/aes.m3u8").status)
    }

    @Test fun `no answer is TIMEOUT, other protocols are UNKNOWN`() {
        assertEquals(HealthStatus.TIMEOUT, check("/hang").status)
        assertEquals(HealthStatus.UNKNOWN, checker.check("rtmp://example.com/live/x").status)
        assertEquals(HealthStatus.OFFLINE, checker.check("http://").status)
    }
}
