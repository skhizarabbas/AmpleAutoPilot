package com.example.experimental.geckoview

import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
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
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Deterministic timeout scheduler abstraction so handshake timeouts run on Android's main Looper
 * in production PoC runs and execute deterministically in JVM/Robolectric unit tests.
 */
internal interface HandshakeTimeoutScheduler {
    fun schedule(delayMs: Long, task: Runnable): () -> Unit
}

internal class MainLooperTimeoutScheduler : HandshakeTimeoutScheduler {
    private val handler = Handler(Looper.getMainLooper())

    override fun schedule(delayMs: Long, task: Runnable): () -> Unit {
        handler.postDelayed(task, delayMs)
        return { handler.removeCallbacks(task) }
    }
}

/**
 * Low-level backend adapter abstracting direct Mozilla GeckoView JNI/native calls so
 * [GeckoViewPocEngineImpl] runs on real Android devices using GeckoView 143 while remaining
 * deterministically testable in JVM/Robolectric unit tests (where libxul.so cannot load).
 */
internal interface GeckoBackendBridge {
    interface Callbacks {
        fun onExtensionInstalled(installed: Boolean, handshakeUrl: String?, error: String?)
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
        val configFileWritten: Boolean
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
    fun attachViewport(slot: ExperimentalSessionSlot, view: GeckoView) {}
    fun detachViewport(slot: ExperimentalSessionSlot, view: GeckoView) {}
    fun readMemorySnapshotMb(): Pair<Double?, Double?>
    fun shutdown()
}

/**
 * Concrete Mozilla GeckoView 143 backend bridge for the isolated Phase 4B.1 PoC.
 * Lazily creates [GeckoRuntime] only when explicitly invoked by the user inside the PoC Lab.
 */
internal class RealGeckoViewBackendBridge(
    private val appContext: Context
) : GeckoBackendBridge {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val liveSessions = mutableMapOf<ExperimentalSessionSlot, GeckoSession>()
    private val attachedViews = mutableMapOf<ExperimentalSessionSlot, WeakReference<GeckoView>>()

    private fun <T> runOnMainThreadSync(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return block()
        }
        val resultRef = AtomicReference<Result<T>>()
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                resultRef.set(Result.success(block()))
            } catch (t: Throwable) {
                resultRef.set(Result.failure(t))
            } finally {
                latch.countDown()
            }
        }
        val completed = latch.await(MAIN_THREAD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (!completed) {
            throw IllegalStateException("Timed out dispatching GeckoView operation to Android main thread.")
        }
        return resultRef.get().getOrThrow()
    }

    override fun initializeRuntime(
        callbacks: GeckoBackendBridge.Callbacks
    ): Result<GeckoBackendBridge.RuntimeInitResult> = runCatching {
        runOnMainThreadSync {
            activeCallbacksRef.set(callbacks)
            val existing = processRuntime
            if (existing != null) {
                safeLogD("Reusing process-scoped GeckoRuntime instance.")
                val ext = processExtension
                if (ext != null) {
                    val derivedUrl = deriveHandshakeUrl(ext)
                    callbacks.onExtensionInstalled(
                        installed = true,
                        handshakeUrl = derivedUrl,
                        error = null
                    )
                    if (processRouterPort != null) {
                        callbacks.onNativePortConnected(true)
                    }
                } else {
                    installBuiltInProxyExtension(existing)
                }
                return@runOnMainThreadSync GeckoBackendBridge.RuntimeInitResult(
                    startupMs = 0L,
                    configFileWritten = configFile().exists()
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
            processRuntime = createdRuntime
            val startupMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
            safeLogD("Created process-scoped GeckoRuntime in ${startupMs}ms.")

            installBuiltInProxyExtension(createdRuntime)

            GeckoBackendBridge.RuntimeInitResult(
                startupMs = startupMs,
                configFileWritten = cfgFile.exists()
            )
        }
    }

    private fun configFile(): File = File(appContext.filesDir, "geckoview-poc-config.yaml")

    private fun writeGeckoConfigFile(): File {
        val file = configFile()
        file.writeText(ExperimentalProxyRoutingPolicy.buildGeckoConfigYaml(disableWebRtcCompletely = false))
        return file
    }

    private fun deriveHandshakeUrl(extension: WebExtension): String? {
        val baseUrl = extension.metaData.baseUrl
        return if (!baseUrl.isNullOrBlank()) {
            if (baseUrl.endsWith("/")) "${baseUrl}handshake.html" else "$baseUrl/handshake.html"
        } else {
            null
        }
    }

    private fun installBuiltInProxyExtension(geckoRuntime: GeckoRuntime) {
        geckoRuntime.webExtensionController
            .ensureBuiltIn(EXTENSION_ASSETS_URI, EXTENSION_ID)
            .accept(
                { extension ->
                    if (extension == null) {
                        activeCallbacksRef.get()?.onExtensionInstalled(
                            installed = false,
                            handshakeUrl = null,
                            error = "ensureBuiltIn returned null WebExtension."
                        )
                        return@accept
                    }
                    processExtension = extension
                    val derivedHandshakeUrl = deriveHandshakeUrl(extension)

                    extension.setMessageDelegate(
                        object : WebExtension.MessageDelegate {
                            override fun onConnect(port: WebExtension.Port) {
                                processRouterPort = port
                                safeLogD("WebExtension native router port connected.")
                                port.setDelegate(object : WebExtension.PortDelegate {
                                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                        val json = message as? JSONObject ?: return
                                        activeCallbacksRef.get()?.onTelemetryMessage(json)
                                    }

                                    override fun onDisconnect(port: WebExtension.Port) {
                                        if (processRouterPort === port) {
                                            processRouterPort = null
                                        }
                                        safeLogW("WebExtension native router port disconnected.")
                                        activeCallbacksRef.get()?.onNativePortConnected(false)
                                    }
                                })
                                activeCallbacksRef.get()?.onNativePortConnected(true)
                            }
                        },
                        NATIVE_ROUTER_APP_ID
                    )
                    activeCallbacksRef.get()?.onExtensionInstalled(
                        installed = true,
                        handshakeUrl = derivedHandshakeUrl,
                        error = null
                    )
                },
                { throwable ->
                    activeCallbacksRef.get()?.onExtensionInstalled(
                        installed = false,
                        handshakeUrl = null,
                        error = throwable?.message ?: "Failed to install built-in GeckoView proxy WebExtension."
                    )
                }
            )
    }

    override fun openSession(
        slot: ExperimentalSessionSlot,
        callbacks: GeckoBackendBridge.Callbacks
    ): Result<Unit> = runCatching {
        runOnMainThreadSync {
            val rt = processRuntime
                ?: error("GeckoRuntime is not initialized. Call initializeRuntime() first.")
            val existing = liveSessions[slot]
            if (existing != null && existing.isOpen) {
                safeLogD("openSession(${slot.sessionId}): session already open, reusing.")
                return@runOnMainThreadSync
            } else if (existing != null) {
                safeLogW("openSession(${slot.sessionId}): replacing stale closed GeckoSession.")
                detachViewportLocked(slot)
                liveSessions.remove(slot)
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
                    if (liveSessions[slot] !== session || !session.isOpen) {
                        safeLogD("Ignored stale onLocationChange for closed/replaced ${slot.sessionId}.")
                        return
                    }
                    if (url != null) {
                        callbacks.onSessionLocationChanged(slot, url)
                    }
                }

                override fun onLoadError(
                    session: GeckoSession,
                    uri: String?,
                    error: WebRequestError
                ): GeckoResult<String>? {
                    if (liveSessions[slot] !== session || !session.isOpen) {
                        safeLogD("Ignored stale onLoadError for closed/replaced ${slot.sessionId}.")
                        return null
                    }
                    callbacks.onSessionLoadError(slot, uri, error.category, error.code)
                    // Return null to let Gecko display its standard error page (never bypass SSL/proxy errors)
                    return null
                }
            }

            session.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    if (liveSessions[slot] !== session || !session.isOpen) return
                    callbacks.onSessionPageStart(slot, url)
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    if (liveSessions[slot] !== session || !session.isOpen) return
                    callbacks.onSessionPageStop(slot, success)
                }

                override fun onProgressChange(session: GeckoSession, progress: Int) {
                    if (liveSessions[slot] !== session || !session.isOpen) return
                    callbacks.onSessionProgressChanged(slot, progress)
                }
            }

            session.contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    if (liveSessions[slot] !== session || !session.isOpen) return
                    callbacks.onSessionTitleChanged(slot, title.orEmpty())
                }
            }

            safeLogD("Opening GeckoSession for ${slot.sessionId} (contextId=${slot.contextId}).")
            session.open(rt)
            liveSessions[slot] = session
        }
    }

    override fun postPortCommand(command: JSONObject): Boolean {
        val port = processRouterPort ?: return false
        return runCatching {
            runOnMainThreadSync {
                port.postMessage(command)
            }
            true
        }.getOrElse { error ->
            safeLogW("postPortCommand failed (${error::class.simpleName}): ${error.message}")
            false
        }
    }

    override fun loadUri(slot: ExperimentalSessionSlot, uri: String): Result<Unit> = runCatching {
        runOnMainThreadSync {
            val session = liveSessions[slot] ?: error("${slot.displayName} is not open.")
            if (!session.isOpen) {
                error("${slot.displayName} GeckoSession is already closed.")
            }
            session.loadUri(uri)
        }
    }

    override fun reload(slot: ExperimentalSessionSlot) {
        runCatching {
            runOnMainThreadSync {
                val session = liveSessions[slot]
                if (session != null && session.isOpen) {
                    session.reload()
                }
            }
        }
    }

    override fun stop(slot: ExperimentalSessionSlot) {
        runCatching {
            runOnMainThreadSync {
                val session = liveSessions[slot]
                if (session != null && session.isOpen) {
                    session.stop()
                }
            }
        }
    }

    override fun clearSessionContextStorage(contextId: String): Result<Unit> = runCatching {
        runOnMainThreadSync {
            val rt = processRuntime ?: error("GeckoRuntime is not initialized.")
            safeLogD("Dispatching StorageController.clearDataForSessionContext(contextId=$contextId).")
            rt.storageController.clearDataForSessionContext(contextId)
        }
    }

    override fun attachViewport(slot: ExperimentalSessionSlot, view: GeckoView) {
        runCatching {
            runOnMainThreadSync {
                val previous = attachedViews[slot]?.get()
                if (previous != null && previous !== view) {
                    safeLogD("Releasing prior GeckoView before re-binding ${slot.sessionId}.")
                    runCatching {
                        if (previous.session != null) {
                            previous.releaseSession()
                        }
                    }
                }
                attachedViews[slot] = WeakReference(view)
            }
        }
    }

    override fun detachViewport(slot: ExperimentalSessionSlot, view: GeckoView) {
        runCatching {
            runOnMainThreadSync {
                val current = attachedViews[slot]?.get()
                if (current === view) {
                    attachedViews.remove(slot)
                }
                if (view.session != null) {
                    runCatching { view.releaseSession() }
                }
            }
        }
    }

    private fun detachViewportLocked(slot: ExperimentalSessionSlot) {
        val view = attachedViews.remove(slot)?.get() ?: return
        runCatching {
            if (view.session != null) {
                safeLogD("Releasing attached GeckoView before closing ${slot.sessionId}.")
                view.releaseSession()
            }
        }.onFailure { error ->
            safeLogW("GeckoView.releaseSession warning for ${slot.sessionId}: ${error.message}")
        }
    }

    override fun closeSession(slot: ExperimentalSessionSlot) {
        runCatching {
            runOnMainThreadSync {
                val session = liveSessions.remove(slot)
                // Always detach GeckoView BEFORE closing GeckoSession to prevent native
                // Display/mIsSessionPoisoned crashes when sessions are closed or reopened.
                detachViewportLocked(slot)
                if (session == null) {
                    safeLogD("closeSession(${slot.sessionId}): no active session to close (idempotent).")
                    return@runOnMainThreadSync
                }
                runCatching {
                    session.navigationDelegate = null
                    session.progressDelegate = null
                    session.contentDelegate = null
                }
                if (session.isOpen) {
                    safeLogD("Closing GeckoSession for ${slot.sessionId} (contextId=${slot.contextId}).")
                    session.close()
                } else {
                    safeLogD("closeSession(${slot.sessionId}): GeckoSession already closed.")
                }
            }
        }.onFailure { error ->
            safeLogW("closeSession(${slot.sessionId}) error (${error::class.simpleName}): ${error.message}")
        }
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
        // Keep process-scoped GeckoRuntime / WebExtension / Port alive so re-entering the lab
        // never attempts a forbidden second GeckoRuntime.create() in the same process.
        activeCallbacksRef.set(null)
    }

    private fun safeLogD(message: String) {
        runCatching { Log.d(LOG_TAG, message) }
    }

    private fun safeLogW(message: String) {
        runCatching { Log.w(LOG_TAG, message) }
    }

    companion object {
        private const val LOG_TAG = "AmpleGeckoPoC"
        private const val MAIN_THREAD_TIMEOUT_MS = 5_000L
        const val EXTENSION_ASSETS_URI = "resource://android/assets/experimental_gecko_proxy_ext/"
        const val EXTENSION_ID = "ample-poc-proxy@ampletech.local"
        const val NATIVE_ROUTER_APP_ID = "ample_poc_proxy_router"

        @Volatile
        private var processRuntime: GeckoRuntime? = null
        @Volatile
        private var processExtension: WebExtension? = null
        @Volatile
        private var processRouterPort: WebExtension.Port? = null
        private val activeCallbacksRef = AtomicReference<GeckoBackendBridge.Callbacks?>(null)
    }
}

