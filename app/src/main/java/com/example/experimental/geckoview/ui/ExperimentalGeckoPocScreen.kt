package com.example.experimental.geckoview.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.experimental.geckoview.ExperimentalHandshakeState
import com.example.experimental.geckoview.ExperimentalProxyProtocol
import com.example.experimental.geckoview.ExperimentalProxyTelemetryEvent
import com.example.experimental.geckoview.ExperimentalRuntimeDiagnostics
import com.example.experimental.geckoview.ExperimentalSessionSlot
import com.example.experimental.geckoview.ExperimentalSessionState
import com.example.ui.theme.MonoCodeStyle
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExperimentalGeckoPocScreen(
    viewModel: ExperimentalGeckoViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val diagnostics by viewModel.runtimeDiagnostics.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val forms by viewModel.forms.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetryEvents.collectAsStateWithLifecycle()
    val noProxyVerification by viewModel.noProxyVerificationState.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(statusMessage) {
        val message = statusMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.consumeStatusMessage()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.poc_gecko_title),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.poc_gecko_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("poc_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = viewModel::refreshMemoryMetrics,
                        modifier = Modifier.testTag("poc_refresh_metrics_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.poc_cd_refresh_metrics)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            val isWide = maxWidth >= 720.dp

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 1120.dp)
                    .testTag("poc_gecko_list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    ExperimentalBannerCard()
                }

                item {
                    RuntimeDiagnosticsCard(
                        diagnostics = diagnostics,
                        onInitializeBoth = viewModel::initializeAndOpenBothSessions,
                        onLoadBoth = viewModel::loadBothSessionsSimultaneously,
                        onToggleGlobalFailClosed = viewModel::setGlobalFailClosedForUnmapped
                    )
                }

                item {
                    ExperimentalNoProxyVerificationSection(
                        state = noProxyVerification,
                        onRunAll = viewModel::runAllNoProxyChecks,
                        onRunHandshake = viewModel::runHandshakeNoProxyChecks,
                        onRunStorage = viewModel::runStorageNoProxyChecks,
                        onRunLifecycle = viewModel::runLifecycleNoProxyChecks,
                        onReset = viewModel::resetNoProxyChecks
                    )
                }

                item {
                    val stateA = sessions[ExperimentalSessionSlot.SESSION_A]
                        ?: ExperimentalSessionState(ExperimentalSessionSlot.SESSION_A)
                    val stateB = sessions[ExperimentalSessionSlot.SESSION_B]
                        ?: ExperimentalSessionState(ExperimentalSessionSlot.SESSION_B)
                    val formA = forms[ExperimentalSessionSlot.SESSION_A] ?: SessionProxyFormState()
                    val formB = forms[ExperimentalSessionSlot.SESSION_B] ?: SessionProxyFormState()

                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SessionLabCard(
                                state = stateA,
                                form = formA,
                                liveSession = viewModel.getLiveGeckoSession(ExperimentalSessionSlot.SESSION_A),
                                onAttachViewport = { viewModel.attachViewport(ExperimentalSessionSlot.SESSION_A, it) },
                                onDetachViewport = { viewModel.detachViewport(ExperimentalSessionSlot.SESSION_A, it) },
                                onUpdateForm = { viewModel.updateForm(ExperimentalSessionSlot.SESSION_A, it) },
                                onApplyProxy = { viewModel.applyProxy(ExperimentalSessionSlot.SESSION_A) },
                                onClearProxy = { viewModel.clearProxy(ExperimentalSessionSlot.SESSION_A) },
                                onRetryHandshake = { viewModel.retrySessionHandshake(ExperimentalSessionSlot.SESSION_A) },
                                onLoadUrl = { viewModel.loadUrl(ExperimentalSessionSlot.SESSION_A, it) },
                                onReload = { viewModel.reload(ExperimentalSessionSlot.SESSION_A) },
                                onStop = { viewModel.stop(ExperimentalSessionSlot.SESSION_A) },
                                onClearStorage = { viewModel.clearSessionStorage(ExperimentalSessionSlot.SESSION_A) },
                                onCloseSession = { viewModel.closeSession(ExperimentalSessionSlot.SESSION_A) },
                                modifier = Modifier.weight(1f)
                            )
                            SessionLabCard(
                                state = stateB,
                                form = formB,
                                liveSession = viewModel.getLiveGeckoSession(ExperimentalSessionSlot.SESSION_B),
                                onAttachViewport = { viewModel.attachViewport(ExperimentalSessionSlot.SESSION_B, it) },
                                onDetachViewport = { viewModel.detachViewport(ExperimentalSessionSlot.SESSION_B, it) },
                                onUpdateForm = { viewModel.updateForm(ExperimentalSessionSlot.SESSION_B, it) },
                                onApplyProxy = { viewModel.applyProxy(ExperimentalSessionSlot.SESSION_B) },
                                onClearProxy = { viewModel.clearProxy(ExperimentalSessionSlot.SESSION_B) },
                                onRetryHandshake = { viewModel.retrySessionHandshake(ExperimentalSessionSlot.SESSION_B) },
                                onLoadUrl = { viewModel.loadUrl(ExperimentalSessionSlot.SESSION_B, it) },
                                onReload = { viewModel.reload(ExperimentalSessionSlot.SESSION_B) },
                                onStop = { viewModel.stop(ExperimentalSessionSlot.SESSION_B) },
                                onClearStorage = { viewModel.clearSessionStorage(ExperimentalSessionSlot.SESSION_B) },
                                onCloseSession = { viewModel.closeSession(ExperimentalSessionSlot.SESSION_B) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            SessionLabCard(
                                state = stateA,
                                form = formA,
                                liveSession = viewModel.getLiveGeckoSession(ExperimentalSessionSlot.SESSION_A),
                                onAttachViewport = { viewModel.attachViewport(ExperimentalSessionSlot.SESSION_A, it) },
                                onDetachViewport = { viewModel.detachViewport(ExperimentalSessionSlot.SESSION_A, it) },
                                onUpdateForm = { viewModel.updateForm(ExperimentalSessionSlot.SESSION_A, it) },
                                onApplyProxy = { viewModel.applyProxy(ExperimentalSessionSlot.SESSION_A) },
                                onClearProxy = { viewModel.clearProxy(ExperimentalSessionSlot.SESSION_A) },
                                onRetryHandshake = { viewModel.retrySessionHandshake(ExperimentalSessionSlot.SESSION_A) },
                                onLoadUrl = { viewModel.loadUrl(ExperimentalSessionSlot.SESSION_A, it) },
                                onReload = { viewModel.reload(ExperimentalSessionSlot.SESSION_A) },
                                onStop = { viewModel.stop(ExperimentalSessionSlot.SESSION_A) },
                                onClearStorage = { viewModel.clearSessionStorage(ExperimentalSessionSlot.SESSION_A) },
                                onCloseSession = { viewModel.closeSession(ExperimentalSessionSlot.SESSION_A) }
                            )
                            SessionLabCard(
                                state = stateB,
                                form = formB,
                                liveSession = viewModel.getLiveGeckoSession(ExperimentalSessionSlot.SESSION_B),
                                onAttachViewport = { viewModel.attachViewport(ExperimentalSessionSlot.SESSION_B, it) },
                                onDetachViewport = { viewModel.detachViewport(ExperimentalSessionSlot.SESSION_B, it) },
                                onUpdateForm = { viewModel.updateForm(ExperimentalSessionSlot.SESSION_B, it) },
                                onApplyProxy = { viewModel.applyProxy(ExperimentalSessionSlot.SESSION_B) },
                                onClearProxy = { viewModel.clearProxy(ExperimentalSessionSlot.SESSION_B) },
                                onRetryHandshake = { viewModel.retrySessionHandshake(ExperimentalSessionSlot.SESSION_B) },
                                onLoadUrl = { viewModel.loadUrl(ExperimentalSessionSlot.SESSION_B, it) },
                                onReload = { viewModel.reload(ExperimentalSessionSlot.SESSION_B) },
                                onStop = { viewModel.stop(ExperimentalSessionSlot.SESSION_B) },
                                onClearStorage = { viewModel.clearSessionStorage(ExperimentalSessionSlot.SESSION_B) },
                                onCloseSession = { viewModel.closeSession(ExperimentalSessionSlot.SESSION_B) }
                            )
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Live Proxy Routing Telemetry (${telemetry.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        OutlinedButton(
                            onClick = viewModel::clearTelemetry,
                            modifier = Modifier.testTag("poc_clear_telemetry_button")
                        ) {
                            Text(stringResource(R.string.action_clear))
                        }
                    }
                }

                if (telemetry.isEmpty()) {
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Text(
                                text = "No telemetry yet. Initialize GeckoRuntime, assign distinct test proxies to Session A and Session B, and load a test endpoint to inspect actual proxy routing events.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                } else {
                    items(
                        items = telemetry.take(30),
                        key = { it.eventId }
                    ) { event ->
                        TelemetryEventRow(event = event)
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun ExperimentalBannerCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Filled.Science,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(22.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.poc_banner_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.poc_banner_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun RuntimeDiagnosticsCard(
    diagnostics: ExperimentalRuntimeDiagnostics,
    onInitializeBoth: () -> Unit,
    onLoadBoth: () -> Unit,
    onToggleGlobalFailClosed: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "GeckoView Runtime & Isolation Telemetry",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(
                text = buildString {
                    appendLine("GeckoView: ${diagnostics.geckoViewVersion}")
                    appendLine("Runtime: ${if (diagnostics.runtimeInitialized) "INITIALIZED (${diagnostics.runtimeStartupMs ?: 0} ms)" else "NOT STARTED"}")
                    appendLine("WebExtension: ${if (diagnostics.extensionInstalled) "INSTALLED" else "PENDING"} · Port: ${if (diagnostics.nativePortConnected) "CONNECTED" else "DISCONNECTED"}")
                    appendLine("Handshake Page URL: ${if (diagnostics.handshakeUrlReady) "READY" else "PENDING"}")
                    appendLine("WebRTC Policy: ${diagnostics.webRtcPolicyStatus}")
                    appendLine("Debug YAML Written: ${diagnostics.debugYamlConfigWritten} (debuggable builds only — unverified on release)")
                    val pssText = diagnostics.processPssMb?.let { String.format(Locale.US, "%.1f MB", it) } ?: "N/A"
                    val heapText = diagnostics.jvmHeapUsedMb?.let { String.format(Locale.US, "%.1f MB", it) } ?: "N/A"
                    append("Memory Snapshot: PSS $pssText · JVM Heap $heapText")
                },
                style = MonoCodeStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Text(
                    text = ExperimentalRuntimeDiagnostics.LEAK_PROTECTION_DISCLAIMER,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }

            diagnostics.lastRuntimeError?.let { error ->
                Text(
                    text = "Runtime Error: $error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Global Fail-Closed (Unmapped Traffic)",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Block any request whose tab/context cannot be matched to a session.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = diagnostics.globalFailClosedForUnmapped,
                    onCheckedChange = onToggleGlobalFailClosed,
                    modifier = Modifier.testTag("poc_global_fail_closed_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onInitializeBoth,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("poc_init_sessions_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Start A & B")
                }
                OutlinedButton(
                    onClick = onLoadBoth,
                    enabled = diagnostics.runtimeInitialized,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("poc_load_both_button")
                ) {
                    Text("Load Both URLs")
                }
            }
        }
    }
}

@Composable
private fun SessionLabCard(
    state: ExperimentalSessionState,
    form: SessionProxyFormState,
    liveSession: GeckoSession?,
    onAttachViewport: (GeckoView) -> Unit,
    onDetachViewport: (GeckoView) -> Unit,
    onUpdateForm: ((SessionProxyFormState) -> SessionProxyFormState) -> Unit,
    onApplyProxy: () -> Unit,
    onClearProxy: () -> Unit,
    onRetryHandshake: () -> Unit,
    onLoadUrl: (String?) -> Unit,
    onReload: () -> Unit,
    onStop: () -> Unit,
    onClearStorage: () -> Unit,
    onCloseSession: () -> Unit,
    modifier: Modifier = Modifier
) {
    val slotKey = state.slot.sessionId

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${state.slot.displayName} (${if (state.isOpen) "OPEN" else "CLOSED"})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    val handshakeColor = when (state.handshakeState) {
                        ExperimentalHandshakeState.BOUND -> MaterialTheme.colorScheme.primary
                        ExperimentalHandshakeState.TIMED_OUT,
                        ExperimentalHandshakeState.FAILED -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.secondary
                    }
                    Text(
                        text = "Handshake: ${state.handshakeState.label} · tabId=${state.boundTabId ?: "unbound"}",
                        style = MonoCodeStyle,
                        color = handshakeColor
                    )
                    Text(
                        text = "contextId=${state.slot.contextId} · cookieStoreId=${state.observedCookieStoreId.ifBlank { "(pending)" }} · matchedBy=${state.lastMatchedBy.ifBlank { "none" }}",
                        style = MonoCodeStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onClearStorage,
                    modifier = Modifier.testTag("poc_clear_storage_$slotKey")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = "Clear ${state.slot.displayName} storage"
                    )
                }
            }

            Text(
                text = "Active Route: ${state.lastRoutedProxySummary}",
                style = MonoCodeStyle,
                color = MaterialTheme.colorScheme.primary
            )

            if (state.isOpen && state.handshakeState != ExperimentalHandshakeState.BOUND) {
                OutlinedButton(
                    onClick = onRetryHandshake,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("poc_retry_handshake_$slotKey")
                ) {
                    Text("Retry Handshake (${state.handshakeState.label})")
                }
            }

            state.handshakeError?.let { hsError ->
                Text(
                    text = "Handshake: $hsError",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (state.authFailed) {
                Text(
                    text = "Proxy authentication failed (blocked fail-closed until valid credentials are re-applied).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            state.lastError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            state.lastStorageCleanupStatus?.let { cleanup ->
                Text(
                    text = cleanup,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Protocol selector
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExperimentalProxyProtocol.entries.forEach { protocol ->
                    FilterChip(
                        selected = form.protocol == protocol,
                        onClick = { onUpdateForm { it.copy(protocol = protocol) } },
                        label = { Text(protocol.label) },
                        modifier = Modifier.testTag("poc_proto_${slotKey}_${protocol.name.lowercase()}")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = form.host,
                    onValueChange = { value -> onUpdateForm { it.copy(host = value) } },
                    label = { Text("Proxy Host") },
                    placeholder = { Text("192.168.1.10") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(2f)
                        .testTag("poc_host_$slotKey")
                )
                OutlinedTextField(
                    value = form.portText,
                    onValueChange = { value -> onUpdateForm { it.copy(portText = value) } },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("poc_port_$slotKey")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = form.username,
                    onValueChange = { value -> onUpdateForm { it.copy(username = value) } },
                    label = { Text("Username (opt)") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("poc_user_$slotKey")
                )
                OutlinedTextField(
                    value = form.password,
                    onValueChange = { value -> onUpdateForm { it.copy(password = value) } },
                    label = { Text("Password (opt)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("poc_pass_$slotKey")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Fail-Closed", style = MaterialTheme.typography.labelMedium)
                    Switch(
                        checked = form.failClosed,
                        onCheckedChange = { checked -> onUpdateForm { it.copy(failClosed = checked) } },
                        modifier = Modifier.testTag("poc_fail_closed_$slotKey")
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("SOCKS Remote DNS (unverified)", style = MaterialTheme.typography.labelSmall)
                    Switch(
                        checked = form.remoteDns,
                        onCheckedChange = { checked -> onUpdateForm { it.copy(remoteDns = checked) } },
                        modifier = Modifier.testTag("poc_remote_dns_$slotKey")
                    )
                }
            }

            if (form.protocol == ExperimentalProxyProtocol.SOCKS5) {
                Text(
                    text = "SOCKS5 supports no-auth and RFC 1929 username/password via ProxyInfo (no GSSAPI or interactive 407). Device verification required.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onApplyProxy,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("poc_apply_proxy_$slotKey")
                ) {
                    Text("Apply Proxy")
                }
                OutlinedButton(
                    onClick = onClearProxy,
                    modifier = Modifier.testTag("poc_clear_proxy_$slotKey")
                ) {
                    Text("Unset")
                }
                OutlinedButton(
                    onClick = onCloseSession,
                    enabled = state.isOpen,
                    modifier = Modifier.testTag("poc_close_session_$slotKey")
                ) {
                    Text("Close")
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // URL navigation bar + test presets
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = form.urlInput,
                    onValueChange = { value -> onUpdateForm { it.copy(urlInput = value) } },
                    label = { Text("Test URL") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("poc_url_$slotKey")
                )
                Button(
                    onClick = { onLoadUrl(null) },
                    modifier = Modifier.testTag("poc_go_$slotKey")
                ) {
                    Text("Go")
                }
                IconButton(
                    onClick = if (state.isLoading) onStop else onReload,
                    modifier = Modifier.testTag("poc_reload_stop_$slotKey")
                ) {
                    Icon(
                        imageVector = if (state.isLoading) Icons.Filled.Stop else Icons.Filled.Refresh,
                        contentDescription = if (state.isLoading) "Stop loading" else "Reload"
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = false,
                    onClick = { onLoadUrl("https://api.ipify.org?format=json") },
                    label = { Text("Check IP") }
                )
                FilterChip(
                    selected = false,
                    onClick = {
                        val tag = if (state.slot == ExperimentalSessionSlot.SESSION_A) "sessionA" else "sessionB"
                        onLoadUrl("https://httpbin.org/cookies/set?ample_poc=$tag")
                    },
                    label = { Text("Set Cookie") }
                )
                FilterChip(
                    selected = false,
                    onClick = { onLoadUrl("https://httpbin.org/cookies") },
                    label = { Text("Read Cookies") }
                )
            }

            if (state.isLoading) {
                LinearProgressIndicator(
                    progress = { (state.progress.coerceIn(0, 100)) / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Live embedded GeckoView viewport
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .testTag("poc_viewport_$slotKey"),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                if (state.isOpen && liveSession != null && liveSession.isOpen) {
                    GeckoSessionViewport(
                        session = liveSession,
                        onAttachViewport = onAttachViewport,
                        onDetachViewport = onDetachViewport,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Tap 'Start A & B' above to open ${state.slot.displayName}'s isolated GeckoSession.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GeckoSessionViewport(
    session: GeckoSession,
    onAttachViewport: (GeckoView) -> Unit,
    onDetachViewport: (GeckoView) -> Unit,
    modifier: Modifier = Modifier
) {
    val holder = remember { arrayOfNulls<GeckoView>(1) }
    DisposableEffect(session) {
        onDispose {
            val view = holder[0]
            if (view != null && view.session === session) {
                runCatching { view.releaseSession() }
            }
        }
    }
    AndroidView(
        factory = { context ->
            GeckoView(context).also { view ->
                holder[0] = view
                onAttachViewport(view)
                if (session.isOpen) {
                    runCatching { view.setSession(session) }
                }
            }
        },
        update = { view ->
            holder[0] = view
            onAttachViewport(view)
            if (view.session !== session) {
                if (view.session != null) {
                    runCatching { view.releaseSession() }
                }
                if (session.isOpen) {
                    runCatching { view.setSession(session) }
                }
            }
        },
        onRelease = { view ->
            onDetachViewport(view)
            if (view.session != null) {
                runCatching { view.releaseSession() }
            }
            if (holder[0] === view) {
                holder[0] = null
            }
        },
        modifier = modifier
    )
}

@Composable
private fun TelemetryEventRow(event: ExperimentalProxyTelemetryEvent) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = "[${event.type}] session=${event.sessionId ?: "none"} tabId=${event.tabId} match=${event.matchedBy.ifBlank { "-" }}",
                style = MonoCodeStyle,
                color = MaterialTheme.colorScheme.primary
            )
            if (event.proxySummary.isNotBlank() || event.cookieStoreId.isNotBlank()) {
                Text(
                    text = "proxy=${event.proxySummary.ifBlank { "-" }} · cookieStoreId=${event.cookieStoreId.ifBlank { "-" }}",
                    style = MonoCodeStyle,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            if (event.url.isNotBlank()) {
                Text(
                    text = event.url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (event.detail.isNotBlank()) {
                Text(
                    text = event.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}
