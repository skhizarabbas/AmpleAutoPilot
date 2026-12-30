package com.example.engine

import com.example.domain.model.BrowserSession
import com.example.domain.model.SessionTab
import com.example.engine.browser.BrowserTabRuntimeState
import com.example.engine.browser.ProfileStorageModel
import com.example.engine.profile.ProfileOperationResult
import com.example.engine.profile.ProfileStorageStatus
import kotlinx.coroutines.flow.StateFlow

/**
 * Decoupled contract for browser runtime implementations.
 * Kept strictly separated from Jetpack Compose UI and ViewModels so future phases
 * can plug in WebView, GeckoView, or custom runtime adapters without changing UI layers.
 */
interface BrowserEngine {
    val engineId: String
    val displayName: String

    fun inspectStatus(): EngineStatus

    suspend fun prepareSession(session: BrowserSession): EngineResult<Unit>

    suspend fun openTab(session: BrowserSession, tab: SessionTab): EngineResult<Unit>

    suspend fun releaseSession(sessionId: Long): EngineResult<Unit>
}

/**
 * Extended Phase 2/3 runtime interface implemented by real interactive browser engines
 * while keeping UI and ViewModels completely decoupled from Android WebView internals.
 */
interface WebBrowserEngine : BrowserEngine {
    fun observeTabState(
        tabId: Long,
        sessionId: Long,
        initialUrl: String = "about:blank",
        initialTitle: String = "New Tab"
    ): StateFlow<BrowserTabRuntimeState>

    fun loadUrl(tabId: Long, rawUrl: String): EngineResult<String>

    fun goBack(tabId: Long): EngineResult<Unit>

    fun goForward(tabId: Long): EngineResult<Unit>

    fun reload(tabId: Long): EngineResult<Unit>

    fun stopLoading(tabId: Long): EngineResult<Unit>

    fun dismissError(tabId: Long)

    fun clearPendingDownload(tabId: Long)

    fun releaseTab(tabId: Long)

    fun pauseEngine()

    fun resumeTab(tabId: Long)

    fun configureLowMemoryMode(enabled: Boolean)

    fun clearSharedBrowsingData(onComplete: (Boolean) -> Unit)

    fun setMetadataPersistenceCallback(
        callback: ((tabId: Long, title: String, url: String, canGoBack: Boolean, canGoForward: Boolean) -> Unit)?
    )

    // Phase 3: AndroidX WebKit Multi-Profile isolation & lifecycle APIs
    fun isMultiProfileSupported(): Boolean

    fun getSessionStorageStatus(sessionId: Long): ProfileStorageStatus

    fun getSessionProfileName(sessionId: Long, persistedName: String? = null): String

    fun prepareSessionProfile(sessionId: Long, persistedName: String? = null): ProfileStorageStatus

    fun clearProfileCookies(
        sessionId: Long,
        profileName: String,
        onComplete: (ProfileOperationResult) -> Unit
    )

    fun clearProfileWebStorage(sessionId: Long, profileName: String): ProfileOperationResult

    fun deleteProfileData(
        sessionId: Long,
        profileName: String,
        releaseActiveWebViewsFirst: Boolean = false
    ): ProfileOperationResult

    fun activeWebViewCountForSession(sessionId: Long): Int
}

enum class EngineReadiness(val label: String) {
    PLANNED_PHASE_2("Interface Only · Phase 2+"),
    READY("Active · Phase 3 Runtime"),
    DEGRADED("Degraded")
}

data class EngineStatus(
    val engineId: String,
    val displayName: String,
    val readiness: EngineReadiness,
    val summary: String,
    val supportsIsolation: Boolean = false,
    val supportsFingerprintProtection: Boolean = false,
    val storageModel: ProfileStorageModel = ProfileStorageModel.UNINITIALIZED,
    val storageStatus: ProfileStorageStatus = ProfileStorageStatus.SHARED_STORAGE
)

sealed interface EngineResult<out T> {
    data class Success<T>(val data: T) : EngineResult<T>
    data class NotImplementedInPhase1(val reason: String) : EngineResult<Nothing>
    data class Failure(val message: String, val cause: Throwable? = null) : EngineResult<Nothing>
}
