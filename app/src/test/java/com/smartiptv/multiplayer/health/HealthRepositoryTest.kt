package com.smartiptv.multiplayer.health

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.db.ChannelEntity
import com.smartiptv.multiplayer.data.db.PlaylistEntity
import com.smartiptv.multiplayer.data.db.RadioStationEntity
import com.smartiptv.multiplayer.data.db.SourceType
import com.smartiptv.multiplayer.data.db.StreamHealthEntity
import com.smartiptv.multiplayer.player.PlaybackResolver
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class HealthRepositoryTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDatabase
    private lateinit var health: HealthRepository
    private val server = MockWebServer()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/ok.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXTINF:6,\ns.ts\n")
                "/s.ts" -> MockResponse().setBody(Buffer().write(ByteArray(2048) { 0x47 }))
                "/radio" -> MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(ByteArray(20000) { 0x11 }))
                "/geo.m3u8" -> MockResponse().setResponseCode(403)
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        health = HealthRepository(db, PlaybackResolver(db) { null }, StreamHealthChecker(OkHttpClient()))
    }

    @After fun tearDown() { server.shutdown(); db.close() }

    private fun channel(pid: Long, n: Int, path: String) = ChannelEntity(uid = "u$pid-$n", playlistId = pid, name = "Ch $n",
        streamUrl = server.url(path).toString(), number = n)

    @Test fun `checks a user playlist and the built-in list, keeps results per playlist`() = runBlocking {
        val mine = db.playlists().insert(PlaylistEntity(name = "Mine", sourceType = SourceType.URL, sourceUri = "https://x/list.m3u"))
        val builtin = db.playlists().insert(PlaylistEntity(name = "Built-in", sourceType = SourceType.BUILTIN, sourceUri = "https://x/c.json"))
        db.channels().insertAll(listOf(channel(mine, 1, "/ok.m3u8"), channel(mine, 2, "/dead.m3u8"), channel(mine, 3, "/geo.m3u8")))
        db.channels().insertAll(listOf(channel(builtin, 1, "/ok.m3u8")))
        db.radio().insertAll(listOf(RadioStationEntity(uid = "r1", playlistId = builtin, name = "FM", streamUrl = server.url("/radio").toString())))

        val summary = health.checkAll(health.targets(mine))
        assertEquals(3, summary.total)
        assertEquals(1, summary.online)
        val st = health.statuses().first()
        assertEquals(HealthStatus.ONLINE, st["u$mine-1"])
        assertEquals(HealthStatus.OFFLINE, st["u$mine-2"])
        assertEquals(HealthStatus.BLOCKED, st["u$mine-3"])
        assertEquals(null, st["u$builtin-1"]) // other playlist not checked yet

        health.checkAll(health.targets(null)) // all enabled playlists, channels + radio
        val counts = health.counts().first()
        assertEquals(1, counts[mine]!![HealthStatus.ONLINE])
        assertEquals(2, counts[builtin]!![HealthStatus.ONLINE])
        assertEquals(HealthStatus.ONLINE, health.statuses().first()["r1"])
    }

    @Test fun `results survive a playlist refresh and are dropped with the playlist`() = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "Mine", sourceType = SourceType.URL, sourceUri = "https://x/list.m3u"))
        db.channels().insertAll(listOf(channel(pid, 1, "/ok.m3u8")))
        health.checkAll(health.targets(pid))
        db.channels().deleteFor(pid); db.channels().insertAll(listOf(channel(pid, 1, "/ok.m3u8"))) // refresh keeps the uid
        assertEquals(HealthStatus.ONLINE, health.statuses().first()["u$pid-1"])
        db.health().deleteFor(pid)
        assertTrue(health.statuses().first().isEmpty())
    }

    @Test fun `database v1 upgrades to v2 without losing data`() {
        val name = "migrate-test.db"
        ctx.deleteDatabase(name)
        val file = ctx.getDatabasePath(name).apply { parentFile?.mkdirs() }
        val schemaDir = listOf(File("schemas"), File("app/schemas")).first { it.exists() }
        val v1 = JSONObject(File(schemaDir, "com.smartiptv.multiplayer.data.db.AppDatabase/1.json").readText()).getJSONObject("database")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { raw ->
            val ents = v1.getJSONArray("entities")
            for (i in 0 until ents.length()) {
                val e = ents.getJSONObject(i); val t = e.getString("tableName")
                raw.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", t))
                e.optJSONArray("indices")?.let { ix -> for (j in 0 until ix.length()) raw.execSQL(ix.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", t)) }
            }
            val setup = v1.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) raw.execSQL(setup.getString(i))
            raw.execSQL("INSERT INTO playlists (id, name, sourceType, sourceUri, enabled, epgUrl, userAgent, xtreamUsername, autoRefreshHours, lastRefresh, lastStatus, lastMessage, channelCount, movieCount, seriesCount, radioCount, format, sortOrder, createdAt) VALUES (1, 'Old', 'URL', 'https://x/list.m3u', 1, '', '', '', 24, 0, 'OK', '', 0, 0, 0, 0, '', 0, 0)")
            raw.version = 1
        }
        val migrated = Room.databaseBuilder(ctx, AppDatabase::class.java, name).addMigrations(*AppDatabase.MIGRATIONS).allowMainThreadQueries().build()
        runBlocking {
            assertNotNull("old playlist kept", migrated.playlists().get(1))
            migrated.health().upsert(StreamHealthEntity("x", 1, "CHANNEL", "ONLINE"))
            assertEquals("ONLINE", migrated.health().get("x")?.status)
        }
        migrated.close()
    }
}
