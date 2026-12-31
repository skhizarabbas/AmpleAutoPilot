package com.example.ui.sessions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.BrowserSession
import com.example.domain.model.SessionStatus
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.ErrorStateView
import com.example.ui.components.LoadingStateView
import com.example.ui.state.UiState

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
    val sortOption by viewModel.sortOption.collectAsStateWithLifecycle()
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
    var showSortMenu by remember { mutableStateOf(false) }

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

    val successData = (uiState as? UiState.Success)?.data
    val profileCountText = when (val count = successData?.sessions?.size) {
        null -> "Independent browser spaces"
        0 -> "Ready for your first profile"
        1 -> "1 profile · Separate browsing space"
        else -> "$count profiles · Separate browsing spaces"
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .align(Alignment.TopCenter)
        ) {
            // Header with prominent Create Profile CTA + Search + Filter & Sort row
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.sessions_title),
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = profileCountText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Button(
                        onClick = {
                            editingSession = null
                            viewModel.clearActionError()
                            showEditorDialog = true
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.testTag("create_session_fab")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.sessions_create_button),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1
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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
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

                    Box {
                        Surface(
                            onClick = { showSortMenu = true },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("profile_sort_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Sort,
                                    contentDescription = "Sort profiles",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = sortOption.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false }
                        ) {
                            ProfileSortOption.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = option.label,
                                            fontWeight = if (option == sortOption) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (option == sortOption) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            }
                                        )
                                    },
                                    onClick = {
                                        viewModel.onSortOptionChange(option)
                                        showSortMenu = false
                                    },
                                    modifier = Modifier.testTag("sort_option_${option.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }

            when (val state = uiState) {
                is UiState.Loading -> LoadingStateView("Loading browser profiles…")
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
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            val isFiltering = searchQuery.isNotBlank() || statusFilter != null
                            EmptyStateCard(
                                icon = Icons.Outlined.Public,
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
                                top = 2.dp,
                                bottom = 80.dp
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
                                val appearance = remember(session.id, data.appearances) {
                                    viewModel.resolveAppearance(session, data.appearances)
                                }
                                val sessionStorageStatus = viewModel.resolveSessionStorageStatus(session)
                                val isDeleting = session.id in data.deletingSessionIds

                                ProfileCard(
                                    session = session,
                                    appearance = appearance,
                                    storageStatus = sessionStorageStatus,
                                    isDeleting = isDeleting,
                                    assignedProxy = session.proxyProfileId?.let { proxyMap[it] },
                                    compact = data.compactCards,
                                    isExpanded = isExpanded,
                                    tabs = tabs,
                                    onLaunch = { onLaunchSession(session.id) },
                                    onEdit = {
                                        editingSession = session
                                        viewModel.clearActionError()
                                        showEditorDialog = true
                                    },
                                    onDuplicate = { viewModel.duplicateSession(session) },
                                    onDelete = {
                                        if (!isDeleting) {
                                            sessionPendingDelete = session
                                        }
                                    },
                                    onTogglePin = { viewModel.togglePin(session) },
                                    onCycleStatus = { viewModel.cycleStatus(session) },
                                    onManageStorage = { storageTargetSession = session },
                                    onToggleExpand = { viewModel.toggleExpandedSession(session.id) },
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

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp, start = 16.dp, end = 16.dp)
        )
    }

    val currentProxies = successData?.proxies.orEmpty()
    val currentAppearances = successData?.appearances.orEmpty()

    if (showEditorDialog) {
        val initialAppearance = editingSession?.let {
            viewModel.resolveAppearance(it, currentAppearances)
        } ?: ProfileAppearance.Default

        SessionEditorDialog(
            initialSession = editingSession,
            initialAppearance = initialAppearance,
            proxies = currentProxies,
            errorMessage = actionError,
            onDismiss = {
                showEditorDialog = false
                viewModel.clearActionError()
            },
            onCreateInlineProxy = { name, host, portText, protocol, onCreated, onError ->
                viewModel.createInlineProxy(
                    name = name,
                    host = host,
                    portText = portText,
                    protocol = protocol,
                    onCreated = onCreated,
                    onError = onError
                )
            },
            onSave = { id, name, url, group, ua, proxyId, status, notes, pinned, iconKey, colorKey ->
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
                    iconKey = iconKey,
                    colorKey = colorKey,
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
