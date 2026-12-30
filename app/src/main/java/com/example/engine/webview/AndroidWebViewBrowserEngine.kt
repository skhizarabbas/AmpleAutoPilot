package com.example.engine.webview

import android.content.Context
import android.content.MutableContextWrapper
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import com.example.domain.model.BrowserSession
import com.example.domain.model.SessionTab
import com.example.engine.EngineReadiness
import com.example.engine.EngineResult
import com.example.engine.EngineStatus
import com.example.engine.WebBrowserEngine
import com.example.engine.browser.BrowserError
import com.example.engine.browser.BrowserTabRuntimeState
import com.example.engine.browser.BrowserTabStateStore
import com.example.engine.browser.BrowserUrlValidator
import com.example.engine.browser.ProfileStorageModel
import com.example.engine.browser.UrlValidationResult
import kotlinx.coroutines.flow.StateFlow

/**
 * Android View-hosting bridge so Compose UI can embed a browser viewport
 * without directly referencing android.webkit.WebView, WebSettings, or WebViewClient.
 */
interface AndroidBrowserViewportHost {
    fun obtainViewportView(
        hostContext: Context,
        tabId: Long,
        sessionId: Long,
        initialUrl: String,
        initialTitle: String
    ): View

    fun detachViewportView(view: View)
}

/**
 * Concrete Phase 2 BrowserEngine built on Android System WebView.
 *
 * Key architectural properties:
 * - Strictly decoupled from Jetpack Compose UI and ViewModels.
 * - Uses MutableContextWrapper(applicationContext) so Activity references are never leaked.
 * - Enforces a bounded LRU pool of live WebViews (3 in standard mode, 1 in low-memory mode)
 *   for mid-range Android devices (e.g., Redmi Note 14), persisting/restoring WebView Bundles
 *   across evictions and tab switches.
 * - Honestly reports SHARED_PROCESS_WEBVIEW storage model (supportsIsolation = false).
 */
