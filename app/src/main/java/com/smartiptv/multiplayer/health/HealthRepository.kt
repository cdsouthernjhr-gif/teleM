package com.smartiptv.multiplayer.health

import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.db.StreamHealthEntity
import com.smartiptv.multiplayer.data.repo.HeaderJson
import com.smartiptv.multiplayer.data.repo.ItemType
import com.smartiptv.multiplayer.player.PlaybackResolver
import com.smartiptv.multiplayer.player.PlaybackState
import com.smartiptv.multiplayer.player.PlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/** Online/offline status of live channels and radio stations, from checks and from real playback. */
class HealthRepository(
    private val db: AppDatabase,
    private val resolver: PlaybackResolver,
    private val checker: StreamHealthChecker = StreamHealthChecker(),
) {
    /** One stream to check. */
    data class Target(
        val uid: String, val playlistId: Long, val itemType: String, val name: String,
        val url: String, val headersJson: String, val userAgent: String, val drm: Boolean,
    )

    data class Summary(val total: Int, val counts: Map<HealthStatus, Int>) {
        val online get() = counts[HealthStatus.ONLINE] ?: 0
        val checked get() = counts.values.sum()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** uid -> status, for list indicators. */
    fun statuses(): Flow<Map<String, HealthStatus>> = db.health().observeStatuses()
        .map { l -> l.associate { it.uid to (HealthStatus.of(it.status) ?: HealthStatus.UNKNOWN) } }
        .distinctUntilChanged()

    fun observe(uid: String): Flow<StreamHealthEntity?> = db.health().observe(uid)

    /** playlistId -> (status -> count). */
    fun counts(): Flow<Map<Long, Map<HealthStatus, Int>>> = db.health().observeCounts().map { rows ->
        rows.groupBy { it.playlistId }.mapValues { (_, l) -> l.associate { (HealthStatus.of(it.status) ?: HealthStatus.UNKNOWN) to it.n } }
    }.distinctUntilChanged()

    /** Live channels + radio of one playlist, or of every enabled playlist when [playlistId] is null. */
    suspend fun targets(playlistId: Long?): List<Target> = withContext(Dispatchers.IO) {
        val ids = if (playlistId != null) listOf(playlistId) else db.playlists().all().filter { it.enabled }.map { it.id }
        ids.flatMap { pid ->
            db.channels().allFor(pid).filter { it.enabled }.map {
                Target(it.uid, pid, ItemType.CHANNEL, it.name, it.streamUrl, it.headersJson, it.userAgent, it.drmScheme != "NONE")
            } + db.radio().allFor(pid).map {
                Target(it.uid, pid, ItemType.RADIO, it.name, it.streamUrl, it.headersJson, it.userAgent, false)
            }
        }
    }

    suspend fun checkOne(t: Target): StreamHealthEntity = withContext(Dispatchers.IO) {
        val r = try {
            val url = resolver.realUrl(t.url)
            checker.check(url, HeaderJson.decode(t.headersJson), t.userAgent, t.drm)
        } catch (e: PlaybackResolver.ResolveException) {
            StreamHealthChecker.Result(HealthStatus.AUTH, e.message ?: "Credentials missing")
        }
        StreamHealthEntity(t.uid, t.playlistId, t.itemType, r.status.name, r.detail.take(200), r.httpCode,
            r.latencyMs, System.currentTimeMillis(), "check")
    }

    /**
     * Checks every target with at most [concurrency] parallel connections and stores each
     * result as it arrives (in small batches). [onProgress] gets (done, total, online).
     */
    suspend fun checkAll(
        targets: List<Target>,
        concurrency: Int = 6,
        onProgress: suspend (done: Int, total: Int, online: Int) -> Unit = { _, _, _ -> },
    ): Summary = coroutineScope {
        val sem = Semaphore(concurrency.coerceIn(1, 16))
        val done = AtomicInteger(); val online = AtomicInteger()
        val lock = Mutex()
        val pending = ArrayList<StreamHealthEntity>()
        val counts = HashMap<HealthStatus, Int>()
        suspend fun flush() { if (pending.isNotEmpty()) { db.health().upsertAll(pending.toList()); pending.clear() } }
        targets.distinctBy { it.uid }.map { t ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val e = checkOne(t)
                    val st = HealthStatus.of(e.status) ?: HealthStatus.UNKNOWN
                    if (st == HealthStatus.ONLINE) online.incrementAndGet()
                    val n = done.incrementAndGet()
                    lock.withLock {
                        pending += e
                        counts[st] = (counts[st] ?: 0) + 1
                        if (pending.size >= 25) flush()
                    }
                    onProgress(n, targets.size, online.get())
                }
            }
        }.awaitAll()
        lock.withLock { flush() }
        Summary(targets.size, counts)
    }

    /** Checks one channel now and stores the result. */
    suspend fun check(c: com.smartiptv.multiplayer.data.db.ChannelEntity): StreamHealthEntity =
        checkOne(Target(c.uid, c.playlistId, ItemType.CHANNEL, c.name, c.streamUrl, c.headersJson, c.userAgent, c.drmScheme != "NONE"))
            .also { db.health().upsert(it) }

    /** Checks one radio station now and stores the result. */
    suspend fun check(r: com.smartiptv.multiplayer.data.db.RadioStationEntity): StreamHealthEntity =
        checkOne(Target(r.uid, r.playlistId, ItemType.RADIO, r.name, r.streamUrl, r.headersJson, r.userAgent, false))
            .also { db.health().upsert(it) }

    suspend fun clearFor(playlistId: Long) = db.health().deleteFor(playlistId)

    /**
     * Real playback is the best evidence: a channel that starts playing is ONLINE, one that
     * fails for a stream reason is recorded with that reason. Device-side failures (codec)
     * are not recorded.
     */
    fun attach(player: PlayerManager) {
        player.addListener(object : PlayerManager.Listener {
            private var recordedKey: String? = null
            override fun onState(state: PlaybackState) {
                val item = player.current ?: return
                if (item.itemType != ItemType.CHANNEL && item.itemType != ItemType.RADIO) return
                when (state) {
                    is PlaybackState.Playing -> if (recordedKey != item.key) {
                        recordedKey = item.key
                        record(item.key, item.itemType, HealthStatus.ONLINE, "Played successfully")
                    }
                    is PlaybackState.Failed -> {
                        recordedKey = null
                        HealthStatus.of(state.health)?.let { record(item.key, item.itemType, it, "Playback: ${state.message}") }
                    }
                    is PlaybackState.Preparing -> recordedKey = null
                    else -> Unit
                }
            }
        })
    }

    private fun record(uid: String, itemType: String, status: HealthStatus, detail: String) = scope.launch {
        try {
            val pid = if (itemType == ItemType.RADIO) db.radio().byUid(uid)?.playlistId else db.channels().byUid(uid)?.playlistId
            if (pid != null) db.health().upsert(StreamHealthEntity(uid, pid, itemType, status.name, detail.take(200), 0, 0,
                System.currentTimeMillis(), "playback"))
        } catch (e: Exception) { DiagLog.w("health", "record failed: ${e.javaClass.simpleName}") }
    }
}
