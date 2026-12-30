package com.example.ui.automation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.AutomationSchedule
import com.example.domain.model.BrowserSession
import com.example.domain.model.InputValidator
import com.example.domain.model.ValidationResult
import com.example.domain.repository.AutomationRepository
import com.example.domain.repository.SessionRepository
import com.example.domain.repository.SettingsRepository
import com.example.ui.state.UiState
import com.example.work.MaintenanceScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

data class AutomationScreenData(
    val schedules: List<AutomationSchedule>,
    val sessions: List<BrowserSession>,
    val autoMaintenanceEnabled: Boolean,
    val maintenanceWorkState: String,
    val lastMaintenanceRunMillis: Long?
)

class AutomationViewModel(
    private val automationRepository: AutomationRepository,
    private val sessionRepository: SessionRepository,
    private val settingsRepository: SettingsRepository,
    private val maintenanceScheduler: MaintenanceScheduler
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState<AutomationScreenData>>(UiState.Loading)
    val uiState: StateFlow<UiState<AutomationScreenData>> = _uiState.asStateFlow()

    private val _actionError = MutableStateFlow<String?>(null)
    val actionError: StateFlow<String?> = _actionError.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        observeAutomation()
    }

    fun observeAutomation() {
        viewModelScope.launch {
            _uiState.value = UiState.Loading
            combine(
                automationRepository.observeSchedules(),
                sessionRepository.observeSessions(),
                settingsRepository.observeSettings(),
                maintenanceScheduler.observePeriodicState()
            ) { schedules, sessions, settings, workState ->
                AutomationScreenData(
                    schedules = schedules,
                    sessions = sessions,
                    autoMaintenanceEnabled = settings.autoMaintenanceEnabled,
                    maintenanceWorkState = workState,
                    lastMaintenanceRunMillis = settings.lastMaintenanceRunMillis
                )
            }
                .catch { error ->
                    _uiState.value = UiState.Error(error.message ?: "Unable to read automation schedules.")
                }
                .collect { data ->
                    _uiState.value = UiState.Success(data)
                }
        }
    }

    fun saveSchedule(
        editingId: Long?,
        name: String,
        targetSessionId: Long?,
        intervalText: String,
        description: String,
        isEnabled: Boolean,
        onSuccess: () -> Unit
    ) {
        when (val validation = InputValidator.validateSchedule(name, intervalText)) {
            is ValidationResult.Invalid -> {
                _actionError.value = validation.message
                return
            }
            ValidationResult.Valid -> _actionError.value = null
        }

        val schedule = AutomationSchedule(
            id = editingId ?: 0L,
            name = name.trim(),
            targetSessionId = targetSessionId,
            intervalMinutes = intervalText.trim().toInt(),
            description = description.trim(),
            isEnabled = isEnabled
        )

        viewModelScope.launch {
            runCatching {
                automationRepository.upsertSchedule(schedule)
            }.onSuccess {
                _snackbarMessage.value = "Saved schedule \"${schedule.name}\"."
                onSuccess()
            }.onFailure { error ->
                _actionError.value = error.message ?: "Could not save schedule."
            }
        }
    }

    fun toggleScheduleEnabled(schedule: AutomationSchedule) {
        viewModelScope.launch {
            runCatching {
                automationRepository.setScheduleEnabled(schedule.id, !schedule.isEnabled)
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Could not update schedule."
            }
        }
    }

    fun deleteSchedule(schedule: AutomationSchedule) {
        viewModelScope.launch {
            runCatching {
                automationRepository.deleteSchedule(schedule)
            }.onSuccess {
                _snackbarMessage.value = "Deleted schedule \"${schedule.name}\"."
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Could not delete schedule."
            }
        }
    }

    fun setAutoMaintenanceEnabled(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                settingsRepository.updateAutoMaintenanceEnabled(enabled)
                maintenanceScheduler.syncPeriodicMaintenance(enabled)
            }.onSuccess {
                _snackbarMessage.value = if (enabled) {
                    "Scheduled 24h battery-safe WorkManager maintenance."
                } else {
                    "Paused periodic WorkManager maintenance."
                }
            }
        }
    }

    fun runMaintenanceNow() {
        maintenanceScheduler.runImmediateMaintenance()
        _snackbarMessage.value = "Triggered immediate local WorkManager cleanup."
    }

    fun clearActionError() {
        _actionError.value = null
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    companion object {
        fun provideFactory(
            automationRepository: AutomationRepository,
            sessionRepository: SessionRepository,
            settingsRepository: SettingsRepository,
            maintenanceScheduler: MaintenanceScheduler
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AutomationViewModel(
                    automationRepository = automationRepository,
                    sessionRepository = sessionRepository,
                    settingsRepository = settingsRepository,
                    maintenanceScheduler = maintenanceScheduler
                ) as T
            }
        }
    }
}
