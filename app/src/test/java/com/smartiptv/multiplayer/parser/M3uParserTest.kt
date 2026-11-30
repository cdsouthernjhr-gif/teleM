package com.smartiptv.multiplayer.parser

import com.smartiptv.multiplayer.model.ContentKind
import com.smartiptv.multiplayer.model.DrmScheme
import com.smartiptv.multiplayer.model.StreamType
import com.smartiptv.multiplayer.model.UnifiedChannel
import com.smartiptv.multiplayer.playlist.parser.M3uParser
import com.smartiptv.multiplayer.playlist.parser.ParseContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {
    private fun parse(text: String): Pair<List<UnifiedChannel>, com.smartiptv.multiplayer.playlist.parser.ParseStats> {
        val out = mutableListOf<UnifiedChannel>()
        val stats = M3uParser().parse(text.reader().buffered(), ParseContext(7, "https://lists.example.com/dir/list.m3u")) { out += it }
        return out to stats
    }

    @Test fun `valid M3U with attributes, headers, catch-up and EPG url`() {
        val (ch, stats) = parse("""
            #EXTM3U x-tvg-url="https://epg.example.com/guide.xml.gz" catchup="shift" catchup-days="3"
            #EXTINF:-1 tvg-id="tv1.my" tvg-name="TV1" tvg-logo="https://img.example.com/tv1.png" tvg-chno="101" group-title="Malaysia;News",TV1 HD, Official
            #EXTVLCOPT:http-referrer=https://site.example.com/
            #EXTVLCOPT:http-user-agent=TestUA/1.0
            https://cdn.example.com/tv1/index.m3u8
            #EXTINF:-1,Relative
            streams/rel.ts
        """.trimIndent())
        assertEquals(2, ch.size)
        val tv1 = ch[0]
        assertEquals("TV1 HD, Official", tv1.channelName)
        assertEquals("tv1.my", tv1.epgChannelId)
        assertEquals("Malaysia", tv1.groupTitle)
        assertEquals(101, tv1.channelNumber)
        assertEquals(StreamType.HLS, tv1.streamType)
        assertEquals("TestUA/1.0", tv1.userAgent)
        assertEquals("https://site.example.com/", tv1.authorizedHeaders["Referer"])
        assertEquals("shift", tv1.catchupMetadata?.type)
        assertEquals(3, tv1.catchupMetadata?.days)
        assertEquals("https://epg.example.com/guide.xml.gz", stats.epgUrl)
        assertEquals("https://lists.example.com/dir/streams/rel.ts", ch[1].streamUrl)
        assertEquals(StreamType.MPEG_TS, ch[1].streamType)
    }

    @Test fun `DRM licence URL accepted, raw keys rejected`() {
        val (ch, stats) = parse("""
            #EXTM3U
            #EXTINF:-1,Licensed
            #KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha
            #KODIPROP:inputstream.adaptive.license_key=https://license.example.com/wv|X-Token=abc
            https://cdn.example.com/a.mpd
            #EXTINF:-1,Raw keys
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            #KODIPROP:inputstream.adaptive.license_key=0123456789abcdef0123456789abcdef:fedcba9876543210fedcba9876543210
            https://cdn.example.com/b.mpd
        """.trimIndent())
        assertEquals(1, ch.size)
        assertEquals(DrmScheme.WIDEVINE, ch[0].drmScheme)
        assertEquals("https://license.example.com/wv", ch[0].licenseUrl)
        assertEquals("abc", ch[0].licenseHeaders["X-Token"])
        assertEquals(StreamType.DASH, ch[0].streamType)
        assertEquals(1, stats.rejectedRawDrmKeys)
    }

    @Test fun `classifies movies, series episodes and radio`() {
        val (ch, _) = parse("""
            #EXTM3U
            #EXTINF:-1 tvg-type="movie" group-title="Action",Big Movie (2024)
            http://srv.example.com/movie/u/p/1.mp4
            #EXTINF:-1 group-title="Drama",My Show S02E05 Title
            http://srv.example.com/series/u/p/2.mkv
            #EXTINF:-1 radio="true",Radio One
            https://radio.example.com/live.mp3
            #EXTINF:-1 group-title="Radio Stations",Radio Two
            https://radio.example.com/two
        """.trimIndent())
        assertEquals(listOf(ContentKind.MOVIE, ContentKind.SERIES_EPISODE, ContentKind.RADIO, ContentKind.RADIO), ch.map { it.kind })
        assertEquals("My Show", ch[1].seriesName)
        assertEquals(2, ch[1].season)
        assertEquals(5, ch[1].episode)
    }

    @Test fun `pipe headers and plain URL lists`() {
        val (ch, _) = parse("""
            One, https://a.example.com/1.m3u8
            Two | https://a.example.com/2.m3u8|User-Agent=UA2&Referer=https%3A%2F%2Fr.example.com%2F
            https://a.example.com/live/three/index.m3u8
        """.trimIndent())
        assertEquals(listOf("One", "Two", "three"), ch.map { it.channelName })
        assertEquals("UA2", ch[1].userAgent)
        assertEquals("https://r.example.com/", ch[1].authorizedHeaders["Referer"])
    }

    @Test fun `invalid M3U entries and empty playlist are handled`() {
        val (ch, stats) = parse("#EXTM3U\n#EXTINF:-1,Bad\nftp://x.example.com/a.ts\n#EXTINF:-1,Spaces\nhttp://bad host/x\n")
        assertTrue(ch.isEmpty())
        assertEquals(2, stats.skippedInvalid)
        val (empty, s2) = parse("")
        assertTrue(empty.isEmpty()); assertEquals(0, s2.accepted)
    }

    @Test fun `stable ids survive re-parsing`() {
        val text = "#EXTM3U\n#EXTINF:-1,A\nhttps://a.example.com/a.m3u8\n"
        assertEquals(parse(text).first[0].id, parse(text).first[0].id)
    }
}
