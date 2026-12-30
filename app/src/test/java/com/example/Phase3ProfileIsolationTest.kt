package com.example

import android.content.Context
import android.webkit.WebView
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.db.AmpleAutoPilotDatabase
import com.example.data.local.db.DatabaseMigrations
import com.example.data.repository.RoomActivityLogRepository
import com.example.data.repository.RoomSessionRepository
import com.example.domain.model.BrowserSession
import com.example.engine.browser.ProfileStorageModel
import com.example.engine.profile.ProfileOperationResult
import com.example.engine.profile.ProfileStorageStatus
import com.example.engine.profile.WebKitProfileBridge
import com.example.engine.profile.WebKitProfileNaming
import com.example.engine.webview.AndroidWebViewBrowserEngine
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 3 automated verification suite (unit + Robolectric JVM tests).
 *
 * IMPORTANT VERIFICATION NOTE:
 * Tests using [RecordingWebKitProfileBridge] verify runtime capability probing, strict
 * WebViewCompat.setProfile() ordering before navigation, LRU pool profile restoration,
 * per-profile cleanup routing, active-WebView deletion guards, and honest fallback logic.
 * Actual on-disk Chromium cookie/localStorage separation across profiles must be verified
 * on a physical Android device running Android System WebView 119+ with MULTI_PROFILE support.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3ProfileIsolationTest {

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
    fun `profile naming generates stable non-default identifiers and validates strictly`() {
        assertEquals("ample_session_1", WebKitProfileNaming.forSessionId(1L))
        assertEquals("ample_session_42", WebKitProfileNaming.forSessionId(42L))

        assertTrue(WebKitProfileNaming.isValidManagedProfileName("ample_session_7"))
        assertFalse(WebKitProfileNaming.isValidManagedProfileName("Default"))
        assertFalse(WebKitProfileNaming.isValidManagedProfileName("default"))
        assertFalse(WebKitProfileNaming.isValidManagedProfileName(""))
        assertFalse(WebKitProfileNaming.isValidManagedProfileName("ample_session_0"))
        assertFalse(WebKitProfileNaming.isValidManagedProfileName("ample_session_-1"))
        assertFalse(WebKitProfileNaming.isValidManagedProfileName("../escape"))

        // Preserves valid persisted name; falls back to derived name if blank or invalid
        assertEquals("ample_session_9", WebKitProfileNaming.resolveForSession(9L, "ample_session_9"))
        assertEquals("ample_session_9", WebKitProfileNaming.resolveForSession(9L, ""))
        assertEquals("ample_session_9", WebKitProfileNaming.resolveForSession(9L, "Default"))
    }

    @Test
    fun `runtime capability detection reports isolated vs shared vs unsupported honestly`() {
        val supportedBridge = RecordingWebKitProfileBridge(supported = true)
        val isolatedEngine = AndroidWebViewBrowserEngine(context, profileBridge = supportedBridge)
        val isolatedStatus = isolatedEngine.inspectStatus()
        assertTrue(isolatedEngine.isMultiProfileSupported())
        assertTrue(isolatedStatus.supportsIsolation)
        assertFalse(isolatedStatus.supportsFingerprintProtection)
        assertEquals(ProfileStorageModel.ISOLATED_CONTAINER, isolatedStatus.storageModel)
        assertEquals(ProfileStorageStatus.ISOLATED_STORAGE, isolatedStatus.storageStatus)

        val unsupportedBridge = RecordingWebKitProfileBridge(supported = false)
        val fallbackEngine = AndroidWebViewBrowserEngine(context, profileBridge = unsupportedBridge)
        val fallbackStatus = fallbackEngine.inspectStatus()
        assertFalse(fallbackEngine.isMultiProfileSupported())
        assertFalse(fallbackStatus.supportsIsolation)
        assertFalse(fallbackStatus.supportsFingerprintProtection)
        assertEquals(ProfileStorageModel.SHARED_PROCESS_WEBVIEW, fallbackStatus.storageModel)
        assertEquals(ProfileStorageStatus.SHARED_STORAGE, fallbackStatus.storageStatus)

        val throwingBridge = RecordingWebKitProfileBridge(supported = false, throwOnProbe = true)
        val errorEngine = AndroidWebViewBrowserEngine(context, profileBridge = throwingBridge)
        val errorStatus = errorEngine.inspectStatus()
        assertFalse(errorStatus.supportsIsolation)
        assertEquals(ProfileStorageModel.SHARED_PROCESS_WEBVIEW, errorStatus.storageModel)
        assertEquals(ProfileStorageStatus.UNSUPPORTED, errorStatus.storageStatus)
    }

    @Test
    fun `multiple tabs in same session share profile while different sessions get distinct profiles`() = runTest {
        val bridge = RecordingWebKitProfileBridge(supported = true)
        val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)

        // Two tabs inside Session 10
        engine.obtainViewportView(context, tabId = 101L, sessionId = 10L, initialUrl = "https://one.example", initialTitle = "Tab 1")
        engine.obtainViewportView(context, tabId = 102L, sessionId = 10L, initialUrl = "https://two.example", initialTitle = "Tab 2")

        // One tab inside Session 20
        engine.obtainViewportView(context, tabId = 201L, sessionId = 20L, initialUrl = "https://three.example", initialTitle = "Tab 3")

        val tab101Profile = engine.assignedProfileForTab(101L)
        val tab102Profile = engine.assignedProfileForTab(102L)
        val tab201Profile = engine.assignedProfileForTab(201L)

        assertEquals("ample_session_10", tab101Profile)
        assertEquals("ample_session_10", tab102Profile)
        assertEquals("ample_session_20", tab201Profile)
        assertNotEquals(tab101Profile, tab201Profile)

        assertEquals(ProfileStorageStatus.ISOLATED_STORAGE, engine.getSessionStorageStatus(10L))
        assertEquals(ProfileStorageStatus.ISOLATED_STORAGE, engine.getSessionStorageStatus(20L))

        engine.releaseSession(10L)
        engine.releaseSession(20L)
    }

    @Test
    fun `setWebViewProfile is strictly called BEFORE navigation and re-applied after LRU eviction`() = runTest {
        val events = mutableListOf<String>()
        val bridge = RecordingWebKitProfileBridge(supported = true, eventLog = events)
        val engine = AndroidWebViewBrowserEngine(
            context = context,
            profileBridge = bridge,
            webViewFactory = { ctx ->
                object : WebView(ctx) {
                    override fun loadUrl(url: String) {
                        events.add("loadUrl:$url")
                        super.loadUrl(url)
                    }
                }
            }
        )

        // Enable low-memory mode (max 1 live WebView) to force deterministic LRU eviction
        engine.configureLowMemoryMode(true)

        engine.obtainViewportView(
            hostContext = context,
            tabId = 1L,
            sessionId = 5L,
            initialUrl = "https://first.example",
            initialTitle = "First",
            profileName = "ample_session_5"
        )
        val firstSetIdx = events.indexOf("setProfile:ample_session_5")
        val firstLoadIdx = events.indexOf("loadUrl:https://first.example")
        assertTrue("setProfile must be recorded", firstSetIdx >= 0)
        assertTrue("loadUrl must be recorded", firstLoadIdx >= 0)
        assertTrue(
            "WebViewCompat.setProfile() MUST execute before loadUrl()",
            firstSetIdx < firstLoadIdx
        )

        // Open a tab in Session 6 -> evicts Session 5 tab from the 1-slot LRU pool
        engine.obtainViewportView(
            hostContext = context,
            tabId = 2L,
            sessionId = 6L,
            initialUrl = "https://second.example",
            initialTitle = "Second",
            profileName = "ample_session_6"
        )
        assertEquals(1, engine.activeLiveWebViewCount())
        assertEquals("ample_session_6", engine.assignedProfileForTab(2L))
        assertNull(engine.assignedProfileForTab(1L))

        // Re-open evicted tab 1 -> MUST recreate WebView and re-apply ample_session_5 BEFORE restoring/loading
        val beforeRecreateCount = events.count { it == "setProfile:ample_session_5" }
        engine.obtainViewportView(
            hostContext = context,
            tabId = 1L,
            sessionId = 5L,
            initialUrl = "https://first.example",
            initialTitle = "First"
        )
        val afterRecreateCount = events.count { it == "setProfile:ample_session_5" }
        assertEquals(beforeRecreateCount + 1, afterRecreateCount)
        assertEquals("ample_session_5", engine.assignedProfileForTab(1L))

        engine.releaseSession(5L)
        engine.releaseSession(6L)
    }

    @Test
    fun `profile-specific cookie and web storage cleanup targets only the specified profile`() {
        val bridge = RecordingWebKitProfileBridge(supported = true)
        val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)

        engine.prepareSessionProfile(1L)
        engine.prepareSessionProfile(2L)

        var cookieResult: ProfileOperationResult? = null
        engine.clearProfileCookies(1L, "ample_session_1") { cookieResult = it }
        assertTrue(cookieResult is ProfileOperationResult.Success)
        assertEquals(listOf("ample_session_1"), bridge.clearedCookieProfiles)

        val storageResult = engine.clearProfileWebStorage(1L, "ample_session_1")
        assertTrue(storageResult is ProfileOperationResult.Success)
        assertEquals(listOf("ample_session_1"), bridge.clearedStorageProfiles)

        // Session 2 profile was never touched
        assertFalse("ample_session_2" in bridge.clearedCookieProfiles)
        assertFalse("ample_session_2" in bridge.clearedStorageProfiles)
    }

    @Test
    fun `profile deletion blocks while WebViews are active and succeeds after releasing them`() {
        val bridge = RecordingWebKitProfileBridge(supported = true)
        val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)

        engine.obtainViewportView(context, tabId = 11L, sessionId = 3L, initialUrl = "https://a.example", initialTitle = "A")
        assertEquals(1, engine.activeWebViewCountForSession(3L))

        // Attempting deletion while WebView is still open MUST be blocked safely
        val blocked = engine.deleteProfileData(
            sessionId = 3L,
            profileName = "ample_session_3",
            releaseActiveWebViewsFirst = false
        )
        assertTrue(blocked is ProfileOperationResult.BlockedActiveWebViews)
        assertEquals(1, (blocked as ProfileOperationResult.BlockedActiveWebViews).activeCount)
        assertTrue(bridge.deletedProfiles.isEmpty())

        // Explicitly releasing WebViews first succeeds and deletes the profile
        val deleted = engine.deleteProfileData(
            sessionId = 3L,
            profileName = "ample_session_3",
            releaseActiveWebViewsFirst = true
        )
        assertTrue(deleted is ProfileOperationResult.Success)
        assertEquals(0, engine.activeWebViewCountForSession(3L))
        assertEquals(listOf("ample_session_3"), bridge.deletedProfiles)
    }

    @Test
    fun `unsupported fallback never calls isolated ProfileStore cleanup or wipes shared cookies on session delete`() {
        val bridge = RecordingWebKitProfileBridge(supported = false)
        val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)

        engine.obtainViewportView(context, tabId = 55L, sessionId = 8L, initialUrl = "https://fallback.example", initialTitle = "Fallback")
        assertNull(engine.assignedProfileForTab(55L))
        assertEquals(ProfileStorageStatus.SHARED_STORAGE, engine.getSessionStorageStatus(8L))

        var cookieResult: ProfileOperationResult? = null
        engine.clearProfileCookies(8L, "ample_session_8") { cookieResult = it }
        assertTrue(cookieResult is ProfileOperationResult.UnsupportedFallback)
        assertTrue(bridge.clearedCookieProfiles.isEmpty())

        val storageResult = engine.clearProfileWebStorage(8L, "ample_session_8")
        assertTrue(storageResult is ProfileOperationResult.UnsupportedFallback)
        assertTrue(bridge.clearedStorageProfiles.isEmpty())

        // Deleting a session in fallback mode releases its WebViews but does NOT call deleteProfile
        val deleteResult = engine.deleteProfileData(8L, "ample_session_8", releaseActiveWebViewsFirst = true)
        assertTrue(deleteResult is ProfileOperationResult.UnsupportedFallback)
        assertEquals(0, engine.activeWebViewCountForSession(8L))
        assertTrue(bridge.deletedProfiles.isEmpty())
    }

    @Test
    fun `room session repository persists deterministic webkit profile name and storage mode`() = runTest {
        val logRepo = RoomActivityLogRepository(db.activityLogDao())
        val repo = RoomSessionRepository(db.browserSessionDao(), db.sessionTabDao(), logRepo)

        val id = repo.createSession(
            BrowserSession(name = "Isolated Workspace", startUrl = "https://ample.tech")
        )
        val created = repo.getSessionById(id)
        assertEquals("ample_session_$id", created?.webkitProfileName)

        repo.updateSessionProfileMetadata(
            sessionId = id,
            profileName = "ample_session_$id",
            storageMode = ProfileStorageStatus.ISOLATED_STORAGE.storageModeKey
        )
        val updated = repo.getSessionById(id)
        assertEquals("ample_session_$id", updated?.webkitProfileName)
        assertEquals("ISOLATED_STORAGE", updated?.storageMode)
    }

    @Test
    fun `chained room migration v1 to v2 to v3 to v4 preserves rows and backfills profile names`() {
        val dbName = "migration_v1_v4_${System.nanoTime()}.db"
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
                        CREATE TABLE IF NOT EXISTS `session_tabs` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `session_id` INTEGER NOT NULL,
                            `title` TEXT NOT NULL,
                            `url` TEXT NOT NULL,
                            `sort_order` INTEGER NOT NULL,
                            `is_active` INTEGER NOT NULL,
                            `created_at_millis` INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `browser_sessions`
                        (`id`, `name`, `start_url`, `user_agent_preset`, `proxy_profile_id`, `status`, `notes`, `created_at_millis`, `updated_at_millis`)
                        VALUES (17, 'Pre-Phase3 Session', 'https://ample.tech', 'Android Mobile Standard', NULL, 'ACTIVE', 'Migrated', 1000, 1000)
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        val helper = factory.create(config)
        val sqliteDb = helper.writableDatabase
        DatabaseMigrations.MIGRATION_1_2.migrate(sqliteDb)
        DatabaseMigrations.MIGRATION_2_3.migrate(sqliteDb)
        DatabaseMigrations.MIGRATION_3_4.migrate(sqliteDb)

        sqliteDb.query("SELECT name, webkit_profile_name, storage_mode FROM browser_sessions WHERE id = 17")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Pre-Phase3 Session", cursor.getString(0))
                assertEquals("ample_session_17", cursor.getString(1))
                assertEquals("UNASSIGNED", cursor.getString(2))
            }

        helper.close()
        context.deleteDatabase(dbName)
    }

    private class RecordingWebKitProfileBridge(
        private val supported: Boolean,
        private val throwOnProbe: Boolean = false,
        private val eventLog: MutableList<String> = mutableListOf()
    ) : WebKitProfileBridge {
        val createdProfiles = linkedSetOf<String>()
        val assignedProfiles = mutableMapOf<WebView, String>()
        val clearedCookieProfiles = mutableListOf<String>()
        val clearedStorageProfiles = mutableListOf<String>()
        val deletedProfiles = mutableListOf<String>()

        override fun isMultiProfileSupported(): Boolean {
            if (throwOnProbe) throw IllegalStateException("Simulated WebKit probe failure")
            return supported
        }

        override fun getOrCreateProfile(profileName: String): Boolean {
            if (!supported) return false
            createdProfiles.add(profileName)
            eventLog.add("getOrCreate:$profileName")
            return true
        }

        override fun setWebViewProfile(webView: WebView, profileName: String): Boolean {
            if (!supported) return false
            assignedProfiles[webView] = profileName
            eventLog.add("setProfile:$profileName")
            return true
        }

        override fun getWebViewProfileName(webView: WebView): String? =
            if (supported) assignedProfiles[webView] else null

        override fun clearProfileCookies(profileName: String, onComplete: (Boolean) -> Unit): Boolean {
            if (!supported) return false
            clearedCookieProfiles.add(profileName)
            onComplete(true)
            return true
        }

        override fun clearProfileWebStorage(profileName: String): Boolean {
            if (!supported) return false
            clearedStorageProfiles.add(profileName)
            return true
        }

        override fun deleteProfile(profileName: String): Boolean {
            if (!supported) return false
            deletedProfiles.add(profileName)
            createdProfiles.remove(profileName)
            return true
        }

        override fun getAllProfileNames(): List<String> = createdProfiles.toList()
    }
}
