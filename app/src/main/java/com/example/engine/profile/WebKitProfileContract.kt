package com.example.engine.profile

import android.webkit.WebView

/**
 * Generates and validates stable, unique WebKit profile identifiers mapped 1:1 to BrowserSessions.
 * Never returns the reserved Chromium "Default" profile name.
 */
object WebKitProfileNaming {
    const val PROFILE_PREFIX = "ample_session_"
    const val RESERVED_DEFAULT_PROFILE = "Default"

    private val MANAGED_PROFILE_REGEX = Regex("^ample_session_[1-9][0-9]*$")

    fun forSessionId(sessionId: Long): String {
        require(sessionId > 0L) { "Session ID must be positive to derive a WebKit profile name." }
        return "$PROFILE_PREFIX$sessionId"
    }

    fun isValidManagedProfileName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        if (name.equals(RESERVED_DEFAULT_PROFILE, ignoreCase = true)) return false
        return MANAGED_PROFILE_REGEX.matches(name)
    }

    fun resolveForSession(sessionId: Long, persistedProfileName: String?): String {
        return if (isValidManagedProfileName(persistedProfileName)) {
            persistedProfileName!!
        } else {
            forSessionId(sessionId)
        }
    }
}

enum class ProfileStorageStatus(val label: String, val storageModeKey: String) {
    ISOLATED_STORAGE("Isolated Storage", "ISOLATED_STORAGE"),
    SHARED_STORAGE("Shared Storage", "SHARED_STORAGE"),
    UNSUPPORTED("Unsupported", "UNSUPPORTED");

    companion object {
        fun fromKey(key: String?): ProfileStorageStatus? =
            entries.firstOrNull { it.storageModeKey == key }
    }
}

sealed interface ProfileOperationResult {
    data class Success(val message: String) : ProfileOperationResult
    data class BlockedActiveWebViews(val activeCount: Int, val reason: String) : ProfileOperationResult
    data class UnsupportedFallback(val reason: String) : ProfileOperationResult
    data class Failure(val reason: String, val cause: Throwable? = null) : ProfileOperationResult
}

/**
 * Platform abstraction over AndroidX WebKit Multi-Profile APIs
 * (WebViewFeature.MULTI_PROFILE, ProfileStore, Profile, WebViewCompat.setProfile/getProfile).
 * Enables deterministic testing of ordering, fallback, and cleanup behavior without hard-coding
 * WebView internals into ViewModels or UI.
 */
interface WebKitProfileBridge {
    fun isMultiProfileSupported(): Boolean
    fun getOrCreateProfile(profileName: String): Boolean
    fun setWebViewProfile(webView: WebView, profileName: String): Boolean
    fun getWebViewProfileName(webView: WebView): String?
    fun clearProfileCookies(profileName: String, onComplete: (Boolean) -> Unit): Boolean
    fun clearProfileWebStorage(profileName: String): Boolean
    fun deleteProfile(profileName: String): Boolean
    fun getAllProfileNames(): List<String>
}
