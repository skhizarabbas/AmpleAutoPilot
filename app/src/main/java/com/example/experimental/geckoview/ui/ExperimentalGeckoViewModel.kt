package com.example.experimental.geckoview.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.experimental.geckoview.ExperimentalGeckoProxyEngine
import com.example.experimental.geckoview.ExperimentalProxyConfig
import com.example.experimental.geckoview.ExperimentalProxyProtocol
import com.example.experimental.geckoview.ExperimentalProxyTelemetryEvent
import com.example.experimental.geckoview.ExperimentalRuntimeDiagnostics
import com.example.experimental.geckoview.ExperimentalSessionSlot
import com.example.experimental.geckoview.ExperimentalSessionState
import com.example.experimental.geckoview.GeckoViewPocEngineImpl
import com.example.experimental.geckoview.NoProxyVerificationRunner
import com.example.experimental.geckoview.NoProxyVerificationState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoSession

data class SessionProxyFormState(
    val protocol: ExperimentalProxyProtocol = ExperimentalProxyProtocol.HTTP,
    val host: String = "",
    val portText: String = "8080",
    val username: String = "",
    val password: String = "",
    val remoteDns: Boolean = true,
    val failClosed: Boolean = true,
    val enabled: Boolean = true,
    val urlInput: String = "https://api.ipify.org?format=json"
)

