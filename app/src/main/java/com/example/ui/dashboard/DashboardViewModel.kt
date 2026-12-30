package com.example.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.DashboardOverview
import com.example.domain.repository.DashboardRepository
import com.example.engine.BrowserEngine
import com.example.engine.EngineStatus
import com.example.engine.ProxyEngine
import com.example.ui.state.UiState
import com.example.work.MaintenanceScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

data class DashboardContent(
    val overview: DashboardOverview,
    val browserEngineStatus: EngineStatus,
    val proxyEngineStatus: EngineStatus,
    val maintenanceWorkState: String
)

class DashboardViewModel(
    private val dashboardRepository: DashboardRepository,
    private val browserEngine: BrowserEngine,
    private val proxyEngine: ProxyEngine,
    private val maintenanceScheduler: MaintenanceScheduler
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState<DashboardContent>>(UiState.Loading)
    val uiState: StateFlow<UiState<DashboardContent>> = _uiState.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        observeDashboard()
    }

    fun observeDashboard() {
        viewModelScope.launch {
            _uiState.value = UiState.Loading
            combine(
                dashboardRepository.observeOverview(),
                maintenanceScheduler.observePeriodicState()
            ) { overview, workState ->
                DashboardContent(
                    overview = overview,
                    browserEngineStatus = browserEngine.inspectStatus(),
                    proxyEngineStatus = proxyEngine.inspectStatus(),
                    maintenanceWorkState = workState
                )
            }
                .catch { error ->
                    _uiState.value = UiState.Error(
                        error.message ?: "Unable to read local telemetry database."
                    )
                }
                .collect { content ->
                    _uiState.value = UiState.Success(content)
                }
        }
    }

    fun triggerImmediateMaintenance() {
        maintenanceScheduler.runImmediateMaintenance()
        _snackbarMessage.value = "Queued local database maintenance via WorkManager."
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    companion object {
        fun provideFactory(
            dashboardRepository: DashboardRepository,
            browserEngine: BrowserEngine,
            proxyEngine: ProxyEngine,
            maintenanceScheduler: MaintenanceScheduler
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DashboardViewModel(
                    dashboardRepository = dashboardRepository,
                    browserEngine = browserEngine,
                    proxyEngine = proxyEngine,
                    maintenanceScheduler = maintenanceScheduler
                ) as T
            }
        }
    }
}
