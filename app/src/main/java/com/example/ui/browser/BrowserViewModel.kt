package com.example.ui.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.ActivitySeverity
import com.example.domain.model.BrowserSession
import com.example.domain.model.SessionTab
import com.example.domain.repository.ActivityLogRepository
import com.example.domain.repository.SessionRepository
import com.example.domain.repository.SettingsRepository
import com.example.engine.EngineResult
import com.example.engine.EngineStatus
import com.example.engine.WebBrowserEngine
import com.example.engine.browser.BrowserTabRuntimeState
import com.example.engine.browser.BrowserUrlValidator
import com.example.engine.browser.UrlValidationResult
import com.example.engine.profile.ProfileOperationResult
import com.example.engine.profile.ProfileStorageStatus
import com.example.ui.state.UiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BrowserWorkspaceData(
    val session: BrowserSession,
    val tabs: List<SessionTab>,
    val activeTab: SessionTab?,
    val activeTabRuntime: BrowserTabRuntimeState?,
    val engineStatus: EngineStatus,
    val profileName: String,
    val storageStatus: ProfileStorageStatus
)

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModel(
    private val sessionId: Long,
    private val sessionRepository: SessionRepository,
    private val settingsRepository: SettingsRepository,
    private val activityLogRepository: ActivityLogRepository,
    private val browserEngine: WebBrowserEngine
) : ViewModel() {

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _addressError = MutableStateFlow<String?>(null)
    val addressError: StateFlow<String?> = _addressError.asStateFlow()

    private val _sessionStorageStatus = MutableStateFlow(
        browserEngine.getSessionStorageStatus(sessionId)
    )

    private val retryTrigger = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            runCatching {
                val existing = sessionRepository.getSessionById(sessionId)
                val profileName = browserEngine.getSessionProfileName(
                    sessionId = sessionId,
                    persistedName = existing?.webkitProfileName
                )
                val status = browserEngine.prepareSessionProfile(
                    sessionId = sessionId,
                    persistedName = profileName
                )
                _sessionStorageStatus.value = status
                sessionRepository.updateSessionProfileMetadata(
                    sessionId = sessionId,
                    profileName = profileName,
                    storageMode = status.storageModeKey
                )
                sessionRepository.markSessionOpened(sessionId)
            }
        }
        viewModelScope.launch {
            settingsRepository.observeSettings().collect { settings ->
                browserEngine.configureLowMemoryMode(settings.lowMemoryMode)
            }
        }
        browserEngine.setMetadataPersistenceCallback { tabId, title, url, canGoBack, canGoForward ->
            viewModelScope.launch {
                runCatching {
                    sessionRepository.updateTabMetadata(
                        tabId = tabId,
                        title = title,
                        url = url,
                        canGoBack = canGoBack,
                        canGoForward = canGoForward
                    )
                }
            }
        }
    }

    val uiState: StateFlow<UiState<BrowserWorkspaceData>> = retryTrigger
        .flatMapLatest {
            combine(
                sessionRepository.observeSessionById(sessionId),
                sessionRepository.observeTabsForSession(sessionId),
                _sessionStorageStatus
            ) { session, tabs, liveStatus -> Triple(session, tabs, liveStatus) }
                .flatMapLatest { (session, tabs, liveStatus) ->
                    if (session == null) {
                        flowOf(UiState.Error("Session #$sessionId could not be found in local storage."))
                    } else {
                        val profileName = browserEngine.getSessionProfileName(
                            sessionId = session.id,
                            persistedName = session.webkitProfileName
                        )
                        val resolvedStatus = browserEngine.getSessionStorageStatus(session.id)
                            .takeIf { it != liveStatus } ?: liveStatus
                        val resolvedActiveTab = resolveActiveTab(session, tabs)
                        if (resolvedActiveTab == null) {
                            flowOf(
                                UiState.Success(
                                    BrowserWorkspaceData(
                                        session = session,
                                        tabs = tabs,
                                        activeTab = null,
                                        activeTabRuntime = null,
                                        engineStatus = browserEngine.inspectStatus(),
                                        profileName = profileName,
                                        storageStatus = resolvedStatus
                                    )
                                )
                            )
                        } else {
                            browserEngine.observeTabState(
                                tabId = resolvedActiveTab.id,
                                sessionId = session.id,
                                initialUrl = resolvedActiveTab.url,
                                initialTitle = resolvedActiveTab.title
                            ).combine(flowOf(resolvedActiveTab)) { runtime, activeTab ->
                                val latestStatus = browserEngine.getSessionStorageStatus(session.id)
                                UiState.Success(
                                    BrowserWorkspaceData(
                                        session = session,
                                        tabs = tabs,
                                        activeTab = activeTab,
                                        activeTabRuntime = runtime,
                                        engineStatus = browserEngine.inspectStatus(),
                                        profileName = profileName,
                                        storageStatus = latestStatus
                                    )
                                ) as UiState<BrowserWorkspaceData>
                            }
                        }
                    }
                }
                .catch { error ->
                    emit(UiState.Error(error.message ?: "Unable to initialize browser session."))
                }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = UiState.Loading
        )

    fun retry() {
        retryTrigger.value += 1
    }

    fun navigateToAddress(rawInput: String) {
        when (val validated = BrowserUrlValidator.validateAndNormalize(rawInput)) {
            is UrlValidationResult.Invalid -> {
                _addressError.value = validated.reason
                return
            }
            is UrlValidationResult.Valid -> {
                _addressError.value = null
                val currentData = (uiState.value as? UiState.Success)?.data
                val activeTab = currentData?.activeTab
                if (activeTab == null) {
                    createNewTab(initialUrl = validated.normalizedUrl)
                } else {
                    when (val result = browserEngine.loadUrl(activeTab.id, validated.normalizedUrl)) {
                        is EngineResult.Failure -> _addressError.value = result.message
                        is EngineResult.NotImplementedInPhase1 -> _snackbarMessage.value = result.reason
                        is EngineResult.Success -> Unit
                    }
                }
            }
        }
    }

    fun goBack() {
        val activeTabId = currentActiveTabId() ?: return
        browserEngine.goBack(activeTabId)
    }

    fun goForward() {
        val activeTabId = currentActiveTabId() ?: return
        browserEngine.goForward(activeTabId)
    }

    fun reload() {
        val activeTabId = currentActiveTabId() ?: return
        browserEngine.reload(activeTabId)
    }

    fun stopLoading() {
        val activeTabId = currentActiveTabId() ?: return
        browserEngine.stopLoading(activeTabId)
    }

    fun dismissError() {
        val activeTabId = currentActiveTabId() ?: return
        browserEngine.dismissError(activeTabId)
    }

    fun clearPendingDownload() {
        val activeTabId = currentActiveTabId() ?: return
        browserEngine.clearPendingDownload(activeTabId)
    }

    fun createNewTab(initialUrl: String? = null) {
        viewModelScope.launch {
            runCatching {
                val session = sessionRepository.getSessionById(sessionId) ?: return@runCatching
                val rawUrl = initialUrl ?: session.startUrl.ifBlank { "https://example.org" }
                val targetUrl = when (val validated = BrowserUrlValidator.validateAndNormalize(rawUrl)) {
                    is UrlValidationResult.Valid -> validated.normalizedUrl
                    is UrlValidationResult.Invalid -> "about:blank"
                }
                val newTabId = sessionRepository.addTab(
                    SessionTab(
                        sessionId = sessionId,
                        title = "New Tab",
                        url = targetUrl,
                        isActive = true
                    )
                )
                browserEngine.openTab(
                    session = session,
                    tab = SessionTab(
                        id = newTabId,
                        sessionId = sessionId,
                        title = "New Tab",
                        url = targetUrl,
                        isActive = true
                    )
                )
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Unable to create new tab."
            }
        }
    }

    fun switchTab(tabId: Long) {
        viewModelScope.launch {
            runCatching {
                sessionRepository.setActiveTab(sessionId, tabId)
                browserEngine.resumeTab(tabId)
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Unable to switch tabs."
            }
        }
    }

    fun closeTab(tabId: Long) {
        viewModelScope.launch {
            runCatching {
                browserEngine.releaseTab(tabId)
                val nextTabId = sessionRepository.closeTabAndSelectNext(sessionId, tabId)
                if (nextTabId != null) {
                    browserEngine.resumeTab(nextTabId)
                }
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Unable to close tab."
            }
        }
    }

    fun closeAllTabs() {
        viewModelScope.launch {
            runCatching {
                browserEngine.releaseSession(sessionId)
                sessionRepository.closeAllTabs(sessionId)
            }.onSuccess {
                _snackbarMessage.value = "Closed all tabs in this session."
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Unable to close tabs."
            }
        }
    }

    fun clearProfileCookies() {
        val currentData = (uiState.value as? UiState.Success)?.data
        val profileName = currentData?.profileName
            ?: browserEngine.getSessionProfileName(sessionId)
        browserEngine.clearProfileCookies(sessionId, profileName) { result ->
            viewModelScope.launch {
                when (result) {
                    is ProfileOperationResult.Success -> {
                        activityLogRepository.log(
                            category = "PROFILE",
                            message = result.message,
                            severity = ActivitySeverity.INFO
                        )
                        _snackbarMessage.value = result.message
                    }
                    is ProfileOperationResult.UnsupportedFallback -> {
                        _snackbarMessage.value = result.reason
                    }
                    is ProfileOperationResult.BlockedActiveWebViews -> {
                        _snackbarMessage.value = result.reason
                    }
                    is ProfileOperationResult.Failure -> {
                        activityLogRepository.log(
                            category = "PROFILE",
                            message = result.reason,
                            severity = ActivitySeverity.ERROR
                        )
                        _snackbarMessage.value = result.reason
                    }
                }
            }
        }
    }

    fun clearProfileWebStorage() {
        val currentData = (uiState.value as? UiState.Success)?.data
        val profileName = currentData?.profileName
            ?: browserEngine.getSessionProfileName(sessionId)
        val result = browserEngine.clearProfileWebStorage(sessionId, profileName)
        viewModelScope.launch {
            when (result) {
                is ProfileOperationResult.Success -> {
                    activityLogRepository.log(
                        category = "PROFILE",
                        message = result.message,
                        severity = ActivitySeverity.INFO
                    )
                    _snackbarMessage.value = result.message
                }
                is ProfileOperationResult.UnsupportedFallback -> {
                    _snackbarMessage.value = result.reason
                }
                is ProfileOperationResult.BlockedActiveWebViews -> {
                    _snackbarMessage.value = result.reason
                }
                is ProfileOperationResult.Failure -> {
                    activityLogRepository.log(
                        category = "PROFILE",
                        message = result.reason,
                        severity = ActivitySeverity.ERROR
                    )
                    _snackbarMessage.value = result.reason
                }
            }
        }
    }

    fun clearSharedBrowsingData() {
        browserEngine.clearSharedBrowsingData {
            viewModelScope.launch {
                activityLogRepository.log(
                    category = "BROWSER",
                    message = "Cleared shared process WebView cookies, cache, and site data (all sessions)",
                    severity = ActivitySeverity.WARNING
                )
                _snackbarMessage.value = "Cleared shared WebView cookies and site data across all sessions."
            }
        }
    }

    fun showMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun clearAddressError() {
        _addressError.value = null
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        browserEngine.setMetadataPersistenceCallback(null)
        browserEngine.pauseEngine()
        super.onCleared()
    }

    private fun currentActiveTabId(): Long? =
        (uiState.value as? UiState.Success)?.data?.activeTab?.id

    companion object {
        internal fun resolveActiveTab(
            session: BrowserSession,
            tabs: List<SessionTab>
        ): SessionTab? {
            if (tabs.isEmpty()) return null
            return tabs.firstOrNull { it.id == session.activeTabId }
                ?: tabs.firstOrNull { it.isActive }
                ?: tabs.first()
        }

        fun provideFactory(
            sessionId: Long,
            sessionRepository: SessionRepository,
            settingsRepository: SettingsRepository,
            activityLogRepository: ActivityLogRepository,
            browserEngine: WebBrowserEngine
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BrowserViewModel(
                    sessionId = sessionId,
                    sessionRepository = sessionRepository,
                    settingsRepository = settingsRepository,
                    activityLogRepository = activityLogRepository,
                    browserEngine = browserEngine
                ) as T
            }
        }
    }
}