/**
 * Isolated Phase 4B.1 implementation of [ExperimentalGeckoProxyEngine].
 *
 * Enforces:
 * - Deterministic local `moz-extension://` session handshake with single-use nonces,
 *   cross-session conflict rejection, and explicit timeout failure states.
 * - Strict fail-closed pre-flight gating: external HTTP/HTTPS navigation is blocked whenever
 *   the router port is disconnected, the session handshake is not BOUND, or a fail-closed
 *   session has no active proxy.
 * - Sanitized telemetry (URL query/fragment/userinfo stripped, passwords/usernames/auth headers redacted).
 */
class GeckoViewPocEngineImpl internal constructor(
    private val backend: GeckoBackendBridge,
    private val timeoutScheduler: HandshakeTimeoutScheduler = MainLooperTimeoutScheduler(),
    private val handshakeTimeoutMs: Long = ExperimentalProxyRoutingPolicy.DEFAULT_HANDSHAKE_TIMEOUT_MS,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val nonceGenerator: (ExperimentalSessionSlot) -> String = { slot ->
        "hs_${slot.sessionId}_${nonceCounter.incrementAndGet()}_${UUID.randomUUID().toString().take(8)}"
    }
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

    private var handshakeBaseUrl: String? = null
    private var authorizedLoopbackProbePort: Int = 0
    private val pendingHandshakeNonces = mutableMapOf<ExperimentalSessionSlot, String>()
    private val pendingHandshakeCancels = mutableMapOf<ExperimentalSessionSlot, () -> Unit>()

    private val backendCallbacks = object : GeckoBackendBridge.Callbacks {
        override fun onExtensionInstalled(
            installed: Boolean,
            handshakeUrl: String?,
            error: String?
        ) {
            if (!handshakeUrl.isNullOrBlank()) {
                handshakeBaseUrl = handshakeUrl
            }
            _runtimeDiagnostics.update {
                it.copy(
                    extensionInstalled = installed,
                    handshakeUrlReady = !handshakeBaseUrl.isNullOrBlank(),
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
            triggerHandshakesForAwaitingSessions()
        }

        override fun onNativePortConnected(connected: Boolean) {
            _runtimeDiagnostics.update { it.copy(nativePortConnected = connected) }
            if (connected) {
                recordTelemetry(
                    ExperimentalProxyTelemetryEvent(
                        timestampMillis = clockMillis(),
                        type = "native_port_connected",
                        detail = "Connected to WebExtension proxy router"
                    )
                )
                pushRoutesToExtension()
                triggerHandshakesForAwaitingSessions()
            } else {
                handleRouterDisconnected()
            }
        }

        override fun onTelemetryMessage(payload: JSONObject) {
            handleExtensionTelemetry(payload)
        }

        override fun onSessionLocationChanged(slot: ExperimentalSessionSlot, url: String) {
            if (_sessions.value[slot]?.isOpen != true) return
            updateSession(slot) {
                it.copy(currentUrl = ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry(url))
            }
        }

        override fun onSessionTitleChanged(slot: ExperimentalSessionSlot, title: String) {
            if (_sessions.value[slot]?.isOpen != true) return
            updateSession(slot) { it.copy(title = title) }
        }

        override fun onSessionProgressChanged(slot: ExperimentalSessionSlot, progress: Int) {
            if (_sessions.value[slot]?.isOpen != true) return
            updateSession(slot) { it.copy(progress = progress) }
        }

        override fun onSessionPageStart(slot: ExperimentalSessionSlot, url: String) {
            if (_sessions.value[slot]?.isOpen != true) return
            updateSession(slot) {
                it.copy(
                    isLoading = true,
                    currentUrl = ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry(url),
                    lastError = null
                )
            }
        }

        override fun onSessionPageStop(slot: ExperimentalSessionSlot, success: Boolean) {
            if (_sessions.value[slot]?.isOpen != true) return
            updateSession(slot) { it.copy(isLoading = false) }
            refreshMemoryMetrics()
        }

        override fun onSessionLoadError(
            slot: ExperimentalSessionSlot,
            uri: String?,
            category: Int,
            code: Int
        ) {
            if (_sessions.value[slot]?.isOpen != true) return
            val safeUri = ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry(uri.orEmpty())
            val categoryLabel = when (category) {
                WebRequestError.ERROR_CATEGORY_PROXY -> "PROXY_ERROR"
                WebRequestError.ERROR_CATEGORY_SECURITY -> "TLS_SECURITY_ERROR"
                WebRequestError.ERROR_CATEGORY_NETWORK -> "NETWORK_ERROR"
                WebRequestError.ERROR_CATEGORY_URI -> "URI_ERROR"
                else -> "LOAD_ERROR($category)"
            }
            val message = "$categoryLabel (code=$code) while loading ${safeUri.ifBlank { "page" }} — fail-closed preserved (no direct fallback)."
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
                    url = safeUri,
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
                        debugYamlConfigWritten = info.configFileWritten,
                        lastRuntimeError = null
                    )
                }
                refreshMemoryMetrics()
                Result.success(Unit)
            },
            onFailure = { error ->
                val msg = sanitizeDetail(error.message ?: "Failed to initialize GeckoRuntime.")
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
                        handshakeState = ExperimentalHandshakeState.PENDING,
                        handshakeError = null,
                        boundTabId = null,
                        observedCookieStoreId = "",
                        lastMatchedBy = "",
                        lastError = null
                    )
                }
                startSessionHandshake(slot)
                refreshMemoryMetrics()
                Result.success(Unit)
            },
            onFailure = { error ->
                val msg = sanitizeDetail(error.message ?: "Failed to open session.")
                updateSession(slot) {
                    it.copy(
                        handshakeState = ExperimentalHandshakeState.FAILED,
                        handshakeError = msg,
                        lastError = msg
                    )
                }
                Result.failure(error)
            }
        )
    }

    override fun retrySessionHandshake(slot: ExperimentalSessionSlot): Result<Unit> {
        val current = _sessions.value[slot]
            ?: return Result.failure(IllegalStateException("Unknown session slot."))
        if (!current.isOpen) {
            return openSession(slot)
        }
        return startSessionHandshake(slot)
    }

    private fun startSessionHandshake(slot: ExperimentalSessionSlot): Result<Unit> {
        cancelHandshakeTimer(slot)

        val diag = _runtimeDiagnostics.value
        val baseUrl = handshakeBaseUrl
        if (!diag.nativePortConnected || baseUrl.isNullOrBlank()) {
            // Stay in PENDING with timeout running so caller sees explicit timeout if router never becomes ready
            val pendingNonce = nonceGenerator(slot)
            pendingHandshakeNonces[slot] = pendingNonce
            updateSession(slot) {
                it.copy(
                    handshakeState = ExperimentalHandshakeState.PENDING,
                    handshakeError = null,
                    boundTabId = null
                )
            }
            scheduleHandshakeTimeout(slot, pendingNonce)
            return Result.success(Unit)
        }

        val nonce = nonceGenerator(slot)
        pendingHandshakeNonces[slot] = nonce
        updateSession(slot) {
            it.copy(
                handshakeState = ExperimentalHandshakeState.PENDING,
                handshakeError = null,
                boundTabId = null,
                observedCookieStoreId = ""
            )
        }

        val registered = backend.postPortCommand(
            ExperimentalProxyRoutingPolicy.buildRegisterHandshakePayload(slot, nonce)
        )
        if (!registered) {
            return failHandshake(slot, "Unable to send register_handshake to WebExtension port.")
        }

        scheduleHandshakeTimeout(slot, nonce)
        val handshakeUri = ExperimentalProxyRoutingPolicy.buildHandshakeUri(baseUrl, slot, nonce)
        val loadResult = backend.loadUri(slot, handshakeUri)
        if (loadResult.isFailure) {
            return failHandshake(
                slot,
                loadResult.exceptionOrNull()?.message ?: "Failed to load local extension handshake page."
            )
        }
        return Result.success(Unit)
    }

    private fun triggerHandshakesForAwaitingSessions() {
        val diag = _runtimeDiagnostics.value
        if (!diag.nativePortConnected || handshakeBaseUrl.isNullOrBlank()) return
        ExperimentalSessionSlot.entries.forEach { slot ->
            val state = _sessions.value[slot]
            if (state != null && state.isOpen && state.handshakeState == ExperimentalHandshakeState.PENDING && state.boundTabId == null) {
                startSessionHandshake(slot)
            }
        }
    }

    private fun scheduleHandshakeTimeout(
        slot: ExperimentalSessionSlot,
        expectedNonce: String,
        overrideTimeoutMs: Long = handshakeTimeoutMs
    ) {
        cancelHandshakeTimer(slot)
        val effectiveTimeoutMs = overrideTimeoutMs.coerceAtLeast(1L)
        val cancelFn = timeoutScheduler.schedule(effectiveTimeoutMs) {
            if (pendingHandshakeNonces[slot] == expectedNonce &&
                _sessions.value[slot]?.handshakeState != ExperimentalHandshakeState.BOUND
            ) {
                pendingHandshakeNonces.remove(slot)
                pendingHandshakeCancels.remove(slot)
                val msg = "${slot.displayName} handshake timed out after ${effectiveTimeoutMs}ms — external navigation blocked (fail-closed)."
                updateSession(slot) {
                    it.copy(
                        handshakeState = ExperimentalHandshakeState.TIMED_OUT,
                        handshakeError = msg,
                        boundTabId = null,
                        observedCookieStoreId = "",
                        lastError = msg
                    )
                }
                recordTelemetry(
                    ExperimentalProxyTelemetryEvent(
                        timestampMillis = clockMillis(),
                        type = "session_handshake_timeout",
                        sessionId = slot.sessionId,
                        proxySummary = "BLOCKED",
                        detail = msg
                    )
                )
            }
        }
        pendingHandshakeCancels[slot] = cancelFn
    }

    private fun cancelHandshakeTimer(slot: ExperimentalSessionSlot) {
        pendingHandshakeCancels.remove(slot)?.invoke()
    }

    private fun failHandshake(
        slot: ExperimentalSessionSlot,
        reason: String,
        eventType: String = "session_handshake_failed"
    ): Result<Unit> {
        cancelHandshakeTimer(slot)
        pendingHandshakeNonces.remove(slot)
        val sanitizedReason = sanitizeDetail(reason)
        updateSession(slot) {
            it.copy(
                handshakeState = ExperimentalHandshakeState.FAILED,
                handshakeError = sanitizedReason,
                boundTabId = null,
                observedCookieStoreId = "",
                lastError = "Handshake failed — navigation blocked (fail-closed): $sanitizedReason"
            )
        }
        recordTelemetry(
            ExperimentalProxyTelemetryEvent(
                timestampMillis = clockMillis(),
                type = eventType,
                sessionId = slot.sessionId,
                proxySummary = "BLOCKED",
                detail = sanitizedReason
            )
        )
        return Result.failure(IllegalStateException(sanitizedReason))
    }

    private fun handleRouterDisconnected() {
        authorizedLoopbackProbePort = 0
        // Cancel pending handshakes, best-effort stop active loads, and invalidate session bindings
        // so zero new external requests can escape while router is disconnected.
        ExperimentalSessionSlot.entries.forEach { slot ->
            cancelHandshakeTimer(slot)
            pendingHandshakeNonces.remove(slot)
            val state = _sessions.value[slot]
            if (state != null && state.isOpen) {
                backend.stop(slot)
                updateSession(slot) {
                    it.copy(
                        isLoading = false,
                        handshakeState = ExperimentalHandshakeState.FAILED,
                        handshakeError = "Proxy router disconnected; re-handshake required.",
                        boundTabId = null,
                        observedCookieStoreId = "",
                        lastError = "Router disconnected — new external navigation blocked (fail-closed). Note: already in-flight sockets cannot be guaranteed to abort instantaneously."
                    )
                }
            }
        }
        recordTelemetry(
            ExperimentalProxyTelemetryEvent(
                timestampMillis = clockMillis(),
                type = "native_port_disconnected",
                proxySummary = "BLOCKED",
                detail = "WebExtension router disconnected; stopped open page loads and blocked new external navigation (fail-closed)."
            )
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
                authFailed = false,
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

        val currentState = _sessions.value[slot]
            ?: return Result.failure(IllegalStateException("Unknown session slot."))
        if (!currentState.isOpen) {
            val openResult = openSession(slot)
            if (openResult.isFailure) return openResult
        }

        val sessionState = _sessions.value[slot]
            ?: return Result.failure(IllegalStateException("Unknown session slot."))
        val isExternalHttp = normalized.startsWith("http://") || normalized.startsWith("https://")
        val safeUrl = ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry(normalized)

        if (isExternalHttp) {
            val diag = _runtimeDiagnostics.value
            if (!diag.nativePortConnected) {
                val msg = "Fail-closed block: WebExtension proxy router is disconnected. External navigation refused."
                return recordPreflightBlock(slot, safeUrl, msg)
            }

            if (sessionState.handshakeState != ExperimentalHandshakeState.BOUND ||
                sessionState.boundTabId == null
            ) {
                val msg = "Fail-closed block: ${slot.displayName} identity is ${sessionState.handshakeState.label} (not bound to router). External navigation refused."
                return recordPreflightBlock(slot, safeUrl, msg)
            }

            val assigned = sessionState.assignedProxy
            val requiresFailClosed = assigned?.failClosed ?: diag.globalFailClosedForUnmapped
            if (requiresFailClosed && (assigned == null || !assigned.enabled)) {
                val msg = "Fail-closed block: ${slot.displayName} has no active proxy configured. Direct connection refused."
                return recordPreflightBlock(slot, safeUrl, msg)
            }
            if (requiresFailClosed && sessionState.authFailed) {
                val msg = "Fail-closed block: ${slot.displayName} proxy authentication failed. Update proxy credentials before retrying."
                return recordPreflightBlock(slot, safeUrl, msg)
            }
        }

        pushRoutesToExtension()
        return backend.loadUri(slot, normalized).onFailure { error ->
            updateSession(slot) { it.copy(lastError = sanitizeDetail(error.message ?: "Navigation failed.")) }
        }
    }

    private fun recordPreflightBlock(
        slot: ExperimentalSessionSlot,
        safeUrl: String,
        message: String
    ): Result<Unit> {
        updateSession(slot) { it.copy(lastError = message) }
        recordTelemetry(
            ExperimentalProxyTelemetryEvent(
                timestampMillis = clockMillis(),
                type = "preflight_fail_closed_blocked",
                sessionId = slot.sessionId,
                tabId = _sessions.value[slot]?.boundTabId ?: -1,
                url = safeUrl,
                proxySummary = "BLOCKED",
                detail = message
            )
        )
        return Result.failure(IllegalStateException(message))
    }

    override fun reload(slot: ExperimentalSessionSlot) {
        val current = _sessions.value[slot] ?: return
        val diag = _runtimeDiagnostics.value
        val requiresFailClosed = current.assignedProxy?.failClosed ?: diag.globalFailClosedForUnmapped
        if (!diag.nativePortConnected ||
            current.handshakeState != ExperimentalHandshakeState.BOUND ||
            (requiresFailClosed && current.authFailed)
        ) {
            recordPreflightBlock(
                slot,
                current.currentUrl,
                "Fail-closed block: cannot reload while router is disconnected, session is unbound, or proxy auth failed."
            )
            return
        }
        backend.reload(slot)
    }

    override fun stop(slot: ExperimentalSessionSlot) {
        backend.stop(slot)
    }

    override fun clearSessionStorage(slot: ExperimentalSessionSlot): Result<Unit> {
        val stateBefore = _sessions.value[slot]
        runCatching {
            Log.d(
                ENGINE_LOG_TAG,
                "clearSessionStorage(${slot.sessionId}): contextId=${slot.contextId} isOpen=${stateBefore?.isOpen} tabId=${stateBefore?.boundTabId} cookieStoreId=${stateBefore?.observedCookieStoreId.orEmpty().ifBlank { "none" }}"
            )
        }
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
                        tabId = stateBefore?.boundTabId ?: -1,
                        cookieStoreId = stateBefore?.observedCookieStoreId.orEmpty(),
                        detail = status
                    )
                )
                Result.success(Unit)
            },
            onFailure = { error ->
                val msg = sanitizeDetail(error.message ?: "Failed to clear Gecko context storage.")
                runCatching { Log.w(ENGINE_LOG_TAG, "clearSessionStorage(${slot.sessionId}) failed: $msg") }
                updateSession(slot) { it.copy(lastError = msg) }
                Result.failure(error)
            }
        )
    }

    override fun closeSession(slot: ExperimentalSessionSlot): Result<Unit> {
        cancelHandshakeTimer(slot)
        pendingHandshakeNonces.remove(slot)
        backend.closeSession(slot)
        backend.postPortCommand(ExperimentalProxyRoutingPolicy.buildUnbindSessionPayload(slot))
        updateSession(slot) {
            it.copy(
                isOpen = false,
                isLoading = false,
                progress = 0,
                handshakeState = ExperimentalHandshakeState.UNBOUND,
                handshakeError = null,
                boundTabId = null,
                observedCookieStoreId = "",
                lastMatchedBy = "",
                authFailed = false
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

    override fun attachViewport(slot: ExperimentalSessionSlot, view: GeckoView) {
        backend.attachViewport(slot, view)
    }

    override fun detachViewport(slot: ExperimentalSessionSlot, view: GeckoView) {
        backend.detachViewport(slot, view)
    }

    override fun setAuthorizedLoopbackProbePort(port: Int): Boolean {
        val sanitizedPort = if (port in 1025..65535) port else 0
        authorizedLoopbackProbePort = sanitizedPort
        if (!_runtimeDiagnostics.value.nativePortConnected) {
            return sanitizedPort == 0
        }
        return backend.postPortCommand(
            ExperimentalProxyRoutingPolicy.buildSetLoopbackProbePortPayload(sanitizedPort)
        )
    }

    override fun loadLocalLoopbackProbeUri(
        slot: ExperimentalSessionSlot,
        uri: String
    ): Result<Unit> {
        val diag = _runtimeDiagnostics.value
        val sessionState = _sessions.value[slot]
            ?: return Result.failure(IllegalStateException("Unknown session slot."))
        if (!diag.nativePortConnected) {
            return Result.failure(IllegalStateException("Fail-closed: WebExtension router port is disconnected."))
        }
        if (!sessionState.isOpen ||
            sessionState.handshakeState != ExperimentalHandshakeState.BOUND ||
            sessionState.boundTabId == null
        ) {
            return Result.failure(
                IllegalStateException("Fail-closed: ${slot.displayName} is not bound (${sessionState.handshakeState.label}).")
            )
        }
        if (!ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl(uri, authorizedLoopbackProbePort)) {
            return Result.failure(
                IllegalStateException("Fail-closed: URI is not an authorized 127.0.0.1:$authorizedLoopbackProbePort/poc_probe/ endpoint.")
            )
        }
        return backend.loadUri(slot, uri)
    }

    override fun probeHandshakeTimeout(
        slot: ExperimentalSessionSlot,
        timeoutMs: Long
    ): Result<Unit> {
        val diag = _runtimeDiagnostics.value
        val sessionState = _sessions.value[slot]
            ?: return Result.failure(IllegalStateException("Unknown session slot."))
        if (!diag.nativePortConnected) {
            return Result.failure(IllegalStateException("Router port must be connected before timeout probe."))
        }
        if (!sessionState.isOpen) {
            return Result.failure(IllegalStateException("${slot.displayName} must be open before timeout probe."))
        }
        cancelHandshakeTimer(slot)
        val probeNonce = nonceGenerator(slot)
        pendingHandshakeNonces[slot] = probeNonce
        updateSession(slot) {
            it.copy(
                handshakeState = ExperimentalHandshakeState.PENDING,
                handshakeError = null,
                boundTabId = null,
                observedCookieStoreId = ""
            )
        }
        val registered = backend.postPortCommand(
            ExperimentalProxyRoutingPolicy.buildRegisterHandshakePayload(slot, probeNonce)
        )
        if (!registered) {
            return failHandshake(slot, "Failed to register timeout-probe nonce with WebExtension.")
        }
        // Intentionally load about:blank instead of handshake.html so real timeout scheduler fires TIMED_OUT
        scheduleHandshakeTimeout(slot, probeNonce, overrideTimeoutMs = timeoutMs.coerceIn(50L, handshakeTimeoutMs))
        backend.loadUri(slot, "about:blank")
        return Result.success(Unit)
    }

    override fun probeDuplicateTabOwnership(
        targetSlot: ExperimentalSessionSlot,
        carrierSlot: ExperimentalSessionSlot
    ): Result<Unit> {
        if (targetSlot == carrierSlot) {
            return Result.failure(IllegalArgumentException("Target and carrier slots must be distinct."))
        }
        val diag = _runtimeDiagnostics.value
        val baseUrl = handshakeBaseUrl
        if (!diag.nativePortConnected || baseUrl.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Router port and handshake URL must be ready."))
        }
        val carrierState = _sessions.value[carrierSlot]
        if (carrierState == null ||
            !carrierState.isOpen ||
            carrierState.handshakeState != ExperimentalHandshakeState.BOUND ||
            carrierState.boundTabId == null
        ) {
            return Result.failure(IllegalStateException("${carrierSlot.displayName} must be BOUND before duplicate-tab probe."))
        }

        cancelHandshakeTimer(targetSlot)
        val probeNonce = nonceGenerator(targetSlot)
        pendingHandshakeNonces[targetSlot] = probeNonce
        updateSession(targetSlot) {
            it.copy(
                handshakeState = ExperimentalHandshakeState.PENDING,
                handshakeError = null,
                boundTabId = null,
                observedCookieStoreId = ""
            )
        }
        val registered = backend.postPortCommand(
            ExperimentalProxyRoutingPolicy.buildRegisterHandshakePayload(targetSlot, probeNonce)
        )
        if (!registered) {
            return failHandshake(targetSlot, "Failed to register duplicate-tab probe nonce.")
        }
        scheduleHandshakeTimeout(targetSlot, probeNonce)
        // Load targetSlot's handshake page INSIDE carrierSlot's bound GeckoSession so real GeckoView
        // reports carrierSlot's sender.tab.id and background.js must reject with session_handshake_conflict
        val conflictUri = ExperimentalProxyRoutingPolicy.buildHandshakeUri(baseUrl, targetSlot, probeNonce)
        return backend.loadUri(carrierSlot, conflictUri)
    }

    override fun probeInvalidHandshakeNonce(slot: ExperimentalSessionSlot): Result<Unit> {
        val diag = _runtimeDiagnostics.value
        val baseUrl = handshakeBaseUrl
        if (!diag.nativePortConnected || baseUrl.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Router port and handshake URL must be ready."))
        }
        val state = _sessions.value[slot]
        if (state == null || !state.isOpen) {
            return Result.failure(IllegalStateException("${slot.displayName} must be open before invalid-nonce probe."))
        }
        // Intentionally do NOT register this nonce via register_handshake so real background.js rejects it
        val invalidNonce = "expired_invalid_nonce_${clockMillis()}"
        val invalidUri = ExperimentalProxyRoutingPolicy.buildHandshakeUri(baseUrl, slot, invalidNonce)
        return backend.loadUri(slot, invalidUri)
    }

    override fun triggerSimulatedRouterDisconnect(reconnectAfterMs: Long): Result<Unit> {
        if (!_runtimeDiagnostics.value.nativePortConnected) {
            return Result.failure(IllegalStateException("Router port is already disconnected."))
        }
        val sent = backend.postPortCommand(
            ExperimentalProxyRoutingPolicy.buildDisconnectPortForTestPayload(reconnectAfterMs)
        )
        return if (sent) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("Failed to post disconnect_port_for_test to WebExtension."))
        }
    }

    override fun shutdown() {
        setAuthorizedLoopbackProbePort(0)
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
        val safeUrl = ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry(payload.optString("url", ""))
        val proxySummary = sanitizeDetail(payload.optString("proxySummary", ""))
        val redactedDetail = sanitizeDetail(payload.optString("detail", ""))

        when (type) {
            "port_ready" -> {
                val announcedUrl = payload.optString("handshakeUrl", "")
                if (announcedUrl.isNotBlank()) {
                    handshakeBaseUrl = announcedUrl
                    _runtimeDiagnostics.update { it.copy(handshakeUrlReady = true) }
                    triggerHandshakesForAwaitingSessions()
                }
            }

            "webrtc_policy_status" -> {
                val status = payload.optString("status", "UNKNOWN")
                _runtimeDiagnostics.update {
                    it.copy(webRtcPolicyStatus = "$status: $redactedDetail")
                }
            }

            "session_handshake_confirmed" -> {
                val slot = ExperimentalSessionSlot.fromSessionId(sessionId)
                val nonce = payload.optString("nonce", "")
                if (slot != null) {
                    if (_sessions.value[slot]?.isOpen != true) {
                        runCatching {
                            Log.d(ENGINE_LOG_TAG, "Ignored stale handshake confirmation for closed ${slot.sessionId}.")
                        }
                        return
                    }
                    val expectedNonce = pendingHandshakeNonces[slot]
                    val otherSlot = ExperimentalSessionSlot.entries.first { it != slot }
                    val otherTabId = _sessions.value[otherSlot]?.boundTabId

                    when {
                        expectedNonce == null || expectedNonce != nonce -> {
                            failHandshake(slot, "Handshake confirmation rejected: nonce mismatch.")
                            return
                        }
                        tabId < 0 -> {
                            failHandshake(slot, "Handshake confirmation rejected: invalid tabId=$tabId.")
                            return
                        }
                        otherTabId != null && otherTabId == tabId -> {
                            failHandshake(
                                slot,
                                "Identity conflict: tabId=$tabId is already exclusively bound to ${otherSlot.displayName}."
                            )
                            return
                        }
                        else -> {
                            cancelHandshakeTimer(slot)
                            pendingHandshakeNonces.remove(slot)
                            updateSession(slot) {
                                it.copy(
                                    handshakeState = ExperimentalHandshakeState.BOUND,
                                    handshakeError = null,
                                    boundTabId = tabId,
                                    observedCookieStoreId = cookieStoreId,
                                    lastError = null
                                )
                            }
                            pushRoutesToExtension()
                        }
                    }
                }
            }

            "session_handshake_rejected", "session_handshake_conflict" -> {
                val slot = ExperimentalSessionSlot.fromSessionId(sessionId)
                if (slot != null) {
                    failHandshake(
                        slot = slot,
                        reason = redactedDetail.ifBlank { "Handshake rejected by router ($type)." },
                        eventType = type
                    )
                    return
                }
            }
        }

        val slot = ExperimentalSessionSlot.fromSessionId(sessionId)
        if (slot != null && type != "session_handshake_confirmed") {
            val isAuthError = type == "proxy_auth_rejected" ||
                type == "proxy_auth_missing" ||
                type == "proxy_auth_host_mismatch"
            val isBlockError = type == "request_blocked_fail_closed" ||
                type == "background_request_blocked_fail_closed" ||
                type == "proxy_fail_closed_blackhole"

            updateSession(slot) { current ->
                val updatedStoreId = if (
                    current.handshakeState == ExperimentalHandshakeState.BOUND &&
                    cookieStoreId.isNotBlank()
                ) {
                    cookieStoreId
                } else {
                    current.observedCookieStoreId
                }
                current.copy(
                    observedCookieStoreId = updatedStoreId,
                    lastMatchedBy = matchedBy.ifBlank { current.lastMatchedBy },
                    lastRoutedProxySummary = proxySummary.ifBlank { current.lastRoutedProxySummary },
                    authFailed = if (isAuthError) true else current.authFailed,
                    lastError = if (isAuthError || isBlockError) redactedDetail else current.lastError
                )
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
                url = safeUrl,
                proxySummary = proxySummary,
                detail = redactedDetail
            )
        )
    }

    private fun sanitizeDetail(raw: String): String =
        ExperimentalProxyRoutingPolicy.redactSecrets(
            rawText = raw,
            configs = _sessions.value.values.map { it.assignedProxy }
        )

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
        private const val ENGINE_LOG_TAG = "AmpleGeckoEngine"
        private const val MAX_TELEMETRY_EVENTS = 80
        private val nonceCounter = AtomicLong(0L)
    }
}
