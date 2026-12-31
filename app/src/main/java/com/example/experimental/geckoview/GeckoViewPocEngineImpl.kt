package com.example.experimental.geckoview

import android.content.Context
import android.os.Debug
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import java.io.File

/**
 * Low-level backend adapter abstracting direct Mozilla GeckoView JNI/native calls so
 * [GeckoViewPocEngineImpl] runs on real Android devices using GeckoView 143 while remaining
 * deterministically testable in JVM/Robolectric unit tests (where libxul.so cannot load).
 */
internal interface GeckoBackendBridge {
    interface Callbacks {
        fun onExtensionInstalled(installed: Boolean, error: String?)
        fun onNativePortConnected(connected: Boolean)
        fun onTelemetryMessage(payload: JSONObject)
        fun onSessionLocationChanged(slot: ExperimentalSessionSlot, url: String)
        fun onSessionTitleChanged(slot: ExperimentalSessionSlot, title: String)
        fun onSessionProgressChanged(slot: ExperimentalSessionSlot, progress: Int)
        fun onSessionPageStart(slot: ExperimentalSessionSlot, url: String)
        fun onSessionPageStop(slot: ExperimentalSessionSlot, success: Boolean)
        fun onSessionLoadError(slot: ExperimentalSessionSlot, uri: String?, category: Int, code: Int)
    }

    data class RuntimeInitResult(
        val startupMs: Long,
        val configFileApplied: Boolean
    )

    fun initializeRuntime(callbacks: Callbacks): Result<RuntimeInitResult>
    fun openSession(slot: ExperimentalSessionSlot, callbacks: Callbacks): Result<Unit>
    fun postPortCommand(command: JSONObject): Boolean
    fun loadUri(slot: ExperimentalSessionSlot, uri: String): Result<Unit>
    fun reload(slot: ExperimentalSessionSlot)
    fun stop(slot: ExperimentalSessionSlot)
    fun clearSessionContextStorage(contextId: String): Result<Unit>
    fun closeSession(slot: ExperimentalSessionSlot)
    fun getLiveSession(slot: ExperimentalSessionSlot): GeckoSession?
    fun readMemorySnapshotMb(): Pair<Double?, Double?>
    fun shutdown()
}

/**
 * Concrete Mozilla GeckoView 143 backend bridge for the isolated Phase 4B PoC.
 * Lazily creates [GeckoRuntime] only when explicitly invoked by the user inside the PoC Lab.
 */
