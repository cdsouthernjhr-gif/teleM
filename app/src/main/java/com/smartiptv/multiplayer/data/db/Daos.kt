package com.smartiptv.multiplayer.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY sortOrder, id") fun observeAll(): Flow<List<PlaylistEntity>>
    @Query("SELECT * FROM playlists ORDER BY sortOrder, id") suspend fun all(): List<PlaylistEntity>
    @Query("SELECT * FROM playlists WHERE id = :id") suspend fun get(id: Long): PlaylistEntity?
    @Query("SELECT * FROM playlists WHERE sourceType = :type LIMIT 1") suspend fun firstOfType(type: String): PlaylistEntity?
    @Insert suspend fun insert(p: PlaylistEntity): Long
    @Update suspend fun update(p: PlaylistEntity)
    @Query("DELETE FROM playlists WHERE id = :id") suspend fun delete(id: Long)
    @Query("UPDATE playlists SET enabled = :enabled WHERE id = :id") suspend fun setEnabled(id: Long, enabled: Boolean)
}

@Dao
interface CategoryDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(c: List<CategoryEntity>)
    @Query("DELETE FROM categories WHERE playlistId = :pid") suspend fun deleteFor(pid: Long)
    @Query(
        """SELECT c.name FROM categories c JOIN playlists p ON p.id = c.playlistId
           WHERE p.enabled = 1 AND c.kind = :kind GROUP BY c.name ORDER BY MIN(p.sortOrder), MIN(c.sortIndex)"""
    )
    fun observeNames(kind: String): Flow<List<String>>
}

@Dao
interface ChannelDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(list: List<ChannelEntity>)
    @Query("DELETE FROM channels WHERE playlistId = :pid") suspend fun deleteFor(pid: Long)
    @Query("SELECT COUNT(*) FROM channels WHERE playlistId = :pid") suspend fun count(pid: Long): Int

    /** Merged view of all enabled playlists, optional group + search filter. */
    @Query(
        """SELECT ch.* FROM channels ch JOIN playlists p ON p.id = ch.playlistId
           WHERE p.enabled = 1 AND ch.enabled = 1
             AND (:group = '' OR ch.groupTitle = :group)
             AND (:q = '' OR ch.name LIKE '%' || :q || '%')
           ORDER BY p.sortOrder, ch.sortIndex LIMIT :limit OFFSET :offset"""
    )
    suspend fun page(group: String, q: String, limit: Int, offset: Int): List<ChannelEntity>

    @Query(
        """SELECT ch.* FROM channels ch JOIN playlists p ON p.id = ch.playlistId
           WHERE p.enabled = 1 AND ch.enabled = 1 AND (:group = '' OR ch.groupTitle = :group)
             AND (:q = '' OR ch.name LIKE '%' || :q || '%')
           ORDER BY p.sortOrder, ch.sortIndex"""
    )
    fun observe(group: String, q: String): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE uid = :uid") suspend fun byUid(uid: String): ChannelEntity?
    @Query("SELECT * FROM channels WHERE uid IN (:uids)") suspend fun byUids(uids: List<String>): List<ChannelEntity>
    @Query(
        """SELECT ch.* FROM channels ch JOIN playlists p ON p.id = ch.playlistId
           WHERE p.enabled = 1 AND ch.enabled = 1 AND ch.number = :number ORDER BY p.sortOrder LIMIT 1"""
    )
    suspend fun byNumber(number: Int): ChannelEntity?
    @Query("SELECT DISTINCT epgChannelId FROM channels WHERE playlistId = :pid AND epgChannelId != ''")
    suspend fun epgIds(pid: Long): List<String>
    @Query("SELECT * FROM channels WHERE playlistId = :pid") suspend fun allFor(pid: Long): List<ChannelEntity>
    @Query("UPDATE channels SET epgChannelId = :epgId WHERE id = :id") suspend fun setEpgId(id: Long, epgId: String)
    @Query("SELECT urlHash FROM channels WHERE playlistId != :pid") suspend fun hashesExcept(pid: Long): List<String>
}

