package com.example.engine

import com.example.domain.model.BrowserSession
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionTab

/**
 * Honest Phase 1 foundation adapter for BrowserEngine.
 * Reports exact Phase 1 boundaries and never simulates browser execution or fake traffic.
 */
class Phase1BrowserEngineAdapter : BrowserEngine {
    override val engineId: String = "ample-browser-contract-v1"
    override val displayName: String = "BrowserEngine Contract"

    override fun inspectStatus(): EngineStatus = EngineStatus(
        engineId = engineId,
        displayName = displayName,
        readiness = EngineReadiness.PLANNED_PHASE_2,
        summary = "Decoupled interface active. Runtime browser rendering and automation execution are deferred to Phase 2.",
        supportsIsolation = false,
        supportsFingerprintProtection = false
    )

    override suspend fun prepareSession(session: BrowserSession): EngineResult<Unit> =
        EngineResult.NotImplementedInPhase1(
            "BrowserEngine runtime execution is scheduled for Phase 2."
        )

    override suspend fun openTab(session: BrowserSession, tab: SessionTab): EngineResult<Unit> =
        EngineResult.NotImplementedInPhase1(
            "Tab rendering is deferred until Phase 2 browser runtime integration."
        )

    override suspend fun releaseSession(sessionId: Long): EngineResult<Unit> =
        EngineResult.NotImplementedInPhase1(
            "No active runtime browser instance exists in Phase 1."
        )
}

/**
 * Honest Phase 1 foundation adapter for ProxyEngine.
 * Validates syntax locally while explicitly reporting that proxy isolation
 * and network routing are NOT implemented in Phase 1.
 */
class Phase1ProxyEngineAdapter : ProxyEngine {
    override val engineId: String = "ample-proxy-contract-v1"
    override val displayName: String = "ProxyEngine Contract"

    override fun inspectStatus(): EngineStatus = EngineStatus(
        engineId = engineId,
        displayName = displayName,
        readiness = EngineReadiness.PLANNED_PHASE_2,
        summary = "Decoupled interface active. Proxy isolation, VPN transport, and fingerprint protection are not implemented in Phase 1.",
        supportsIsolation = false,
        supportsFingerprintProtection = false
    )

    override suspend fun validateProfileSyntax(profile: ProxyProfile): EngineResult<Unit> {
        if (profile.host.isBlank() || profile.port !in 1..65535) {
            return EngineResult.Failure("Invalid host or port range.")
        }
        return EngineResult.Success(Unit)
    }

    override suspend fun bindProfileToSession(
        sessionId: Long,
        profile: ProxyProfile
    ): EngineResult<Unit> = EngineResult.NotImplementedInPhase1(
        "Network proxy routing and isolation are deferred to a future phase."
    )

    override suspend fun unbindSession(sessionId: Long): EngineResult<Unit> =
        EngineResult.NotImplementedInPhase1(
            "No active proxy transport bindings exist in Phase 1."
        )
}
