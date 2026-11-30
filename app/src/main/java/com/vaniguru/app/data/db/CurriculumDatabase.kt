package com.vaniguru.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Offline curriculum store (docs/KRD.md §4.4): one content table plus an FTS4 index over its
 * title and keywords.
 *
 * Building the database does no I/O; the file is opened lazily by the first DAO call, which
 * Room runs on its own executors. The first-launch seed is written by
 * [RoomCurriculumRepository.awaitSeeded], not by a [RoomDatabase.Callback], so callers can
 * reliably wait for it.
 */
@Database(
    entities = [TopicEntity::class, TopicFtsEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class CurriculumDatabase : RoomDatabase() {

    abstract fun topicDao(): TopicDao

    companion object {
        const val DATABASE_NAME = "vaniguru_curriculum.db"

        fun build(context: Context): CurriculumDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                CurriculumDatabase::class.java,
                DATABASE_NAME,
            )
                // The pack is re-seeded from NcertSeedData, so a schema change may simply drop it.
                .fallbackToDestructiveMigration(true)
                .build()
    }
}