class AndroidWebViewBrowserEngine(
    context: Context,
    private val stateStore: BrowserTabStateStore = BrowserTabStateStore()
) : WebBrowserEngine, AndroidBrowserViewportHost {

    private val appContext = context.applicationContext

    private data class LiveWebViewEntry(
        val tabId: Long,
        val sessionId: Long,
        val contextWrapper: MutableContextWrapper,
        val webView: WebView,
        var hasLoadedInitialUrl: Boolean = false
    )

    // LinkedHashMap in access-order acts as a deterministic LRU cache of live WebViews
    private val liveWebViews = LinkedHashMap<Long, LiveWebViewEntry>(4, 0.75f, true)
    private val savedBundles = HashMap<Long, Bundle>()

    @Volatile
    private var maxLiveWebViews: Int = DEFAULT_MAX_LIVE_WEBVIEWS

    @Volatile
    private var lowMemoryMode: Boolean = false

    @Volatile
    private var metadataCallback: ((Long, String, String, Boolean, Boolean) -> Unit)? = null

    override val engineId: String = "ample-android-webview-v2"
    override val displayName: String = "Android WebView Runtime"

    override fun inspectStatus(): EngineStatus = EngineStatus(
        engineId = engineId,
        displayName = displayName,
        readiness = EngineReadiness.READY,
        summary = "Active HTTP/HTTPS WebView runtime with strict TLS verification and bounded tab pool. Uses shared single-process CookieManager/WebStorage (sessions are not isolated).",
        supportsIsolation = false,
        supportsFingerprintProtection = false,
        storageModel = ProfileStorageModel.SHARED_PROCESS_WEBVIEW
    )

    override suspend fun prepareSession(session: BrowserSession): EngineResult<Unit> {
        return EngineResult.Success(Unit)
    }

    override suspend fun openTab(session: BrowserSession, tab: SessionTab): EngineResult<Unit> {
        stateStore.getOrCreate(
            tabId = tab.id,
            sessionId = session.id,
            initialUrl = tab.url,
            initialTitle = tab.title
        )
        return EngineResult.Success(Unit)
    }

    override suspend fun releaseSession(sessionId: Long): EngineResult<Unit> {
        val tabIds = synchronized(liveWebViews) {
            liveWebViews.values.filter { it.sessionId == sessionId }.map { it.tabId }
        }
        tabIds.forEach { destroyWebViewEntry(it, dropSavedBundle = true) }
        stateStore.removeSession(sessionId)
        return EngineResult.Success(Unit)
    }

    override fun observeTabState(
        tabId: Long,
        sessionId: Long,
        initialUrl: String,
        initialTitle: String
    ): StateFlow<BrowserTabRuntimeState> {
        return stateStore.getOrCreate(tabId, sessionId, initialUrl, initialTitle)
    }

    override fun obtainViewportView(
        hostContext: Context,
        tabId: Long,
        sessionId: Long,
        initialUrl: String,
        initialTitle: String
    ): View {
        stateStore.getOrCreate(tabId, sessionId, initialUrl, initialTitle)

        val entry = synchronized(liveWebViews) {
            liveWebViews[tabId]?.also { existing ->
                existing.contextWrapper.baseContext = hostContext
                (existing.webView.parent as? ViewGroup)?.removeView(existing.webView)
            } ?: createWebViewEntryLocked(hostContext, tabId, sessionId, initialUrl)
        }

        if (!entry.hasLoadedInitialUrl) {
            entry.hasLoadedInitialUrl = true
            val savedState = savedBundles.remove(tabId)
            val restored = if (savedState != null) {
                entry.webView.restoreState(savedState) != null
            } else {
                false
            }
            if (!restored) {
                val targetUrl = stateStore.snapshot(tabId)?.currentUrl ?: initialUrl
                loadNormalizedInternal(tabId, entry.webView, targetUrl)
            }
        }

        entry.webView.onResume()
        return entry.webView
    }

    override fun detachViewportView(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
        synchronized(liveWebViews) {
            liveWebViews.values.firstOrNull { it.webView === view }?.let { entry ->
                // Swap back to applicationContext immediately so Activity cannot be retained
                entry.contextWrapper.baseContext = appContext
                entry.webView.onPause()
            }
        }
    }

    override fun loadUrl(tabId: Long, rawUrl: String): EngineResult<String> {
        return when (val result = BrowserUrlValidator.validateAndNormalize(rawUrl)) {
            is UrlValidationResult.Invalid -> {
                stateStore.onError(
                    tabId,
                    BrowserError.InvalidUrl(url = rawUrl, description = result.reason)
                )
                EngineResult.Failure(result.reason)
            }
            is UrlValidationResult.Valid -> {
                stateStore.clearError(tabId)
                val webView = synchronized(liveWebViews) { liveWebViews[tabId]?.webView }
                if (webView != null) {
                    webView.loadUrl(result.normalizedUrl)
                } else {
                    stateStore.onPageStarted(
                        tabId = tabId,
                        url = result.normalizedUrl,
                        canGoBack = false,
                        canGoForward = false
                    )
                }
                EngineResult.Success(result.normalizedUrl)
            }
        }
    }

    override fun goBack(tabId: Long): EngineResult<Unit> {
        val webView = synchronized(liveWebViews) { liveWebViews[tabId]?.webView }
            ?: return EngineResult.Failure("Tab renderer is not active.")
        if (!webView.canGoBack()) {
            return EngineResult.Failure("No back history available.")
        }
        stateStore.clearError(tabId)
        webView.goBack()
        return EngineResult.Success(Unit)
    }

    override fun goForward(tabId: Long): EngineResult<Unit> {
        val webView = synchronized(liveWebViews) { liveWebViews[tabId]?.webView }
            ?: return EngineResult.Failure("Tab renderer is not active.")
        if (!webView.canGoForward()) {
            return EngineResult.Failure("No forward history available.")
        }
        stateStore.clearError(tabId)
        webView.goForward()
        return EngineResult.Success(Unit)
    }

    override fun reload(tabId: Long): EngineResult<Unit> {
        val entry = synchronized(liveWebViews) { liveWebViews[tabId] }
            ?: return EngineResult.Failure("Tab renderer is not active.")
        stateStore.clearError(tabId)
        val currentUrl = stateStore.snapshot(tabId)?.currentUrl
        if (entry.webView.url.isNullOrBlank() && !currentUrl.isNullOrBlank()) {
            loadNormalizedInternal(tabId, entry.webView, currentUrl)
        } else {
            entry.webView.reload()
        }
        return EngineResult.Success(Unit)
    }

    override fun stopLoading(tabId: Long): EngineResult<Unit> {
        val webView = synchronized(liveWebViews) { liveWebViews[tabId]?.webView }
        webView?.stopLoading()
        stateStore.onStopped(tabId)
        return EngineResult.Success(Unit)
    }

    override fun dismissError(tabId: Long) {
        stateStore.clearError(tabId)
    }

    override fun clearPendingDownload(tabId: Long) {
        stateStore.setPendingDownload(tabId, null)
    }

    override fun releaseTab(tabId: Long) {
        destroyWebViewEntry(tabId, dropSavedBundle = true)
        stateStore.removeTab(tabId)
    }

    override fun pauseEngine() {
        synchronized(liveWebViews) {
            liveWebViews.values.forEach { entry ->
                entry.webView.onPause()
                entry.contextWrapper.baseContext = appContext
            }
        }
    }

    override fun resumeTab(tabId: Long) {
        synchronized(liveWebViews) {
            liveWebViews[tabId]?.webView?.onResume()
        }
    }

    override fun configureLowMemoryMode(enabled: Boolean) {
        lowMemoryMode = enabled
        maxLiveWebViews = if (enabled) LOW_MEMORY_MAX_LIVE_WEBVIEWS else DEFAULT_MAX_LIVE_WEBVIEWS
        synchronized(liveWebViews) {
            evictExcessWebViewsLocked(keepTabId = null)
        }
    }

    override fun clearSharedBrowsingData(onComplete: (Boolean) -> Unit) {
        runCatching {
            CookieManager.getInstance().removeAllCookies { cleared ->
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                synchronized(liveWebViews) {
                    liveWebViews.values.forEach { entry ->
                        entry.webView.clearCache(true)
                        entry.webView.clearFormData()
                    }
                }
                onComplete(cleared)
            }
        }.onFailure {
            onComplete(false)
        }
    }

    override fun setMetadataPersistenceCallback(
        callback: ((tabId: Long, title: String, url: String, canGoBack: Boolean, canGoForward: Boolean) -> Unit)?
    ) {
        metadataCallback = callback
    }

    fun activeLiveWebViewCount(): Int = synchronized(liveWebViews) { liveWebViews.size }

    private fun createWebViewEntryLocked(
        hostContext: Context,
        tabId: Long,
        sessionId: Long,
        initialUrl: String
    ): LiveWebViewEntry {
        evictExcessWebViewsLocked(keepTabId = tabId)

        val wrapper = MutableContextWrapper(hostContext)
        val webView = WebView(wrapper).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            WebViewSecurityConfigurator.applyHardenedSettings(this, lowMemoryMode)
            webViewClient = SecureAutoPilotWebViewClient(
                tabId = tabId,
                appContext = appContext,
                stateStore = stateStore,
                onMetadataPersist = { id, title, url, back, fwd ->
                    metadataCallback?.invoke(id, title, url, back, fwd)
                },
                onRendererGone = { id, url, didCrash ->
                    destroyWebViewEntry(id, dropSavedBundle = false)
                    stateStore.onError(id, BrowserError.RenderProcessGone(url, didCrash))
                }
            )
            webChromeClient = SecureAutoPilotWebChromeClient(
                tabId = tabId,
                stateStore = stateStore
            )
            attachSafeDownloadListener(this, tabId, stateStore)
        }

        val entry = LiveWebViewEntry(
            tabId = tabId,
            sessionId = sessionId,
            contextWrapper = wrapper,
            webView = webView,
            hasLoadedInitialUrl = false
        )
        liveWebViews[tabId] = entry
        stateStore.getOrCreate(tabId, sessionId, initialUrl)
        return entry
    }

    private fun loadNormalizedInternal(tabId: Long, webView: WebView, rawUrl: String) {
        when (val result = BrowserUrlValidator.validateAndNormalize(rawUrl)) {
            is UrlValidationResult.Valid -> webView.loadUrl(result.normalizedUrl)
            is UrlValidationResult.Invalid -> stateStore.onError(
                tabId,
                BrowserError.InvalidUrl(rawUrl, result.reason)
            )
        }
    }

    private fun evictExcessWebViewsLocked(keepTabId: Long?) {
        while (liveWebViews.size >= maxLiveWebViews) {
            val eldestKey = liveWebViews.keys.firstOrNull { it != keepTabId } ?: break
            val entry = liveWebViews.remove(eldestKey) ?: break
            val bundle = Bundle()
            runCatching { entry.webView.saveState(bundle) }
            savedBundles[eldestKey] = bundle
            disposeWebView(entry)
        }
    }

    private fun destroyWebViewEntry(tabId: Long, dropSavedBundle: Boolean) {
        val entry = synchronized(liveWebViews) { liveWebViews.remove(tabId) }
        if (dropSavedBundle) {
            savedBundles.remove(tabId)
        }
        if (entry != null) {
            disposeWebView(entry)
        }
    }

    private fun disposeWebView(entry: LiveWebViewEntry) {
        runCatching {
            entry.webView.stopLoading()
            entry.webView.onPause()
            (entry.webView.parent as? ViewGroup)?.removeView(entry.webView)
            entry.contextWrapper.baseContext = appContext
            entry.webView.webChromeClient = null
            entry.webView.setDownloadListener(null)
            entry.webView.removeAllViews()
            entry.webView.destroy()
        }
    }

    companion object {
        private const val DEFAULT_MAX_LIVE_WEBVIEWS = 3
        private const val LOW_MEMORY_MAX_LIVE_WEBVIEWS = 1
    }
}
