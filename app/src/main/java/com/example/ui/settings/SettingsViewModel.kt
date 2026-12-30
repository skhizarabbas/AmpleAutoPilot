package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.AppSettings
import com.example.domain.repository.ActivityLogRepository
import com.example.domain.repository.SettingsRepository
import com.example.engine.BrowserEngine
import com.example.engine.EngineStatus
import com.example.engine.ProxyEngine
import com.example.ui.state.UiState
import com.example.work.MaintenanceScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

data class SettingsScreenData(
    val settings: AppSettings,
    val browserEngineStatus: EngineStatus,
    val proxyEngineStatus: EngineStatus
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val activityLogRepository: ActivityLogRepository,
    private val maintenanceScheduler: MaintenanceScheduler,
    private val browserEngine: BrowserEngine,
    private val proxyEngine: ProxyEngine
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState<SettingsScreenData>>(UiState.Loading)
    val uiState: StateFlow<UiState<SettingsScreenData>> = _uiState.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        observeSettings()
    }

    fun observeSettings() {
        viewModelScope.launch {
            _uiState.value = UiState.Loading
            settingsRepository.observeSettings()
                .catch { error ->
                    _uiState.value = UiState.Error(error.message ?: "Unable to read local settings.")
                }
                .collect { settings ->
                    _uiState.value = UiState.Success(
                        SettingsScreenData(
                            settings = settings,
                            browserEngineStatus = browserEngine.inspectStatus(),
                            proxyEngineStatus = proxyEngine.inspectStatus()
                        )
                    )
                }
        }
    }

    fun setDefaultStartupTab(tabKey: String) {
        viewModelScope.launch {
            settingsRepository.updateDefaultStartupTab(tabKey)
        }
    }

    fun setCompactSessionCards(compact: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateCompactSessionCards(compact)
        }
    }

    fun setConfirmBeforeDelete(confirm: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateConfirmBeforeDelete(confirm)
        }
    }

    fun setLowMemoryMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateLowMemoryMode(enabled)
            _snackbarMessage.value = if (enabled) {
                "Mid-range low-memory optimization enabled."
            } else {
                "Standard memory profile active."
            }
        }
    }

    fun setLogRetentionDays(days: Int) {
        viewModelScope.launch {
            settingsRepository.updateLogRetentionDays(days)
        }
    }

    fun setAutoMaintenanceEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateAutoMaintenanceEnabled(enabled)
            maintenanceScheduler.syncPeriodicMaintenance(enabled)
        }
    }

    fun clearActivityLogs() {
        viewModelScope.launch {
            runCatching {
                activityLogRepository.clearAll()
            }.onSuccess {
                _snackbarMessage.value = "Cleared local ActivityLog history."
            }
        }
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    companion object {
        fun provideFactory(
            settingsRepository: SettingsRepository,
            activityLogRepository: ActivityLogRepository,
            maintenanceScheduler: MaintenanceScheduler,
            browserEngine: BrowserEngine,
            proxyEngine: ProxyEngine
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(
                    settingsRepository = settingsRepository,
                    activityLogRepository = activityLogRepository,
                    maintenanceScheduler = maintenanceScheduler,
                    browserEngine = browserEngine,
                    proxyEngine = proxyEngine
                ) as T
            }
        }
    }
}
