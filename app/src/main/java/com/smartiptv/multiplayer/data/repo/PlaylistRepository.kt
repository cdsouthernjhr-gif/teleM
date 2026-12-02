package com.smartiptv.multiplayer.data.repo

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.core.SecureStore
import com.smartiptv.multiplayer.core.UrlSafety
import com.smartiptv.multiplayer.data.db.AppDatabase
import com.smartiptv.multiplayer.data.db.PlaylistEntity
import com.smartiptv.multiplayer.data.db.SourceType
import com.smartiptv.multiplayer.playlist.xtream.XtreamApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** Multi-playlist manager (spec §5). */
class PlaylistRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val secure: SecureStore,
) {
    private val importer = PlaylistImporter(context, db) { id -> secure.get(SecureStore.xtreamPasswordKey(id)) }
    private val refreshLock = Mutex()

    fun observe(): Flow<List<PlaylistEntity>> = db.playlists().observeAll()
    suspend fun all() = db.playlists().all()
    suspend fun get(id: Long) = db.playlists().get(id)

    private suspend fun nextOrder() = (db.playlists().all().maxOfOrNull { it.sortOrder } ?: 0) + 1

    suspend fun addUrl(name: String, url: String, epgUrl: String = "", userAgent: String = "", autoRefreshHours: Int = 24): Pair<Long, ImportResult> {
        val clean = url.trim()
        UrlSafety.problem(clean)?.let { return -1L to ImportResult(false, "Invalid URL ($it)") }
        val id = db.playlists().insert(PlaylistEntity(
            name = UrlSafety.sanitizeText(name).ifEmpty { Uri.parse(clean).host ?: "Playlist" }, sourceType = SourceType.URL,
            sourceUri = clean, epgUrl = epgUrl.trim(), userAgent = UrlSafety.sanitizeText(userAgent),
            autoRefreshHours = autoRefreshHours, sortOrder = nextOrder()))
        return id to refresh(id)
    }

    /** Local file chosen with the Android document picker (works for USB storage too). */
    suspend fun addFile(name: String, uri: Uri): Pair<Long, ImportResult> {
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) { /* provider does not offer persistable grants; one-time import still works */ }
        val id = db.playlists().insert(PlaylistEntity(
            name = UrlSafety.sanitizeText(name).ifEmpty { uri.lastPathSegment ?: "File" }, sourceType = SourceType.FILE,
            sourceUri = uri.toString(), autoRefreshHours = 0, sortOrder = nextOrder()))
        return id to refresh(id)
    }

    /** Pasted M3U / JSON / URL list. Kept as a private file so it can be re-parsed. */
    suspend fun addText(name: String, text: String): Pair<Long, ImportResult> = withContext(Dispatchers.IO) {
        val id = db.playlists().insert(PlaylistEntity(name = UrlSafety.sanitizeText(name).ifEmpty { "Pasted playlist" },
            sourceType = SourceType.TEXT, autoRefreshHours = 0, sortOrder = nextOrder()))
        val f = File(File(context.filesDir, "playlists").apply { mkdirs() }, "text_$id.txt")
        f.writeText(text)
        db.playlists().update(db.playlists().get(id)!!.copy(sourceUri = Uri.fromFile(f).toString()))
        id to refresh(id)
    }

    /** Authorised Xtream Codes account. The password goes to encrypted storage only. */
    suspend fun addXtream(name: String, server: String, user: String, pass: String): Pair<Long, ImportResult> {
        val srv = XtreamApi.normalizeServer(server)
        UrlSafety.problem(srv)?.let { return -1L to ImportResult(false, "Invalid server ($it)") }
        val id = db.playlists().insert(PlaylistEntity(
            name = UrlSafety.sanitizeText(name).ifEmpty { Uri.parse(srv).host ?: "Xtream" }, sourceType = SourceType.XTREAM,
            sourceUri = srv, xtreamUsername = user.trim(), epgUrl = "xtream-epg://auto", sortOrder = nextOrder()))
        secure.put(SecureStore.xtreamPasswordKey(id), pass)
        return id to refresh(id)
    }

    suspend fun update(p: PlaylistEntity, newPassword: String? = null) {
        db.playlists().update(p.copy(name = UrlSafety.sanitizeText(p.name), userAgent = UrlSafety.sanitizeText(p.userAgent)))
        if (!newPassword.isNullOrEmpty()) secure.put(SecureStore.xtreamPasswordKey(p.id), newPassword)
    }

    suspend fun rename(id: Long, name: String) { get(id)?.let { db.playlists().update(it.copy(name = UrlSafety.sanitizeText(name))) } }
    suspend fun setEnabled(id: Long, enabled: Boolean) = db.playlists().setEnabled(id, enabled)

    suspend fun delete(id: Long) {
        val p = get(id) ?: return
        if (p.sourceType == SourceType.BUILTIN) { setEnabled(id, false); return } // built-in can only be disabled
        db.playlists().delete(id) // cascades to channels, VOD, radio, EPG
        db.health().deleteFor(id)
        secure.remove(SecureStore.xtreamPasswordKey(id))
        if (p.sourceType == SourceType.TEXT) Uri.parse(p.sourceUri).path?.let { File(it).delete() }
        if (p.sourceType == SourceType.FILE) try {
            context.contentResolver.releasePersistableUriPermission(Uri.parse(p.sourceUri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
    }

    suspend fun refresh(id: Long): ImportResult = refreshLock.withLock {
        val p = get(id) ?: return ImportResult(false, "Playlist not found")
        importer.refresh(p)
    }

    /** Refreshes enabled playlists whose auto-refresh interval elapsed. */
    suspend fun refreshDue(now: Long = System.currentTimeMillis()): Int {
        var n = 0
        for (p in all()) {
            if (!p.enabled || p.autoRefreshHours <= 0) continue
            if (now - p.lastRefresh >= p.autoRefreshHours * 3_600_000L) { refresh(p.id); n++ }
        }
        return n
    }

    fun xtreamPassword(id: Long): String? = secure.get(SecureStore.xtreamPasswordKey(id))

    /** Makes sure the built-in verified channel list exists (first launch). */
    suspend fun ensureBuiltin() {
        if (db.playlists().firstOfType(SourceType.BUILTIN) != null) return
        val id = db.playlists().insert(PlaylistEntity(
            name = "MY ASEAN TV (FTA rasmi)", sourceType = SourceType.BUILTIN, sourceUri = BUILTIN_URL,
            autoRefreshHours = 24, sortOrder = 0))
        DiagLog.i("playlist", "built-in playlist created")
        refresh(id)
    }

    // ---- Import / export configuration -------------------------------------------------

    @Serializable
    data class ExportedPlaylist(
        val name: String, val sourceType: String, val sourceUri: String = "", val xtreamUsername: String = "",
        val epgUrl: String = "", val enabled: Boolean = true, val autoRefreshHours: Int = 24, val userAgent: String = "",
    )

    @Serializable
    data class ExportedConfig(val version: Int = 1, val app: String = "SMART IPTV MULTIPLAYER",
                              val playlists: List<ExportedPlaylist>, val settings: Map<String, String> = emptyMap())

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    /** Passwords are never exported; Xtream accounts ask for them again on import. */
    suspend fun exportConfig(settings: Map<String, String>): String = json.encodeToString(ExportedConfig(
        playlists = all().filter { it.sourceType != SourceType.BUILTIN && it.sourceType != SourceType.TEXT }.map {
            ExportedPlaylist(it.name, it.sourceType, it.sourceUri, it.xtreamUsername, it.epgUrl.takeUnless { e -> e.startsWith("xtream-epg") }.orEmpty(),
                it.enabled, it.autoRefreshHours, it.userAgent)
        },
        settings = settings,
    ))

    /** Returns (imported count, settings to apply). Xtream entries are created without a password. */
    suspend fun importConfig(text: String): Pair<Int, Map<String, String>> {
        val cfg = json.decodeFromString<ExportedConfig>(text)
        var n = 0
        for (p in cfg.playlists) {
            if (p.sourceType !in setOf(SourceType.URL, SourceType.XTREAM, SourceType.FILE)) continue
            if (p.sourceType != SourceType.FILE && UrlSafety.problem(p.sourceUri) != null) continue
            db.playlists().insert(PlaylistEntity(
                name = UrlSafety.sanitizeText(p.name), sourceType = p.sourceType, sourceUri = p.sourceUri,
                xtreamUsername = p.xtreamUsername, epgUrl = if (p.sourceType == SourceType.XTREAM) "xtream-epg://auto" else p.epgUrl,
                enabled = p.enabled, autoRefreshHours = p.autoRefreshHours, userAgent = UrlSafety.sanitizeText(p.userAgent),
                sortOrder = nextOrder(), lastStatus = if (p.sourceType == SourceType.XTREAM) "NEEDS_PASSWORD" else "NEVER"))
            n++
        }
        return n to cfg.settings
    }

    companion object {
        const val BUILTIN_URL = "https://raw.githubusercontent.com/cdsouthernjhr-gif/teleM/main/database/channels.json"
    }
}