@Dao
interface MovieDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(list: List<MovieEntity>)
    @Query("DELETE FROM movies WHERE playlistId = :pid") suspend fun deleteFor(pid: Long)
    @Query(
        """SELECT m.* FROM movies m JOIN playlists p ON p.id = m.playlistId WHERE p.enabled = 1
           AND (:cat = '' OR m.category = :cat) AND (:q = '' OR m.name LIKE '%' || :q || '%')
           ORDER BY m.name LIMIT :limit OFFSET :offset"""
    )
    suspend fun page(cat: String, q: String, limit: Int, offset: Int): List<MovieEntity>
    @Query("SELECT * FROM movies WHERE uid = :uid") suspend fun byUid(uid: String): MovieEntity?
    @Update suspend fun update(m: MovieEntity)
}

@Dao
interface SeriesDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(list: List<SeriesEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(s: SeriesEntity): Long
    @Query("DELETE FROM series WHERE playlistId = :pid") suspend fun deleteFor(pid: Long)
    @Query(
        """SELECT s.* FROM series s JOIN playlists p ON p.id = s.playlistId WHERE p.enabled = 1
           AND (:cat = '' OR s.category = :cat) AND (:q = '' OR s.name LIKE '%' || :q || '%')
           ORDER BY s.name LIMIT :limit OFFSET :offset"""
    )
    suspend fun page(cat: String, q: String, limit: Int, offset: Int): List<SeriesEntity>
    @Query("SELECT * FROM series WHERE uid = :uid") suspend fun byUid(uid: String): SeriesEntity?
    @Query("SELECT * FROM series WHERE id = :id") suspend fun get(id: Long): SeriesEntity?
    @Update suspend fun update(s: SeriesEntity)
}

@Dao
interface EpisodeDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(list: List<EpisodeEntity>)
    @Query("SELECT * FROM episodes WHERE seriesId = :sid ORDER BY season, episode") suspend fun forSeries(sid: Long): List<EpisodeEntity>
    @Query("SELECT * FROM episodes WHERE uid = :uid") suspend fun byUid(uid: String): EpisodeEntity?
    @Query("DELETE FROM episodes WHERE seriesId = :sid") suspend fun deleteFor(sid: Long)
}

@Dao
interface RadioDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(list: List<RadioStationEntity>)
    @Query("DELETE FROM radio_stations WHERE playlistId = :pid") suspend fun deleteFor(pid: Long)
    @Query(
        """SELECT r.* FROM radio_stations r JOIN playlists p ON p.id = r.playlistId WHERE p.enabled = 1
           AND (:cat = '' OR r.category = :cat) AND (:q = '' OR r.name LIKE '%' || :q || '%') ORDER BY p.sortOrder, r.id"""
    )
    fun observe(cat: String, q: String): Flow<List<RadioStationEntity>>
    @Query("SELECT * FROM radio_stations WHERE uid = :uid") suspend fun byUid(uid: String): RadioStationEntity?
    @Query("SELECT * FROM radio_stations WHERE playlistId = :pid") suspend fun allFor(pid: Long): List<RadioStationEntity>
}

