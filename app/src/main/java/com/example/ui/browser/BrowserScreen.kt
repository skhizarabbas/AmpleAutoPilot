package com.example.ui.browser

import android.view.View
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.GppBad
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PublicOff
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.SessionTab
import com.example.engine.browser.BrowserError
import com.example.engine.profile.ProfileStorageStatus
import com.example.engine.webview.AndroidBrowserViewportHost
import com.example.engine.webview.SafeDownloadHelper
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.ErrorStateView
import com.example.ui.components.LoadingStateView
import com.example.ui.state.UiState
import com.example.ui.theme.MonoCodeStyle

@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    viewportHost: AndroidBrowserViewportHost,
    onExitBrowser: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val addressError by viewModel.addressError.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    var showTabSwitcher by remember { mutableStateOf(false) }
    var showCloseAllConfirm by remember { mutableStateOf(false) }
    var showClearSharedConfirm by remember { mutableStateOf(false) }
    var showStorageInfo by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    val currentData = (uiState as? UiState.Success)?.data
    val activeRuntime = currentData?.activeTabRuntime

    BackHandler(enabled = true) {
        if (activeRuntime?.canGoBack == true) {
            viewModel.goBack()
        } else {
            onExitBrowser()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (currentData != null) {
                BrowserBottomControlBar(
                    canGoBack = activeRuntime?.canGoBack == true,
                    canGoForward = activeRuntime?.canGoForward == true,
                    isLoading = activeRuntime?.isLoading == true,
                    hasActiveTab = currentData.activeTab != null,
                    onBack = viewModel::goBack,
                    onForward = viewModel::goForward,
                    onReloadOrStop = {
                        if (activeRuntime?.isLoading == true) viewModel.stopLoading() else viewModel.reload()
                    }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (val state = uiState) {
                is UiState.Loading -> LoadingStateView("Starting browser session…")
                is UiState.Error -> ErrorStateView(
                    message = state.message,
                    onRetry = viewModel::retry
                )
                is UiState.Success -> {
                    val data = state.data
                    val activeTab = data.activeTab
                    val runtime = data.activeTabRuntime
                    val isIsolated = data.storageStatus == ProfileStorageStatus.ISOLATED_STORAGE

                    BrowserTopAddressBar(
                        activeTabId = activeTab?.id,
                        sessionName = data.session.name,
                        storageStatus = data.storageStatus,
                        currentUrl = runtime?.currentUrl ?: activeTab?.url.orEmpty(),
                        isSecureHttps = runtime?.isSecureHttps == true,
                        hasSslError = runtime?.error is BrowserError.SslError,
                        tabCount = data.tabs.size,
                        isIsolatedStorage = isIsolated,
                        addressError = addressError,
                        showOverflowMenu = showOverflowMenu,
                        onDismissOverflow = { showOverflowMenu = false },
                        onOpenOverflow = { showOverflowMenu = true },
                        onExitBrowser = onExitBrowser,
                        onSubmitAddress = { raw ->
                            focusManager.clearFocus()
                            viewModel.navigateToAddress(raw)
                        },
                        onClearAddressError = viewModel::clearAddressError,
                        onOpenTabs = { showTabSwitcher = true },
                        onClearProfileCookies = {
                            showOverflowMenu = false
                            viewModel.clearProfileCookies()
                        },
                        onClearProfileWebStorage = {
                            showOverflowMenu = false
                            viewModel.clearProfileWebStorage()
                        },
                        onRequestClearSharedData = {
                            showOverflowMenu = false
                            showClearSharedConfirm = true
                        },
                        onShowStorageInfo = {
                            showOverflowMenu = false
                            showStorageInfo = true
                        },
                        onRequestCloseAll = {
                            showOverflowMenu = false
                            if (data.tabs.isNotEmpty()) showCloseAllConfirm = true
                        }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    // Compact horizontally scrollable top tab strip directly below the address bar
                    BrowserTopTabStrip(
                        tabs = data.tabs,
                        activeTabId = activeTab?.id,
                        activeRuntimeTitle = runtime?.title,
                        isActiveTabLoading = runtime?.isLoading == true,
                        onSelectTab = { tabId ->
                            focusManager.clearFocus()
                            viewModel.switchTab(tabId)
                        },
                        onCloseTab = viewModel::closeTab,
                        onNewTab = {
                            focusManager.clearFocus()
                            viewModel.createNewTab()
                        }
                    )

                    // Loading progress bar or crisp divider directly above the web viewport
                    if (runtime != null && runtime.isLoading) {
                        LinearProgressIndicator(
                            progress = { (runtime.progress / 100f).coerceIn(0.05f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp)
                                .testTag("browser_loading_progress"),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    } else {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }

                    // Main embedded browser viewport occupying the remaining screen area
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        if (activeTab == null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                EmptyStateCard(
                                    icon = Icons.Outlined.Tab,
                                    title = stringResource(R.string.browser_empty_tabs_title),
                                    subtitle = stringResource(R.string.browser_empty_tabs_subtitle),
                                    actionLabel = stringResource(R.string.browser_new_tab),
                                    onAction = { viewModel.createNewTab() },
                                    actionTestTag = "browser_empty_new_tab_button"
                                )
                            }
                        } else {
                            BrowserViewportContainer(
                                tab = activeTab,
                                profileName = data.profileName,
                                viewportHost = viewportHost,
                                modifier = Modifier.fillMaxSize()
                            )

                            val error = runtime?.error
                            if (error != null) {
                                BrowserErrorOverlay(
                                    error = error,
                                    canGoBack = runtime.canGoBack,
                                    onGoBack = {
                                        viewModel.dismissError()
                                        viewModel.goBack()
                                    },
                                    onReload = { viewModel.reload() },
                                    onDismiss = { viewModel.dismissError() }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showTabSwitcher && currentData != null) {
        TabSwitcherBottomSheet(
            session = currentData.session,
            tabs = currentData.tabs,
            activeTabId = currentData.activeTab?.id,
            profileName = currentData.profileName,
            storageStatus = currentData.storageStatus,
            onSelectTab = viewModel::switchTab,
            onCloseTab = viewModel::closeTab,
            onNewTab = { viewModel.createNewTab() },
            onRequestCloseAll = {
                showTabSwitcher = false
                showCloseAllConfirm = true
            },
            onDismiss = { showTabSwitcher = false }
        )
    }

    if (showCloseAllConfirm && currentData != null) {
        CloseAllTabsConfirmDialog(
            tabCount = currentData.tabs.size,
            onDismiss = { showCloseAllConfirm = false },
            onConfirm = {
                viewModel.closeAllTabs()
                showCloseAllConfirm = false
            }
        )
    }

    if (showClearSharedConfirm) {
        ClearSharedDataConfirmDialog(
            onDismiss = { showClearSharedConfirm = false },
            onConfirm = {
                viewModel.clearSharedBrowsingData()
                showClearSharedConfirm = false
            }
        )
    }

    if (showStorageInfo && currentData != null) {
        StorageIsolationInfoDialog(
            engineStatus = currentData.engineStatus,
            profileName = currentData.profileName,
            storageStatus = currentData.storageStatus,
            onClearProfileCookies = viewModel::clearProfileCookies,
            onClearProfileWebStorage = viewModel::clearProfileWebStorage,
            onRequestClearSharedData = { showClearSharedConfirm = true },
            onDismiss = { showStorageInfo = false }
        )
    }

    activeRuntime?.pendingDownload?.let { download ->
        DownloadConfirmationDialog(
            download = download,
            onDismiss = viewModel::clearPendingDownload,
            onConfirmDownload = {
                val result = SafeDownloadHelper.enqueueUserConfirmedDownload(context, download)
                viewModel.clearPendingDownload()
                viewModel.showMessage(
                    result.getOrElse { it.message ?: "Download could not be started." }
                )
            }
        )
    }
}

@Composable
private fun BrowserViewportContainer(
    tab: SessionTab,
    profileName: String,
    viewportHost: AndroidBrowserViewportHost,
    modifier: Modifier = Modifier
) {
    var attachedChild by remember(tab.id) { mutableStateOf<View?>(null) }

    DisposableEffect(tab.id) {
        onDispose {
            attachedChild?.let { viewportHost.detachViewportView(it) }
            attachedChild = null
        }
    }

    AndroidView(
        modifier = modifier.testTag("browser_viewport_${tab.id}"),
        factory = { context ->
            FrameLayout(context).also { container ->
                val child = viewportHost.obtainViewportView(
                    hostContext = context,
                    tabId = tab.id,
                    sessionId = tab.sessionId,
                    initialUrl = tab.url,
                    initialTitle = tab.title,
                    profileName = profileName
                )
                container.addView(child)
                attachedChild = child
            }
        },
        update = { container ->
            val desired = viewportHost.obtainViewportView(
                hostContext = container.context,
                tabId = tab.id,
                sessionId = tab.sessionId,
                initialUrl = tab.url,
                initialTitle = tab.title,
                profileName = profileName
            )
            if (container.childCount != 1 || container.getChildAt(0) !== desired) {
                container.removeAllViews()
                container.addView(desired)
                attachedChild = desired
            }
        },
        onRelease = { container ->
            for (i in 0 until container.childCount) {
                viewportHost.detachViewportView(container.getChildAt(i))
            }
            container.removeAllViews()
            attachedChild = null
        }
    )
}

@Composable
private fun BrowserTopAddressBar(
    activeTabId: Long?,
    sessionName: String,
    storageStatus: ProfileStorageStatus,
    currentUrl: String,
    isSecureHttps: Boolean,
    hasSslError: Boolean,
    tabCount: Int,
    isIsolatedStorage: Boolean,
    addressError: String?,
    showOverflowMenu: Boolean,
    onDismissOverflow: () -> Unit,
    onOpenOverflow: () -> Unit,
    onExitBrowser: () -> Unit,
    onSubmitAddress: (String) -> Unit,
    onClearAddressError: () -> Unit,
    onOpenTabs: () -> Unit,
    onClearProfileCookies: () -> Unit,
    onClearProfileWebStorage: () -> Unit,
    onRequestClearSharedData: () -> Unit,
    onShowStorageInfo: () -> Unit,
    onRequestCloseAll: () -> Unit
) {
    var addressInput by remember(activeTabId, currentUrl) { mutableStateOf(currentUrl) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onExitBrowser,
                modifier = Modifier.testTag("browser_exit_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.cd_browser_exit),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(
                    width = 1.dp,
                    color = when {
                        addressError != null || hasSslError -> MaterialTheme.colorScheme.error
                        isSecureHttps -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)
                        else -> MaterialTheme.colorScheme.outline
                    }
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 10.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = when {
                            hasSslError -> Icons.Outlined.GppBad
                            isSecureHttps -> Icons.Filled.Lock
                            else -> Icons.Outlined.LockOpen
                        },
                        contentDescription = when {
                            hasSslError -> "SSL certificate error"
                            isSecureHttps -> "HTTPS connection"
                            else -> "Non-HTTPS address"
                        },
                        tint = when {
                            hasSslError -> MaterialTheme.colorScheme.error
                            isSecureHttps -> MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.tertiary
                        },
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    BasicTextField(
                        value = addressInput,
                        onValueChange = {
                            addressInput = it
                            if (addressError != null) onClearAddressError()
                        },
                        singleLine = true,
                        textStyle = MonoCodeStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go
                        ),
                        keyboardActions = KeyboardActions(
                            onGo = { onSubmitAddress(addressInput) }
                        ),
                        decorationBox = { innerTextField ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (addressInput.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.browser_address_placeholder),
                                        style = MonoCodeStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                innerTextField()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("browser_address_input")
                    )
                    if (addressInput.isNotEmpty()) {
                        IconButton(
                            onClick = { addressInput = "" },
                            modifier = Modifier.testTag("browser_clear_address_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Clear address bar",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(4.dp))

            CompactProfilePill(
                sessionName = sessionName,
                storageStatus = storageStatus,
                onClick = onShowStorageInfo
            )

            Box {
                IconButton(
                    onClick = onOpenOverflow,
                    modifier = Modifier.testTag("browser_menu_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.cd_browser_menu),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                DropdownMenu(
                    expanded = showOverflowMenu,
                    onDismissRequest = onDismissOverflow
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_profile_info_menu)) },
                        leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                        onClick = onShowStorageInfo
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_all_tabs_menu, tabCount)) },
                        leadingIcon = { Icon(Icons.Outlined.Tab, contentDescription = null) },
                        onClick = {
                            onDismissOverflow()
                            onOpenTabs()
                        }
                    )
                    if (isIsolatedStorage) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.profile_clear_cookies)) },
                            leadingIcon = { Icon(Icons.Outlined.CleaningServices, contentDescription = null) },
                            onClick = onClearProfileCookies
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.profile_clear_web_storage)) },
                            leadingIcon = { Icon(Icons.Outlined.Storage, contentDescription = null) },
                            onClick = onClearProfileWebStorage
                        )
                    } else {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_clear_site_data)) },
                            leadingIcon = { Icon(Icons.Outlined.CleaningServices, contentDescription = null) },
                            onClick = onRequestClearSharedData
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.browser_close_all_tabs),
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.DeleteSweep,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = onRequestCloseAll
                    )
                }
            }
        }

        if (addressError != null) {
            Text(
                text = addressError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("browser_address_error")
            )
        }
    }
}

