package com.example.engine.webview

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.webkit.URLUtil
import com.example.engine.browser.BrowserUrlValidator
import com.example.engine.browser.PendingDownloadInfo

/**
 * Handles user-confirmed downloads safely without requiring legacy storage permissions.
 * Strictly allows http:// and https:// URLs and sanitizes filenames to prevent path traversal.
 */
object SafeDownloadHelper {

    fun sanitizeFilename(rawUrl: String, contentDisposition: String?, mimeType: String?): String {
        val guessed = runCatching {
            URLUtil.guessFileName(rawUrl, contentDisposition, mimeType)
        }.getOrDefault("download.bin")

        val stripped = guessed
            .replace('\\', '_')
            .replace('/', '_')
            .replace("..", "_")
            .filter { !it.isISOControl() }
            .trim()
            .trimStart('.')

        return stripped.ifEmpty { "download.bin" }.take(120)
    }

    fun enqueueUserConfirmedDownload(
        context: Context,
        download: PendingDownloadInfo
    ): Result<String> {
        if (!BrowserUrlValidator.isNavigableWebUrl(download.url) ||
            (!download.url.startsWith("https://", ignoreCase = true) &&
                !download.url.startsWith("http://", ignoreCase = true))
        ) {
            return Result.failure(IllegalArgumentException("Only HTTP and HTTPS downloads are permitted."))
        }

        val safeName = sanitizeFilename(download.url, null, download.mimeType)
        return runCatching {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            if (manager != null) {
                val request = DownloadManager.Request(Uri.parse(download.url))
                    .setTitle(safeName)
                    .setDescription("Ample AutoPilot download")
                    .setMimeType(download.mimeType.ifBlank { null })
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName)
                manager.enqueue(request)
                "Downloading $safeName via Android Download Manager."
            } else {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(download.url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Opened download link in external handler."
            }
        }
    }
}
