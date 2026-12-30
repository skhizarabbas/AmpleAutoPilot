package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.db.AmpleAutoPilotDatabase
import com.example.data.local.db.DatabaseMigrations
import com.example.data.local.db.entity.ActivityLogEntity
import com.example.data.local.db.entity.AppSettingsEntity
import com.example.data.local.db.entity.AutomationScheduleEntity
import com.example.data.local.db.entity.BrowserSessionEntity
import com.example.data.local.db.entity.ProxyProfileEntity
import com.example.data.local.db.entity.SessionTabEntity
import com.example.domain.model.ActivitySeverity
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SessionStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AmpleAutoPilotDatabaseTest {

    private lateinit var context: Context
    private lateinit var db: AmpleAutoPilotDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AmpleAutoPilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `browserSession and sessionTab CRUD search and cascade delete work correctly`() = runTest {
        val sessionId = db.browserSessionDao().insert(
            BrowserSessionEntity(
                name = "Release Monitor",
                startUrl = "https://releases.ample.tech",
                profileGroup = "Ops",
                status = SessionStatus.ACTIVE,
                isPinned = true
            )
        )
        db.sessionTabDao().insert(
            SessionTabEntity(
                sessionId = sessionId,
                title = "Build Status",
                url = "https://releases.ample.tech/builds",
                sortOrder = 0
            )
        )
        db.sessionTabDao().insert(
            SessionTabEntity(
                sessionId = sessionId,
                title = "Changelog",
                url = "https://releases.ample.tech/changelog",
                sortOrder = 1
            )
        )

        val queried = db.browserSessionDao()
            .observeSessionsWithTabCount(query = "Ops", status = SessionStatus.ACTIVE)
            .first()
        assertEquals(1, queried.size)
        assertEquals(2, queried.first().tabCount)

        // Delete parent session -> child tabs must cascade delete
        db.browserSessionDao().deleteById(sessionId)
        val remainingTabs = db.sessionTabDao().observeTabsForSession(sessionId).first()
        assertTrue(remainingTabs.isEmpty())
    }

    @Test
    fun `proxyProfile automationSchedule activityLog and appSettings DAOs persist reliably`() = runTest {
        val proxyId = db.proxyProfileDao().upsert(
            ProxyProfileEntity(
                name = "Lab SOCKS5",
                host = "10.0.0.5",
                port = 1080,
                protocol = ProxyProtocol.SOCKS5
            )
        )
        assertTrue(proxyId > 0)
        assertEquals(1, db.proxyProfileDao().observeAll().first().size)

        val sessionId = db.browserSessionDao().insert(
            BrowserSessionEntity(
                name = "Scheduled Target",
                startUrl = "https://example.org",
                proxyProfileId = proxyId
            )
        )
        val scheduleId = db.automationScheduleDao().upsert(
            AutomationScheduleEntity(
                name = "Hourly Check",
                targetSessionId = sessionId,
                intervalMinutes = 60,
                isEnabled = true
            )
        )
        assertTrue(scheduleId > 0)
        assertEquals(1, db.automationScheduleDao().observeEnabledCount().first())

        // Deleting target session sets schedule target_session_id to NULL rather than deleting schedule
        db.browserSessionDao().deleteById(sessionId)
        val schedules = db.automationScheduleDao().observeAll().first()
        assertEquals(1, schedules.size)
        assertNull(schedules.first().targetSessionId)

        // ActivityLog insert and retention prune
        db.activityLogDao().insert(
            ActivityLogEntity(
                category = "MAINTENANCE",
                message = "Old entry",
                severity = ActivitySeverity.INFO,
                timestampMillis = 1_000L
            )
        )
        db.activityLogDao().insert(
            ActivityLogEntity(
                category = "MAINTENANCE",
                message = "Fresh entry",
                severity = ActivitySeverity.INFO,
                timestampMillis = 50_000L
            )
        )
        val pruned = db.activityLogDao().deleteOlderThan(10_000L)
        assertEquals(1, pruned)
        assertEquals(1, db.activityLogDao().countAll())

        // AppSettings single-row upsert
        db.appSettingsDao().upsert(
            AppSettingsEntity(
                id = 1,
                compactSessionCards = true,
                lowMemoryMode = true,
                activityLogRetentionDays = 30
            )
        )
        val settings = db.appSettingsDao().getSettings()
        assertNotNull(settings)
        assertTrue(settings!!.lowMemoryMode)
        assertEquals(30, settings.activityLogRetentionDays)
    }

    @Test
    fun `migration 1 to 2 adds profile_group and is_pinned columns preserving existing rows`() {
        val dbName = "migration_test_${System.nanoTime()}.db"
        val factory = FrameworkSQLiteOpenHelperFactory()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `browser_sessions` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `name` TEXT NOT NULL,
                            `start_url` TEXT NOT NULL,
                            `user_agent_preset` TEXT NOT NULL,
                            `proxy_profile_id` INTEGER,
                            `status` TEXT NOT NULL,
                            `notes` TEXT NOT NULL,
                            `created_at_millis` INTEGER NOT NULL,
                            `updated_at_millis` INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `browser_sessions`
                        (`id`, `name`, `start_url`, `user_agent_preset`, `proxy_profile_id`, `status`, `notes`, `created_at_millis`, `updated_at_millis`)
                        VALUES (1, 'Legacy Session', 'https://legacy.example.org', 'Android Mobile Standard', NULL, 'ACTIVE', '', 1000, 1000)
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        val helper = factory.create(config)
        val sqliteDb = helper.writableDatabase
        DatabaseMigrations.MIGRATION_1_2.migrate(sqliteDb)

        sqliteDb.query("SELECT name, profile_group, is_pinned FROM browser_sessions WHERE id = 1").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Legacy Session", cursor.getString(0))
            assertEquals("Default", cursor.getString(1))
            assertEquals(0, cursor.getInt(2))
        }

        helper.close()
        context.deleteDatabase(dbName)
    }
}