@Composable
private fun CompactProfilePill(
    sessionName: String,
    storageStatus: ProfileStorageStatus,
    onClick: () -> Unit
) {
    val statusDotColor = when (storageStatus) {
        ProfileStorageStatus.ISOLATED_STORAGE -> MaterialTheme.colorScheme.secondary
        ProfileStorageStatus.SHARED_STORAGE -> MaterialTheme.colorScheme.tertiary
        ProfileStorageStatus.UNSUPPORTED -> MaterialTheme.colorScheme.error
    }
    val accessibilityLabel = stringResource(
        R.string.cd_browser_profile_info,
        sessionName,
        storageStatus.label
    )

    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .semantics { contentDescription = accessibilityLabel }
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("browser_profile_pill"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 98.dp),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusDotColor)
                )
                Text(
                    text = sessionName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BrowserBottomControlBar(
    canGoBack: Boolean,
    canGoForward: Boolean,
    isLoading: Boolean,
    hasActiveTab: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReloadOrStop: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("browser_bottom_bar"),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                enabled = canGoBack,
                modifier = Modifier.testTag("browser_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.cd_browser_back)
                )
            }
            IconButton(
                onClick = onForward,
                enabled = canGoForward,
                modifier = Modifier.testTag("browser_forward_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = stringResource(R.string.cd_browser_forward)
                )
            }
            IconButton(
                onClick = onReloadOrStop,
                enabled = hasActiveTab,
                modifier = Modifier.testTag("browser_reload_stop_button")
            ) {
                Icon(
                    imageVector = if (isLoading) Icons.Filled.Close else Icons.Filled.Refresh,
                    contentDescription = if (isLoading) {
                        stringResource(R.string.cd_browser_stop)
                    } else {
                        stringResource(R.string.cd_browser_reload)
                    }
                )
            }
        }
    }
}

