package com.smartiptv.multiplayer.parser

import com.smartiptv.multiplayer.model.ContentKind
import com.smartiptv.multiplayer.model.DrmScheme
import com.smartiptv.multiplayer.model.StreamType
import com.smartiptv.multiplayer.model.UnifiedChannel
import com.smartiptv.multiplayer.playlist.parser.FormatDetector
import com.smartiptv.multiplayer.playlist.parser.JsonPlaylistParser
import com.smartiptv.multiplayer.playlist.parser.ParseContext
import com.smartiptv.multiplayer.playlist.parser.PlaylistFormat
import com.smartiptv.multiplayer.playlist.parser.SimpleParsers
import com.smartiptv.multiplayer.player.StreamProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FormatAndJsonTest {
    private val ctx = ParseContext(1)

    @Test fun `detects real format, not extension`() {
        assertEquals(PlaylistFormat.M3U, FormatDetector.detect("#EXTM3U\n#EXTINF:-1,A\nhttp://a/b"))
        assertEquals(PlaylistFormat.HLS_STREAM, FormatDetector.detect("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow.m3u8"))
        assertEquals(PlaylistFormat.HLS_STREAM, FormatDetector.detect("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg.ts"))
        assertEquals(PlaylistFormat.JSON, FormatDetector.detect("﻿ [ {\"name\":\"a\"} ]"))
        assertEquals(PlaylistFormat.MPD, FormatDetector.detect("<?xml version=\"1.0\"?><MPD type=\"dynamic\">"))
        assertEquals(PlaylistFormat.PLS, FormatDetector.detect("[playlist]\nFile1=http://a"))
        assertEquals(PlaylistFormat.XSPF, FormatDetector.detect("<?xml?><playlist><trackList></trackList></playlist>"))
        assertEquals(PlaylistFormat.DIRECT_MEDIA, FormatDetector.detect("", "video/mp2t"))
        assertEquals(PlaylistFormat.UNKNOWN, FormatDetector.detect("hello world"))
    }

    @Test fun `stream probe classification from bytes`() {
        val ts = ByteArray(400).also { it[0] = 0x47; it[188] = 0x47 }
        assertEquals(StreamType.MPEG_TS, StreamProbe.classify("application/octet-stream", ts, ""))
        val mp4 = "\u0000\u0000\u0000\u0018ftypisom".toByteArray(Charsets.ISO_8859_1)
        assertEquals(StreamType.MP4, StreamProbe.classify("", mp4, ""))
        assertEquals(StreamType.HLS, StreamProbe.classify("", ByteArray(0), "#EXTM3U\n"))
        assertEquals(StreamType.DASH, StreamProbe.classify("application/dash+xml", ByteArray(0), "<MPD"))
        assertEquals(StreamType.AUDIO, StreamProbe.classify("audio/mpeg", ByteArray(0), ""))
        assertEquals(StreamType.UNKNOWN, StreamProbe.classify("text/html", "<html>".toByteArray(), "<html>"))
    }

    private fun json(text: String): Pair<List<UnifiedChannel>, com.smartiptv.multiplayer.playlist.parser.ParseStats> {
        val out = mutableListOf<UnifiedChannel>()
        val s = JsonPlaylistParser().parse(text, ctx) { out += it }
        return out to s
    }

    @Test fun `JSON list with headers, drm licence and kinds`() {
        val (ch, s) = json("""[
          {"name":"A","url":"https://a.example.com/a.m3u8","group":"News","referer":"https://r.example.com/","epg_id":"a.id"},
          {"title":"Film","stream_url":"https://v.example.com/f.mp4","type":"movie","year":"2020","description":"Plot"},
          {"name":"WV","url":"https://w.example.com/w.mpd","drm":{"scheme":"widevine","license_url":"https://lic.example.com/"}},
          {"name":"Keys","url":"https://w.example.com/k.mpd","drm":{"scheme":"clearkey","keys":{"aa":"bb"}}},
          {"name":"Bad"}
        ]""")
        assertEquals(listOf("A", "Film", "WV"), ch.map { it.channelName })
        assertEquals("https://r.example.com/", ch[0].authorizedHeaders["Referer"])
        assertEquals(ContentKind.MOVIE, ch[1].kind)
        assertEquals(DrmScheme.WIDEVINE, ch[2].drmScheme)
        assertEquals("https://lic.example.com/", ch[2].licenseUrl)
        assertEquals(1, s.rejectedRawDrmKeys)
        assertEquals(1, s.skippedInvalid)
    }

    @Test fun `invalid JSON is reported, not crashing`() {
        val (ch, s) = json("{ not json")
        assertTrue(ch.isEmpty()); assertEquals(1, s.skippedInvalid)
    }

    @Test fun `built-in channels json parses with only playable channels`() {
        val f = listOf(File("../database/channels.json"), File("database/channels.json")).first { it.exists() }
        val (ch, s) = json(f.readText())
        assertTrue("expected verified channels", ch.isNotEmpty())
        assertTrue(ch.all { it.streamUrl.startsWith("https://") })
        assertEquals(0, s.skippedInvalid)
        assertEquals(ch.size, ch.map { it.id }.toSet().size)
        val radio = ch.filter { it.kind == com.smartiptv.multiplayer.model.ContentKind.RADIO }
        assertTrue("expected built-in Malaysian radio", radio.size >= 40)
        assertTrue(radio.all { it.streamType == com.smartiptv.multiplayer.model.StreamType.AUDIO && it.groupTitle.isNotBlank() })
        assertTrue(radio.any { it.channelName == "Nasional FM" && it.groupTitle == "RTM Nasional" })
        assertTrue(ch.none { it.kind == com.smartiptv.multiplayer.model.ContentKind.RADIO && it.channelName == "TV1" })
    }

    @Test fun `PLS, XSPF and MPD playlists`() {
        val out = mutableListOf<UnifiedChannel>()
        SimpleParsers.parsePls("[playlist]\nFile1=https://r.example.com/a.mp3\nTitle1=Radio A\nFile2=https://r.example.com/b\n", ctx) { out += it }
        assertEquals(listOf("Radio A", "b"), out.map { it.channelName })
        assertEquals(ContentKind.RADIO, out[0].kind)
        out.clear()
        SimpleParsers.parseXspf("<playlist><trackList><track><title>X &amp; Y</title><location>https://x.example.com/live.m3u8</location></track></trackList></playlist>", ctx) { out += it }
        assertEquals("X & Y", out.single().channelName)
        out.clear()
        val mpd = """<MPD><ProgramInformation><Title>Event</Title></ProgramInformation>
            <ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc"/>
            <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"><ms:laurl licenseUrl="https://lic.example.com/wv"/></ContentProtection></MPD>"""
        SimpleParsers.parseMpd(mpd, "https://d.example.com/e.mpd", ctx) { out += it }
        assertEquals("Event", out.single().channelName)
        assertEquals(DrmScheme.WIDEVINE, out.single().drmScheme)
        assertEquals(StreamType.DASH, out.single().streamType)
    }
}