internal class RealGeckoViewBackendBridge(
    private val appContext: Context
) : GeckoBackendBridge {

    private var runtime: GeckoRuntime? = null
    private var builtInExtension: WebExtension? = null
    private var routerPort: WebExtension.Port? = null
    private var activeCallbacks: GeckoBackendBridge.Callbacks? = null
    private val liveSessions = mutableMapOf<ExperimentalSessionSlot, GeckoSession>()

    override fun initializeRuntime(
        callbacks: GeckoBackendBridge.Callbacks
    ): Result<GeckoBackendBridge.RuntimeInitResult> = runCatching {
        activeCallbacks = callbacks
        val existing = runtime
        if (existing != null) {
            return@runCatching GeckoBackendBridge.RuntimeInitResult(
                startupMs = 0L,
                configFileApplied = configFile().exists()
            )
        }

        val startMs = SystemClock.elapsedRealtime()
        val cfgFile = writeGeckoConfigFile()
        val settings = GeckoRuntimeSettings.Builder()
            .configFilePath(cfgFile.absolutePath)
            .javaScriptEnabled(true)
            .consoleOutput(true)
            .build()

        val createdRuntime = GeckoRuntime.create(appContext, settings)
        runtime = createdRuntime
        val startupMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)

        installBuiltInProxyExtension(createdRuntime, callbacks)

        GeckoBackendBridge.RuntimeInitResult(
            startupMs = startupMs,
            configFileApplied = cfgFile.exists()
        )
    }

    private fun configFile(): File = File(appContext.filesDir, "geckoview-poc-config.yaml")

    private fun writeGeckoConfigFile(): File {
        val file = configFile()
        file.writeText(ExperimentalProxyRoutingPolicy.buildGeckoConfigYaml(disableWebRtcCompletely = false))
        return file
    }

    private fun installBuiltInProxyExtension(
        geckoRuntime: GeckoRuntime,
        callbacks: GeckoBackendBridge.Callbacks
    ) {
        geckoRuntime.webExtensionController
            .ensureBuiltIn(EXTENSION_ASSETS_URI, EXTENSION_ID)
            .accept(
                { extension ->
                    if (extension == null) {
                        callbacks.onExtensionInstalled(false, "ensureBuiltIn returned null WebExtension.")
                        return@accept
                    }
                    builtInExtension = extension
                    extension.setMessageDelegate(
                        object : WebExtension.MessageDelegate {
                            override fun onConnect(port: WebExtension.Port) {
                                routerPort = port
                                port.setDelegate(object : WebExtension.PortDelegate {
                                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                        val json = message as? JSONObject ?: return
                                        callbacks.onTelemetryMessage(json)
                                    }

                                    override fun onDisconnect(port: WebExtension.Port) {
                                        if (routerPort === port) {
                                            routerPort = null
                                        }
                                        callbacks.onNativePortConnected(false)
                                    }
                                })
                                callbacks.onNativePortConnected(true)
                            }
                        },
                        NATIVE_ROUTER_APP_ID
                    )
                    // Bind session message delegates for any already-open sessions
                    liveSessions.forEach { (slot, session) ->
                        attachSessionIdentificationBridge(slot, session, extension)
                    }
                    callbacks.onExtensionInstalled(true, null)
                },
                { throwable ->
                    callbacks.onExtensionInstalled(
                        false,
                        throwable?.message ?: "Failed to install built-in GeckoView proxy WebExtension."
                    )
                }
            )
    }

    private fun attachSessionIdentificationBridge(
        slot: ExperimentalSessionSlot,
        session: GeckoSession,
        extension: WebExtension
    ) {
        session.webExtensionController.setMessageDelegate(
            extension,
            object : WebExtension.MessageDelegate {
                override fun onMessage(
                    nativeApp: String,
                    message: Any,
                    sender: WebExtension.MessageSender
                ): GeckoResult<Any>? {
                    val reply = JSONObject().apply {
                        put("sessionId", slot.sessionId)
                        put("contextId", slot.contextId)
                    }
                    return GeckoResult.fromValue(reply)
                }
            },
            NATIVE_SESSION_BRIDGE_APP_ID
        )
    }

    override fun openSession(
        slot: ExperimentalSessionSlot,
        callbacks: GeckoBackendBridge.Callbacks
    ): Result<Unit> = runCatching {
        val rt = runtime ?: error("GeckoRuntime is not initialized. Call initializeRuntime() first.")
        if (liveSessions.containsKey(slot)) {
            return@runCatching
        }

        val sessionSettings = GeckoSessionSettings.Builder()
            .contextId(slot.contextId)
            .useTrackingProtection(false)
            .build()

        val session = GeckoSession(sessionSettings)
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (url != null) {
                    callbacks.onSessionLocationChanged(slot, url)
                }
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                callbacks.onSessionLoadError(slot, uri, error.category, error.code)
                // Returning null uses Gecko's default error page (no silent fallback, no SSL bypass)
                return null
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                callbacks.onSessionPageStart(slot, url)
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                callbacks.onSessionPageStop(slot, success)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                callbacks.onSessionProgressChanged(slot, progress)
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                callbacks.onSessionTitleChanged(slot, title.orEmpty())
            }
        }

        session.open(rt)
        liveSessions[slot] = session
        builtInExtension?.let { ext ->
            attachSessionIdentificationBridge(slot, session, ext)
        }
        // Trigger zero-network about:blank load so session_probe.js binds tabId/cookieStoreId
        session.loadUri("about:blank")
    }

    override fun postPortCommand(command: JSONObject): Boolean {
        val port = routerPort ?: return false
        return runCatching {
            port.postMessage(command)
            true
        }.getOrDefault(false)
    }

    override fun loadUri(slot: ExperimentalSessionSlot, uri: String): Result<Unit> = runCatching {
        val session = liveSessions[slot] ?: error("${slot.displayName} is not open.")
        session.loadUri(uri)
    }

    override fun reload(slot: ExperimentalSessionSlot) {
        liveSessions[slot]?.reload()
    }

    override fun stop(slot: ExperimentalSessionSlot) {
        liveSessions[slot]?.stop()
    }

    override fun clearSessionContextStorage(contextId: String): Result<Unit> = runCatching {
        val rt = runtime ?: error("GeckoRuntime is not initialized.")
        rt.storageController.clearDataForSessionContext(contextId)
    }

    override fun closeSession(slot: ExperimentalSessionSlot) {
        val session = liveSessions.remove(slot) ?: return
        runCatching { session.close() }
    }

    override fun getLiveSession(slot: ExperimentalSessionSlot): GeckoSession? = liveSessions[slot]

    override fun readMemorySnapshotMb(): Pair<Double?, Double?> {
        val pssMb = runCatching {
            val memInfo = Debug.MemoryInfo()
            Debug.getMemoryInfo(memInfo)
            memInfo.totalPss / 1024.0
        }.getOrNull()
        val jvmMb = runCatching {
            val rt = Runtime.getRuntime()
            (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
        }.getOrNull()
        return pssMb to jvmMb
    }

    override fun shutdown() {
        liveSessions.keys.toList().forEach { closeSession(it) }
        routerPort = null
        builtInExtension = null
        // Note: GeckoRuntime in Mozilla GeckoView is process-singleton in practice;
        // we release sessions cleanly and avoid re-creating a second runtime in the same process.
    }

    companion object {
        const val EXTENSION_ASSETS_URI = "resource://android/assets/experimental_gecko_proxy_ext/"
        const val EXTENSION_ID = "ample-poc-proxy@ampletech.local"
        const val NATIVE_ROUTER_APP_ID = "ample_poc_proxy_router"
        const val NATIVE_SESSION_BRIDGE_APP_ID = "ample_poc_session_bridge"
    }
}

