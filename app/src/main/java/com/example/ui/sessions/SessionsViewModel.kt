package com.example.ui.sessions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.ActivitySeverity
import com.example.domain.model.BrowserSession
import com.example.domain.model.InputValidator
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionStatus
import com.example.domain.model.SessionTab
import com.example.domain.model.ValidationResult
import com.example.domain.repository.ActivityLogRepository
import com.example.domain.repository.ProxyRepository
import com.example.domain.repository.SessionRepository
import com.example.domain.repository.SettingsRepository
import com.example.engine.WebBrowserEngine
import com.example.engine.profile.ProfileOperationResult
import com.example.engine.profile.ProfileStorageStatus
import com.example.engine.profile.WebKitProfileNaming
import com.example.ui.state.UiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FailedSessionDeletion(
    val session: BrowserSession,
    val profileName: String,
    val reason: String,
    val title: String = "Profile Cleanup Failed"
)

data class SessionsScreenData(
    val sessions: List<BrowserSession>,
    val proxies: List<ProxyProfile>,
    val compactCards: Boolean,
    val confirmBeforeDelete: Boolean,
    val deviceStorageStatus: ProfileStorageStatus = ProfileStorageStatus.SHARED_STORAGE,
    val deletingSessionIds: Set<Long> = emptySet()
)

