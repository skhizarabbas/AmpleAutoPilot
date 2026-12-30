package com.example.ui.proxies

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.InputValidator
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.ValidationResult
import com.example.domain.repository.ProxyRepository
import com.example.engine.EngineResult
import com.example.engine.EngineStatus
import com.example.engine.ProxyEngine
import com.example.ui.state.UiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

data class ProxiesScreenData(
    val profiles: List<ProxyProfile>,
    val engineStatus: EngineStatus
)

class ProxiesViewModel(
    private val proxyRepository: ProxyRepository,
    private val proxyEngine: ProxyEngine
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState<ProxiesScreenData>>(UiState.Loading)
    val uiState: StateFlow<UiState<ProxiesScreenData>> = _uiState.asStateFlow()

    private val _actionError = MutableStateFlow<String?>(null)
    val actionError: StateFlow<String?> = _actionError.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        observeProxies()
    }

    fun observeProxies() {
        viewModelScope.launch {
            _uiState.value = UiState.Loading
            proxyRepository.observeProxies()
                .catch { error ->
                    _uiState.value = UiState.Error(error.message ?: "Unable to read proxy profiles.")
                }
                .collect { list ->
                    _uiState.value = UiState.Success(
                        ProxiesScreenData(
                            profiles = list,
                            engineStatus = proxyEngine.inspectStatus()
                        )
                    )
                }
        }
    }

    fun saveProxy(
        editingId: Long?,
        name: String,
        host: String,
        portText: String,
        protocol: ProxyProtocol,
        username: String,
        notes: String,
        onSuccess: () -> Unit
    ) {
        when (val validation = InputValidator.validateProxy(name, host, portText)) {
            is ValidationResult.Invalid -> {
                _actionError.value = validation.message
                return
            }
            ValidationResult.Valid -> _actionError.value = null
        }

        val profile = ProxyProfile(
            id = editingId ?: 0L,
            name = name.trim(),
            host = host.trim(),
            port = portText.trim().toInt(),
            protocol = protocol,
            username = username.trim(),
            notes = notes.trim()
        )

        viewModelScope.launch {
            when (val syntaxCheck = proxyEngine.validateProfileSyntax(profile)) {
                is EngineResult.Failure -> {
                    _actionError.value = syntaxCheck.message
                    return@launch
                }
                is EngineResult.NotImplementedInPhase1 -> {
                    _actionError.value = syntaxCheck.reason
                    return@launch
                }
                is EngineResult.Success -> Unit
            }

            runCatching {
                proxyRepository.upsertProxy(profile)
            }.onSuccess {
                _snackbarMessage.value = "Saved proxy config \"${profile.name}\"."
                onSuccess()
            }.onFailure { error ->
                _actionError.value = error.message ?: "Could not save proxy profile."
            }
        }
    }

    fun toggleEnabled(profile: ProxyProfile) {
        viewModelScope.launch {
            runCatching {
                proxyRepository.setProxyEnabled(profile.id, !profile.isEnabled)
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Could not update profile state."
            }
        }
    }

    fun deleteProxy(profile: ProxyProfile) {
        viewModelScope.launch {
            runCatching {
                proxyRepository.deleteProxy(profile)
            }.onSuccess {
                _snackbarMessage.value = "Removed \"${profile.name}\"."
            }.onFailure { error ->
                _snackbarMessage.value = error.message ?: "Could not remove proxy profile."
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
            proxyRepository: ProxyRepository,
            proxyEngine: ProxyEngine
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ProxiesViewModel(proxyRepository, proxyEngine) as T
            }
        }
    }
}
