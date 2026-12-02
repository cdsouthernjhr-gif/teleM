package com.smartiptv.multiplayer.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** How a playlist was added. */
object SourceType {
    const val URL = "URL"
    const val FILE = "FILE"
    const val TEXT = "TEXT"
    const val XTREAM = "XTREAM"
    const val BUILTIN = "BUILTIN"
}

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val sourceType: String,
    /** URL / content URI / Xtream server. Xtream passwords live in SecureStore. */
    val sourceUri: String = "",
    val xtreamUsername: String = "",
    val epgUrl: String = "",
    val enabled: Boolean = true,
    /** 0 = manual only. */
    val autoRefreshHours: Int = 24,
    val lastRefresh: Long = 0,
    /** OK | ERROR | EMPTY | NEVER */
    val lastStatus: String = "NEVER",
    val lastMessage: String = "",
    val channelCount: Int = 0,
    val movieCount: Int = 0,
    val seriesCount: Int = 0,
    val radioCount: Int = 0,
    val userAgent: String = "",
    val format: String = "",
    val sortOrder: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "categories",
    foreignKeys = [ForeignKey(entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["playlistId", "kind", "name"], unique = true)],
)
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    /** LIVE | MOVIE | SERIES | RADIO */
    val kind: String,
    val name: String,
    val sortIndex: Int = 0,
)

@Entity(
    tableName = "channels",
    foreignKeys = [ForeignKey(entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("playlistId"), Index("groupTitle"), Index("name"), Index("epgChannelId"), Index("urlHash"), Index(value = ["uid"], unique = true)],
)
data class ChannelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Stable id (playlist + URL + name); favourites/history reference it. */
    val uid: String,
    val playlistId: Long,
    val name: String,
    val number: Int = 0,
    val streamUrl: String,
    val logoUrl: String = "",
    val category: String = "",
    val groupTitle: String = "",
    val epgChannelId: String = "",
    val streamType: String = "UNKNOWN",
    val userAgent: String = "",
    val headersJson: String = "",
    val drmScheme: String = "NONE",
    val licenseUrl: String = "",
    val licenseHeadersJson: String = "",
    val catchupType: String = "",
    val catchupDays: Int = 0,
    val catchupSource: String = "",
    val enabled: Boolean = true,
    val lastUpdated: Long = 0,
    val urlHash: String = "",
    val sortIndex: Int = 0,
)

@Entity(
    tableName = "movies",
    foreignKeys = [ForeignKey(entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("playlistId"), Index("name"), Index("category"), Index(value = ["uid"], unique = true)],
)
data class MovieEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uid: String,
    val playlistId: Long,
    val name: String,
    val streamUrl: String,
    val posterUrl: String = "",
    val description: String = "",
    val genre: String = "",
    val year: String = "",
    val durationSec: Long = 0,
    val rating: String = "",
    val category: String = "",
    val userAgent: String = "",
    val headersJson: String = "",
    val drmScheme: String = "NONE",
    val licenseUrl: String = "",
    val licenseHeadersJson: String = "",
    /** Xtream vod id for lazy detail loading (0 = none). */
    val providerId: Long = 0,
    val lastUpdated: Long = 0,
)

@Entity(
    tableName = "series",
    foreignKeys = [ForeignKey(entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("playlistId"), Index("name"), Index(value = ["uid"], unique = true)],
)
data class SeriesEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uid: String,
    val playlistId: Long,
    val name: String,
    val posterUrl: String = "",
    val description: String = "",
    val genre: String = "",
    val year: String = "",
    val category: String = "",
    /** Xtream series id; episodes are fetched on demand when > 0. */
    val providerId: Long = 0,
    val lastUpdated: Long = 0,
)

@Entity(
    tableName = "episodes",
    foreignKeys = [ForeignKey(entity = SeriesEntity::class, parentColumns = ["id"], childColumns = ["seriesId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("seriesId"), Index(value = ["uid"], unique = true)],
)
data class EpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uid: String,
    val seriesId: Long,
    val season: Int,
    val episode: Int,
    val title: String,
    val description: String = "",
    val streamUrl: String,
    val durationSec: Long = 0,
    val posterUrl: String = "",
    val userAgent: String = "",
    val headersJson: String = "",
)

@Entity(
    tableName = "radio_stations",
    foreignKeys = [ForeignKey(entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("playlistId"), Index("category"), Index(value = ["uid"], unique = true)],
)
data class RadioStationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uid: String,
    val playlistId: Long,
    val name: String,
    val streamUrl: String,
    val logoUrl: String = "",
    val category: String = "",
    val userAgent: String = "",
    val headersJson: String = "",
    val lastUpdated: Long = 0,
)

@Entity(
    tableName = "epg_channels",
    foreignKeys = [ForeignKey(entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["playlistId", "xmltvId"], unique = true), Index("normalizedName")],
)
data class EpgChannelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val xmltvId: String,
    val displayName: String,
    val normalizedName: String,
    val iconUrl: String = "",
)

@Entity(
    tableName = "epg_programs",
    foreignKeys = [ForeignKey(entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["playlistId", "xmltvId", "startMs"]), Index("stopMs"), Index("title")],
)
data class EpgProgramEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val xmltvId: String,
    val startMs: Long,
    val stopMs: Long,
    val title: String,
    val description: String = "",
    val category: String = "",
    /** Reminder scheduled for this programme. */
    val reminder: Boolean = false,
)

/** itemType: CHANNEL | MOVIE | SERIES | RADIO ; itemKey = entity uid. */
@Entity(tableName = "favorites", indices = [Index(value = ["itemType", "itemKey"], unique = true)])
data class FavoriteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val itemType: String,
    val itemKey: String,
    val title: String,
    val imageUrl: String = "",
    val addedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "playback_history", indices = [Index(value = ["itemType", "itemKey"], unique = true), Index("playedAt")])
data class PlaybackHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val itemType: String,
    val itemKey: String,
    val title: String,
    val imageUrl: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playedAt: Long = System.currentTimeMillis(),
)

/** Per-item or global player settings (key: "global.aspect", "ch:<uid>.audio" ...). */
@Entity(tableName = "playback_settings")
data class PlaybackSettingsEntity(
    @PrimaryKey val key: String,
    val value: String,
)

/**
 * Last known health of a live channel or radio stream (keyed by the item's stable uid,
 * so the result survives playlist refreshes). Written by the stream health check and
 * by real playback (source = "playback").
 */
@Entity(tableName = "stream_health", indices = [Index("playlistId")])
data class StreamHealthEntity(
    @PrimaryKey val uid: String,
    val playlistId: Long,
    val itemType: String,
    /** HealthStatus name */
    val status: String,
    val detail: String = "",
    val httpCode: Int = 0,
    val latencyMs: Long = 0,
    val checkedAt: Long = 0,
    /** check | playback */
    val source: String = "check",
)
