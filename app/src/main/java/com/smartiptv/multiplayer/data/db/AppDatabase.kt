package com.smartiptv.multiplayer.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PlaylistEntity::class, CategoryEntity::class, ChannelEntity::class, MovieEntity::class, SeriesEntity::class,
        EpisodeEntity::class, RadioStationEntity::class, EpgChannelEntity::class, EpgProgramEntity::class,
        FavoriteEntity::class, PlaybackHistoryEntity::class, PlaybackSettingsEntity::class, StreamHealthEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun playlists(): PlaylistDao
    abstract fun categories(): CategoryDao
    abstract fun channels(): ChannelDao
    abstract fun movies(): MovieDao
    abstract fun series(): SeriesDao
    abstract fun episodes(): EpisodeDao
    abstract fun radio(): RadioDao
    abstract fun epg(): EpgDao
    abstract fun library(): LibraryDao
    abstract fun health(): HealthDao

    companion object {
        /**
         * Schema migrations. Version 1 is the first release; add
         * `Migration(1, 2) { db -> db.execSQL(...) }` here for every schema
         * change (schemas are exported to app/schemas for review/tests).
         */
        /** v2: stream health table (channel online/offline status). */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SQL_CREATE_HEALTH)
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_stream_health_playlistId` ON `stream_health` (`playlistId`)")
            }
        }
        const val SQL_CREATE_HEALTH = "CREATE TABLE IF NOT EXISTS `stream_health` (`uid` TEXT NOT NULL, `playlistId` INTEGER NOT NULL, " +
            "`itemType` TEXT NOT NULL, `status` TEXT NOT NULL, `detail` TEXT NOT NULL, `httpCode` INTEGER NOT NULL, " +
            "`latencyMs` INTEGER NOT NULL, `checkedAt` INTEGER NOT NULL, `source` TEXT NOT NULL, PRIMARY KEY(`uid`))"

        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "smart_iptv.db")
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