class ExperimentalGeckoViewModel(
    private val engine: ExperimentalGeckoProxyEngine
) : ViewModel() {

    val runtimeDiagnostics: StateFlow<ExperimentalRuntimeDiagnostics> = engine.runtimeDiagnostics
    val sessions: StateFlow<Map<ExperimentalSessionSlot, ExperimentalSessionState>> = engine.sessions
    val telemetryEvents: StateFlow<List<ExperimentalProxyTelemetryEvent>> = engine.telemetryEvents

    private val verificationRunner = NoProxyVerificationRunner(
        engine = engine,
        scope = viewModelScope
    )
    val noProxyVerificationState: StateFlow<NoProxyVerificationState> = verificationRunner.state

    private val _forms = MutableStateFlow(
        mapOf(
            ExperimentalSessionSlot.SESSION_A to SessionProxyFormState(
                protocol = ExperimentalProxyProtocol.HTTP,
                portText = "8080",
                urlInput = "https://api.ipify.org?format=json"
            ),
            ExperimentalSessionSlot.SESSION_B to SessionProxyFormState(
                protocol = ExperimentalProxyProtocol.SOCKS5,
                portText = "1080",
                urlInput = "https://api.ipify.org?format=json"
            )
        )
    )
    val forms: StateFlow<Map<ExperimentalSessionSlot, SessionProxyFormState>> = _forms.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    fun initializeAndOpenBothSessions() {
        val init = engine.initializeRuntime()
        if (init.isFailure) {
            _statusMessage.value = init.exceptionOrNull()?.message ?: "GeckoRuntime initialization failed."
            return
        }
        val openA = engine.openSession(ExperimentalSessionSlot.SESSION_A)
        val openB = engine.openSession(ExperimentalSessionSlot.SESSION_B)
        _statusMessage.value = when {
            openA.isFailure -> "Session A failed: ${openA.exceptionOrNull()?.message}"
            openB.isFailure -> "Session B failed: ${openB.exceptionOrNull()?.message}"
            else -> "GeckoRuntime initialized and both isolated sessions (A & B) opened."
        }
    }

    fun updateForm(
        slot: ExperimentalSessionSlot,
        transform: (SessionProxyFormState) -> SessionProxyFormState
    ) {
        _forms.update { current ->
            val existing = current[slot] ?: SessionProxyFormState()
            current + (slot to transform(existing))
        }
    }

    fun applyProxy(slot: ExperimentalSessionSlot) {
        val form = _forms.value[slot] ?: return
        val port = form.portText.trim().toIntOrNull()
        if (form.enabled && port == null) {
            _statusMessage.value = "${slot.displayName}: Port must be a valid integer (1–65535)."
            return
        }
        val config = ExperimentalProxyConfig(
            protocol = form.protocol,
            host = form.host.trim(),
            port = port ?: 0,
            username = form.username.trim(),
            password = form.password,
            remoteDns = form.remoteDns,
            failClosed = form.failClosed,
            enabled = form.enabled
        )
        val result = engine.assignProxy(slot, config)
        _statusMessage.value = result.fold(
            onSuccess = { "${slot.displayName} proxy updated: ${config.redactedSummary()}" },
            onFailure = { "${slot.displayName}: ${it.message}" }
        )
    }

    fun clearProxy(slot: ExperimentalSessionSlot) {
        engine.assignProxy(slot, null)
        _statusMessage.value = "${slot.displayName} proxy cleared (Fail-Closed active)."
    }

    fun loadUrl(slot: ExperimentalSessionSlot, overrideUrl: String? = null) {
        val url = overrideUrl ?: _forms.value[slot]?.urlInput.orEmpty()
        if (overrideUrl != null) {
            updateForm(slot) { it.copy(urlInput = overrideUrl) }
        }
        val result = engine.loadUrl(slot, url)
        result.onFailure { error ->
            _statusMessage.value = "${slot.displayName}: ${error.message}"
        }
    }

    fun loadBothSessionsSimultaneously() {
        loadUrl(ExperimentalSessionSlot.SESSION_A)
        loadUrl(ExperimentalSessionSlot.SESSION_B)
    }

    fun reload(slot: ExperimentalSessionSlot) = engine.reload(slot)

    fun stop(slot: ExperimentalSessionSlot) = engine.stop(slot)

    fun retrySessionHandshake(slot: ExperimentalSessionSlot) {
        val result = engine.retrySessionHandshake(slot)
        _statusMessage.value = result.fold(
            onSuccess = { "${slot.displayName}: Retrying local extension session handshake…" },
            onFailure = { "${slot.displayName}: ${it.message}" }
        )
    }

    fun clearSessionStorage(slot: ExperimentalSessionSlot) {
        val result = engine.clearSessionStorage(slot)
        _statusMessage.value = result.fold(
            onSuccess = { "${slot.displayName}: Cleared Gecko storage context (${slot.contextId})." },
            onFailure = { "${slot.displayName}: ${it.message}" }
        )
    }

    fun closeSession(slot: ExperimentalSessionSlot) {
        engine.closeSession(slot)
        _statusMessage.value = "${slot.displayName} closed."
    }

    fun setGlobalFailClosedForUnmapped(enabled: Boolean) {
        engine.setGlobalFailClosedForUnmapped(enabled)
    }

    fun refreshMemoryMetrics() = engine.refreshMemoryMetrics()

    fun clearTelemetry() = engine.clearTelemetry()

    fun consumeStatusMessage() {
        _statusMessage.value = null
    }

    fun runAllNoProxyChecks() = verificationRunner.runAllChecks()
    fun runHandshakeNoProxyChecks() = verificationRunner.runHandshakeChecks()
    fun runStorageNoProxyChecks() = verificationRunner.runStorageIsolationChecks()
    fun runLifecycleNoProxyChecks() = verificationRunner.runLifecycleAndFailClosedChecks()
    fun resetNoProxyChecks() = verificationRunner.reset()

    fun getLiveGeckoSession(slot: ExperimentalSessionSlot): GeckoSession? =
        engine.getLiveGeckoSession(slot)

    fun attachViewport(slot: ExperimentalSessionSlot, view: org.mozilla.geckoview.GeckoView) =
        engine.attachViewport(slot, view)

    fun detachViewport(slot: ExperimentalSessionSlot, view: org.mozilla.geckoview.GeckoView) =
        engine.detachViewport(slot, view)

    override fun onCleared() {
        verificationRunner.shutdown()
        engine.shutdown()
        super.onCleared()
    }

    companion object {
        fun provideFactory(appContext: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ExperimentalGeckoViewModel(
                        engine = GeckoViewPocEngineImpl(appContext.applicationContext)
                    ) as T
                }
            }
    }
}
