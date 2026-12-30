package com.example.ui.automation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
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
import com.example.domain.model.AutomationSchedule
import com.example.domain.model.BrowserSession
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.ErrorStateView
import com.example.ui.components.LoadingStateView
import com.example.ui.components.Phase1ScopeNoticeCard
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.formatTimestamp
import com.example.ui.state.UiState
import com.example.ui.theme.MonoCodeStyle

@Composable
fun AutomationScreen(
    viewModel: AutomationViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val actionError by viewModel.actionError.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var showDialog by remember { mutableStateOf(false) }
    var editingSchedule by remember { mutableStateOf<AutomationSchedule?>(null) }

    LaunchedEffect(snackbarMessage) {
        val message = snackbarMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearSnackbar()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        when (val state = uiState) {
            is UiState.Loading -> LoadingStateView("Loading schedules & WorkManager…")
            is UiState.Error -> ErrorStateView(
                message = state.message,
                onRetry = viewModel::observeAutomation
            )
            is UiState.Success -> {
                val data = state.data
                val sessionMap = remember(data.sessions) { data.sessions.associateBy { it.id } }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 760.dp)
                            .testTag("automation_list"),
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
                                    text = stringResource(R.string.automation_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    text = "Battery-safe WorkManager maintenance & local schedule registry",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        item {
                            Phase1ScopeNoticeCard(
                                title = stringResource(R.string.automation_phase1_banner_title),
                                body = stringResource(R.string.automation_phase1_banner_body)
                            )
                        }

                        item {
                            WorkManagerMaintenanceCard(
                                enabled = data.autoMaintenanceEnabled,
                                workState = data.maintenanceWorkState,
                                lastRun = formatTimestamp(data.lastMaintenanceRunMillis),
                                onToggle = viewModel::setAutoMaintenanceEnabled,
                                onRunNow = viewModel::runMaintenanceNow
                            )
                        }

                        item {
                            SectionHeader(
                                title = "Saved Schedule Plans (${data.schedules.size})"
                            )
                        }

                        if (data.schedules.isEmpty()) {
                            item {
                                EmptyStateCard(
                                    icon = Icons.Outlined.Schedule,
                                    title = stringResource(R.string.automation_empty_title),
                                    subtitle = stringResource(R.string.automation_empty_subtitle),
                                    actionLabel = stringResource(R.string.automation_create_button),
                                    onAction = {
                                        editingSchedule = null
                                        viewModel.clearActionError()
                                        showDialog = true
                                    },
                                    actionTestTag = "automation_empty_add_button"
                                )
                            }
                        } else {
                            items(
                                items = data.schedules,
                                key = { it.id }
                            ) { schedule ->
                                ScheduleCard(
                                    schedule = schedule,
                                    targetSessionName = schedule.targetSessionId?.let { sessionMap[it]?.name },
                                    onToggleEnabled = { viewModel.toggleScheduleEnabled(schedule) },
                                    onEdit = {
                                        editingSchedule = schedule
                                        viewModel.clearActionError()
                                        showDialog = true
                                    },
                                    onDelete = { viewModel.deleteSchedule(schedule) }
                                )
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = {
                editingSchedule = null
                viewModel.clearActionError()
                showDialog = true
            },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("create_schedule_fab")
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = stringResource(R.string.automation_create_button)
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 80.dp, start = 16.dp, end = 16.dp)
        )
    }

    val currentSessions = (uiState as? UiState.Success)?.data?.sessions.orEmpty()

    if (showDialog) {
        ScheduleEditorDialog(
            initialSchedule = editingSchedule,
            sessions = currentSessions,
            errorMessage = actionError,
            onDismiss = {
                showDialog = false
                viewModel.clearActionError()
            },
            onSave = { id, name, targetSessionId, intervalText, desc, enabled ->
                viewModel.saveSchedule(
                    editingId = id,
                    name = name,
                    targetSessionId = targetSessionId,
                    intervalText = intervalText,
                    description = desc,
                    isEnabled = enabled,
                    onSuccess = { showDialog = false }
                )
            }
        )
    }
}

@Composable
private fun WorkManagerMaintenanceCard(
    enabled: Boolean,
    workState: String,
    lastRun: String,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f))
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
                        text = stringResource(R.string.automation_workmanager_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Prunes expired local ActivityLog rows · Zero network usage",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag("workmanager_maintenance_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "State: $workState",
                        style = MonoCodeStyle,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = "Last run: $lastRun",
                        style = MonoCodeStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = onRunNow,
                    modifier = Modifier.testTag("automation_run_maintenance_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CleaningServices,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Run Now")
                }
            }
        }
    }
}

