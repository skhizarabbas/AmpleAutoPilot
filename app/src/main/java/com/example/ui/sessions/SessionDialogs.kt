package com.example.ui.sessions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.BrowserSession
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionStatus

private val USER_AGENT_PRESETS = listOf(
    "Android Mobile Standard",
    "Desktop Chrome Metadata",
    "Tablet Responsive Metadata",
    "Minimal Diagnostics Metadata"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionEditorDialog(
    initialSession: BrowserSession?,
    proxies: List<ProxyProfile>,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (
        editingId: Long?,
        name: String,
        startUrl: String,
        profileGroup: String,
        userAgentPreset: String,
        proxyProfileId: Long?,
        status: SessionStatus,
        notes: String,
        isPinned: Boolean
    ) -> Unit
) {
    var name by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.name ?: "")
    }
    var startUrl by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.startUrl ?: "https://")
    }
    var profileGroup by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.profileGroup ?: "Default")
    }
    var userAgentPreset by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.userAgentPreset ?: USER_AGENT_PRESETS.first())
    }
    var selectedProxyId by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.proxyProfileId)
    }
    var status by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.status ?: SessionStatus.ACTIVE)
    }
    var notes by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.notes ?: "")
    }
    var isPinned by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.isPinned ?: false)
    }

    var uaExpanded by remember { mutableStateOf(false) }
    var proxyExpanded by remember { mutableStateOf(false) }

    val selectedProxyLabel = remember(selectedProxyId, proxies) {
        proxies.firstOrNull { it.id == selectedProxyId }?.let { "${it.name} (${it.host}:${it.port})" }
            ?: "None (Direct / Unassigned)"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = if (initialSession == null) {
                    stringResource(R.string.sessions_create_title)
                } else {
                    stringResource(R.string.sessions_edit_title)
                },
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
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("session_editor_error")
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Session Name *") },
                    placeholder = { Text("e.g., QA Staging Workspace") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("session_name_input")
                )

                OutlinedTextField(
                    value = startUrl,
                    onValueChange = { startUrl = it },
                    label = { Text("Start URL *") },
                    placeholder = { Text("https://example.org") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("session_url_input")
                )

                OutlinedTextField(
                    value = profileGroup,
                    onValueChange = { profileGroup = it },
                    label = { Text("Workspace Group") },
                    placeholder = { Text("Default, Staging, Research") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("session_group_input")
                )

                ExposedDropdownMenuBox(
                    expanded = uaExpanded,
                    onExpandedChange = { uaExpanded = !uaExpanded }
                ) {
                    OutlinedTextField(
                        value = userAgentPreset,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Metadata Preset (Phase 2 Ready)") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = uaExpanded) },
                        modifier = Modifier
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = uaExpanded,
                        onDismissRequest = { uaExpanded = false }
                    ) {
                        USER_AGENT_PRESETS.forEach { preset ->
                            DropdownMenuItem(
                                text = { Text(preset) },
                                onClick = {
                                    userAgentPreset = preset
                                    uaExpanded = false
                                }
                            )
                        }
                    }
                }

                ExposedDropdownMenuBox(
                    expanded = proxyExpanded,
                    onExpandedChange = { proxyExpanded = !proxyExpanded }
                ) {
                    OutlinedTextField(
                        value = selectedProxyLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Assigned Proxy Registry Profile") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = proxyExpanded) },
                        modifier = Modifier
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = proxyExpanded,
                        onDismissRequest = { proxyExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("None (Direct / Unassigned)") },
                            onClick = {
                                selectedProxyId = null
                                proxyExpanded = false
                            }
                        )
                        proxies.forEach { proxy ->
                            DropdownMenuItem(
                                text = { Text("${proxy.name} (${proxy.protocol.label} ${proxy.host}:${proxy.port})") },
                                onClick = {
                                    selectedProxyId = proxy.id
                                    proxyExpanded = false
                                }
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Status",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SessionStatus.entries.forEach { option ->
                            FilterChip(
                                selected = status == option,
                                onClick = { status = option },
                                label = { Text(option.label) }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes") },
                    placeholder = { Text("Optional operational context") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("session_notes_input")
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Pin to top of Sessions list",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Switch(
                        checked = isPinned,
                        onCheckedChange = { isPinned = it }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initialSession?.id,
                        name,
                        startUrl,
                        profileGroup,
                        userAgentPreset,
                        selectedProxyId,
                        status,
                        notes,
                        isPinned
                    )
                },
                modifier = Modifier.testTag("session_save_button")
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

@Composable
fun AddTabDialog(
    sessionName: String,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (title: String, url: String) -> Unit
) {
    var title by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("https://") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = "Add Tab to $sessionName",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Tab Title *") },
                    placeholder = { Text("e.g., Release Dashboard") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tab_title_input")
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Tab URL *") },
                    placeholder = { Text("https://example.org/status") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tab_url_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title, url) },
                modifier = Modifier.testTag("tab_save_button")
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

@Composable
fun DeleteSessionDialog(
    session: BrowserSession,
    storageStatus: com.example.engine.profile.ProfileStorageStatus = com.example.engine.profile.ProfileStorageStatus.SHARED_STORAGE,
    profileName: String = "",
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val bodyText = if (storageStatus == com.example.engine.profile.ProfileStorageStatus.ISOLATED_STORAGE) {
        "This permanently removes \"${session.name}\", all of its saved tabs, and deletes its isolated WebKit profile storage ($profileName) including cookies, localStorage, IndexedDB, and site cache."
    } else {
        "This permanently removes \"${session.name}\" and all of its saved tabs from local storage. Because this device uses shared WebView storage, shared cookies used by other sessions will NOT be wiped automatically."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(R.string.sessions_delete_confirm_title),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.testTag("confirm_delete_session_button")
            ) {
                Text(stringResource(R.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
fun SessionProfileStorageDialog(
    session: BrowserSession,
    profileName: String,
    storageStatus: com.example.engine.profile.ProfileStorageStatus,
    onClearProfileCookies: () -> Unit,
    onClearProfileWebStorage: () -> Unit,
    onClearSharedData: () -> Unit,
    onDismiss: () -> Unit
) {
    val isIsolated = storageStatus == com.example.engine.profile.ProfileStorageStatus.ISOLATED_STORAGE
    var confirmSharedWipe by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = "Profile Storage · ${session.name}",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Storage Mode: ${storageStatus.label}",
                    style = com.example.ui.theme.MonoCodeStyle,
                    color = when (storageStatus) {
                        com.example.engine.profile.ProfileStorageStatus.ISOLATED_STORAGE -> MaterialTheme.colorScheme.secondary
                        com.example.engine.profile.ProfileStorageStatus.SHARED_STORAGE -> MaterialTheme.colorScheme.tertiary
                        com.example.engine.profile.ProfileStorageStatus.UNSUPPORTED -> MaterialTheme.colorScheme.error
                    }
                )
                Text(
                    text = "WebKit Profile: $profileName",
                    style = com.example.ui.theme.MonoCodeStyle,
                    color = MaterialTheme.colorScheme.primary
                )

                if (isIsolated) {
                    Text(
                        text = stringResource(R.string.profile_isolated_disclaimer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            onClearProfileCookies()
                            onDismiss()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("session_clear_profile_cookies_${session.id}")
                    ) {
                        Text(stringResource(R.string.profile_clear_cookies))
                    }
                    Button(
                        onClick = {
                            onClearProfileWebStorage()
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("session_clear_profile_storage_${session.id}")
                    ) {
                        Text(stringResource(R.string.profile_clear_web_storage))
                    }
                } else {
                    Text(
                        text = stringResource(R.string.profile_shared_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!confirmSharedWipe) {
                        Button(
                            onClick = { confirmSharedWipe = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("session_request_clear_shared_${session.id}")
                        ) {
                            Text(stringResource(R.string.browser_clear_site_data))
                        }
                    } else {
                        Text(
                            text = "Confirm: this wipes cookies and site storage for ALL browser sessions on this device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        Button(
                            onClick = {
                                onClearSharedData()
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("session_confirm_clear_shared_${session.id}")
                        ) {
                            Text("Confirm Clear All Shared Data")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
fun DeleteSessionFailureDialog(
    failure: FailedSessionDeletion,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = "Profile Cleanup Failed",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.error
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = failure.reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Retained Session: ${failure.session.name} (${failure.profileName})",
                    style = com.example.ui.theme.MonoCodeStyle,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.testTag("retry_delete_session_button")
            ) {
                Text(stringResource(R.string.action_retry))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("dismiss_delete_failure_button")
            ) {
                Text("Keep Session")
            }
        }
    )
}
