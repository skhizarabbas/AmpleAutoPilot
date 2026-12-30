package com.example.engine

import com.example.domain.model.ProxyProfile

/**
 * Decoupled contract for future proxy or VPN transport adapters.
 * Phase 1 defines this boundary without performing traffic routing,
 * proxy isolation, or browser fingerprint modification.
 */
interface ProxyEngine {
    val engineId: String
    val displayName: String

    fun inspectStatus(): EngineStatus

    suspend fun validateProfileSyntax(profile: ProxyProfile): EngineResult<Unit>

    suspend fun bindProfileToSession(sessionId: Long, profile: ProxyProfile): EngineResult<Unit>

    suspend fun unbindSession(sessionId: Long): EngineResult<Unit>
}
