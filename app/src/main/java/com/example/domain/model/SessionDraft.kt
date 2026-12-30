package com.example.domain.model

sealed interface ValidationResult {
    data object Valid : ValidationResult
    data class Invalid(val message: String) : ValidationResult
}

object InputValidator {
    private val ALLOWED_SCHEMES = listOf("https://", "http://", "about:")

    fun validateSession(name: String, startUrl: String): ValidationResult {
        val trimmedName = name.trim()
        val trimmedUrl = startUrl.trim()
        if (trimmedName.isEmpty()) {
            return ValidationResult.Invalid("Session name is required.")
        }
        if (trimmedName.length > 64) {
            return ValidationResult.Invalid("Session name must be 64 characters or fewer.")
        }
        if (trimmedUrl.isEmpty()) {
            return ValidationResult.Invalid("Start URL is required.")
        }
        if (!ALLOWED_SCHEMES.any { trimmedUrl.startsWith(it, ignoreCase = true) }) {
            return ValidationResult.Invalid("Start URL must begin with https://, http://, or about:")
        }
        return ValidationResult.Valid
    }

    fun validateTab(title: String, url: String): ValidationResult {
        if (title.trim().isEmpty()) {
            return ValidationResult.Invalid("Tab title is required.")
        }
        val trimmedUrl = url.trim()
        if (trimmedUrl.isEmpty() || !ALLOWED_SCHEMES.any { trimmedUrl.startsWith(it, ignoreCase = true) }) {
            return ValidationResult.Invalid("Tab URL must begin with https://, http://, or about:")
        }
        return ValidationResult.Valid
    }

    fun validateProxy(name: String, host: String, portText: String): ValidationResult {
        if (name.trim().isEmpty()) {
            return ValidationResult.Invalid("Profile name is required.")
        }
        val trimmedHost = host.trim()
        if (trimmedHost.isEmpty() || trimmedHost.contains(" ")) {
            return ValidationResult.Invalid("Enter a valid hostname or IP address without spaces.")
        }
        val port = portText.trim().toIntOrNull()
        if (port == null || port !in 1..65535) {
            return ValidationResult.Invalid("Port must be a number between 1 and 65535.")
        }
        return ValidationResult.Valid
    }

    fun validateSchedule(name: String, intervalText: String): ValidationResult {
        if (name.trim().isEmpty()) {
            return ValidationResult.Invalid("Schedule name is required.")
        }
        val interval = intervalText.trim().toIntOrNull()
        if (interval == null || interval < 15 || interval > 10080) {
            return ValidationResult.Invalid("Interval must be between 15 and 10080 minutes.")
        }
        return ValidationResult.Valid
    }
}
