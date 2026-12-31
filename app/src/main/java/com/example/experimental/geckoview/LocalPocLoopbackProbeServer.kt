package com.example.experimental.geckoview

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Self-contained, loopback-only (`127.0.0.1`) HTTP test server used exclusively by the
 * Phase 4B.2 No-Proxy Physical Device Verification Suite to test real GeckoView HTTP cookie
 * and `localStorage` partitioning (`GeckoSessionSettings.Builder.contextId`) without requiring
 * external proxies or internet connectivity.
 *
 * Security & Privacy Invariants:
 * - Binds strictly to `127.0.0.1` on an ephemeral OS port (> 1024).
 * - Uses synthetic controlled test markers only; NEVER stores or exposes raw cookie strings
 *   or HTTP `Cookie` headers in logs or returned diagnostic snapshots.
 */
internal class LocalPocLoopbackProbeServer {

    enum class MarkerClassification {
        MATCHED_SESSION_A,
        MATCHED_SESSION_B,
        ABSENT,
        UNEXPECTED_OTHER
    }

    data class StorageProbeObservation(
        val probeId: String,
        val cookieState: MarkerClassification,
        val localStorageState: MarkerClassification?,
        val setAcknowledged: Boolean,
        val observedAtMillis: Long
    )

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptExecutor: ExecutorService? = null
    private var workerExecutor: ExecutorService? = null

    @Volatile
    private var markerA: String = ""

    @Volatile
    private var markerB: String = ""

    private val observations = ConcurrentHashMap<String, StorageProbeObservation>()

    val port: Int
        get() = serverSocket?.localPort ?: 0

    val isRunning: Boolean
        get() = running.get() && port > 0

    fun configureControlledMarkers(sessionAMarker: String, sessionBMarker: String) {
        markerA = sessionAMarker
        markerB = sessionBMarker
        observations.clear()
    }