@Composable
private fun BrowserErrorOverlay(
    error: BrowserError,
    canGoBack: Boolean,
    onGoBack: () -> Unit,
    onReload: () -> Unit,
    onDismiss: () -> Unit
) {
    val isSsl = error is BrowserError.SslError

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.96f))
            .padding(24.dp)
            .testTag("browser_error_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = 1.dp,
                color = if (isSsl) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline
            )
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = if (isSsl) Icons.Outlined.GppBad else Icons.Outlined.PublicOff,
                    contentDescription = null,
                    tint = if (isSsl) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(40.dp)
                )
                Text(
                    text = error.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )
                if (error.url.isNotBlank()) {
                    Text(
                        text = error.url,
                        style = MonoCodeStyle,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = error.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                if (isSsl) {
                    Text(
                        text = stringResource(R.string.browser_ssl_blocked_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (canGoBack) {
                        Button(
                            onClick = onGoBack,
                            modifier = Modifier.testTag("browser_error_go_back")
                        ) {
                            Text("Go Back Safely")
                        }
                    }
                    if (!isSsl) {
                        Button(
                            onClick = onReload,
                            modifier = Modifier.testTag("browser_error_reload")
                        ) {
                            Text("Reload")
                        }
                    } else {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("browser_error_dismiss")
                        ) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }
    }
}
