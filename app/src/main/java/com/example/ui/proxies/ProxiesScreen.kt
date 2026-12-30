package com.example.ui.proxies

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.ErrorStateView
import com.example.ui.components.LoadingStateView
import com.example.ui.components.Phase1ScopeNoticeCard
import com.example.ui.components.StatusPill
import com.example.ui.state.UiState
import com.example.ui.theme.MonoCodeStyle

@Composable
fun ProxiesScreen(
    viewModel: ProxiesViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val actionError by viewModel.actionError.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var showDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<ProxyProfile?>(null) }

    LaunchedEffect(snackbarMessage) {
        val message = snackbarMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearSnackbar()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        when (val state = uiState) {
            is UiState.Loading -> LoadingStateView("Loading proxy registry…")
            is UiState.Error -> ErrorStateView(
                message = state.message,
                onRetry = viewModel::observeProxies
            )
            is UiState.Success -> {
                val data = state.data
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 760.dp)
                            .testTag("proxies_list"),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 14.dp,
                            bottom = 92.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.proxies_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    text = "Local configuration store for future ProxyEngine adapters",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        item {
                            Phase1ScopeNoticeCard(
                                title = stringResource(R.string.proxies_phase1_banner_title),
                                body = stringResource(R.string.proxies_phase1_banner_body)
                            )
                        }

                        if (data.profiles.isEmpty()) {
                            item {
                                EmptyStateCard(
                                    icon = Icons.Outlined.Hub,
                                    title = stringResource(R.string.proxies_empty_title),
                                    subtitle = stringResource(R.string.proxies_empty_subtitle),
                                    actionLabel = stringResource(R.string.proxies_create_button),
                                    onAction = {
                                        editingProfile = null
                                        viewModel.clearActionError()
                                        showDialog = true
                                    },
                                    actionTestTag = "proxies_empty_add_button"
                                )
                            }
                        } else {
                            items(
                                items = data.profiles,
                                key = { it.id }
                            ) { profile ->
                                ProxyProfileCard(
                                    profile = profile,
                                    onToggleEnabled = { viewModel.toggleEnabled(profile) },
                                    onEdit = {
                                        editingProfile = profile
                                        viewModel.clearActionError()
                                        showDialog = true
                                    },
                                    onDelete = { viewModel.deleteProxy(profile) }
                                )
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = {
                editingProfile = null
                viewModel.clearActionError()
                showDialog = true
            },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("create_proxy_fab")
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = stringResource(R.string.proxies_create_button)
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 80.dp, start = 16.dp, end = 16.dp)
        )
    }

    if (showDialog) {
        ProxyEditorDialog(
            initialProfile = editingProfile,
            errorMessage = actionError,
            onDismiss = {
                showDialog = false
                viewModel.clearActionError()
            },
            onSave = { id, name, host, portText, protocol, username, notes ->
                viewModel.saveProxy(
                    editingId = id,
                    name = name,
                    host = host,
                    portText = portText,
                    protocol = protocol,
                    username = username,
                    notes = notes,
                    onSuccess = { showDialog = false }
                )
            }
        )
    }
}

@Composable
private fun ProxyProfileCard(
    profile: ProxyProfile,
    onToggleEnabled: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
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
                            text = profile.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        StatusPill(
                            label = profile.protocol.label,
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            contentColor = MaterialTheme.colorScheme.primary,
                            showDot = false
                        )
                    }
                    Text(
                        text = "${profile.host}:${profile.port}",
                        style = MonoCodeStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Switch(
                    checked = profile.isEnabled,
                    onCheckedChange = { onToggleEnabled() }
                )
            }

            if (profile.username.isNotBlank() || profile.notes.isNotBlank()) {
                val detail = buildString {
                    if (profile.username.isNotBlank()) append("User: ${profile.username}")
                    if (profile.username.isNotBlank() && profile.notes.isNotBlank()) append(" · ")
                    if (profile.notes.isNotBlank()) append(profile.notes)
                }
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Config only · Routing inactive in Phase 1",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
                Row {
                    IconButton(onClick = onEdit) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "Edit ${profile.name}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = "Delete ${profile.name}",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProxyEditorDialog(
    initialProfile: ProxyProfile?,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (
        id: Long?,
        name: String,
        host: String,
        portText: String,
        protocol: ProxyProtocol,
        username: String,
        notes: String
    ) -> Unit
) {
    var name by rememberSaveable(initialProfile?.id) { mutableStateOf(initialProfile?.name ?: "") }
    var host by rememberSaveable(initialProfile?.id) { mutableStateOf(initialProfile?.host ?: "") }
    var portText by rememberSaveable(initialProfile?.id) {
        mutableStateOf(initialProfile?.port?.toString() ?: "8080")
    }
    var protocol by rememberSaveable(initialProfile?.id) {
        mutableStateOf(initialProfile?.protocol ?: ProxyProtocol.HTTP)
    }
    var username by rememberSaveable(initialProfile?.id) {
        mutableStateOf(initialProfile?.username ?: "")
    }
    var notes by rememberSaveable(initialProfile?.id) {
        mutableStateOf(initialProfile?.notes ?: "")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = if (initialProfile == null) "Register Proxy Profile" else "Edit Proxy Profile",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Profile Name *") },
                    placeholder = { Text("e.g., Lab Staging Gateway") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("proxy_name_input")
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host / IP *") },
                    placeholder = { Text("192.168.1.50") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("proxy_host_input")
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit) },
                    label = { Text("Port (1–65535) *") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("proxy_port_input")
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProxyProtocol.entries.forEach { option ->
                        FilterChip(
                            selected = protocol == option,
                            onClick = { protocol = option },
                            label = { Text(option.label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username (Optional metadata)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(initialProfile?.id, name, host, portText, protocol, username, notes) },
                modifier = Modifier.testTag("proxy_save_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
