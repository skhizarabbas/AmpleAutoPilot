package com.example.ui.sessions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.BrowserSession
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SessionStatus
import com.example.engine.profile.ProfileStorageStatus
import com.example.ui.theme.MonoCodeStyle

private val BROWSER_STYLE_PRESETS = listOf(
    "Android Mobile Standard",
    "Desktop Chrome Metadata",
    "Tablet Responsive Metadata",
    "Minimal Diagnostics Metadata"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionEditorDialog(
    initialSession: BrowserSession?,
    initialAppearance: ProfileAppearance = ProfileAppearance.Default,
    proxies: List<ProxyProfile>,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onCreateInlineProxy: (
        name: String,
        host: String,
        portText: String,
        protocol: ProxyProtocol,
        onCreated: (Long) -> Unit,
        onError: (String) -> Unit
    ) -> Unit = { _, _, _, _, _, _ -> },
    onSave: (
        editingId: Long?,
        name: String,
        startUrl: String,
        profileGroup: String,
        userAgentPreset: String,
        proxyProfileId: Long?,
        status: SessionStatus,
        notes: String,
        isPinned: Boolean,
        iconKey: String?,
        colorKey: String?
    ) -> Unit
) {
    var name by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.name ?: "")
    }
    var startUrl by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.startUrl ?: "https://")
    }
    var selectedIconKey by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialAppearance.iconKey)
    }
    var selectedColorKey by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialAppearance.colorKey)
    }
    var profileGroup by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.profileGroup ?: "Default")
    }
    var userAgentPreset by rememberSaveable(initialSession?.id) {
        mutableStateOf(initialSession?.userAgentPreset ?: BROWSER_STYLE_PRESETS.first())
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
    var showAdvanced by rememberSaveable(initialSession?.id) { mutableStateOf(false) }

    // Optional inline proxy quick-create form
    var showInlineProxyForm by remember { mutableStateOf(false) }
    var newProxyName by remember { mutableStateOf("") }
    var newProxyHost by remember { mutableStateOf("") }
    var newProxyPort by remember { mutableStateOf("") }
    var newProxyProtocol by remember { mutableStateOf(ProxyProtocol.HTTP) }
    var inlineProxyError by remember { mutableStateOf<String?>(null) }

    val selectedIcon = ProfileIconOption.fromKey(selectedIconKey)
    val selectedColor = ProfileColorOption.fromKey(selectedColorKey)

    val selectedProxyLabel = remember(selectedProxyId, proxies) {
        proxies.firstOrNull { it.id == selectedProxyId }?.let { "${it.name} (${it.protocol.label} ${it.host}:${it.port})" }
            ?: "None (Direct connection)"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ProfileAvatar(
                    iconOption = selectedIcon,
                    colorOption = selectedColor,
                    isPinned = isPinned,
                    sizeDp = 40
                )
                Column {
                    Text(
                        text = if (initialSession == null) {
                            stringResource(R.string.sessions_create_title)
                        } else {
                            stringResource(R.string.sessions_edit_title)
                        },
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = if (initialSession == null) {
                            "Each profile keeps its own cookies & tabs."
                        } else {
                            "Update settings without losing saved tabs."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .testTag("session_editor_scroll"),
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

                // Core field 1: Profile Name
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Profile Name *") },
                    placeholder = { Text("e.g., Work Account or Store A") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("session_name_input")
                )

                // Core field 2: Starting Website
                OutlinedTextField(
                    value = startUrl,
                    onValueChange = { startUrl = it },
                    label = { Text("Start Page URL *") },
                    placeholder = { Text("https://example.org") },
                    supportingText = {
                        Text(
                            text = "Opens automatically inside this profile's browser.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("session_url_input")
                )

                // Optional Icon & Color Picker
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Icon & Accent Color",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        ProfileIconOption.entries.forEach { option ->
                            val isSelected = option.key == selectedIconKey
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("profile_icon_${option.key}")
                                    .clip(RoundedCornerShape(12.dp))
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = { selectedIconKey = option.key }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isSelected) selectedColor.container else MaterialTheme.colorScheme.surfaceVariant
                                        )
                                        .border(
                                            width = if (isSelected) 1.5.dp else 1.dp,
                                            color = if (isSelected) selectedColor.accent else MaterialTheme.colorScheme.outlineVariant,
                                            shape = RoundedCornerShape(10.dp)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = option.icon,
                                        contentDescription = option.label,
                                        tint = if (isSelected) selectedColor.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ProfileColorOption.entries.forEach { option ->
                            val isSelected = option.key == selectedColorKey
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("profile_color_${option.key}")
                                    .clip(CircleShape)
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = { selectedColorKey = option.key }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(option.accent)
                                        .border(
                                            width = if (isSelected) 2.5.dp else 0.dp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            shape = CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = option.label,
                                            tint = MaterialTheme.colorScheme.background,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Proxy selection + optional inline add proxy
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExposedDropdownMenuBox(
                        expanded = proxyExpanded,
                        onExpandedChange = { proxyExpanded = !proxyExpanded }
                    ) {
                        OutlinedTextField(
                            value = selectedProxyLabel,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Proxy Connection") },
                            supportingText = {
                                Text(
                                    text = "Saved with this profile for future proxy routing. Standard browsing currently uses your device network.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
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
                                text = { Text("None (Direct connection)") },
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

                    TextButton(
                        onClick = {
                            showInlineProxyForm = !showInlineProxyForm
                            inlineProxyError = null
                        },
                        modifier = Modifier.testTag("toggle_inline_proxy_button")
                    ) {
                        Icon(
                            imageVector = if (showInlineProxyForm) Icons.Outlined.ExpandLess else Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (showInlineProxyForm) "Hide Proxy Form" else "Add New Proxy")
                    }

                    AnimatedVisibility(visible = showInlineProxyForm) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (inlineProxyError != null) {
                                    Text(
                                        text = inlineProxyError!!,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                OutlinedTextField(
                                    value = newProxyName,
                                    onValueChange = { newProxyName = it },
                                    label = { Text("Proxy Label") },
                                    placeholder = { Text("e.g., US Office") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("inline_proxy_name_input")
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = newProxyHost,
                                        onValueChange = { newProxyHost = it },
                                        label = { Text("Host / IP") },
                                        placeholder = { Text("1.2.3.4") },
                                        singleLine = true,
                                        modifier = Modifier
                                            .weight(1.6f)
                                            .testTag("inline_proxy_host_input")
                                    )
                                    OutlinedTextField(
                                        value = newProxyPort,
                                        onValueChange = { newProxyPort = it.filter(Char::isDigit) },
                                        label = { Text("Port") },
                                        placeholder = { Text("8080") },
                                        singleLine = true,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("inline_proxy_port_input")
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ProxyProtocol.entries.forEach { protocol ->
                                        FilterChip(
                                            selected = newProxyProtocol == protocol,
                                            onClick = { newProxyProtocol = protocol },
                                            label = { Text(protocol.label) }
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        onCreateInlineProxy(
                                            newProxyName,
                                            newProxyHost,
                                            newProxyPort,
                                            newProxyProtocol,
                                            { createdId ->
                                                selectedProxyId = createdId
                                                newProxyName = ""
                                                newProxyHost = ""
                                                newProxyPort = ""
                                                inlineProxyError = null
                                                showInlineProxyForm = false
                                            },
                                            { message ->
                                                inlineProxyError = message
                                            }
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("inline_proxy_save_button")
                                ) {
                                    Text("Save & Assign Proxy")
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Expandable Advanced Settings (collapsed by default)
                Surface(
                    onClick = { showAdvanced = !showAdvanced },
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("toggle_advanced_settings")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Advanced Settings",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Icon(
                            imageVector = if (showAdvanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = if (showAdvanced) "Collapse advanced settings" else "Expand advanced settings",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                AnimatedVisibility(visible = showAdvanced) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = profileGroup,
                            onValueChange = { profileGroup = it },
                            label = { Text("Folder / Group") },
                            placeholder = { Text("Default, Work, Research") },
                            supportingText = {
                                Text(
                                    text = "Helps you organize and search similar profiles together.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("session_group_input")
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Profile Status",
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

                        ExposedDropdownMenuBox(
                            expanded = uaExpanded,
                            onExpandedChange = { uaExpanded = !uaExpanded }
                        ) {
                            OutlinedTextField(
                                value = userAgentPreset,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Browser Style") },
                                supportingText = {
                                    Text(
                                        text = "Saves your preferred device view label for this profile.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = uaExpanded) },
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                    .fillMaxWidth()
                            )
                            ExposedDropdownMenu(
                                expanded = uaExpanded,
                                onDismissRequest = { uaExpanded = false }
                            ) {
                                BROWSER_STYLE_PRESETS.forEach { preset ->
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

                        OutlinedTextField(
                            value = notes,
                            onValueChange = { notes = it },
                            label = { Text("Notes") },
                            placeholder = { Text("Optional reminder about this profile") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("session_notes_input")
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Pin to top",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Keep this profile at the top of your dashboard.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = isPinned,
                                onCheckedChange = { isPinned = it }
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(16.dp)
                            )
                            Text(
                                text = "When supported by this device, cookies and saved website data stay separate for each profile.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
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
                        isPinned,
                        selectedIconKey,
                        selectedColorKey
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
    storageStatus: ProfileStorageStatus = ProfileStorageStatus.SHARED_STORAGE,
    profileName: String = "",
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val bodyText = if (storageStatus == ProfileStorageStatus.ISOLATED_STORAGE) {
        "Delete \"${session.name}\"? This removes the profile, its saved tabs, and its separate browsing data (cookies and site storage) on this device."
    } else {
        "Delete \"${session.name}\"? This removes the profile and its saved tabs. Shared cookies used by other profiles on this device will stay safe."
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
    storageStatus: ProfileStorageStatus,
    onClearProfileCookies: () -> Unit,
    onClearProfileWebStorage: () -> Unit,
    onClearSharedData: () -> Unit,
    onDismiss: () -> Unit
) {
    val isIsolated = storageStatus == ProfileStorageStatus.ISOLATED_STORAGE
    var confirmSharedWipe by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = "Storage & Cookies · ${session.name}",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Storage Mode: ${storageStatus.label}",
                    style = MonoCodeStyle,
                    color = when (storageStatus) {
                        ProfileStorageStatus.ISOLATED_STORAGE -> MaterialTheme.colorScheme.secondary
                        ProfileStorageStatus.SHARED_STORAGE -> MaterialTheme.colorScheme.tertiary
                        ProfileStorageStatus.UNSUPPORTED -> MaterialTheme.colorScheme.error
                    }
                )
                Text(
                    text = "Profile ID: $profileName",
                    style = MonoCodeStyle,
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
                            text = "Confirm: this wipes cookies and site storage for ALL browser profiles on this device.",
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
                text = failure.title,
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
                    text = "Kept Profile: ${failure.session.name}",
                    style = MonoCodeStyle,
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
                Text("Keep Profile")
            }
        }
    )
}