@Dao
interface EpgDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertChannels(list: List<EpgChannelEntity>)
    @Insert suspend fun insertPrograms(list: List<EpgProgramEntity>)
    @Query("DELETE FROM epg_programs WHERE playlistId = :pid") suspend fun deletePrograms(pid: Long)
    @Query("DELETE FROM epg_channels WHERE playlistId = :pid") suspend fun deleteChannels(pid: Long)
    @Query("DELETE FROM epg_programs WHERE stopMs < :before") suspend fun purgeOlderThan(before: Long)
    @Query("SELECT * FROM epg_channels WHERE playlistId = :pid") suspend fun channels(pid: Long): List<EpgChannelEntity>

    @Query(
        """SELECT * FROM epg_programs WHERE playlistId = :pid AND xmltvId = :xid AND stopMs > :now
           ORDER BY startMs LIMIT :limit"""
    )
    suspend fun upcoming(pid: Long, xid: String, now: Long, limit: Int): List<EpgProgramEntity>

    @Query(
        """SELECT * FROM epg_programs WHERE playlistId = :pid AND xmltvId = :xid
           AND stopMs > :from AND startMs < :to ORDER BY startMs"""
    )
    suspend fun range(pid: Long, xid: String, from: Long, to: Long): List<EpgProgramEntity>

    @Query("SELECT * FROM epg_programs WHERE title LIKE '%' || :q || '%' AND stopMs > :now ORDER BY startMs LIMIT 200")
    suspend fun search(q: String, now: Long): List<EpgProgramEntity>
    @Query("SELECT COUNT(*) FROM epg_programs WHERE playlistId = :pid") suspend fun programCount(pid: Long): Int
    @Query("UPDATE epg_programs SET reminder = :on WHERE id = :id") suspend fun setReminder(id: Long, on: Boolean)
    @Query("SELECT * FROM epg_programs WHERE id = :id") suspend fun program(id: Long): EpgProgramEntity?
}

@Dao
interface LibraryDao {
    @Upsert suspend fun upsertFavorite(f: FavoriteEntity)
    @Query("DELETE FROM favorites WHERE itemType = :type AND itemKey = :key") suspend fun deleteFavorite(type: String, key: String)
    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE itemType = :type AND itemKey = :key)") suspend fun isFavorite(type: String, key: String): Boolean
    @Query("SELECT * FROM favorites ORDER BY addedAt DESC") fun observeFavorites(): Flow<List<FavoriteEntity>>
    @Query("SELECT itemKey FROM favorites WHERE itemType = :type") fun observeFavoriteKeys(type: String): Flow<List<String>>

    @Upsert suspend fun upsertHistory(h: PlaybackHistoryEntity)
    @Query("SELECT * FROM playback_history ORDER BY playedAt DESC LIMIT :limit") fun observeHistory(limit: Int): Flow<List<PlaybackHistoryEntity>>
    @Query("SELECT * FROM playback_history WHERE itemType = :type AND itemKey = :key") suspend fun history(type: String, key: String): PlaybackHistoryEntity?
    @Query("DELETE FROM playback_history") suspend fun clearHistory()

    @Upsert suspend fun putSetting(s: PlaybackSettingsEntity)
    @Query("SELECT value FROM playback_settings WHERE `key` = :key") suspend fun setting(key: String): String?
}

data class UidStatus(val uid: String, val status: String)
data class HealthCount(val playlistId: Long, val status: String, val n: Int)

@Dao
interface HealthDao {
    @Upsert suspend fun upsert(e: StreamHealthEntity)
    @Upsert suspend fun upsertAll(list: List<StreamHealthEntity>)
    @Query("SELECT * FROM stream_health WHERE uid = :uid") suspend fun get(uid: String): StreamHealthEntity?
    @Query("SELECT uid, status FROM stream_health") fun observeStatuses(): Flow<List<UidStatus>>
    @Query("SELECT * FROM stream_health WHERE uid = :uid") fun observe(uid: String): Flow<StreamHealthEntity?>

    /** Counts per playlist, only for items that still exist in the playlist. */
    @Query(
        """SELECT playlistId, status, COUNT(*) AS n FROM stream_health
           WHERE uid IN (SELECT uid FROM channels) OR uid IN (SELECT uid FROM radio_stations)
           GROUP BY playlistId, status"""
    )
    fun observeCounts(): Flow<List<HealthCount>>

    @Query("DELETE FROM stream_health WHERE playlistId = :pid") suspend fun deleteFor(pid: Long)
    @Query("DELETE FROM stream_health") suspend fun clear()
}
