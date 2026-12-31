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
import com.example.engine.profile.AndroidXWebKitProfileBridge
import com.example.engine.profile.ProfileOperationResult
import com.example.engine.profile.ProfileStorageStatus
import com.example.engine.profile.WebKitProfileBridge
import com.example.engine.profile.WebKitProfileNaming
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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
        initialTitle: String,
        profileName: String? = null
    ): View

    fun detachViewportView(view: View)
}

/**
 * Concrete Phase 2/3 BrowserEngine built on Android System WebView + AndroidX WebKit Multi-Profile.
 *
 * Key architectural properties:
 * - Strictly decoupled from Jetpack Compose UI and ViewModels.
 * - Probes WebViewFeature.MULTI_PROFILE dynamically at runtime via [WebKitProfileBridge].
 * - Assigns each session's dedicated profile via WebViewCompat.setProfile() IMMEDIATELY after
 *   WebView construction and BEFORE hardened settings, clients, restoreState(), or loadUrl().
 * - Preserves the bounded LRU pool (3 in standard mode, 1 in low-memory mode) and always
 *   re-applies the session's profile when a WebView is evicted and later recreated.
 * - Uses profile-specific Profile.getCookieManager() and Profile.getWebStorage() exclusively
 *   for isolated sessions, never default-profile singletons.
 * - Falls back honestly to SHARED_PROCESS_WEBVIEW (supportsIsolation = false) on devices where
 *   MULTI_PROFILE is unsupported or fails at runtime.
 * - Blocks ProfileStore.deleteProfile() if any live WebViews remain bound to that session.
 */
