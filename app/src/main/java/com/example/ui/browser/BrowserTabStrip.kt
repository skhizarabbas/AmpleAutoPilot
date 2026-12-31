package com.example.ui.browser

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.SessionTab

/**
 * Formats a compact, readable label for a browser tab chip in the top tab strip.
 * Prefers a meaningful page title and falls back to the cleaned domain host.
 */
internal fun formatCompactTabLabel(
    title: String,
    url: String,
    runtimeTitle: String? = null
): String {
    val host = extractCompactHost(url)
    val candidates = listOfNotNull(runtimeTitle, title)
    for (candidate in candidates) {
        val trimmed = candidate.trim()
        if (trimmed.isEmpty()) continue
        val lower = trimmed.lowercase()
        val isGeneric = lower == "new tab" || lower == "untitled tab" || lower == "about:blank"
        val isRawUrl = lower.startsWith("http://") || lower.startsWith("https://")
        if (!isGeneric && !isRawUrl) {
            return trimmed
        }
    }
    return host ?: "New Tab"
}

/**
 * Extracts a clean hostname (without leading "www.") for compact tab display.
 */
internal fun extractCompactHost(url: String): String? {
    val trimmed = url.trim()
    if (trimmed.isEmpty() || trimmed.equals("about:blank", ignoreCase = true)) return null
    val parsed = runCatching { Uri.parse(trimmed) }.getOrNull()
    val host = parsed?.host?.trim()?.takeIf { it.isNotEmpty() }
        ?: runCatching { Uri.parse("https://$trimmed").host }.getOrNull()?.takeIf { it.isNotEmpty() }
    return host?.removePrefix("www.")?.removePrefix("m.")?.ifBlank { host }
}

/**
 * Compact, horizontally scrollable top tab strip placed directly below the address bar.
 * Displays every open tab for the active profile with active highlighting, inline close (X),
 * and a pinned trailing '+' button for instant new-tab creation.
 */
@Composable
fun BrowserTopTabStrip(
    tabs: List<SessionTab>,
    activeTabId: Long?,
    activeRuntimeTitle: String?,
    isActiveTabLoading: Boolean,
    onSelectTab: (Long) -> Unit,
    onCloseTab: (Long) -> Unit,
    onNewTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    LaunchedEffect(activeTabId, tabs.size) {
        val activeIndex = tabs.indexOfFirst { it.id == activeTabId }
        if (activeIndex >= 0) {
            listState.animateScrollToItem(activeIndex)
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("browser_top_tab_strip"),
        color = MaterialTheme.colorScheme.background
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (tabs.isEmpty()) {
                Text(
                    text = stringResource(R.string.browser_empty_tabs_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp)
                )
            } else {
                LazyRow(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("browser_tab_strip_list"),
                    contentPadding = PaddingValues(start = 8.dp, end = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(items = tabs, key = { it.id }) { tab ->
                        val isActive = tab.id == activeTabId
                        val label = formatCompactTabLabel(
                            title = tab.title,
                            url = tab.url,
                            runtimeTitle = if (isActive) activeRuntimeTitle else null
                        )
                        BrowserTabChip(
                            tabId = tab.id,
                            label = label,
                            isActive = isActive,
                            isLoading = isActive && isActiveTabLoading,
                            onSelect = { onSelectTab(tab.id) },
                            onClose = { onCloseTab(tab.id) }
                        )
                    }
                }
            }

            VerticalDivider(
                modifier = Modifier.height(22.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            IconButton(
                onClick = onNewTab,
                modifier = Modifier.testTag("browser_new_tab_button")
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                ) {
                    Box(
                        modifier = Modifier.size(30.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = stringResource(R.string.cd_browser_new_tab),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserTabChip(
    tabId: Long,
    label: String,
    isActive: Boolean,
    isLoading: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit
) {
    val containerColor = if (isActive) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surface
    }
    val borderColor = if (isActive) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val labelColor = if (isActive) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(
        modifier = Modifier
            .height(48.dp)
            .widthIn(min = 124.dp, max = 152.dp)
            .semantics { selected = isActive }
            .clickable(role = Role.Tab, onClick = onSelect)
            .testTag("browser_tab_item_$tabId"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp),
            shape = RoundedCornerShape(10.dp),
            color = containerColor,
            border = BorderStroke(width = if (isActive) 1.2.dp else 1.dp, color = borderColor)
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth(0.55f)
                            .height(2.dp)
                            .clip(RoundedCornerShape(bottomStart = 2.dp, bottomEnd = 2.dp))
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .padding(start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isActive) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isLoading) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }

                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = labelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 36.dp)
                    )
                }
            }
        }

        // Standard 48.dp IconButton overlay on the trailing edge preserves touch target accessibility
        // while keeping the tab chip visually sleek and compact.
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .testTag("browser_tab_close_$tabId")
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.cd_browser_close_tab, label),
                tint = if (isActive) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                },
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
