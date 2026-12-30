package com.example.engine

import com.example.domain.model.BrowserSession
import com.example.domain.model.SessionTab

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

enum class EngineReadiness(val label: String) {
    PLANNED_PHASE_2("Interface Only · Phase 2+"),
    READY("Ready"),
    DEGRADED("Degraded")
}

data class EngineStatus(
    val engineId: String,
    val displayName: String,
    val readiness: EngineReadiness,
    val summary: String,
    val supportsIsolation: Boolean = false,
    val supportsFingerprintProtection: Boolean = false
)

sealed interface EngineResult<out T> {
    data class Success<T>(val data: T) : EngineResult<T>
    data class NotImplementedInPhase1(val reason: String) : EngineResult<Nothing>
    data class Failure(val message: String, val cause: Throwable? = null) : EngineResult<Nothing>
}