class AndroidWebViewBrowserEngine(
    context: Context,
    private val stateStore: BrowserTabStateStore = BrowserTabStateStore(),
    private val profileBridge: WebKitProfileBridge = AndroidXWebKitProfileBridge(),
    private val webViewFactory: (Context) -> WebView = { WebView(it) }
) : WebBrowserEngine, AndroidBrowserViewportHost {

    private val appContext = context.applicationContext

    private data class LiveWebViewEntry(
        val tabId: Long,
        val sessionId: Long,
        val assignedProfileName: String?,
        val contextWrapper: MutableContextWrapper,
        val webView: WebView,
        var hasLoadedInitialUrl: Boolean = false
    )

    // LinkedHashMap in access-order acts as a deterministic LRU cache of live WebViews
    private val liveWebViews = LinkedHashMap<Long, LiveWebViewEntry>(4, 0.75f, true)
    private val savedBundles = HashMap<Long, Bundle>()
    private val savedBundleSessionIds = HashMap<Long, Long>()

    // Stable per-session profile names and verified runtime storage statuses
    private val sessionProfileNames = ConcurrentHashMap<Long, String>()
    private val sessionStorageStatuses = ConcurrentHashMap<Long, ProfileStorageStatus>()

    @Volatile
    private var maxLiveWebViews: Int = DEFAULT_MAX_LIVE_WEBVIEWS

    @Volatile
    private var lowMemoryMode: Boolean = false

    @Volatile
    private var metadataCallback: ((Long, String, String, Boolean, Boolean) -> Unit)? = null

    override val engineId: String = "ample-android-webview-v3"
    override val displayName: String = "Android WebView Runtime"

    override fun isMultiProfileSupported(): Boolean {
        return runCatching { profileBridge.isMultiProfileSupported() }.getOrDefault(false)
    }

    override fun inspectStatus(): EngineStatus {
        val probeResult = runCatching { profileBridge.isMultiProfileSupported() }
        val multiProfileSupported = probeResult.getOrNull() == true
        val probeFailed = probeResult.isFailure

        return if (multiProfileSupported) {
            EngineStatus(
                engineId = engineId,
                displayName = displayName,
                readiness = EngineReadiness.READY,
                summary = "Active HTTP/HTTPS WebView runtime with AndroidX WebKit Multi-Profile storage isolation (per-session cookies, localStorage, IndexedDB, and site cache). Proxy routing and fingerprint protection are not implemented.",
                supportsIsolation = true,
                supportsFingerprintProtection = false,
                storageModel = ProfileStorageModel.ISOLATED_CONTAINER,
                storageStatus = ProfileStorageStatus.ISOLATED_STORAGE
            )
        } else {
            val status = if (probeFailed) ProfileStorageStatus.UNSUPPORTED else ProfileStorageStatus.SHARED_STORAGE
            EngineStatus(
                engineId = engineId,
                displayName = displayName,
                readiness = EngineReadiness.READY,
                summary = "Active HTTP/HTTPS WebView runtime in shared-process fallback mode. WebViewFeature.MULTI_PROFILE is unavailable on this device, so browser sessions share cookies and website data.",
                supportsIsolation = false,
                supportsFingerprintProtection = false,
                storageModel = ProfileStorageModel.SHARED_PROCESS_WEBVIEW,
                storageStatus = status
            )
        }
    }

    override fun getSessionProfileName(sessionId: Long, persistedName: String?): String {
        val existing = sessionProfileNames[sessionId]
        val resolved = when {
            WebKitProfileNaming.isValidManagedProfileName(persistedName) -> persistedName!!
            existing != null && WebKitProfileNaming.isValidManagedProfileName(existing) -> existing
            else -> WebKitProfileNaming.forSessionId(sessionId)
        }
        sessionProfileNames[sessionId] = resolved
        return resolved
    }

    override fun getSessionStorageStatus(sessionId: Long): ProfileStorageStatus {
        sessionStorageStatuses[sessionId]?.let { return it }
        val probeResult = runCatching { profileBridge.isMultiProfileSupported() }
        return when {
            probeResult.isFailure -> ProfileStorageStatus.UNSUPPORTED
            probeResult.getOrDefault(false) -> ProfileStorageStatus.ISOLATED_STORAGE
            else -> ProfileStorageStatus.SHARED_STORAGE
        }
    }

    override fun prepareSessionProfile(sessionId: Long, persistedName: String?): ProfileStorageStatus {
        val profileName = getSessionProfileName(sessionId, persistedName)
        val probeResult = runCatching { profileBridge.isMultiProfileSupported() }
        if (probeResult.isFailure) {
            sessionStorageStatuses[sessionId] = ProfileStorageStatus.UNSUPPORTED
            return ProfileStorageStatus.UNSUPPORTED
        }
        if (!probeResult.getOrDefault(false)) {
            sessionStorageStatuses[sessionId] = ProfileStorageStatus.SHARED_STORAGE
            return ProfileStorageStatus.SHARED_STORAGE
        }
        val created = runCatching { profileBridge.getOrCreateProfile(profileName) }.getOrDefault(false)
        val status = if (created) {
            ProfileStorageStatus.ISOLATED_STORAGE
        } else {
            ProfileStorageStatus.UNSUPPORTED
        }
        sessionStorageStatuses[sessionId] = status
        return status
    }

    override suspend fun prepareSession(session: BrowserSession): EngineResult<Unit> {
        if (session.id > 0L) {
            prepareSessionProfile(session.id, session.webkitProfileName)
        }
        return EngineResult.Success(Unit)
    }

    override suspend fun openTab(session: BrowserSession, tab: SessionTab): EngineResult<Unit> {
        if (session.id > 0L) {
            getSessionProfileName(session.id, session.webkitProfileName)
        }
        stateStore.getOrCreate(
            tabId = tab.id,
            sessionId = session.id,
            initialUrl = tab.url,
            initialTitle = tab.title
        )
        return EngineResult.Success(Unit)
    }

    override suspend fun releaseSession(sessionId: Long): EngineResult<Unit> {
        releaseSessionWebViewsInternal(sessionId)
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
        initialTitle: String,
        profileName: String?
    ): View {
        val resolvedProfileName = getSessionProfileName(sessionId, profileName)
        stateStore.getOrCreate(tabId, sessionId, initialUrl, initialTitle)

        val entry = synchronized(liveWebViews) {
            liveWebViews[tabId]?.also { existing ->
                existing.contextWrapper.baseContext = hostContext
                (existing.webView.parent as? ViewGroup)?.removeView(existing.webView)
            } ?: createWebViewEntryLocked(
                hostContext = hostContext,
                tabId = tabId,
                sessionId = sessionId,
                initialUrl = initialUrl,
                profileName = resolvedProfileName
            )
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

    /**
     * Explicit shared-storage cleanup used ONLY when MULTI_PROFILE is unavailable
     * and the user confirms wiping data shared across all sessions.
     */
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

    /**
     * Clears cookies ONLY for the target isolated profile using Profile.getCookieManager().
     * Never falls back to default-profile CookieManager.getInstance().
     * Reports [ProfileOperationResult.Success] ONLY when the cookie manager callback returns true,
     * and [ProfileOperationResult.Failure] when it returns false or an exception occurs.
     */
    override fun clearProfileCookies(
        sessionId: Long,
        profileName: String,
        onComplete: (ProfileOperationResult) -> Unit
    ) {
        val completed = AtomicBoolean(false)
        fun completeOnce(result: ProfileOperationResult) {
            if (completed.compareAndSet(false, true)) {
                onComplete(result)
            }
        }

        if (!isMultiProfileSupported()) {
            completeOnce(
                ProfileOperationResult.UnsupportedFallback(
                    "Device WebView does not support MULTI_PROFILE. Use explicit shared data cleanup instead."
                )
            )
            return
        }
        val resolvedName = runCatching {
            getSessionProfileName(sessionId, profileName)
        }.getOrElse { error ->
            completeOnce(
                ProfileOperationResult.Failure(
                    reason = "Invalid profile identifier for session #$sessionId: ${error.message ?: error::class.simpleName}",
                    cause = error
                )
            )
            return
        }

        val invoked = runCatching {
            profileBridge.clearProfileCookies(resolvedName) { removed ->
                runCatching {
                    if (!removed) {
                        completeOnce(
                            ProfileOperationResult.Failure(
                                reason = "Cookie removal did not succeed for isolated profile $resolvedName (cookie manager returned false)."
                            )
                        )
                        return@runCatching
                    }
                    // Clear transient cache/form data only on WebViews belonging to this session
                    synchronized(liveWebViews) {
                        liveWebViews.values
                            .filter { it.sessionId == sessionId }
                            .forEach { entry ->
                                runCatching {
                                    entry.webView.clearCache(true)
                                    entry.webView.clearFormData()
                                }
                            }
                    }
                    completeOnce(
                        ProfileOperationResult.Success(
                            "Cleared cookies for isolated profile $resolvedName."
                        )
                    )
                }.onFailure { callbackError ->
                    completeOnce(
                        ProfileOperationResult.Failure(
                            reason = "Cookie cleanup callback failed for profile $resolvedName: ${callbackError.message ?: callbackError::class.simpleName}",
                            cause = callbackError
                        )
                    )
                }
            }
        }.getOrElse { error ->
            completeOnce(
                ProfileOperationResult.Failure(
                    reason = "Failed to clear cookies for profile $resolvedName: ${error.message ?: error::class.simpleName}",
                    cause = error
                )
            )
            return
        }
        if (!invoked) {
            completeOnce(
                ProfileOperationResult.Failure(
                    reason = "WebKit ProfileStore rejected cookie clear for profile $resolvedName."
                )
            )
        }
    }

    /**
     * Clears website storage (localStorage, IndexedDB, CacheStorage) ONLY for the target
     * isolated profile using Profile.getWebStorage(). Never falls back to WebStorage.getInstance().
     */
    override fun clearProfileWebStorage(
        sessionId: Long,
        profileName: String
    ): ProfileOperationResult {
        if (!isMultiProfileSupported()) {
            return ProfileOperationResult.UnsupportedFallback(
                "Device WebView does not support MULTI_PROFILE. Use explicit shared data cleanup instead."
            )
        }
        val resolvedName = getSessionProfileName(sessionId, profileName)
        return runCatching {
            val cleared = profileBridge.clearProfileWebStorage(resolvedName)
            if (cleared) {
                synchronized(liveWebViews) {
                    liveWebViews.values
                        .filter { it.sessionId == sessionId }
                        .forEach { entry ->
                            runCatching { entry.webView.clearCache(true) }
                        }
                }
                ProfileOperationResult.Success(
                    "Cleared website storage for isolated profile $resolvedName."
                )
            } else {
                ProfileOperationResult.Failure(
                    reason = "WebKit ProfileStore could not clear web storage for profile $resolvedName."
                )
            }
        }.getOrElse { error ->
            val detail = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName ?: "Unknown error"
            ProfileOperationResult.Failure(
                reason = "Failed to clear website storage for profile $resolvedName ($detail).",
                cause = error
            )
        }
    }

    /**
     * Safely deletes an isolated profile's on-disk data.
     * Guards against ProfileStore.deleteProfile() failure when WebViews are still bound to
     * the profile: either returns [ProfileOperationResult.BlockedActiveWebViews] or releases
     * all WebViews for [sessionId] first when [releaseActiveWebViewsFirst] is true.
     * In shared-fallback mode, releases session WebViews without wiping shared storage used by
     * other sessions.
     */
    override fun deleteProfileData(
        sessionId: Long,
        profileName: String,
        releaseActiveWebViewsFirst: Boolean
    ): ProfileOperationResult {
        val resolvedName = getSessionProfileName(sessionId, profileName)
        val activeCount = activeWebViewCountForSession(sessionId)
        if (activeCount > 0 && !releaseActiveWebViewsFirst) {
            return ProfileOperationResult.BlockedActiveWebViews(
                activeCount = activeCount,
                reason = "Cannot delete profile $resolvedName while $activeCount active WebView(s) are open. Close the session tabs first."
            )
        }

        if (activeCount > 0 && releaseActiveWebViewsFirst) {
            releaseSessionWebViewsInternal(sessionId)
        }

        val remainingActive = activeWebViewCountForSession(sessionId)
        if (remainingActive > 0) {
            return ProfileOperationResult.BlockedActiveWebViews(
                activeCount = remainingActive,
                reason = "Could not release all WebViews for profile $resolvedName ($remainingActive still active)."
            )
        }

        if (!isMultiProfileSupported()) {
            sessionProfileNames.remove(sessionId)
            sessionStorageStatuses.remove(sessionId)
            return ProfileOperationResult.UnsupportedFallback(
                "Shared storage mode active: closed session tabs without deleting cookies shared with other sessions."
            )
        }

        return runCatching {
            val deleted = profileBridge.deleteProfile(resolvedName)
            if (deleted) {
                sessionProfileNames.remove(sessionId)
                sessionStorageStatuses.remove(sessionId)
                ProfileOperationResult.Success("Deleted isolated WebKit profile $resolvedName.")
            } else {
                ProfileOperationResult.Failure(
                    reason = "Android WebView ProfileStore refused to delete \"$resolvedName\" (deleteProfile returned false). Close and reopen the app, then delete this session before opening it."
                )
            }
        }.getOrElse { error ->
            runCatching {
                android.util.Log.w(
                    LOG_TAG,
                    "deleteProfileData($resolvedName) failed (${error::class.simpleName}): ${error.message}"
                )
            }
            val causeSummary = buildString {
                append(error::class.simpleName ?: "Error")
                if (!error.message.isNullOrBlank()) {
                    append(": ")
                    append(error.message)
                }
            }
            val reason = if (error is IllegalStateException) {
                "Android WebView still holds isolated profile \"$resolvedName\" loaded in memory from this app session ($causeSummary). Close and reopen Ample AutoPilot, then delete this session before opening it."
            } else {
                "Failed to delete isolated WebKit profile \"$resolvedName\" ($causeSummary)."
            }
            ProfileOperationResult.Failure(
                reason = reason,
                cause = error
            )
        }
    }

    override fun activeWebViewCountForSession(sessionId: Long): Int =
        synchronized(liveWebViews) { liveWebViews.values.count { it.sessionId == sessionId } }

    override fun setMetadataPersistenceCallback(
        callback: ((tabId: Long, title: String, url: String, canGoBack: Boolean, canGoForward: Boolean) -> Unit)?
    ) {
        metadataCallback = callback
    }

    fun activeLiveWebViewCount(): Int = synchronized(liveWebViews) { liveWebViews.size }

    fun assignedProfileForTab(tabId: Long): String? =
        synchronized(liveWebViews) { liveWebViews[tabId]?.assignedProfileName }

    private fun releaseSessionWebViewsInternal(sessionId: Long) {
        val tabIds = synchronized(liveWebViews) {
            val liveTabIds = liveWebViews.values.filter { it.sessionId == sessionId }.map { it.tabId }
            val evictedTabIds = savedBundleSessionIds.entries
                .filter { it.value == sessionId }
                .map { it.key }
            evictedTabIds.forEach { tabId ->
                savedBundles.remove(tabId)
                savedBundleSessionIds.remove(tabId)
            }
            liveTabIds
        }
        tabIds.forEach { destroyWebViewEntry(it, dropSavedBundle = true) }
        stateStore.removeSession(sessionId)
    }

    private fun createWebViewEntryLocked(
        hostContext: Context,
        tabId: Long,
        sessionId: Long,
        initialUrl: String,
        profileName: String
    ): LiveWebViewEntry {
        evictExcessWebViewsLocked(keepTabId = tabId)

        val wrapper = MutableContextWrapper(hostContext)
        val webView = webViewFactory(wrapper)

        // CRITICAL API ORDERING:
        // WebViewCompat.setProfile() MUST run immediately after WebView construction and BEFORE
        // any navigation, settings access, client attachment, or state restoration.
        val assignedProfile = applyProfileBeforeInit(webView, sessionId, profileName)

        webView.apply {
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
            assignedProfileName = assignedProfile,
            contextWrapper = wrapper,
            webView = webView,
            hasLoadedInitialUrl = false
        )
        liveWebViews[tabId] = entry
        stateStore.getOrCreate(tabId, sessionId, initialUrl)
        return entry
    }

    private fun applyProfileBeforeInit(
        webView: WebView,
        sessionId: Long,
        profileName: String
    ): String? {
        val probeResult = runCatching { profileBridge.isMultiProfileSupported() }
        if (probeResult.isFailure) {
            sessionStorageStatuses[sessionId] = ProfileStorageStatus.UNSUPPORTED
            return null
        }
        if (!probeResult.getOrDefault(false)) {
            sessionStorageStatuses[sessionId] = ProfileStorageStatus.SHARED_STORAGE
            return null
        }

        val created = runCatching { profileBridge.getOrCreateProfile(profileName) }.getOrDefault(false)
        if (!created) {
            sessionStorageStatuses[sessionId] = ProfileStorageStatus.UNSUPPORTED
            return null
        }

        val assigned = runCatching {
            profileBridge.setWebViewProfile(webView, profileName)
        }.getOrDefault(false)

        if (!assigned) {
            sessionStorageStatuses[sessionId] = ProfileStorageStatus.UNSUPPORTED
            return null
        }

        val verified = runCatching { profileBridge.getWebViewProfileName(webView) }.getOrNull()
        return if (verified == profileName) {
            sessionStorageStatuses[sessionId] = ProfileStorageStatus.ISOLATED_STORAGE
            verified
        } else {
            sessionStorageStatuses[sessionId] = ProfileStorageStatus.UNSUPPORTED
            null
        }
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
            savedBundleSessionIds[eldestKey] = entry.sessionId
            disposeWebView(entry)
        }
    }

    private fun destroyWebViewEntry(tabId: Long, dropSavedBundle: Boolean) {
        val entry = synchronized(liveWebViews) {
            if (dropSavedBundle) {
                savedBundles.remove(tabId)
                savedBundleSessionIds.remove(tabId)
            }
            liveWebViews.remove(tabId)
        }
        if (entry != null) {
            disposeWebView(entry)
        }
    }

    private fun disposeWebView(entry: LiveWebViewEntry) {
        runCatching {
            entry.webView.stopLoading()
            entry.webView.onPause()
            runCatching { entry.webView.loadUrl("about:blank") }
            (entry.webView.parent as? ViewGroup)?.removeView(entry.webView)
            entry.contextWrapper.baseContext = appContext
            entry.webView.webChromeClient = null
            entry.webView.setDownloadListener(null)
            entry.webView.removeAllViews()
            entry.webView.destroy()
        }
    }

    companion object {
        private const val LOG_TAG = "AmpleProfileDelete"
        private const val DEFAULT_MAX_LIVE_WEBVIEWS = 3
        private const val LOW_MEMORY_MAX_LIVE_WEBVIEWS = 1
    }
}
