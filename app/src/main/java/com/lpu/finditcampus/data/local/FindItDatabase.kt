package com.lpu.finditcampus.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lpu.finditcampus.data.local.dao.ItemDao
import com.lpu.finditcampus.data.local.entity.ItemEntity

@Database(
    entities = [ItemEntity::class],
    version = 2,
    exportSchema = false
)
abstract class FindItDatabase : RoomDatabase() {

    abstract fun itemDao(): ItemDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE items ADD COLUMN imagesJson TEXT NOT NULL DEFAULT '[]'"
                )
                db.execSQL(
                    """
                    UPDATE items
                    SET imagesJson = '[{"url":"' ||
                        replace(replace(imageUrl, '\', '\\'), '"', '\"') ||
                        '","storagePath":"' ||
                        replace(replace(storagePath, '\', '\\'), '"', '\"') ||
                        '"}]'
                    WHERE imageUrl != '' OR storagePath != ''
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: FindItDatabase? = null

        fun getInstance(context: Context): FindItDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    FindItDatabase::class.java,
                    "findit_campus_db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
