package com.example

import com.example.engine.browser.BrowserUrlValidator
import com.example.engine.browser.UrlValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserUrlValidatorTest {

    @Test
    fun `normalizes bare domains to https and preserves explicit http and https`() {
        val bare = BrowserUrlValidator.validateAndNormalize("developer.android.com/guide")
        assertTrue(bare is UrlValidationResult.Valid)
        assertEquals("https://developer.android.com/guide", (bare as UrlValidationResult.Valid).normalizedUrl)
        assertEquals("https", bare.scheme)

        val http = BrowserUrlValidator.validateAndNormalize("http://example.org:8080/status")
        assertTrue(http is UrlValidationResult.Valid)
        assertEquals("http://example.org:8080/status", (http as UrlValidationResult.Valid).normalizedUrl)
        assertEquals("http", http.scheme)

        val localhost = BrowserUrlValidator.validateAndNormalize("http://localhost:3000")
        assertTrue(localhost is UrlValidationResult.Valid)

        val blank = BrowserUrlValidator.validateAndNormalize("about:blank")
        assertTrue(blank is UrlValidationResult.Valid)
        assertEquals("about:blank", (blank as UrlValidationResult.Valid).normalizedUrl)
    }

    @Test
    fun `blocks dangerous uri schemes including javascript file content data and intent`() {
        val blocked = listOf(
            "javascript:alert(1)",
            "JAVASCRIPT:void(0)",
            "file:///etc/hosts",
            "content://com.android.contacts/data",
            "data:text/html,<script>alert(1)</script>",
            "intent://scan/#Intent;end"
        )
        blocked.forEach { uri ->
            val result = BrowserUrlValidator.validateAndNormalize(uri)
            assertTrue("Expected $uri to be rejected", result is UrlValidationResult.Invalid)
            assertTrue("Expected isBlockedScheme=true for $uri", BrowserUrlValidator.isBlockedScheme(uri))
            assertFalse(BrowserUrlValidator.isNavigableWebUrl(uri))
        }
    }

    @Test
    fun `rejects empty whitespace malformed hostnames invalid ipv4 and invalid ports`() {
        val invalidInputs = listOf(
            "",
            "   ",
            "https://exa mple.org",
            "https://999.1.1.1",
            "https://example.org:70000",
            "not_a_domain",
            "ftp://files.example.org"
        )
        invalidInputs.forEach { input ->
            val result = BrowserUrlValidator.validateAndNormalize(input)
            assertTrue("Expected '$input' to be invalid", result is UrlValidationResult.Invalid)
        }
    }
}
