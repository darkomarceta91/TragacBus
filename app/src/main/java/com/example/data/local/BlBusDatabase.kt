package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [RouteEntity::class, StopEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class BlBusDatabase : RoomDatabase() {
    abstract fun routeDao(): RouteDao
    abstract fun stopDao(): StopDao

    companion object {
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE routes_cache ADD COLUMN operator TEXT")
                db.execSQL("ALTER TABLE routes_cache ADD COLUMN lineGroup TEXT")
                db.execSQL("ALTER TABLE routes_cache ADD COLUMN dataSource TEXT")
                db.execSQL(
                    "ALTER TABLE routes_cache ADD COLUMN completenessStatus TEXT NOT NULL DEFAULT 'VERIFIED'"
                )
                db.execSQL(
                    "ALTER TABLE routes_cache ADD COLUMN hasGpsCoverage INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL("ALTER TABLE routes_cache ADD COLUMN officialStopCount INTEGER")
                db.execSQL("ALTER TABLE routes_cache ADD COLUMN officialDurationMin INTEGER")
                db.execSQL("ALTER TABLE routes_cache ADD COLUMN timetablePdfUrl TEXT")
                db.execSQL("ALTER TABLE routes_cache ADD COLUMN reviewNote TEXT")
            }
        }

        @Volatile
        private var instance: BlBusDatabase? = null

        fun getInstance(context: Context): BlBusDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BlBusDatabase::class.java,
                    "blbus_cache.db",
                ).addMigrations(MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
