package com.example.ui.sessions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.BrowserSession
import com.example.domain.model.InputValidator
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionStatus
import com.example.domain.model.SessionTab
import com.example.domain.model.ValidationResult
import com.example.domain.repository.ProxyRepository
import com.example.domain.repository.SessionRepository
import com.example.domain.repository.SettingsRepository
import com.example.engine.WebBrowserEngine
import com.example.ui.state.UiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SessionsScreenData(
    val sessions: List<BrowserSession>,
    val proxies: List<ProxyProfile>,
    val compactCards: Boolean,
    val confirmBeforeDelete: Boolean
)

@OptIn(ExperimentalCoroutinesApi::class)
class SessionsViewModel(
    private val sessionRepository: SessionRepository,
    private val proxyRepository: ProxyRepository,
    private val settingsRepository: SettingsRepository,
    private val webBrowserEngine: WebBrowserEngine? = null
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
                settingsRepository.observeSettings()
            ) { sessions, proxies, settings ->
                UiState.Success(
                    SessionsScreenData(
                        sessions = sessions,
                        proxies = proxies,
                        compactCards = settings.compactSessionCards,
                        confirmBeforeDelete = settings.confirmBeforeDelete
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
                            isPinned = isPinned
                        )
                    )
                    _snackbarMessage.value = "Session \"${name.trim()}\" created."
                } else {
                    val existing = sessionRepository.getSessionById(editingId)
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
        viewModelScope.launch {
            runCatching {
                webBrowserEngine?.releaseSession(session.id)
                sessionRepository.deleteSession(session.id, session.name)
                if (_expandedSessionId.value == session.id) {
                    _expandedSessionId.value = null
                }
            }.onSuccess {
                _snackbarMessage.value = "Deleted \"${session.name}\"."
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Failed to delete session."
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
            webBrowserEngine: WebBrowserEngine? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SessionsViewModel(
                    sessionRepository = sessionRepository,
                    proxyRepository = proxyRepository,
                    settingsRepository = settingsRepository,
                    webBrowserEngine = webBrowserEngine
                ) as T
            }
        }
    }
}