@OptIn(ExperimentalCoroutinesApi::class)
class SessionsViewModel(
    private val sessionRepository: SessionRepository,
    private val proxyRepository: ProxyRepository,
    private val settingsRepository: SettingsRepository,
    private val webBrowserEngine: WebBrowserEngine? = null,
    private val activityLogRepository: ActivityLogRepository? = null
) : ViewModel() {

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _statusFilter = MutableStateFlow<SessionStatus?>(null)
    val statusFilter: StateFlow<SessionStatus?> = _statusFilter.asStateFlow()

    private val _expandedSessionId = MutableStateFlow<Long?>(null)
    val expandedSessionId: StateFlow<Long?> = _expandedSessionId.asStateFlow()

    private val _actionError = MutableStateFlow<String?>(null)
    val actionError: StateFlow<String?> = _actionError.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _deletingSessionIds = MutableStateFlow<Set<Long>>(emptySet())
    val deletingSessionIds: StateFlow<Set<Long>> = _deletingSessionIds.asStateFlow()

    private val _failedDeletion = MutableStateFlow<FailedSessionDeletion?>(null)
    val failedDeletion: StateFlow<FailedSessionDeletion?> = _failedDeletion.asStateFlow()

    private val retryTrigger = MutableStateFlow(0)

    val uiState: StateFlow<UiState<SessionsScreenData>> = combine(
        _searchQuery,
        _statusFilter,
        retryTrigger
    ) { query, status, _ -> query to status }
        .flatMapLatest { (query, status) ->
            combine(
                sessionRepository.observeSessions(query, status),
                proxyRepository.observeProxies(),
                settingsRepository.observeSettings(),
                _deletingSessionIds
            ) { sessions, proxies, settings, deletingIds ->
                val deviceStatus = webBrowserEngine?.inspectStatus()?.storageStatus
                    ?: ProfileStorageStatus.SHARED_STORAGE
                UiState.Success(
                    SessionsScreenData(
                        sessions = sessions,
                        proxies = proxies,
                        compactCards = settings.compactSessionCards,
                        confirmBeforeDelete = settings.confirmBeforeDelete,
                        deviceStorageStatus = deviceStatus,
                        deletingSessionIds = deletingIds
                    )
                ) as UiState<SessionsScreenData>
            }.catch { error ->
                emit(UiState.Error(error.message ?: "Failed to load browser sessions."))
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = UiState.Loading
        )

    fun observeTabsForSession(sessionId: Long): Flow<List<SessionTab>> =
        sessionRepository.observeTabsForSession(sessionId)

    fun resolveProfileName(session: BrowserSession): String {
        return webBrowserEngine?.getSessionProfileName(session.id, session.webkitProfileName)
            ?: WebKitProfileNaming.resolveForSession(session.id, session.webkitProfileName)
    }

    fun resolveSessionStorageStatus(session: BrowserSession): ProfileStorageStatus {
        return webBrowserEngine?.getSessionStorageStatus(session.id)
            ?: ProfileStorageStatus.fromKey(session.storageMode)
            ?: ProfileStorageStatus.SHARED_STORAGE
    }

    fun onSearchQueryChange(query: String) {
        _searchQuery.value = query
    }

    fun onStatusFilterChange(status: SessionStatus?) {
        _statusFilter.value = status
    }

    fun toggleExpandedSession(sessionId: Long) {
        _expandedSessionId.value = if (_expandedSessionId.value == sessionId) null else sessionId
    }

    fun retry() {
        retryTrigger.value += 1
    }

    fun saveSession(
        editingId: Long?,
        name: String,
        startUrl: String,
        profileGroup: String,
        userAgentPreset: String,
        proxyProfileId: Long?,
        status: SessionStatus,
        notes: String,
        isPinned: Boolean,
        onSuccess: () -> Unit
    ) {
        when (val validation = InputValidator.validateSession(name, startUrl)) {
            is ValidationResult.Invalid -> {
                _actionError.value = validation.message
                return
            }
            ValidationResult.Valid -> _actionError.value = null
        }

        viewModelScope.launch {
            runCatching {
                val deviceStorageKey = webBrowserEngine?.inspectStatus()?.storageStatus?.storageModeKey
                    ?: "UNASSIGNED"
                if (editingId == null || editingId == 0L) {
                    sessionRepository.createSession(
                        BrowserSession(
                            name = name.trim(),
                            startUrl = startUrl.trim(),
                            profileGroup = profileGroup.trim().ifEmpty { "Default" },
                            userAgentPreset = userAgentPreset.trim().ifEmpty { "Android Mobile Standard" },
                            proxyProfileId = proxyProfileId,
                            status = status,
                            notes = notes.trim(),
                            isPinned = isPinned,
                            storageMode = deviceStorageKey
                        )
                    )
                    _snackbarMessage.value = "Session \"${name.trim()}\" created."
                } else {
                    val existing = sessionRepository.getSessionById(editingId)
                    val preservedProfileName = WebKitProfileNaming.resolveForSession(
                        sessionId = editingId,
                        persistedProfileName = existing?.webkitProfileName
                    )
                    sessionRepository.updateSession(
                        BrowserSession(
                            id = editingId,
                            name = name.trim(),
                            startUrl = startUrl.trim(),
                            profileGroup = profileGroup.trim().ifEmpty { "Default" },
                            userAgentPreset = userAgentPreset.trim().ifEmpty { "Android Mobile Standard" },
                            proxyProfileId = proxyProfileId,
                            status = status,
                            notes = notes.trim(),
                            isPinned = isPinned,
                            activeTabId = existing?.activeTabId,
                            lastOpenedAtMillis = existing?.lastOpenedAtMillis,
                            webkitProfileName = preservedProfileName,
                            storageMode = existing?.storageMode ?: deviceStorageKey,
                            createdAtMillis = existing?.createdAtMillis ?: System.currentTimeMillis()
                        )
                    )
                    _snackbarMessage.value = "Session \"${name.trim()}\" updated."
                }
            }.onSuccess {
                onSuccess()
            }.onFailure { error ->
                _actionError.value = error.message ?: "Could not save session."
            }
        }
    }

    fun deleteSession(session: BrowserSession) {
        // Prevent duplicate concurrent deletion runs for the same session
        var acquired = false
        _deletingSessionIds.update { current ->
            if (session.id in current) {
                current
            } else {
                acquired = true
                current + session.id
            }
        }
        if (!acquired) return

        if (_failedDeletion.value?.session?.id == session.id) {
            _failedDeletion.value = null
        }

        viewModelScope.launch {
            val profileName = resolveProfileName(session)
            try {
                val profileDeletionResult = try {
                    webBrowserEngine?.deleteProfileData(
                        sessionId = session.id,
                        profileName = profileName,
                        releaseActiveWebViewsFirst = true
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (error: Throwable) {
                    val detail = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName ?: "Unexpected error"
                    ProfileOperationResult.Failure(
                        reason = "Browser profile cleanup threw ${error::class.simpleName ?: "Error"}: $detail",
                        cause = error
                    )
                }

                when (profileDeletionResult) {
                    is ProfileOperationResult.BlockedActiveWebViews -> {
                        val message = "Could not delete \"${session.name}\" ($profileName): ${profileDeletionResult.reason} The session was retained so you can retry."
                        activityLogRepository?.log(
                            category = "PROFILE",
                            message = message,
                            severity = ActivitySeverity.WARNING
                        )
                        _failedDeletion.value = FailedSessionDeletion(
                            session = session,
                            profileName = profileName,
                            reason = message,
                            title = "Profile In Use"
                        )
                        _snackbarMessage.value = message
                    }
                    is ProfileOperationResult.Failure -> {
                        val title = if (profileDeletionResult.cause is IllegalStateException) {
                            "Profile Loaded In Memory"
                        } else {
                            "Profile Cleanup Failed"
                        }
                        val message = "${profileDeletionResult.reason} Session \"${session.name}\" was retained in the database so you can retry safely."
                        activityLogRepository?.log(
                            category = "PROFILE",
                            message = message,
                            severity = ActivitySeverity.ERROR
                        )
                        _failedDeletion.value = FailedSessionDeletion(
                            session = session,
                            profileName = profileName,
                            reason = message,
                            title = title
                        )
                        _snackbarMessage.value = message
                    }
                    is ProfileOperationResult.Success -> {
                        deleteFromDatabaseSafely(
                            session = session,
                            profileName = profileName,
                            onDeleted = {
                                activityLogRepository?.log(
                                    category = "PROFILE",
                                    message = profileDeletionResult.message,
                                    severity = ActivitySeverity.WARNING
                                )
                                _snackbarMessage.value = "Deleted \"${session.name}\" and its isolated WebKit profile."
                            }
                        )
                    }
                    is ProfileOperationResult.UnsupportedFallback -> {
                        // Shared-storage fallback: session WebViews were closed without wiping shared cookies.
                        deleteFromDatabaseSafely(
                            session = session,
                            profileName = profileName,
                            onDeleted = {
                                _snackbarMessage.value = "Deleted \"${session.name}\" (shared cookies kept for other sessions)."
                            }
                        )
                    }
                    null -> {
                        deleteFromDatabaseSafely(
                            session = session,
                            profileName = profileName,
                            onDeleted = {
                                _snackbarMessage.value = "Deleted \"${session.name}\"."
                            }
                        )
                    }
                }
            } finally {
                _deletingSessionIds.update { it - session.id }
            }
        }
    }

    private suspend fun deleteFromDatabaseSafely(
        session: BrowserSession,
        profileName: String,
        onDeleted: suspend () -> Unit
    ) {
        try {
            sessionRepository.deleteSession(session.id, session.name)
            if (_expandedSessionId.value == session.id) {
                _expandedSessionId.value = null
            }
            onDeleted()
        } catch (ce: CancellationException) {
            throw ce
        } catch (error: Throwable) {
            val detail = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName ?: "Unexpected database error"
            val message = "Database error while deleting \"${session.name}\" ($detail). Session was retained so you can retry."
            runCatching {
                activityLogRepository?.log(
                    category = "SESSION",
                    message = message,
                    severity = ActivitySeverity.ERROR
                )
            }
            _failedDeletion.value = FailedSessionDeletion(
                session = session,
                profileName = profileName,
                reason = message,
                title = "Database Deletion Failed"
            )
            _snackbarMessage.value = message
        }
    }

    fun retryFailedDeletion() {
        val pending = _failedDeletion.value ?: return
        _failedDeletion.value = null
        deleteSession(pending.session)
    }

    fun dismissFailedDeletion() {
        _failedDeletion.value = null
    }

    fun clearSessionProfileCookies(session: BrowserSession) {
        val engine = webBrowserEngine ?: return
        val profileName = resolveProfileName(session)
        engine.clearProfileCookies(session.id, profileName) { result ->
            viewModelScope.launch {
                when (result) {
                    is ProfileOperationResult.Success -> {
                        activityLogRepository?.log(
                            category = "PROFILE",
                            message = result.message,
                            severity = ActivitySeverity.INFO
                        )
                        _snackbarMessage.value = "Cleared cookies for \"${session.name}\" ($profileName)."
                    }
                    is ProfileOperationResult.UnsupportedFallback -> {
                        _snackbarMessage.value = result.reason
                    }
                    is ProfileOperationResult.BlockedActiveWebViews -> {
                        _snackbarMessage.value = result.reason
                    }
                    is ProfileOperationResult.Failure -> {
                        activityLogRepository?.log(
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

    fun clearSessionProfileWebStorage(session: BrowserSession) {
        val engine = webBrowserEngine ?: return
        val profileName = resolveProfileName(session)
        val result = engine.clearProfileWebStorage(session.id, profileName)
        viewModelScope.launch {
            when (result) {
                is ProfileOperationResult.Success -> {
                    activityLogRepository?.log(
                        category = "PROFILE",
                        message = result.message,
                        severity = ActivitySeverity.INFO
                    )
                    _snackbarMessage.value = "Cleared site storage for \"${session.name}\" ($profileName)."
                }
                is ProfileOperationResult.UnsupportedFallback -> {
                    _snackbarMessage.value = result.reason
                }
                is ProfileOperationResult.BlockedActiveWebViews -> {
                    _snackbarMessage.value = result.reason
                }
                is ProfileOperationResult.Failure -> {
                    activityLogRepository?.log(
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
        val engine = webBrowserEngine ?: return
        engine.clearSharedBrowsingData {
            viewModelScope.launch {
                activityLogRepository?.log(
                    category = "BROWSER",
                    message = "Cleared shared WebView cookies and site data across all sessions",
                    severity = ActivitySeverity.WARNING
                )
                _snackbarMessage.value = "Cleared shared cookies and website storage across all sessions."
            }
        }
    }

    fun togglePin(session: BrowserSession) {
        viewModelScope.launch {
            runCatching {
                sessionRepository.togglePin(session.id, !session.isPinned)
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Could not update pin state."
            }
        }
    }

    fun cycleStatus(session: BrowserSession) {
        val next = when (session.status) {
            SessionStatus.ACTIVE -> SessionStatus.PAUSED
            SessionStatus.PAUSED -> SessionStatus.ARCHIVED
            SessionStatus.ARCHIVED -> SessionStatus.ACTIVE
        }
        viewModelScope.launch {
            runCatching {
                sessionRepository.updateStatus(session.id, next)
            }.onSuccess {
                _snackbarMessage.value = "\"${session.name}\" marked ${next.label}."
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Could not change status."
            }
        }
    }

    fun addTab(
        sessionId: Long,
        title: String,
        url: String,
        onSuccess: () -> Unit
    ) {
        when (val validation = InputValidator.validateTab(title, url)) {
            is ValidationResult.Invalid -> {
                _actionError.value = validation.message
                return
            }
            ValidationResult.Valid -> _actionError.value = null
        }

        viewModelScope.launch {
            runCatching {
                sessionRepository.addTab(
                    SessionTab(
                        sessionId = sessionId,
                        title = title.trim(),
                        url = url.trim()
                    )
                )
            }.onSuccess {
                _snackbarMessage.value = "Tab \"${title.trim()}\" saved."
                onSuccess()
            }.onFailure { error ->
                _actionError.value = error.message ?: "Could not add tab."
            }
        }
    }

    fun deleteTab(tab: SessionTab) {
        viewModelScope.launch {
            runCatching {
                webBrowserEngine?.releaseTab(tab.id)
                sessionRepository.deleteTab(tab.id)
            }.onSuccess {
                _snackbarMessage.value = "Removed tab \"${tab.title}\"."
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Could not remove tab."
            }
        }
    }

    fun clearActionError() {
        _actionError.value = null
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    companion object {
        fun provideFactory(
            sessionRepository: SessionRepository,
            proxyRepository: ProxyRepository,
            settingsRepository: SettingsRepository,
            webBrowserEngine: WebBrowserEngine? = null,
            activityLogRepository: ActivityLogRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SessionsViewModel(
                    sessionRepository = sessionRepository,
                    proxyRepository = proxyRepository,
                    settingsRepository = settingsRepository,
                    webBrowserEngine = webBrowserEngine,
                    activityLogRepository = activityLogRepository
                ) as T
            }
        }
    }
}
