package com.example.ui.settings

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.ErrorStateView
import com.example.ui.components.LoadingStateView
import com.example.ui.components.SectionHeader
import com.example.ui.components.formatTimestamp
import com.example.ui.state.UiState
import com.example.ui.theme.MonoCodeStyle

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onOpenExperimentalGeckoPoc: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(snackbarMessage) {
        val message = snackbarMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearSnackbar()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        when (val state = uiState) {
            is UiState.Loading -> LoadingStateView("Loading preferences…")
            is UiState.Error -> ErrorStateView(
                message = state.message,
                onRetry = viewModel::observeSettings
            )
            is UiState.Success -> {
                val data = state.data
                val settings = data.settings

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 760.dp)
                            .testTag("settings_list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.settings_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    text = "Persisted locally via Jetpack DataStore & Room",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        item {
                            SectionHeader(title = stringResource(R.string.settings_section_workspace))
                        }

                        item {
                            SettingsCard {
                                SettingToggleRow(
                                    title = "Compact Session Cards",
                                    subtitle = "Denser layout for long session lists",
                                    checked = settings.compactSessionCards,
                                    onCheckedChange = viewModel::setCompactSessionCards,
                                    testTag = "setting_compact_cards"
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                SettingToggleRow(
                                    title = "Confirm Before Deleting Sessions",
                                    subtitle = "Show confirmation modal before removing sessions and tabs",
                                    checked = settings.confirmBeforeDelete,
                                    onCheckedChange = viewModel::setConfirmBeforeDelete,
                                    testTag = "setting_confirm_delete"
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Default Startup Destination",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf("dashboard" to "Dashboard", "sessions" to "Sessions").forEach { (key, label) ->
                                            FilterChip(
                                                selected = settings.defaultStartupTab == key,
                                                onClick = { viewModel.setDefaultStartupTab(key) },
                                                label = { Text(label) }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            SectionHeader(title = stringResource(R.string.settings_section_performance))
                        }

                        item {
                            SettingsCard {
                                SettingToggleRow(
                                    title = "Low-Memory Device Profile",
                                    subtitle = "Minimizes cached items and background churn for mid-range phones (e.g., Redmi Note 14)",
                                    checked = settings.lowMemoryMode,
                                    onCheckedChange = viewModel::setLowMemoryMode,
                                    testTag = "setting_low_memory"
                                )
                            }
                        }

                        item {
                            SectionHeader(title = stringResource(R.string.settings_section_maintenance))
                        }

                        item {
                            SettingsCard {
                                SettingToggleRow(
                                    title = "Periodic WorkManager Cleanup",
                                    subtitle = "Runs every 24h when battery is not low · Last: ${formatTimestamp(settings.lastMaintenanceRunMillis)}",
                                    checked = settings.autoMaintenanceEnabled,
                                    onCheckedChange = viewModel::setAutoMaintenanceEnabled,
                                    testTag = "setting_auto_maintenance"
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Activity Log Retention",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf(7, 14, 30, 90).forEach { days ->
                                            FilterChip(
                                                selected = settings.activityLogRetentionDays == days,
                                                onClick = { viewModel.setLogRetentionDays(days) },
                                                label = { Text("${days}d") }
                                            )
                                        }
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Clear Activity History",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "Deletes all local ActivityLog entries",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = viewModel::clearActivityLogs,
                                        modifier = Modifier.testTag("settings_clear_logs_button")
                                    ) {
                                        Text(stringResource(R.string.action_clear))
                                    }
                                }
                            }
                        }

                        item {
                            SectionHeader(title = stringResource(R.string.settings_section_about))
                        }

                        item {
                            SettingsCard {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "${stringResource(R.string.app_name)} · ${stringResource(R.string.developer_name)}",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "Phase 3 Profile Isolation · Offline-First Architecture · Zero Mandatory Cloud Backend",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "BrowserEngine: ${data.browserEngineStatus.readiness.label} (${data.browserEngineStatus.storageStatus.label})",
                                        style = MonoCodeStyle,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                    Text(
                                        text = "ProxyEngine: ${data.proxyEngineStatus.readiness.label}",
                                        style = MonoCodeStyle,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                    Text(
                                        text = "Schema: Room v4 (MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4) · Min SDK 24 · Target SDK 36",
                                        style = MonoCodeStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (onOpenExperimentalGeckoPoc != null) {
                            item {
                                SectionHeader(title = stringResource(R.string.settings_section_experimental))
                            }

                            item {
                                SettingsCard {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(end = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.poc_gecko_title),
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = "Isolated dual-session GeckoView proxy routing PoC. Does not affect production WebView sessions.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = onOpenExperimentalGeckoPoc,
                                            modifier = Modifier.testTag("settings_open_gecko_poc_button")
                                        ) {
                                            Text("Open Lab")
                                        }
                                    }
                                }
                            }
                        }

                        item { Spacer(modifier = Modifier.height(16.dp)) }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
        )
    }
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
