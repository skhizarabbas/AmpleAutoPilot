package com.example

import com.example.domain.model.BrowserSession
import com.example.domain.model.InputValidator
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionTab
import com.example.domain.model.ValidationResult
import com.example.engine.EngineReadiness
import com.example.engine.EngineResult
import com.example.engine.Phase1BrowserEngineAdapter
import com.example.engine.Phase1ProxyEngineAdapter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputValidatorAndEngineTest {

    @Test
    fun `validateSession rejects blank name and invalid url scheme`() {
        assertTrue(InputValidator.validateSession("", "https://example.org") is ValidationResult.Invalid)
        assertTrue(InputValidator.validateSession("QA Session", "ftp://example.org") is ValidationResult.Invalid)
        assertTrue(InputValidator.validateSession("QA Session", "https://example.org") is ValidationResult.Valid)
        assertTrue(InputValidator.validateSession("Local Blank", "about:blank") is ValidationResult.Valid)
    }

    @Test
    fun `validateProxy validates hostname and TCP port bounds`() {
        assertTrue(InputValidator.validateProxy("Lab", "192.168.1.10", "8080") is ValidationResult.Valid)
        assertTrue(InputValidator.validateProxy("Lab", "bad host", "8080") is ValidationResult.Invalid)
        assertTrue(InputValidator.validateProxy("Lab", "192.168.1.10", "0") is ValidationResult.Invalid)
        assertTrue(InputValidator.validateProxy("Lab", "192.168.1.10", "70000") is ValidationResult.Invalid)
    }

    @Test
    fun `validateSchedule enforces minimum 15 minute interval`() {
        assertTrue(InputValidator.validateSchedule("Cleanup", "14") is ValidationResult.Invalid)
        assertTrue(InputValidator.validateSchedule("Cleanup", "60") is ValidationResult.Valid)
    }

    @Test
    fun `Phase1 engine adapters honestly report Phase 2 readiness and no isolation claims`() = runTest {
        val browserEngine = Phase1BrowserEngineAdapter()
        val proxyEngine = Phase1ProxyEngineAdapter()

        val browserStatus = browserEngine.inspectStatus()
        val proxyStatus = proxyEngine.inspectStatus()

        assertEquals(EngineReadiness.PLANNED_PHASE_2, browserStatus.readiness)
        assertEquals(EngineReadiness.PLANNED_PHASE_2, proxyStatus.readiness)
        assertFalse(browserStatus.supportsIsolation)
        assertFalse(browserStatus.supportsFingerprintProtection)
        assertFalse(proxyStatus.supportsIsolation)
        assertFalse(proxyStatus.supportsFingerprintProtection)

        val session = BrowserSession(id = 1, name = "Demo", startUrl = "https://example.org")
        val tab = SessionTab(id = 1, sessionId = 1, title = "Home", url = "https://example.org")
        val proxy = ProxyProfile(id = 1, name = "Local", host = "127.0.0.1", port = 8888)

        assertTrue(browserEngine.prepareSession(session) is EngineResult.NotImplementedInPhase1)
        assertTrue(browserEngine.openTab(session, tab) is EngineResult.NotImplementedInPhase1)
        assertTrue(proxyEngine.validateProfileSyntax(proxy) is EngineResult.Success)
        assertTrue(proxyEngine.bindProfileToSession(1, proxy) is EngineResult.NotImplementedInPhase1)
    }
}
