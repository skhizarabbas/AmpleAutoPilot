package com.example.engine.browser

sealed interface BrowserError {
    val url: String
    val title: String
    val description: String

    data class InvalidUrl(
        override val url: String,
        override val description: String
    ) : BrowserError {
        override val title: String = "Invalid Address"
    }

    data class NetworkError(
        override val url: String,
        val errorCode: Int,
        override val description: String
    ) : BrowserError {
        override val title: String = "Page Could Not Be Loaded"
    }

    data class SslError(
        override val url: String,
        val primaryErrorCode: Int,
        override val description: String
    ) : BrowserError {
        override val title: String = "Connection Blocked (SSL Error)"
    }

    data class HttpError(
        override val url: String,
        val statusCode: Int,
        override val description: String
    ) : BrowserError {
        override val title: String = "HTTP $statusCode Error"
    }

    data class RenderProcessGone(
        override val url: String,
        val didCrash: Boolean
    ) : BrowserError {
        override val title: String = "Browser Renderer Stopped"
        override val description: String = if (didCrash) {
            "The web rendering process stopped unexpectedly. Reload to start a fresh renderer."
        } else {
            "Android reclaimed the web renderer to free memory. Reload to restore this page."
        }
    }
}

data class PendingDownloadInfo(
    val url: String,
    val suggestedFilename: String,
    val mimeType: String,
    val contentLength: Long
)

data class BrowserTabRuntimeState(
    val tabId: Long,
    val sessionId: Long,
    val currentUrl: String = "about:blank",
    val title: String = "New Tab",
    val progress: Int = 0,
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isSecureHttps: Boolean = false,
    val error: BrowserError? = null,
    val pendingDownload: PendingDownloadInfo? = null
)

enum class ProfileStorageModel(val label: String, val summary: String) {
    UNINITIALIZED(
        label = "Uninitialized",
        summary = "No browser runtime active."
    ),
    SHARED_PROCESS_WEBVIEW(
        label = "Shared Process Storage",
        summary = "Android WebView shares CookieManager and WebStorage across a single app process. Sessions are NOT isolated."
    ),
    ISOLATED_CONTAINER(
        label = "Isolated Profile Storage",
        summary = "Dedicated AndroidX WebKit Profile per session isolating cookies, localStorage, IndexedDB, and site cache. Does not isolate IP/proxy or browser fingerprint."
    )
}
