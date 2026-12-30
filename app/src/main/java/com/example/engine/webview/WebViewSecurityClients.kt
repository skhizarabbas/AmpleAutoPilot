package com.example.engine.webview

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.BuildConfig
import com.example.engine.browser.BrowserError
import com.example.engine.browser.BrowserTabStateStore
import com.example.engine.browser.BrowserUrlValidator
import com.example.engine.browser.PendingDownloadInfo

internal object WebViewSecurityConfigurator {

    fun applyHardenedSettings(webView: WebView, lowMemoryMode: Boolean) {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = false
            // Strictly block local filesystem and content provider access from untrusted web pages
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            // Block mixed HTTP subresources inside HTTPS pages
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // Keep target=_blank links inside the same tab cleanly via shouldOverrideUrlLoading
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = if (lowMemoryMode) {
                WebSettings.LOAD_NO_CACHE
            } else {
                WebSettings.LOAD_DEFAULT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }
        }
        // Explicitly never register addJavascriptInterface() bridges for untrusted web content.
    }
}

internal class SecureAutoPilotWebViewClient(
    private val tabId: Long,
    private val appContext: Context,
    private val stateStore: BrowserTabStateStore,
    private val onMetadataPersist: (tabId: Long, title: String, url: String, canGoBack: Boolean, canGoForward: Boolean) -> Unit,
    private val onRendererGone: (tabId: Long, url: String, didCrash: Boolean) -> Unit
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url ?: return true
        val urlString = uri.toString()
        val scheme = uri.scheme?.lowercase().orEmpty()

        // Block dangerous schemes immediately
        if (BrowserUrlValidator.isBlockedScheme(urlString)) {
            stateStore.onError(
                tabId,
                BrowserError.InvalidUrl(
                    url = urlString,
                    description = "Blocked navigation to unsafe '$scheme:' URI."
                )
            )
            return true
        }

        // Keep standard HTTP/HTTPS navigation inside our browser runtime
        if (scheme == "http" || scheme == "https" || urlString.equals("about:blank", ignoreCase = true)) {
            return false
        }

        // Allow safe user-initiated external handlers for mailto: and tel: only
        if (scheme == "mailto" || scheme == "tel") {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
            }
            return true
        }

        // Reject any unrecognized or custom deep-link schemes safely
        return true
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        val resolvedUrl = url ?: return
        stateStore.onPageStarted(
            tabId = tabId,
            url = resolvedUrl,
            canGoBack = view.canGoBack(),
            canGoForward = view.canGoForward()
        )
    }

    override fun onPageFinished(view: WebView, url: String?) {
        val resolvedUrl = url ?: return
        val title = view.title?.trim().takeUnless { it.isNullOrEmpty() } ?: resolvedUrl
        val canGoBack = view.canGoBack()
        val canGoForward = view.canGoForward()
        stateStore.onPageFinished(
            tabId = tabId,
            url = resolvedUrl,
            title = title,
            canGoBack = canGoBack,
            canGoForward = canGoForward
        )
        onMetadataPersist(tabId, title, resolvedUrl, canGoBack, canGoForward)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError
    ) {
        if (!request.isForMainFrame) return
        val failingUrl = request.url?.toString().orEmpty()
        val code = error.errorCode
        val description = error.description?.toString().orEmpty().ifBlank {
            "Network request failed (code $code)."
        }
        stateStore.onError(
            tabId,
            BrowserError.NetworkError(
                url = failingUrl,
                errorCode = code,
                description = description
            )
        )
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse
    ) {
        if (!request.isForMainFrame) return
        val statusCode = errorResponse.statusCode
        if (statusCode >= 400) {
            stateStore.onError(
                tabId,
                BrowserError.HttpError(
                    url = request.url?.toString().orEmpty(),
                    statusCode = statusCode,
                    description = errorResponse.reasonPhrase.ifBlank {
                        "The server responded with HTTP status $statusCode."
                    }
                )
            )
        }
    }

    /**
     * Security invariant: NEVER call handler.proceed().
     * Always cancel untrusted TLS connections and surface a dedicated SSL error screen.
     */
    override fun onReceivedSslError(
        view: WebView,
        handler: SslErrorHandler,
        error: SslError
    ) {
        handleSslError(
            failingUrl = error.url ?: view.url.orEmpty(),
            primaryError = error.primaryError,
            cancelConnection = { handler.cancel() }
        )
    }

    internal fun handleSslError(
        failingUrl: String,
        primaryError: Int,
        cancelConnection: () -> Unit
    ) {
        cancelConnection()
        val reason = when (primaryError) {
            SslError.SSL_EXPIRED -> "The site's SSL certificate has expired."
            SslError.SSL_IDMISMATCH -> "The certificate hostname does not match the requested domain."
            SslError.SSL_NOTYETVALID -> "The site's SSL certificate is not yet valid."
            SslError.SSL_UNTRUSTED -> "The certificate authority is not trusted by Android."
            SslError.SSL_DATE_INVALID -> "The certificate date is invalid."
            else -> "The TLS handshake failed certificate verification."
        }
        stateStore.onError(
            tabId,
            BrowserError.SslError(
                url = failingUrl,
                primaryErrorCode = primaryError,
                description = reason
            )
        )
    }

    override fun onRenderProcessGone(
        view: WebView,
        detail: RenderProcessGoneDetail
    ): Boolean {
        val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            detail.didCrash()
        } else {
            true
        }
        val failingUrl = stateStore.snapshot(tabId)?.currentUrl ?: "about:blank"
        onRendererGone(tabId, failingUrl, didCrash)
        return true
    }
}

internal class SecureAutoPilotWebChromeClient(
    private val tabId: Long,
    private val stateStore: BrowserTabStateStore
) : WebChromeClient() {

    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        stateStore.onProgressChanged(tabId, newProgress)
    }

    override fun onReceivedTitle(view: WebView?, title: String?) {
        if (!title.isNullOrBlank()) {
            stateStore.onTitleReceived(tabId, title)
        }
    }
}

internal fun attachSafeDownloadListener(
    webView: WebView,
    tabId: Long,
    stateStore: BrowserTabStateStore
) {
    webView.setDownloadListener { url, _, contentDisposition, mimetype, contentLength ->
        if (BrowserUrlValidator.isNavigableWebUrl(url) &&
            (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true))
        ) {
            val filename = SafeDownloadHelper.sanitizeFilename(url, contentDisposition, mimetype)
            stateStore.setPendingDownload(
                tabId,
                PendingDownloadInfo(
                    url = url,
                    suggestedFilename = filename,
                    mimeType = mimetype.orEmpty(),
                    contentLength = contentLength
                )
            )
        }
    }
}
