package com.smartiptv.multiplayer.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

@Database(
    entities = [
        PlaylistEntity::class, CategoryEntity::class, ChannelEntity::class, MovieEntity::class, SeriesEntity::class,
        EpisodeEntity::class, RadioStationEntity::class, EpgChannelEntity::class, EpgProgramEntity::class,
        FavoriteEntity::class, PlaybackHistoryEntity::class, PlaybackSettingsEntity::class,
    ],
    version = 1,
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

    companion object {
        /**
         * Schema migrations. Version 1 is the first release; add
         * `Migration(1, 2) { db -> db.execSQL(...) }` here for every schema
         * change (schemas are exported to app/schemas for review/tests).
         */
        val MIGRATIONS: Array<Migration> = arrayOf()

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "smart_iptv.db")
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