@Composable
private fun ScheduleCard(
    schedule: AutomationSchedule,
    targetSessionName: String?,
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
                            text = schedule.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        StatusPill(
                            label = "Every ${schedule.intervalMinutes}m",
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            contentColor = MaterialTheme.colorScheme.primary,
                            showDot = false
                        )
                    }
                    Text(
                        text = "Target: ${targetSessionName ?: "No session linked"}",
                        style = MonoCodeStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = schedule.isEnabled,
                    onCheckedChange = { onToggleEnabled() }
                )
            }

            if (schedule.description.isNotBlank()) {
                Text(
                    text = schedule.description,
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
                    text = "Plan record · Execution deferred to Phase 2",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
                Row {
                    IconButton(onClick = onEdit) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "Edit ${schedule.name}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = "Delete ${schedule.name}",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleEditorDialog(
    initialSchedule: AutomationSchedule?,
    sessions: List<BrowserSession>,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (
        id: Long?,
        name: String,
        targetSessionId: Long?,
        intervalText: String,
        description: String,
        isEnabled: Boolean
    ) -> Unit
) {
    var name by rememberSaveable(initialSchedule?.id) {
        mutableStateOf(initialSchedule?.name ?: "")
    }
    var targetSessionId by rememberSaveable(initialSchedule?.id) {
        mutableStateOf(initialSchedule?.targetSessionId)
    }
    var intervalText by rememberSaveable(initialSchedule?.id) {
        mutableStateOf((initialSchedule?.intervalMinutes ?: 60).toString())
    }
    var description by rememberSaveable(initialSchedule?.id) {
        mutableStateOf(initialSchedule?.description ?: "")
    }
    var isEnabled by rememberSaveable(initialSchedule?.id) {
        mutableStateOf(initialSchedule?.isEnabled ?: false)
    }
    var sessionExpanded by remember { mutableStateOf(false) }

    val targetLabel = remember(targetSessionId, sessions) {
        sessions.firstOrNull { it.id == targetSessionId }?.name ?: "None (Unlinked)"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = if (initialSchedule == null) "New Automation Schedule" else "Edit Schedule",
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
                    label = { Text("Schedule Name *") },
                    placeholder = { Text("e.g., Nightly Session Health Check") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("schedule_name_input")
                )
                ExposedDropdownMenuBox(
                    expanded = sessionExpanded,
                    onExpandedChange = { sessionExpanded = !sessionExpanded }
                ) {
                    OutlinedTextField(
                        value = targetLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Target Browser Session") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = sessionExpanded) },
                        modifier = Modifier
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = sessionExpanded,
                        onDismissRequest = { sessionExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("None (Unlinked)") },
                            onClick = {
                                targetSessionId = null
                                sessionExpanded = false
                            }
                        )
                        sessions.forEach { session ->
                            DropdownMenuItem(
                                text = { Text(session.name) },
                                onClick = {
                                    targetSessionId = session.id
                                    sessionExpanded = false
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = intervalText,
                    onValueChange = { intervalText = it.filter(Char::isDigit) },
                    label = { Text("Interval in Minutes (15–10080) *") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("schedule_interval_input")
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Workflow Notes") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Mark schedule ready",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Switch(
                        checked = isEnabled,
                        onCheckedChange = { isEnabled = it }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initialSchedule?.id,
                        name,
                        targetSessionId,
                        intervalText,
                        description,
                        isEnabled
                    )
                },
                modifier = Modifier.testTag("schedule_save_button")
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
