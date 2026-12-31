package com.example.ui.sessions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.WebAsset
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.BrowserSession
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionStatus
import com.example.domain.model.SessionTab
import com.example.engine.profile.ProfileStorageStatus
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.ErrorStateView
import com.example.ui.components.LoadingStateView
import com.example.ui.components.StatusPill
import com.example.ui.components.formatTimestamp
import com.example.ui.state.UiState
import com.example.ui.theme.MonoCodeStyle

@Composable
fun SessionsScreen(
    viewModel: SessionsViewModel,
    openCreateInitially: Boolean,
    onConsumeCreateRequest: () -> Unit,
    onLaunchSession: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val statusFilter by viewModel.statusFilter.collectAsStateWithLifecycle()
    val expandedSessionId by viewModel.expandedSessionId.collectAsStateWithLifecycle()
    val actionError by viewModel.actionError.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val failedDeletion by viewModel.failedDeletion.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    var showEditorDialog by remember { mutableStateOf(false) }
    var editingSession by remember { mutableStateOf<BrowserSession?>(null) }
    var sessionPendingDelete by remember { mutableStateOf<BrowserSession?>(null) }
    var tabTargetSession by remember { mutableStateOf<BrowserSession?>(null) }
    var storageTargetSession by remember { mutableStateOf<BrowserSession?>(null) }

    LaunchedEffect(openCreateInitially) {
        if (openCreateInitially) {
            editingSession = null
            viewModel.clearActionError()
            showEditorDialog = true
            onConsumeCreateRequest()
        }
    }

    LaunchedEffect(snackbarMessage) {
        val message = snackbarMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearSnackbar()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .align(Alignment.TopCenter)
        ) {
            // Header + Search + Filter Chips
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.sessions_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Persistent Room workspace containers",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = viewModel::onSearchQueryChange,
                    placeholder = { Text(stringResource(R.string.sessions_search_placeholder)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { viewModel.onSearchQueryChange("") },
                                modifier = Modifier.testTag("sessions_clear_search_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.cd_search_clear)
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sessions_search_input")
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = statusFilter == null,
                            onClick = { viewModel.onStatusFilterChange(null) },
                            label = { Text(stringResource(R.string.sessions_filter_all)) },
                            modifier = Modifier.testTag("filter_all")
                        )
                    }
                    items(SessionStatus.entries) { status ->
                        FilterChip(
                            selected = statusFilter == status,
                            onClick = { viewModel.onStatusFilterChange(status) },
                            label = { Text(status.label) },
                            modifier = Modifier.testTag("filter_${status.name.lowercase()}")
                        )
                    }
                }
            }

            when (val state = uiState) {
                is UiState.Loading -> LoadingStateView("Loading browser sessions…")
                is UiState.Error -> ErrorStateView(
                    message = state.message,
                    onRetry = viewModel::retry
                )
                is UiState.Success -> {
                    val data = state.data
                    val proxyMap = remember(data.proxies) {
                        data.proxies.associateBy { it.id }
                    }

                    if (data.sessions.isEmpty()) {
                        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            val isFiltering = searchQuery.isNotBlank() || statusFilter != null
                            EmptyStateCard(
                                icon = Icons.Outlined.WebAsset,
                                title = if (isFiltering) {
                                    stringResource(R.string.sessions_search_empty_title)
                                } else {
                                    stringResource(R.string.sessions_empty_title)
                                },
                                subtitle = if (isFiltering) {
                                    stringResource(R.string.sessions_search_empty_subtitle)
                                } else {
                                    stringResource(R.string.sessions_empty_subtitle)
                                },
                                actionLabel = if (isFiltering) "Clear Filters" else stringResource(R.string.sessions_create_button),
                                onAction = {
                                    if (isFiltering) {
                                        viewModel.onSearchQueryChange("")
                                        viewModel.onStatusFilterChange(null)
                                    } else {
                                        editingSession = null
                                        viewModel.clearActionError()
                                        showEditorDialog = true
                                    }
                                },
                                actionTestTag = "sessions_empty_action_button"
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("sessions_list"),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 4.dp,
                                bottom = 92.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(if (data.compactCards) 8.dp else 12.dp)
                        ) {
                            items(
                                items = data.sessions,
                                key = { it.id }
                            ) { session ->
                                val isExpanded = expandedSessionId == session.id
                                val tabsFlow = remember(session.id) {
                                    viewModel.observeTabsForSession(session.id)
                                }
                                val tabs by tabsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

                                val sessionProfileName = remember(session.id, session.webkitProfileName) {
                                    viewModel.resolveProfileName(session)
                                }
                                val sessionStorageStatus = viewModel.resolveSessionStorageStatus(session)
                                val isDeleting = session.id in data.deletingSessionIds

                                SessionCard(
                                    session = session,
                                    profileName = sessionProfileName,
                                    storageStatus = sessionStorageStatus,
                                    isDeleting = isDeleting,
                                    assignedProxy = session.proxyProfileId?.let { proxyMap[it] },
                                    compact = data.compactCards,
                                    isExpanded = isExpanded,
                                    tabs = tabs,
                                    onLaunch = { onLaunchSession(session.id) },
                                    onManageStorage = { storageTargetSession = session },
                                    onToggleExpand = { viewModel.toggleExpandedSession(session.id) },
                                    onTogglePin = { viewModel.togglePin(session) },
                                    onCycleStatus = { viewModel.cycleStatus(session) },
                                    onEdit = {
                                        editingSession = session
                                        viewModel.clearActionError()
                                        showEditorDialog = true
                                    },
                                    onDelete = {
                                        if (!isDeleting) {
                                            if (data.confirmBeforeDelete) {
                                                sessionPendingDelete = session
                                            } else {
                                                viewModel.deleteSession(session)
                                            }
                                        }
                                    },
                                    onAddTab = {
                                        viewModel.clearActionError()
                                        tabTargetSession = session
                                    },
                                    onDeleteTab = { viewModel.deleteTab(it) }
                                )
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = {
                editingSession = null
                viewModel.clearActionError()
                showEditorDialog = true
            },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("create_session_fab")
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = stringResource(R.string.sessions_create_button)
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 80.dp, start = 16.dp, end = 16.dp)
        )
    }

    val currentProxies = (uiState as? UiState.Success)?.data?.proxies.orEmpty()

    if (showEditorDialog) {
        SessionEditorDialog(
            initialSession = editingSession,
            proxies = currentProxies,
            errorMessage = actionError,
            onDismiss = {
                showEditorDialog = false
                viewModel.clearActionError()
            },
            onSave = { id, name, url, group, ua, proxyId, status, notes, pinned ->
                viewModel.saveSession(
                    editingId = id,
                    name = name,
                    startUrl = url,
                    profileGroup = group,
                    userAgentPreset = ua,
                    proxyProfileId = proxyId,
                    status = status,
                    notes = notes,
                    isPinned = pinned,
                    onSuccess = { showEditorDialog = false }
                )
            }
        )
    }

    tabTargetSession?.let { target ->
        AddTabDialog(
            sessionName = target.name,
            errorMessage = actionError,
            onDismiss = {
                tabTargetSession = null
                viewModel.clearActionError()
            },
            onSave = { title, url ->
                viewModel.addTab(
                    sessionId = target.id,
                    title = title,
                    url = url,
                    onSuccess = { tabTargetSession = null }
                )
            }
        )
    }

    sessionPendingDelete?.let { pending ->
        DeleteSessionDialog(
            session = pending,
            storageStatus = viewModel.resolveSessionStorageStatus(pending),
            profileName = viewModel.resolveProfileName(pending),
            onDismiss = { sessionPendingDelete = null },
            onConfirm = {
                viewModel.deleteSession(pending)
                sessionPendingDelete = null
            }
        )
    }

    storageTargetSession?.let { target ->
        SessionProfileStorageDialog(
            session = target,
            profileName = viewModel.resolveProfileName(target),
            storageStatus = viewModel.resolveSessionStorageStatus(target),
            onClearProfileCookies = { viewModel.clearSessionProfileCookies(target) },
            onClearProfileWebStorage = { viewModel.clearSessionProfileWebStorage(target) },
            onClearSharedData = { viewModel.clearSharedBrowsingData() },
            onDismiss = { storageTargetSession = null }
        )
    }

    failedDeletion?.let { failure ->
        DeleteSessionFailureDialog(
            failure = failure,
            onRetry = viewModel::retryFailedDeletion,
            onDismiss = viewModel::dismissFailedDeletion
        )
    }
}

@Composable
private fun SessionCard(
    session: BrowserSession,
    profileName: String,
    storageStatus: ProfileStorageStatus,
    isDeleting: Boolean,
    assignedProxy: ProxyProfile?,
    compact: Boolean,
    isExpanded: Boolean,
    tabs: List<SessionTab>,
    onLaunch: () -> Unit,
    onManageStorage: () -> Unit,
    onToggleExpand: () -> Unit,
    onTogglePin: () -> Unit,
    onCycleStatus: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onAddTab: () -> Unit,
    onDeleteTab: (SessionTab) -> Unit
) {
    val (pillBg, pillFg) = when (session.status) {
        SessionStatus.ACTIVE -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.secondary
        SessionStatus.PAUSED -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.tertiary
        SessionStatus.ARCHIVED -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    val (storageBg, storageFg) = when (storageStatus) {
        ProfileStorageStatus.ISOLATED_STORAGE -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f) to MaterialTheme.colorScheme.secondary
        ProfileStorageStatus.SHARED_STORAGE -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f) to MaterialTheme.colorScheme.tertiary
        ProfileStorageStatus.UNSUPPORTED -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f) to MaterialTheme.colorScheme.error
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("session_card_${session.id}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (session.isPinned) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = if (compact) 10.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = session.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        StatusPill(
                            label = session.status.label,
                            containerColor = pillBg,
                            contentColor = pillFg
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = session.startUrl,
                        style = MonoCodeStyle,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = onTogglePin,
                    modifier = Modifier.testTag("pin_session_${session.id}")
                ) {
                    Icon(
                        imageVector = if (session.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        contentDescription = stringResource(R.string.cd_pin_session),
                        tint = if (session.isPinned) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Honest storage isolation status + profile ID row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusPill(
                    label = storageStatus.label,
                    containerColor = storageBg,
                    contentColor = storageFg,
                    showDot = storageStatus == ProfileStorageStatus.ISOLATED_STORAGE
                )
                Text(
                    text = profileName,
                    style = MonoCodeStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            if (!compact) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Group: ${session.profileGroup}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Text(
                        text = "${session.tabCount} tab(s)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Text(
                        text = formatTimestamp(session.updatedAtMillis),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (assignedProxy != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Hub,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Registry Proxy: ${assignedProxy.name} (${assignedProxy.protocol.label} ${assignedProxy.host}:${assignedProxy.port})",
                            style = MonoCodeStyle,
                            color = MaterialTheme.colorScheme.tertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (session.notes.isNotBlank()) {
                    Text(
                        text = session.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Action row with full 48dp touch targets
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = onLaunch,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.testTag("launch_session_${session.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInBrowser,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open")
                    }
                    TextButton(
                        onClick = onToggleExpand,
                        modifier = Modifier.testTag("toggle_tabs_${session.id}")
                    ) {
                        Icon(
                            imageVector = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Text("Tabs (${session.tabCount})")
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onManageStorage,
                        modifier = Modifier.testTag("profile_storage_${session.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Storage,
                            contentDescription = stringResource(R.string.profile_storage_manage),
                            tint = storageFg,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("edit_session_${session.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.cd_edit_session),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        enabled = !isDeleting,
                        modifier = Modifier.testTag("delete_session_${session.id}")
                    ) {
                        if (isDeleting) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Delete,
                                contentDescription = stringResource(R.string.cd_delete_session),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            if (!compact) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start
                ) {
                    TextButton(
                        onClick = onCycleStatus,
                        modifier = Modifier.testTag("cycle_status_${session.id}")
                    ) {
                        Text("Cycle Status (${session.status.label})")
                    }
                }
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.sessions_tabs_section, tabs.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        OutlinedButton(
                            onClick = onAddTab,
                            modifier = Modifier.testTag("add_tab_button_${session.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.sessions_add_tab))
                        }
                    }

                    if (tabs.isEmpty()) {
                        Text(
                            text = "No tabs saved for this session yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        tabs.forEach { tab ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Tab,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = tab.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = tab.url,
                                            style = MonoCodeStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(onClick = { onDeleteTab(tab) }) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = "Remove tab ${tab.title}",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
