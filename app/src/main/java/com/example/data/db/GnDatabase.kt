package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DownloadTaskEntity::class,
        DownloadSegmentEntity::class,
        SniffedMediaEntity::class,
        MediaJobEntity::class
    ],
    version = 3,
    exportSchema = false
)
@TypeConverters(GnTypeConverters::class)
abstract class GnDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun sniffedMediaDao(): SniffedMediaDao
    abstract fun mediaJobDao(): MediaJobDao

    companion object {
        @Volatile
        private var instance: GnDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN taskMode TEXT NOT NULL DEFAULT 'DIRECT'")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN audioSourceUrl TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN extractAudioAfterDownload INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN headersJson TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN sourcePageUrl TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN preferredHeight INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun getInstance(context: Context): GnDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    GnDatabase::class.java,
                    "gn_downloader.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigration(dropAllTables = false)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
