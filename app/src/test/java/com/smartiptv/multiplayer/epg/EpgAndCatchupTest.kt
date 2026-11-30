package com.smartiptv.multiplayer.epg

import android.util.Xml
import com.smartiptv.multiplayer.catchup.CatchupResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EpgAndCatchupTest {
    private val all = Long.MIN_VALUE..Long.MAX_VALUE

    private class Collect : EpgSink {
        val ch = mutableListOf<EpgChannel>(); val pr = mutableListOf<EpgProgramme>()
        override fun channel(c: EpgChannel) { ch += c }
        override fun programme(p: EpgProgramme) { pr += p }
    }

    @Test fun `timezone conversion`() {
        val utc = EpgTime.parseXmltv("20261130120000 +0000")!!
        assertEquals(utc, EpgTime.parseXmltv("20261130200000 +0800"))
        assertEquals(utc, EpgTime.parseXmltv("20261130063000 -0530"))
        assertEquals(utc, EpgTime.parseFlexible("2026-11-30T20:00:00+08:00"))
        assertEquals(utc, EpgTime.parseFlexible("2026-11-30T12:00:00Z"))
        assertEquals(utc, EpgTime.parseFlexible((utc / 1000).toString()))
    }

    @Test fun `XMLTV parsing and channel matching names`() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?><tv>
            <channel id="tv1.my"><display-name>TV1 HD</display-name><icon src="https://i.example.com/tv1.png"/></channel>
            <programme start="20261130200000 +0800" stop="20261130203000 +0800" channel="tv1.my">
              <title lang="ms">Berita Perdana</title><desc>News &amp; more</desc><category>News</category></programme>
            <programme start="20261130203000 +0800" channel="tv1.my"><title>No stop</title></programme>
            <programme start="bad" stop="bad" channel="tv1.my"><title>Broken</title></programme></tv>"""
        val c = Collect()
        val (nc, np) = XmltvParser { Xml.newPullParser() }.parse(xml.reader(), all, c)
        assertEquals(1, nc); assertEquals(2, np)
        assertEquals("News & more", c.pr[0].description)
        assertEquals(30 * 60_000L, c.pr[1].stop - c.pr[1].start)
        assertEquals(EpgNames.normalize("TV1 HD"), EpgNames.normalize("tv1.my"))
    }

    @Test fun `JSON EPG in both layouts`() {
        val c = Collect()
        JsonEpgParser.parse("""{"channels":[{"id":"a","name":"A"}],"programmes":[{"channel":"a","start":"2026-11-30T20:00:00+08:00","stop":"2026-11-30T21:00:00+08:00","title":"T"}]}""", all, c)
        JsonEpgParser.parse("""{"programs":{"my_tv1":[{"start":"2026-11-30T20:00:00+08:00","end":"2026-11-30T20:30:00+08:00","title":"B"}]}}""", all, c)
        assertEquals(listOf("a", "my_tv1"), c.pr.map { it.channelId })
    }

    @Test fun `large XMLTV file parses quickly with bounded memory`() {
        val sb = StringBuilder("<tv>")
        for (ch in 0 until 200) {
            sb.append("<channel id=\"c$ch\"><display-name>C$ch</display-name></channel>")
            for (i in 0 until 100) sb.append("<programme start=\"2026113${i % 10}0${i % 10}0000 +0000\" stop=\"2026113${i % 10}0${i % 10}3000 +0000\" channel=\"c$ch\"><title>P$i</title></programme>")
        }
        sb.append("</tv>")
        var count = 0
        val t = System.currentTimeMillis()
        XmltvParser { Xml.newPullParser() }.parse(sb.toString().reader(), all, object : EpgSink {
            override fun channel(c: EpgChannel) {}
            override fun programme(p: EpgProgramme) { count++ }
        })
        assertEquals(20_000, count)
        assertTrue("took ${System.currentTimeMillis() - t} ms", System.currentTimeMillis() - t < 20_000)
    }

    @Test fun `catch-up URLs only from provider metadata`() {
        val now = EpgTime.parseFlexible("2026-11-30T12:00:00Z")!!
        val start = now - 2 * 3_600_000L; val end = start + 3_600_000L
        assertTrue(CatchupResolver.resolve("https://a/x.m3u8", "", 3, "", start, end, now) is CatchupResolver.Result.Unavailable)
        assertTrue(CatchupResolver.resolve("https://a/x.m3u8", "shift", 0, "", start, end, now) is CatchupResolver.Result.Unavailable)
        assertTrue(CatchupResolver.resolve("https://a/x.m3u8", "shift", 1, "", now - 3 * 86_400_000L, now - 3 * 86_400_000L + 1, now) is CatchupResolver.Result.Unavailable)
        val shift = CatchupResolver.resolve("https://a/x.m3u8?t=1", "shift", 3, "", start, end, now) as CatchupResolver.Result.Ok
        assertEquals("https://a/x.m3u8?t=1&utc=${start / 1000}&lutc=${now / 1000}", shift.url)
        val append = CatchupResolver.resolve("https://a/x.m3u8", "append", 3, "?start={utc}&dur={duration}", start, end, now) as CatchupResolver.Result.Ok
        assertEquals("https://a/x.m3u8?start=${start / 1000}&dur=3600", append.url)
        val def = CatchupResolver.resolve("https://a/x.m3u8", "default", 3, "https://arc/{Y}/{m}/{d}/{H}{M}.m3u8", start, end, now) as CatchupResolver.Result.Ok
        assertEquals("https://arc/2026/11/30/1000.m3u8", def.url)
        val fl = CatchupResolver.resolve("https://f/ch/index.m3u8", "flussonic", 3, "", start, end, now) as CatchupResolver.Result.Ok
        assertEquals("https://f/ch/index-${start / 1000}-3600.m3u8", fl.url)
        val xc = CatchupResolver.resolve("xtream://1/live/55.ts", "xc", 2, "55", start, end, now,
            CatchupResolver.Xtream("http://srv:8080", "u", "p")) as CatchupResolver.Result.Ok
        assertEquals("http://srv:8080/timeshift/u/p/60/2026-11-30:10-00/55.ts", xc.url)
    }
}
