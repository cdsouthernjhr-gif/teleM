package com.smartiptv.multiplayer.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.smartiptv.multiplayer.core.SecureStore
import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.db.SourceType
import com.smartiptv.multiplayer.data.repo.ContentRepository
import com.smartiptv.multiplayer.data.repo.ItemType
import com.smartiptv.multiplayer.data.repo.PlaylistRepository
import com.smartiptv.multiplayer.epg.EpgRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaylistRepositoryTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDatabase
    private lateinit var secure: SecureStore
    private lateinit var repo: PlaylistRepository
    private lateinit var content: ContentRepository
    private val server = MockWebServer()
    @Volatile private var m3u = ""
    @Volatile private var fail = false

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        secure = SecureStore(ctx)
        repo = PlaylistRepository(ctx, db, secure)
        content = ContentRepository(db) { secure.get(SecureStore.xtreamPasswordKey(it)) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (fail) return MockResponse().setResponseCode(503)
                return when {
                    path.startsWith("/list.m3u") -> MockResponse().setBody(m3u)
                    path.startsWith("/epg.xml") -> MockResponse().setBody(EPG.replace("NOW", stamp(System.currentTimeMillis())).replace("LATER", stamp(System.currentTimeMillis() + 3_600_000)))
                    path.startsWith("/player_api.php") -> xtream(request)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After fun tearDown() { db.close(); server.shutdown() }

    private fun stamp(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.US)
        .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms)) + " +0000"

    private fun xtream(r: RecordedRequest): MockResponse {
        val u = r.requestUrl!!
        if (u.queryParameter("password") != "pw") return MockResponse().setBody("""{"user_info":{"auth":0}}""")
        val body = when (u.queryParameter("action")) {
            null -> """{"user_info":{"auth":1,"status":"Active","exp_date":"1900000000"}}"""
            "get_live_categories" -> """[{"category_id":"1","category_name":"News"}]"""
            "get_live_streams" -> """[{"stream_id":10,"name":"News One","category_id":"1","epg_channel_id":"n1","num":5,"tv_archive":1,"tv_archive_duration":3}]"""
            "get_vod_categories" -> """[{"category_id":"2","category_name":"Action"}]"""
            "get_vod_streams" -> """[{"stream_id":20,"name":"Film","category_id":"2","container_extension":"mkv","year":"2021"}]"""
            "get_series_categories" -> """[{"category_id":"3","category_name":"Drama"}]"""
            "get_series" -> """[{"series_id":30,"name":"Show","category_id":"3","plot":"P"}]"""
            "get_series_info" -> """{"episodes":{"1":[{"id":"301","episode_num":1,"title":"Pilot","container_extension":"mp4","info":{"duration_secs":"1200"}}]}}"""
            else -> "[]"
        }
        return MockResponse().setBody(body)
    }

    private val list = """#EXTM3U
#EXTINF:-1 tvg-id="tv1" tvg-chno="1" group-title="News",TV One
https://cdn.example.com/tv1.m3u8
#EXTINF:-1 group-title="News",TV One duplicate
https://cdn.example.com/tv1.m3u8
#EXTINF:-1 group-title="News",TV One again
https://cdn.example.com/tv1.m3u8
#EXTINF:-1 tvg-chno="2" group-title="Sport",Sport TV
https://cdn.example.com/sport.m3u8
#EXTINF:-1 tvg-type="movie" group-title="Films",Movie A
https://vod.example.com/movie/a.mp4
#EXTINF:-1 group-title="Shows",Show X S01E01
https://vod.example.com/series/x101.mp4
#EXTINF:-1 group-title="Shows",Show X S01E02
https://vod.example.com/series/x102.mp4
#EXTINF:-1 radio="true",Radio Z
https://radio.example.com/z.mp3
#EXTINF:-1,Raw
#KODIPROP:inputstream.adaptive.license_key=0123456789abcdef0123456789abcdef:fedcba9876543210fedcba9876543210
https://drm.example.com/x.mpd
"""

    @Test fun `URL playlist import, merge, refresh failure and favourites`() = runBlocking {
        m3u = list
        val (id, r) = repo.addUrl("Mine", server.url("/list.m3u").toString(), epgUrl = server.url("/epg.xml").toString())
        assertTrue(r.message, r.ok)
        assertEquals(2, r.live); assertEquals(1, r.movies); assertEquals(1, r.series); assertEquals(1, r.radio)
        assertTrue(r.stats.skippedDuplicate >= 2)
        assertEquals(1, r.stats.rejectedRawDrmKeys)
        val channels = content.channels("", "").first()
        assertEquals(listOf("TV One", "Sport TV"), channels.map { it.name })
        assertEquals(listOf("TV One"), content.channels("", "one").first().map { it.name })
        assertEquals(listOf("News", "Sport"), content.categories("LIVE").first())
        val show = content.series("", "", 0).single()
        assertEquals(2, content.episodes(show).size)

        // Favourite survives a refresh (stable ids).
        val uid = channels.first().uid
        content.toggleFavorite(ItemType.CHANNEL, uid, "TV One", "")
        repo.refresh(id)
        assertNotNull(content.channel(uid))
        assertTrue(content.isFavorite(ItemType.CHANNEL, uid))

        // Failed refresh keeps the previous data and records the error.
        fail = true
        val bad = repo.refresh(id)
        assertFalse(bad.ok)
        assertEquals(2, content.channels("", "").first().size)
        assertEquals("ERROR", repo.get(id)!!.lastStatus)
        fail = false

        // EPG import + mapping by tvg-id.
        val epg = EpgRepository(ctx, db) { null }.refresh(repo.get(id)!!)
        assertTrue(epg.message, epg.ok)
        assertEquals(1, epg.mapped)
        assertEquals("Live Show", EpgRepository(ctx, db) { null }.nowNext(id, "tv1").first().title)

        // Disable hides the playlist from the merged view; delete cascades.
        repo.setEnabled(id, false)
        assertTrue(content.channels("", "").first().isEmpty())
        repo.delete(id)
        assertEquals(0, db.channels().count(id))
    }

    @Test fun `pasted text and unknown format`() = runBlocking {
        val (_, ok) = repo.addText("Pasted", "One, https://a.example.com/1.m3u8\nhttps://a.example.com/2.m3u8")
        assertTrue(ok.ok); assertEquals(2, ok.live)
        val (_, bad) = repo.addText("Junk", "just some words")
        assertFalse(bad.ok)
        assertEquals(PlaylistRepository::class.java.simpleName, "PlaylistRepository")
    }

    @Test fun `Xtream account import with encrypted credentials and lazy episodes`() = runBlocking {
        val (id, r) = repo.addXtream("XC", server.url("/").toString(), "user", "pw")
        assertTrue(r.message, r.ok)
        assertTrue(r.message.contains("Active"))
        val ch = content.channels("", "").first().single()
        assertTrue(ch.streamUrl.startsWith("xtream://"))
        assertFalse("password must not be stored in Room", ch.streamUrl.contains("pw"))
        assertEquals("xc", ch.catchupType); assertEquals(3, ch.catchupDays)
        assertEquals(1, content.movies("", "", 0).size)
        val s = content.series("", "", 0).single()
        val eps = content.episodes(s)
        assertEquals("Pilot", eps.single().title)
        // Wrong password is reported.
        repo.update(repo.get(id)!!, "bad")
        assertFalse(repo.refresh(id).ok)
    }

    @Test fun `config export never contains passwords and can be imported`() = runBlocking {
        m3u = list
        repo.addUrl("Mine", server.url("/list.m3u").toString())
        repo.addXtream("XC", server.url("/").toString(), "user", "pw")
        val json = repo.exportConfig(mapOf("buffer_profile" to "low"))
        assertFalse(json.contains("\"pw\""))
        val (n, settings) = PlaylistRepository(ctx, Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build(), secure)
            .importConfig(json)
        assertEquals(2, n)
        assertEquals("low", settings["buffer_profile"])
    }

    @Test fun `built-in playlist falls back to the bundled copy`() = runBlocking {
        repo.ensureBuiltin() // GitHub not reachable in tests -> bundled asset
        val p = db.playlists().firstOfType(SourceType.BUILTIN)!!
        assertEquals("OK", p.lastStatus)
        assertTrue(p.channelCount > 0)
        assertTrue("built-in radio stations", p.radioCount >= 40)
    }

    companion object {
        const val EPG = """<tv><channel id="tv1"><display-name>TV One</display-name></channel>
<programme start="NOW" stop="LATER" channel="tv1"><title>Live Show</title></programme></tv>"""
    }
}
