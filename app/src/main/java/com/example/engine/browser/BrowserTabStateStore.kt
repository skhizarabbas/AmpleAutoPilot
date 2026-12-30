package com.example.engine.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure-Kotlin state machine holding per-tab browser runtime state.
 * Completely independent of Android View / WebView classes so navigation state,
 * SSL/network errors, progress tracking, and lifecycle transitions are deterministic
 * and directly unit-testable.
 */
class BrowserTabStateStore {

    private val tabStates = ConcurrentHashMap<Long, MutableStateFlow<BrowserTabRuntimeState>>()

    fun getOrCreate(
        tabId: Long,
        sessionId: Long,
        initialUrl: String = "about:blank",
        initialTitle: String = "New Tab"
    ): StateFlow<BrowserTabRuntimeState> {
        return tabStates.computeIfAbsent(tabId) {
            MutableStateFlow(
                BrowserTabRuntimeState(
                    tabId = tabId,
                    sessionId = sessionId,
                    currentUrl = initialUrl,
                    title = initialTitle,
                    isSecureHttps = initialUrl.startsWith("https://", ignoreCase = true)
                )
            )
        }.asStateFlow()
    }

    fun snapshot(tabId: Long): BrowserTabRuntimeState? = tabStates[tabId]?.value

    fun onPageStarted(tabId: Long, url: String, canGoBack: Boolean, canGoForward: Boolean) {
        tabStates[tabId]?.update { current ->
            current.copy(
                currentUrl = url,
                isLoading = true,
                progress = if (current.progress in 1..99) current.progress else 10,
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                isSecureHttps = url.startsWith("https://", ignoreCase = true),
                error = null
            )
        }
    }

    fun onProgressChanged(tabId: Long, progress: Int) {
        val bounded = progress.coerceIn(0, 100)
        tabStates[tabId]?.update { current ->
            current.copy(
                progress = bounded,
                isLoading = bounded in 1..99
            )
        }
    }

    fun onTitleReceived(tabId: Long, title: String) {
        if (title.isBlank()) return
        tabStates[tabId]?.update { current ->
            current.copy(title = title.trim())
        }
    }

    fun onPageFinished(
        tabId: Long,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean
    ) {
        tabStates[tabId]?.update { current ->
            val resolvedTitle = title?.trim().takeUnless { it.isNullOrEmpty() } ?: current.title
            current.copy(
                currentUrl = url,
                title = resolvedTitle,
                progress = 100,
                isLoading = false,
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                isSecureHttps = url.startsWith("https://", ignoreCase = true)
            )
        }
    }

    fun onStopped(tabId: Long) {
        tabStates[tabId]?.update { current ->
            current.copy(isLoading = false, progress = 0)
        }
    }

    fun onError(tabId: Long, error: BrowserError) {
        tabStates[tabId]?.update { current ->
            current.copy(
                isLoading = false,
                progress = 0,
                error = error,
                isSecureHttps = if (error is BrowserError.SslError) false else current.isSecureHttps
            )
        }
    }

    fun clearError(tabId: Long) {
        tabStates[tabId]?.update { it.copy(error = null) }
    }

    fun setPendingDownload(tabId: Long, download: PendingDownloadInfo?) {
        tabStates[tabId]?.update { it.copy(pendingDownload = download) }
    }

    fun removeTab(tabId: Long) {
        tabStates.remove(tabId)
    }

    fun removeSession(sessionId: Long) {
        val toRemove = tabStates.entries
            .filter { it.value.value.sessionId == sessionId }
            .map { it.key }
        toRemove.forEach { tabStates.remove(it) }
    }

    fun activeTabCount(): Int = tabStates.size
}
