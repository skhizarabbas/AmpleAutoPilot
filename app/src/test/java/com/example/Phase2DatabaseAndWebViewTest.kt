package com.example

import android.content.Context
import android.content.MutableContextWrapper
import android.net.http.SslError
import android.webkit.WebSettings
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
import com.example.domain.model.SessionTab
import com.example.engine.EngineReadiness
import com.example.engine.browser.BrowserError
import com.example.engine.browser.BrowserTabStateStore
import com.example.engine.browser.ProfileStorageModel
import com.example.engine.webview.AndroidWebViewBrowserEngine
import com.example.engine.webview.SafeDownloadHelper
import com.example.engine.webview.SecureAutoPilotWebViewClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class Phase2DatabaseAndWebViewTest {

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
    fun `chained migration v1 to v2 to v3 preserves existing sessions and tabs`() {
        val dbName = "migration_v1_v3_${System.nanoTime()}.db"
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
                        VALUES (10, 'Legacy Workspace', 'https://ample.tech', 'Android Mobile Standard', NULL, 'ACTIVE', 'Phase 1 row', 1000, 1000)
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `session_tabs`
                        (`id`, `session_id`, `title`, `url`, `sort_order`, `is_active`, `created_at_millis`)
                        VALUES (50, 10, 'Ample Home', 'https://ample.tech', 0, 1, 1000)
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

        sqliteDb.query("SELECT name, profile_group, is_pinned, active_tab_id, last_opened_at_millis FROM browser_sessions WHERE id = 10")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Legacy Workspace", cursor.getString(0))
                assertEquals("Default", cursor.getString(1))
                assertEquals(0, cursor.getInt(2))
                assertTrue(cursor.isNull(3))
                assertTrue(cursor.isNull(4))
            }

        sqliteDb.query("SELECT title, can_go_back, can_go_forward, last_visited_at_millis FROM session_tabs WHERE id = 50")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Ample Home", cursor.getString(0))
                assertEquals(0, cursor.getInt(1))
                assertEquals(0, cursor.getInt(2))
                assertEquals(0L, cursor.getLong(3))
            }

        helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `room session repository persists active tab switches metadata updates and close-all`() = runTest {
        val logRepo = RoomActivityLogRepository(db.activityLogDao())
        val repo = RoomSessionRepository(db.browserSessionDao(), db.sessionTabDao(), logRepo)

        val sessionId = repo.createSession(
            BrowserSession(name = "Browser QA", startUrl = "https://example.org")
        )
        val createdSession = repo.getSessionById(sessionId)
        assertNotNull(createdSession?.activeTabId)
        val tab1Id = createdSession!!.activeTabId!!

        val tab2Id = repo.addTab(
            SessionTab(sessionId = sessionId, title = "Second", url = "https://example.com", isActive = true)
        )
        assertEquals(tab2Id, repo.getSessionById(sessionId)?.activeTabId)

        // Verify exclusive is_active flag
        val tabsAfterAdd = repo.observeTabsForSession(sessionId).first()
        assertEquals(1, tabsAfterAdd.count { it.isActive })
        assertTrue(tabsAfterAdd.first { it.id == tab2Id }.isActive)

        // Update navigation metadata for tab 2
        repo.updateTabMetadata(
            tabId = tab2Id,
            title = "Example Domain",
            url = "https://example.com/about",
            canGoBack = true,
            canGoForward = false
        )
        val updatedTab2 = repo.getTabsForSessionOnce(sessionId).first { it.id == tab2Id }
        assertEquals("Example Domain", updatedTab2.title)
        assertEquals("https://example.com/about", updatedTab2.url)
        assertTrue(updatedTab2.canGoBack)
        assertFalse(updatedTab2.canGoForward)

        // Close active tab 2 -> falls back cleanly to tab 1
        val nextActive = repo.closeTabAndSelectNext(sessionId, tab2Id)
        assertEquals(tab1Id, nextActive)
        assertEquals(tab1Id, repo.getSessionById(sessionId)?.activeTabId)

        // Close all tabs -> leaves 0 tabs and null activeTabId
        repo.closeAllTabs(sessionId)
        assertTrue(repo.getTabsForSessionOnce(sessionId).isEmpty())
        assertNull(repo.getSessionById(sessionId)?.activeTabId)
    }

    @Test
    fun `android webview engine enforces bounded LRU pool low-memory cap and leak-free detach`() = runTest {
        val engine = AndroidWebViewBrowserEngine(context)
        val status = engine.inspectStatus()
        assertEquals(EngineReadiness.READY, status.readiness)
        assertEquals(ProfileStorageModel.SHARED_PROCESS_WEBVIEW, status.storageModel)
        assertFalse(status.supportsIsolation)
        assertFalse(status.supportsFingerprintProtection)

        // Standard mode caps live WebViews at 3
        val v1 = engine.obtainViewportView(context, tabId = 1L, sessionId = 1L, initialUrl = "https://one.example", initialTitle = "1")
        val v2 = engine.obtainViewportView(context, tabId = 2L, sessionId = 1L, initialUrl = "https://two.example", initialTitle = "2")
        val v3 = engine.obtainViewportView(context, tabId = 3L, sessionId = 1L, initialUrl = "https://three.example", initialTitle = "3")
        val v4 = engine.obtainViewportView(context, tabId = 4L, sessionId = 1L, initialUrl = "https://four.example", initialTitle = "4")
        assertTrue(engine.activeLiveWebViewCount() <= 3)

        // Detaching swaps MutableContextWrapper back to applicationContext to avoid Activity leaks
        engine.detachViewportView(v4)
        val wrapper = v4.context as MutableContextWrapper
        assertEquals(context.applicationContext, wrapper.baseContext)

        // Low-memory mode evicts down to 1 live WebView
        engine.configureLowMemoryMode(true)
        assertTrue(engine.activeLiveWebViewCount() <= 1)

        // Releasing session destroys remaining live WebViews
        engine.releaseSession(1L)
        assertEquals(0, engine.activeLiveWebViewCount())
        assertNotNull(v1)
        assertNotNull(v2)
        assertNotNull(v3)
    }

    @Test
    fun `ssl errors strictly cancel connection and clear https security state`() {
        val stateStore = BrowserTabStateStore()
        stateStore.getOrCreate(tabId = 77L, sessionId = 1L, initialUrl = "https://expired.badssl.com")
        val client = SecureAutoPilotWebViewClient(
            tabId = 77L,
            appContext = context,
            stateStore = stateStore,
            onMetadataPersist = { _, _, _, _, _ -> },
            onRendererGone = { _, _, _ -> }
        )

        var canceled = false
        client.handleSslError(
            failingUrl = "https://expired.badssl.com",
            primaryError = SslError.SSL_EXPIRED,
            cancelConnection = { canceled = true }
        )

        assertTrue("SSL error connection MUST be canceled", canceled)
        val state = stateStore.snapshot(77L)
        assertTrue(state?.error is BrowserError.SslError)
        assertFalse(state?.isSecureHttps ?: true)
    }

    @Test
    fun `webview engine applies hardened security settings without file or mixed content access`() {
        val engine = AndroidWebViewBrowserEngine(context)
        val view = engine.obtainViewportView(
            hostContext = context,
            tabId = 99L,
            sessionId = 9L,
            initialUrl = "https://example.org",
            initialTitle = "Example"
        ) as WebView

        assertTrue(view.settings.javaScriptEnabled)
        assertFalse(view.settings.allowFileAccess)
        assertFalse(view.settings.allowContentAccess)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, view.settings.mixedContentMode)
        engine.releaseTab(99L)
    }

    @Test
    fun `safe download helper sanitizes path traversal filenames`() {
        val sanitized = SafeDownloadHelper.sanitizeFilename(
            rawUrl = "https://example.org/files/../../evil.apk",
            contentDisposition = "attachment; filename=\"../../secret/report.pdf\"",
            mimeType = "application/pdf"
        )
        assertFalse(sanitized.contains(".."))
        assertFalse(sanitized.contains("/"))
        assertFalse(sanitized.contains("\\"))
        assertTrue(sanitized.isNotBlank())
    }
}
