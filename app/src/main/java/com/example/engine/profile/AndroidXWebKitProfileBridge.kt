package com.example.engine.profile

import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Production bridge backed by official AndroidX WebKit Multi-Profile APIs.
 * Always probes WebViewFeature.MULTI_PROFILE at runtime and catches platform exceptions safely.
 */
class AndroidXWebKitProfileBridge : WebKitProfileBridge {

    override fun isMultiProfileSupported(): Boolean {
        return runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)
    }

    override fun getOrCreateProfile(profileName: String): Boolean {
        if (!isMultiProfileSupported() || !WebKitProfileNaming.isValidManagedProfileName(profileName)) {
            return false
        }
        return runCatching {
            ProfileStore.getInstance().getOrCreateProfile(profileName)
            true
        }.getOrDefault(false)
    }

    /**
     * MUST be called strictly BEFORE any navigation or profile-initializing call on [webView].
     */
    override fun setWebViewProfile(webView: WebView, profileName: String): Boolean {
        if (!isMultiProfileSupported() || !WebKitProfileNaming.isValidManagedProfileName(profileName)) {
            return false
        }
        return runCatching {
            WebViewCompat.setProfile(webView, profileName)
            true
        }.getOrDefault(false)
    }

    override fun getWebViewProfileName(webView: WebView): String? {
        if (!isMultiProfileSupported()) return null
        return runCatching {
            WebViewCompat.getProfile(webView).name
        }.getOrNull()
    }

    /**
     * Clears cookies ONLY for [profileName] via Profile.getCookieManager().
     * Never invokes the default-profile CookieManager.getInstance().
     * Reports the actual Boolean outcome of removeAllCookies (and flush safety) to [onComplete],
     * and propagates synchronous ProfileStore exceptions to the caller rather than swallowing them.
     */
    override fun clearProfileCookies(profileName: String, onComplete: (Boolean) -> Unit): Boolean {
        if (!isMultiProfileSupported() || !WebKitProfileNaming.isValidManagedProfileName(profileName)) {
            return false
        }
        val profile = ProfileStore.getInstance().getProfile(profileName)
            ?: ProfileStore.getInstance().getOrCreateProfile(profileName)
        val cookieManager = profile.cookieManager
        cookieManager.removeAllCookies { removed ->
            val flushSucceeded = runCatching { cookieManager.flush() }.isSuccess
            onComplete(removed && flushSucceeded)
        }
        return true
    }

    /**
     * Clears website storage (localStorage, IndexedDB, CacheStorage, etc.) ONLY for [profileName]
     * via Profile.getWebStorage(). Never invokes the default-profile WebStorage.getInstance().
     */
    override fun clearProfileWebStorage(profileName: String): Boolean {
        if (!isMultiProfileSupported() || !WebKitProfileNaming.isValidManagedProfileName(profileName)) {
            return false
        }
        val profile = ProfileStore.getInstance().getProfile(profileName)
            ?: ProfileStore.getInstance().getOrCreateProfile(profileName)
        profile.webStorage.deleteAllData()
        return true
    }

    /**
     * Deletes [profileName] from ProfileStore without first loading it into memory.
     *
     * IMPORTANT: Never call `store.getProfile(profileName)` before `store.deleteProfile(profileName)` —
     * AndroidX WebKit's `getProfile()` loads the AwBrowserContext into memory, which causes
     * `ProfileStore.deleteProfile()` to throw `IllegalStateException`. Check `allProfileNames` instead.
     * Callers MUST also ensure zero active WebViews are bound to [profileName] before invoking this method.
     */
    override fun deleteProfile(profileName: String): Boolean {
        if (!isMultiProfileSupported() || !WebKitProfileNaming.isValidManagedProfileName(profileName)) {
            return false
        }
        val store = ProfileStore.getInstance()
        val existingNames = store.allProfileNames
        if (profileName !in existingNames) {
            runCatching {
                android.util.Log.d(
                    LOG_TAG,
                    "deleteProfile($profileName): profile not present in ProfileStore.allProfileNames; treating as already clean."
                )
            }
            return true
        }
        val deleted = store.deleteProfile(profileName)
        runCatching {
            android.util.Log.d(LOG_TAG, "deleteProfile($profileName): ProfileStore.deleteProfile returned $deleted.")
        }
        return deleted
    }

    override fun getAllProfileNames(): List<String> {
        if (!isMultiProfileSupported()) return emptyList()
        return runCatching {
            ProfileStore.getInstance().allProfileNames
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val LOG_TAG = "AmpleWebKitProfile"
    }
}