    fun start(): Result<Int> = runCatching {
        if (isRunning) {
            return@runCatching port
        }
        val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        running.set(true)
        acceptExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "poc-loopback-accept").apply { isDaemon = true }
        }
        workerExecutor = Executors.newCachedThreadPool { r ->
            Thread(r, "poc-loopback-worker").apply { isDaemon = true }
        }
        acceptExecutor?.execute { acceptLoop(socket) }
        socket.localPort
    }

    fun buildSetUrl(probeId: String, slot: ExperimentalSessionSlot): String {
        val marker = if (slot == ExperimentalSessionSlot.SESSION_A) markerA else markerB
        return "http://127.0.0.1:$port/poc_probe/set?probe=$probeId&slot=${slot.sessionId}&marker=$marker"
    }

    fun buildReadUrl(probeId: String, slot: ExperimentalSessionSlot): String =
        "http://127.0.0.1:$port/poc_probe/read?probe=$probeId&slot=${slot.sessionId}"

    fun getObservation(probeId: String): StorageProbeObservation? = observations[probeId]

    fun clearObservations() {
        observations.clear()
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { acceptExecutor?.shutdownNow() }
        runCatching { workerExecutor?.shutdownNow() }
        acceptExecutor = null
        workerExecutor = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                break
            }
            workerExecutor?.execute {
                try {
                    handleClient(client)
                } catch (error: Throwable) {
                    runCatching {
                        android.util.Log.w(
                            LOG_TAG,
                            "Loopback probe worker handled error (${error::class.simpleName}): ${error.message}"
                        )
                    }
                }
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 3_000
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val rawTarget = parts[1]

            var cookieHeaderValue = ""
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colonIndex = line.indexOf(':')
                if (colonIndex > 0) {
                    val headerName = line.substring(0, colonIndex).trim()
                    if (headerName.equals("Cookie", ignoreCase = true)) {
                        cookieHeaderValue = line.substring(colonIndex + 1).trim()
                    }
                }
            }

            val path = rawTarget.substringBefore('?')
            val query = rawTarget.substringAfter('?', "")
            val params = parseQueryParams(query)

            when (path) {
                "/poc_probe/set" -> handleSetRequest(sock, params)
                "/poc_probe/ack_set" -> handleAckSetRequest(sock, params)
                "/poc_probe/read" -> handleReadRequest(sock, params, cookieHeaderValue)
                "/poc_probe/ack_read" -> handleAckReadRequest(sock, params)
                else -> sendResponse(
                    socket = sock,
                    statusLine = "404 Not Found",
                    contentType = "text/plain; charset=utf-8",
                    body = "Not found"
                )
            }
        }
    }

    private fun handleSetRequest(socket: Socket, params: Map<String, String>) {
        val probeId = params["probe"].orEmpty()
        val slot = params["slot"].orEmpty().filter { it.isLetterOrDigit() || it == '_' }
        val marker = params["marker"].orEmpty().filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        val safeProbe = probeId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        val classification = classifyMarker(marker)

        runCatching {
            android.util.Log.d(
                LOG_TAG,
                "Probe SET received: probe=$safeProbe slot=$slot markerClass=$classification (value redacted)"
            )
        }

        // Record initial set receipt; localStorage ack upgrades setAcknowledged
        if (safeProbe.isNotEmpty()) {
            observations[safeProbe] = StorageProbeObservation(
                probeId = safeProbe,
                cookieState = classification,
                localStorageState = null,
                setAcknowledged = false,
                observedAtMillis = System.currentTimeMillis()
            )
        }

        val html = """
            <!doctype html>
            <html><head><meta charset="utf-8"><title>PoC Storage Set</title></head>
            <body>
              <p>Local PoC storage probe set completed (value redacted).</p>
              <script>
                (function() {
                  var lsOk = "0";
                  try {
                    localStorage.setItem("$LOCAL_STORAGE_KEY", "$marker");
                    lsOk = localStorage.getItem("$LOCAL_STORAGE_KEY") === "$marker" ? "1" : "0";
                  } catch (e) { lsOk = "0"; }
                  fetch("/poc_probe/ack_set?probe=$safeProbe&ls_ok=" + lsOk, { credentials: "include" }).catch(function() {});
                })();
              </script>
            </body></html>
        """.trimIndent()

        sendResponse(
            socket = socket,
            statusLine = "200 OK",
            contentType = "text/html; charset=utf-8",
            extraHeaders = listOf(
                "Set-Cookie: $COOKIE_NAME=$marker; Path=/poc_probe; SameSite=Lax"
            ),
            body = html
        )
    }

    private fun handleAckSetRequest(socket: Socket, params: Map<String, String>) {
        val probeId = params["probe"].orEmpty()
        val lsOk = params["ls_ok"] == "1"
        val existing = observations[probeId]
        if (existing != null) {
            observations[probeId] = existing.copy(
                localStorageState = if (lsOk) existing.cookieState else MarkerClassification.ABSENT,
                setAcknowledged = true,
                observedAtMillis = System.currentTimeMillis()
            )
        }
        sendResponse(socket, "200 OK", "text/plain; charset=utf-8", body = "ok")
    }

    private fun handleReadRequest(
        socket: Socket,
        params: Map<String, String>,
        cookieHeader: String
    ) {
        val probeId = params["probe"].orEmpty().filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        val slot = params["slot"].orEmpty().filter { it.isLetterOrDigit() || it == '_' }
        val extractedCookieValue = extractCookieValue(cookieHeader, COOKIE_NAME)
        val cookieClass = classifyMarker(extractedCookieValue)

        runCatching {
            android.util.Log.d(
                LOG_TAG,
                "Probe READ received: probe=$probeId slot=$slot cookieClass=$cookieClass (value redacted)"
            )
        }

        if (probeId.isNotEmpty()) {
            observations[probeId] = StorageProbeObservation(
                probeId = probeId,
                cookieState = cookieClass,
                localStorageState = null,
                setAcknowledged = false,
                observedAtMillis = System.currentTimeMillis()
            )
        }

        val html = """
            <!doctype html>
            <html><head><meta charset="utf-8"><title>PoC Storage Read</title></head>
            <body>
              <p>Local PoC storage read probe completed (values redacted).</p>
              <script>
                (function() {
                  var lsState = "absent";
                  try {
                    var val = localStorage.getItem("$LOCAL_STORAGE_KEY") || "";
                    if (val === "$markerA" && val.length > 0) lsState = "a";
                    else if (val === "$markerB" && val.length > 0) lsState = "b";
                    else if (val.length > 0) lsState = "other";
                  } catch (e) { lsState = "absent"; }
                  fetch("/poc_probe/ack_read?probe=$probeId&ls_state=" + lsState, { credentials: "include" }).catch(function() {});
                })();
              </script>
            </body></html>
        """.trimIndent()

        sendResponse(socket, "200 OK", "text/html; charset=utf-8", body = html)
    }

    private fun handleAckReadRequest(socket: Socket, params: Map<String, String>) {
        val probeId = params["probe"].orEmpty()
        val lsClass = when (params["ls_state"]) {
            "a" -> MarkerClassification.MATCHED_SESSION_A
            "b" -> MarkerClassification.MATCHED_SESSION_B
            "other" -> MarkerClassification.UNEXPECTED_OTHER
            else -> MarkerClassification.ABSENT
        }
        val existing = observations[probeId]
        if (existing != null) {
            observations[probeId] = existing.copy(
                localStorageState = lsClass,
                setAcknowledged = true,
                observedAtMillis = System.currentTimeMillis()
            )
            runCatching {
                android.util.Log.d(
                    LOG_TAG,
                    "Probe ACK_READ: probe=$probeId cookieClass=${existing.cookieState} localStorageClass=$lsClass (values redacted)"
                )
            }
        }
        sendResponse(socket, "200 OK", "text/plain; charset=utf-8", body = "ok")
    }

    internal fun classifyMarker(value: String?): MarkerClassification {
        val trimmed = value?.trim().orEmpty()
        return when {
            trimmed.isEmpty() -> MarkerClassification.ABSENT
            markerA.isNotEmpty() && trimmed == markerA -> MarkerClassification.MATCHED_SESSION_A
            markerB.isNotEmpty() && trimmed == markerB -> MarkerClassification.MATCHED_SESSION_B
            else -> MarkerClassification.UNEXPECTED_OTHER
        }
    }

    private fun sendResponse(
        socket: Socket,
        statusLine: String,
        contentType: String,
        extraHeaders: List<String> = emptyList(),
        body: String
    ) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val writer = OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8)
        writer.write("HTTP/1.1 $statusLine\r\n")
        writer.write("Content-Type: $contentType\r\n")
        writer.write("Content-Length: ${bodyBytes.size}\r\n")
        writer.write("Cache-Control: no-store, no-cache, must-revalidate\r\n")
        writer.write("Connection: close\r\n")
        extraHeaders.forEach { header -> writer.write("$header\r\n") }
        writer.write("\r\n")
        writer.flush()
        socket.getOutputStream().write(bodyBytes)
        socket.getOutputStream().flush()
    }

    companion object {
        private const val LOG_TAG = "AmpleGeckoProbe"
        const val COOKIE_NAME = "ample_poc_isolation"
        const val LOCAL_STORAGE_KEY = "ample_poc_ls"

        internal fun extractCookieValue(cookieHeader: String, cookieName: String): String {
            if (cookieHeader.isBlank()) return ""
            return cookieHeader
                .split(';')
                .map { it.trim() }
                .firstOrNull { it.startsWith("$cookieName=") }
                ?.substringAfter("$cookieName=")
                ?.trim()
                .orEmpty()
        }

        internal fun parseQueryParams(query: String): Map<String, String> {
            if (query.isBlank()) return emptyMap()
            val map = linkedMapOf<String, String>()
            query.split('&').forEach { pair ->
                if (pair.isBlank()) return@forEach
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val key = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }
                        .getOrDefault(pair.substring(0, idx))
                    val value = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }
                        .getOrDefault(pair.substring(idx + 1))
                    map[key] = value
                }
            }
            return map
        }
    }
}
