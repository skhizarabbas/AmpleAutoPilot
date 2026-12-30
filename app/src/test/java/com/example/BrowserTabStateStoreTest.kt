package com.example

import com.example.engine.browser.BrowserError
import com.example.engine.browser.BrowserTabStateStore
import com.example.engine.browser.PendingDownloadInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabStateStoreTest {

    @Test
    fun `tracks page start progress title finish and history flags accurately`() {
        val store = BrowserTabStateStore()
        val stateFlow = store.getOrCreate(tabId = 10L, sessionId = 1L, initialUrl = "https://example.org")

        assertEquals("https://example.org", stateFlow.value.currentUrl)
        assertTrue(stateFlow.value.isSecureHttps)
        assertFalse(stateFlow.value.isLoading)

        store.onPageStarted(tabId = 10L, url = "https://example.org/docs", canGoBack = true, canGoForward = false)
        assertTrue(stateFlow.value.isLoading)
        assertTrue(stateFlow.value.canGoBack)
        assertFalse(stateFlow.value.canGoForward)

        store.onProgressChanged(tabId = 10L, progress = 65)
        assertEquals(65, stateFlow.value.progress)
        assertTrue(stateFlow.value.isLoading)

        store.onTitleReceived(tabId = 10L, title = "Documentation")
        assertEquals("Documentation", stateFlow.value.title)

        store.onPageFinished(
            tabId = 10L,
            url = "https://example.org/docs",
            title = "Documentation · Example",
            canGoBack = true,
            canGoForward = false
        )
        assertEquals(100, stateFlow.value.progress)
        assertFalse(stateFlow.value.isLoading)
        assertEquals("Documentation · Example", stateFlow.value.title)
    }

    @Test
    fun `ssl and network errors stop loading clear security badge and can be cleared on retry`() {
        val store = BrowserTabStateStore()
        val flow = store.getOrCreate(tabId = 20L, sessionId = 1L, initialUrl = "https://badssl.test")

        store.onPageStarted(20L, "https://badssl.test", canGoBack = false, canGoForward = false)
        store.onError(
            20L,
            BrowserError.SslError(
                url = "https://badssl.test",
                primaryErrorCode = 3,
                description = "Untrusted certificate authority."
            )
        )

        assertFalse(flow.value.isLoading)
        assertFalse(flow.value.isSecureHttps)
        assertTrue(flow.value.error is BrowserError.SslError)

        store.clearError(20L)
        assertNull(flow.value.error)

        store.onError(
            20L,
            BrowserError.NetworkError(
                url = "https://offline.test",
                errorCode = -2,
                description = "ERR_NAME_NOT_RESOLVED"
            )
        )
        assertTrue(flow.value.error is BrowserError.NetworkError)

        store.setPendingDownload(
            20L,
            PendingDownloadInfo("https://example.org/report.pdf", "report.pdf", "application/pdf", 1024L)
        )
        assertNotNull(flow.value.pendingDownload)
        store.setPendingDownload(20L, null)
        assertNull(flow.value.pendingDownload)
    }

    @Test
    fun `removing tab and session cleans up state entries without leaking`() {
        val store = BrowserTabStateStore()
        store.getOrCreate(tabId = 1L, sessionId = 100L)
        store.getOrCreate(tabId = 2L, sessionId = 100L)
        store.getOrCreate(tabId = 3L, sessionId = 200L)
        assertEquals(3, store.activeTabCount())

        store.removeTab(1L)
        assertEquals(2, store.activeTabCount())
        assertNull(store.snapshot(1L))

        store.removeSession(100L)
        assertEquals(1, store.activeTabCount())
        assertNull(store.snapshot(2L))
        assertNotNull(store.snapshot(3L))
    }
}
