package com.example.data.local.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.example.data.local.db.dao.ActivityLogDao
import com.example.data.local.db.dao.AppSettingsDao
import com.example.data.local.db.dao.AutomationScheduleDao
import com.example.data.local.db.dao.BrowserSessionDao
import com.example.data.local.db.dao.ProxyProfileDao
import com.example.data.local.db.dao.SessionTabDao
import com.example.data.local.db.entity.ActivityLogEntity
import com.example.data.local.db.entity.AppSettingsEntity
import com.example.data.local.db.entity.AutomationScheduleEntity
import com.example.data.local.db.entity.BrowserSessionEntity
import com.example.data.local.db.entity.ProxyProfileEntity
import com.example.data.local.db.entity.SessionTabEntity

@Database(
    entities = [
        BrowserSessionEntity::class,
        SessionTabEntity::class,
        ProxyProfileEntity::class,
        AutomationScheduleEntity::class,
        ActivityLogEntity::class,
        AppSettingsEntity::class
    ],
    version = 3,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AmpleAutoPilotDatabase : RoomDatabase() {
    abstract fun browserSessionDao(): BrowserSessionDao
    abstract fun sessionTabDao(): SessionTabDao
    abstract fun proxyProfileDao(): ProxyProfileDao
    abstract fun automationScheduleDao(): AutomationScheduleDao
    abstract fun activityLogDao(): ActivityLogDao
    abstract fun appSettingsDao(): AppSettingsDao

    companion object {
        const val DATABASE_NAME = "ample_autopilot.db"

        @Volatile
        private var INSTANCE: AmpleAutoPilotDatabase? = null

        fun getInstance(context: Context): AmpleAutoPilotDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AmpleAutoPilotDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