/**
 * Isolated Phase 4B implementation of [ExperimentalGeckoProxyEngine].
 * Coordinates two simultaneous GeckoSessions (Session A and Session B), each with its own
 * distinct `contextId`, proxy configuration, credentials, fail-closed gate, and telemetry log.
 */
class GeckoViewPocEngineImpl internal constructor(
    private val backend: GeckoBackendBridge,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : ExperimentalGeckoProxyEngine {

    constructor(context: Context) : this(
        backend = RealGeckoViewBackendBridge(context.applicationContext)
    )

    private val _runtimeDiagnostics = MutableStateFlow(ExperimentalRuntimeDiagnostics())
    override val runtimeDiagnostics: StateFlow<ExperimentalRuntimeDiagnostics> = _runtimeDiagnostics.asStateFlow()

    private val _sessions = MutableStateFlow(
        mapOf(
            ExperimentalSessionSlot.SESSION_A to ExperimentalSessionState(slot = ExperimentalSessionSlot.SESSION_A),
            ExperimentalSessionSlot.SESSION_B to ExperimentalSessionState(slot = ExperimentalSessionSlot.SESSION_B)
        )
    )
    override val sessions: StateFlow<Map<ExperimentalSessionSlot, ExperimentalSessionState>> = _sessions.asStateFlow()

    private val _telemetryEvents = MutableStateFlow<List<ExperimentalProxyTelemetryEvent>>(emptyList())
    override val telemetryEvents: StateFlow<List<ExperimentalProxyTelemetryEvent>> = _telemetryEvents.asStateFlow()

    private val backendCallbacks = object : GeckoBackendBridge.Callbacks {
        override fun onExtensionInstalled(installed: Boolean, error: String?) {
            _runtimeDiagnostics.update {
                it.copy(
                    extensionInstalled = installed,
                    lastRuntimeError = error ?: it.lastRuntimeError
                )
            }
            recordTelemetry(
                ExperimentalProxyTelemetryEvent(
                    timestampMillis = clockMillis(),
                    type = if (installed) "extension_installed" else "extension_install_failed",
                    detail = error ?: "Built-in GeckoView proxy WebExtension installed"
                )
            )
        }

        override fun onNativePortConnected(connected: Boolean) {
            _runtimeDiagnostics.update { it.copy(nativePortConnected = connected) }
            recordTelemetry(
                ExperimentalProxyTelemetryEvent(
                    timestampMillis = clockMillis(),
                    type = if (connected) "native_port_connected" else "native_port_disconnected",
                    detail = if (connected) "Connected to WebExtension proxy router" else "WebExtension router port disconnected"
                )
            )
            if (connected) {
                pushRoutesToExtension()
            }
        }

        override fun onTelemetryMessage(payload: JSONObject) {
            handleExtensionTelemetry(payload)
        }

        override fun onSessionLocationChanged(slot: ExperimentalSessionSlot, url: String) {
            updateSession(slot) { it.copy(currentUrl = url) }
        }

        override fun onSessionTitleChanged(slot: ExperimentalSessionSlot, title: String) {
            updateSession(slot) { it.copy(title = title) }
        }

        override fun onSessionProgressChanged(slot: ExperimentalSessionSlot, progress: Int) {
            updateSession(slot) { it.copy(progress = progress) }
        }

        override fun onSessionPageStart(slot: ExperimentalSessionSlot, url: String) {
            updateSession(slot) {
                it.copy(
                    isLoading = true,
                    currentUrl = url,
                    lastError = null
                )
            }
        }

        override fun onSessionPageStop(slot: ExperimentalSessionSlot, success: Boolean) {
            updateSession(slot) { it.copy(isLoading = false) }
            refreshMemoryMetrics()
        }

        override fun onSessionLoadError(
            slot: ExperimentalSessionSlot,
            uri: String?,
            category: Int,
            code: Int
        ) {
            val categoryLabel = when (category) {
                WebRequestError.ERROR_CATEGORY_PROXY -> "PROXY_ERROR"
                WebRequestError.ERROR_CATEGORY_SECURITY -> "TLS_SECURITY_ERROR"
                WebRequestError.ERROR_CATEGORY_NETWORK -> "NETWORK_ERROR"
                WebRequestError.ERROR_CATEGORY_URI -> "URI_ERROR"
                else -> "LOAD_ERROR($category)"
            }
            val message = "$categoryLabel (code=$code) while loading ${uri ?: "page"} — fail-closed preserved (no direct fallback)."
            updateSession(slot) {
                it.copy(
                    isLoading = false,
                    lastError = message
                )
            }
            recordTelemetry(
                ExperimentalProxyTelemetryEvent(
                    timestampMillis = clockMillis(),
                    type = "gecko_load_error",
                    sessionId = slot.sessionId,
                    url = uri.orEmpty(),
                    detail = message
                )
            )
        }
    }

    override fun initializeRuntime(): Result<Unit> {
        val result = backend.initializeRuntime(backendCallbacks)
        return result.fold(
            onSuccess = { info ->
                _runtimeDiagnostics.update {
                    it.copy(
                        runtimeInitialized = true,
                        runtimeStartupMs = it.runtimeStartupMs ?: info.startupMs,
                        webRtcConfigFileApplied = info.configFileApplied,
                        lastRuntimeError = null
                    )
                }
                refreshMemoryMetrics()
                Result.success(Unit)
            },
            onFailure = { error ->
                val msg = error.message ?: "Failed to initialize GeckoRuntime."
                _runtimeDiagnostics.update { it.copy(lastRuntimeError = msg) }
                Result.failure(error)
            }
        )
    }

    override fun openSession(slot: ExperimentalSessionSlot): Result<Unit> {
        if (!_runtimeDiagnostics.value.runtimeInitialized) {
            val initResult = initializeRuntime()
            if (initResult.isFailure) {
                return initResult
            }
        }
        val result = backend.openSession(slot, backendCallbacks)
        return result.fold(
            onSuccess = {
                updateSession(slot) {
                    it.copy(
                        isOpen = true,
                        lastError = null
                    )
                }
                pushRoutesToExtension()
                refreshMemoryMetrics()
                Result.success(Unit)
            },
            onFailure = { error ->
                updateSession(slot) { it.copy(lastError = error.message ?: "Failed to open session.") }
                Result.failure(error)
            }
        )
    }

    override fun assignProxy(
        slot: ExperimentalSessionSlot,
        config: ExperimentalProxyConfig?
    ): Result<Unit> {
        if (config != null) {
            val validation = ExperimentalProxyRoutingPolicy.validateProxyConfig(config)
            if (validation is ExperimentalValidationResult.Invalid) {
                updateSession(slot) { it.copy(lastError = validation.reason) }
                return Result.failure(IllegalArgumentException(validation.reason))
            }
        }

        updateSession(slot) {
            it.copy(
                assignedProxy = config,
                lastError = null,
                lastRoutedProxySummary = config?.redactedSummary() ?: "No proxy assigned (Fail-Closed)"
            )
        }
        val synced = pushRoutesToExtension()
        recordTelemetry(
            ExperimentalProxyTelemetryEvent(
                timestampMillis = clockMillis(),
                type = "proxy_assigned",
                sessionId = slot.sessionId,
                proxySummary = config?.redactedSummary() ?: "NONE",
                detail = if (synced) {
                    "Assigned ${config?.redactedSummary() ?: "NONE"} and synced to WebExtension"
                } else {
                    "Assigned ${config?.redactedSummary() ?: "NONE"} (pending WebExtension port)"
                }
            )
        )
        return Result.success(Unit)
    }

    override fun setGlobalFailClosedForUnmapped(enabled: Boolean) {
        _runtimeDiagnostics.update { it.copy(globalFailClosedForUnmapped = enabled) }
        pushRoutesToExtension()
    }

    override fun loadUrl(slot: ExperimentalSessionSlot, rawUrl: String): Result<Unit> {
        val normalized = ExperimentalProxyRoutingPolicy.validateNavigationUrl(rawUrl)
            ?: return Result.failure(IllegalArgumentException("Only http://, https://, or about:blank URLs are allowed."))

        val sessionState = _sessions.value[slot]
            ?: return Result.failure(IllegalStateException("Unknown session slot."))
        if (!sessionState.isOpen) {
            val openResult = openSession(slot)
            if (openResult.isFailure) return openResult
        }

        // Fail-closed pre-flight guard: refuse HTTP/HTTPS navigation if native router port is
        // not connected while a proxy or fail-closed policy is required.
        val isExternalHttp = normalized.startsWith("http://") || normalized.startsWith("https://")
        val assigned = _sessions.value[slot]?.assignedProxy
        val requiresFailClosed = assigned?.failClosed ?: _runtimeDiagnostics.value.globalFailClosedForUnmapped
        if (isExternalHttp && requiresFailClosed) {
            val diag = _runtimeDiagnostics.value
            if (!diag.nativePortConnected) {
                val msg = "Fail-closed block: GeckoView WebExtension proxy router is not connected yet. Navigation blocked to prevent direct leak."
                updateSession(slot) { it.copy(lastError = msg) }
                recordTelemetry(
                    ExperimentalProxyTelemetryEvent(
                        timestampMillis = clockMillis(),
                        type = "preflight_fail_closed_blocked",
                        sessionId = slot.sessionId,
                        url = normalized,
                        proxySummary = "BLOCKED",
                        detail = msg
                    )
                )
                return Result.failure(IllegalStateException(msg))
            }
            if (assigned == null || !assigned.enabled) {
                val msg = "Fail-closed block: ${slot.displayName} has no active proxy configured. Direct connection refused."
                updateSession(slot) { it.copy(lastError = msg) }
                recordTelemetry(
                    ExperimentalProxyTelemetryEvent(
                        timestampMillis = clockMillis(),
                        type = "preflight_fail_closed_blocked",
                        sessionId = slot.sessionId,
                        url = normalized,
                        proxySummary = "BLOCKED",
                        detail = msg
                    )
                )
                return Result.failure(IllegalStateException(msg))
            }
        }

        // Sync latest routes right before loading
        pushRoutesToExtension()
        return backend.loadUri(slot, normalized).onFailure { error ->
            updateSession(slot) { it.copy(lastError = error.message ?: "Navigation failed.") }
        }
    }

    override fun reload(slot: ExperimentalSessionSlot) {
        backend.reload(slot)
    }

    override fun stop(slot: ExperimentalSessionSlot) {
        backend.stop(slot)
    }

    override fun clearSessionStorage(slot: ExperimentalSessionSlot): Result<Unit> {
        val result = backend.clearSessionContextStorage(slot.contextId)
        return result.fold(
            onSuccess = {
                val status = "Cleared Gecko storage context '${slot.contextId}' at ${clockMillis()}"
                updateSession(slot) { it.copy(lastStorageCleanupStatus = status, lastError = null) }
                recordTelemetry(
                    ExperimentalProxyTelemetryEvent(
                        timestampMillis = clockMillis(),
                        type = "storage_cleared",
                        sessionId = slot.sessionId,
                        detail = status
                    )
                )
                Result.success(Unit)
            },
            onFailure = { error ->
                val msg = error.message ?: "Failed to clear Gecko context storage."
                updateSession(slot) { it.copy(lastError = msg) }
                Result.failure(error)
            }
        )
    }

    override fun closeSession(slot: ExperimentalSessionSlot): Result<Unit> {
        backend.closeSession(slot)
        backend.postPortCommand(ExperimentalProxyRoutingPolicy.buildUnbindSessionPayload(slot))
        updateSession(slot) {
            it.copy(
                isOpen = false,
                isLoading = false,
                progress = 0,
                boundTabId = null,
                observedCookieStoreId = "",
                lastMatchedBy = ""
            )
        }
        pushRoutesToExtension()
        refreshMemoryMetrics()
        return Result.success(Unit)
    }

    override fun clearTelemetry() {
        _telemetryEvents.value = emptyList()
    }

    override fun refreshMemoryMetrics() {
        val (pssMb, jvmMb) = backend.readMemorySnapshotMb()
        _runtimeDiagnostics.update {
            it.copy(
                processPssMb = pssMb,
                jvmHeapUsedMb = jvmMb
            )
        }
    }

    override fun getLiveGeckoSession(slot: ExperimentalSessionSlot): GeckoSession? =
        backend.getLiveSession(slot)

    override fun shutdown() {
        ExperimentalSessionSlot.entries.forEach { slot ->
            closeSession(slot)
        }
        backend.shutdown()
    }

    private fun pushRoutesToExtension(): Boolean {
        val payload = ExperimentalProxyRoutingPolicy.buildSyncRoutesPayload(
            sessions = _sessions.value,
            globalFailClosedForUnmapped = _runtimeDiagnostics.value.globalFailClosedForUnmapped
        )
        return backend.postPortCommand(payload)
    }

    private fun handleExtensionTelemetry(payload: JSONObject) {
        val type = payload.optString("type", "unknown")
        val sessionId = payload.optString("sessionId").takeIf { it.isNotBlank() && it != "null" }
        val tabId = payload.optInt("tabId", -1)
        val cookieStoreId = payload.optString("cookieStoreId", "")
        val matchedBy = payload.optString("matchedBy", "")
        val url = payload.optString("url", "")
        val proxySummary = payload.optString("proxySummary", "")
        val rawDetail = payload.optString("detail", "")
        val redactedDetail = ExperimentalProxyRoutingPolicy.redactSecrets(
            rawText = rawDetail,
            configs = _sessions.value.values.map { it.assignedProxy }
        )

        if (type == "webrtc_policy_status") {
            val status = payload.optString("status", "UNKNOWN")
            _runtimeDiagnostics.update {
                it.copy(webRtcPolicyStatus = "$status: $redactedDetail")
            }
        }

        val slot = ExperimentalSessionSlot.fromSessionId(sessionId)
        if (slot != null) {
            updateSession(slot) { current ->
                current.copy(
                    boundTabId = if (tabId >= 0) tabId else current.boundTabId,
                    observedCookieStoreId = cookieStoreId.ifBlank { current.observedCookieStoreId },
                    lastMatchedBy = matchedBy.ifBlank { current.lastMatchedBy },
                    lastRoutedProxySummary = proxySummary.ifBlank { current.lastRoutedProxySummary },
                    lastError = if (
                        type == "request_blocked_fail_closed" ||
                        type == "proxy_fail_closed_blackhole" ||
                        type == "proxy_auth_rejected" ||
                        type == "proxy_auth_missing" ||
                        type == "proxy_auth_host_mismatch"
                    ) {
                        redactedDetail
                    } else {
                        current.lastError
                    }
                )
            }
            if (type == "session_handshake" && tabId >= 0) {
                pushRoutesToExtension()
            }
        }

        recordTelemetry(
            ExperimentalProxyTelemetryEvent(
                timestampMillis = payload.optLong("timestampMs", clockMillis()),
                type = type,
                sessionId = sessionId,
                tabId = tabId,
                cookieStoreId = cookieStoreId,
                matchedBy = matchedBy,
                url = url,
                proxySummary = proxySummary,
                detail = redactedDetail
            )
        )
    }

    private fun updateSession(
        slot: ExperimentalSessionSlot,
        transform: (ExperimentalSessionState) -> ExperimentalSessionState
    ) {
        _sessions.update { current ->
            val existing = current[slot] ?: ExperimentalSessionState(slot = slot)
            current + (slot to transform(existing))
        }
    }

    private fun recordTelemetry(event: ExperimentalProxyTelemetryEvent) {
        _telemetryEvents.update { current ->
            (listOf(event) + current).take(MAX_TELEMETRY_EVENTS)
        }
    }

    companion object {
        private const val MAX_TELEMETRY_EVENTS = 80
    }
}
