package com.example.engine.browser

import java.net.URI

sealed interface UrlValidationResult {
    data class Valid(
        val normalizedUrl: String,
        val scheme: String,
        val host: String
    ) : UrlValidationResult

    data class Invalid(val reason: String) : UrlValidationResult
}

/**
 * Pure Kotlin URL validator and normalizer for Ample AutoPilot's browser runtime.
 * Enforces safe HTTP/HTTPS/about:blank navigation and rejects dangerous schemes
 * such as javascript:, file:, content:, and data:.
 */
object BrowserUrlValidator {

    private val BLOCKED_SCHEMES = setOf(
        "javascript",
        "file",
        "content",
        "data",
        "vbscript",
        "blob",
        "intent"
    )

    private val HOST_REGEX = Regex(
        "^(localhost|([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,63}|(\\d{1,3}\\.){3}\\d{1,3}|\\[[0-9a-fA-F:]+\\])$"
    )

    fun validateAndNormalize(rawInput: String): UrlValidationResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return UrlValidationResult.Invalid("Enter a URL to navigate.")
        }
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return UrlValidationResult.Invalid("URLs cannot contain spaces or control characters.")
        }
        if (trimmed.equals("about:blank", ignoreCase = true)) {
            return UrlValidationResult.Valid(
                normalizedUrl = "about:blank",
                scheme = "about",
                host = ""
            )
        }

        val schemeSeparatorIndex = trimmed.indexOf(':')
        val hasExplicitScheme = schemeSeparatorIndex > 0 &&
            trimmed.substring(0, schemeSeparatorIndex).all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' } &&
            (trimmed.contains("://") || BLOCKED_SCHEMES.contains(trimmed.substring(0, schemeSeparatorIndex).lowercase()) || trimmed.startsWith("about:", ignoreCase = true))

        if (hasExplicitScheme) {
            val scheme = trimmed.substring(0, schemeSeparatorIndex).lowercase()
            if (scheme in BLOCKED_SCHEMES) {
                return UrlValidationResult.Invalid("The '$scheme:' scheme is blocked for security.")
            }
            if (scheme != "http" && scheme != "https") {
                return UrlValidationResult.Invalid("Only http:// and https:// URLs are supported.")
            }
        }

        val candidate = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }

        val uri = try {
            URI(candidate)
        } catch (e: Exception) {
            return UrlValidationResult.Invalid("Malformed URL syntax.")
        }

        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return UrlValidationResult.Invalid("Only http:// and https:// URLs are supported.")
        }

        val host = uri.host?.lowercase()
        if (host.isNullOrBlank()) {
            return UrlValidationResult.Invalid("URL must include a valid domain or IP address.")
        }
        if (!HOST_REGEX.matches(host)) {
            return UrlValidationResult.Invalid("Invalid hostname '$host'.")
        }
        if (isInvalidIpv4(host)) {
            return UrlValidationResult.Invalid("Invalid IPv4 address '$host'.")
        }
        if (uri.port != -1 && uri.port !in 1..65535) {
            return UrlValidationResult.Invalid("Port number must be between 1 and 65535.")
        }

        return UrlValidationResult.Valid(
            normalizedUrl = uri.toASCIIString(),
            scheme = scheme,
            host = host
        )
    }

    fun isNavigableWebUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return validateAndNormalize(url) is UrlValidationResult.Valid
    }

    fun isBlockedScheme(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim().lowercase()
        return BLOCKED_SCHEMES.any { trimmed.startsWith("$it:") }
    }

    private fun isInvalidIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4 || !parts.all { p -> p.isNotEmpty() && p.all(Char::isDigit) }) {
            return false
        }
        return parts.any { it.toIntOrNull()?.let { num -> num !in 0..255 } ?: true }
    }
}
