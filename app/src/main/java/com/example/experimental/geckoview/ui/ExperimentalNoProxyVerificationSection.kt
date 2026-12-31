package com.example.experimental.geckoview.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.experimental.geckoview.NoProxyCheckId
import com.example.experimental.geckoview.NoProxyCheckResult
import com.example.experimental.geckoview.NoProxyVerificationState
import com.example.experimental.geckoview.VerificationCategory
import com.example.experimental.geckoview.VerificationStatus
import com.example.ui.theme.MonoCodeStyle

/**
 * Phase 4B.2 No-Proxy Physical Device Verification Suite UI.
 *
 * Designed for clear, non-technical physical-device testing (Redmi Note 14 / Android 16 / HyperOS)
 * with explicit PASS / FAIL / NOT TESTED statuses, timestamps, expected vs. observed diagnostics,
 * and an unmissable scope disclaimer separating local tests from live proxy verification.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExperimentalNoProxyVerificationSection(
    state: NoProxyVerificationState,
    onRunAll: () -> Unit,
    onRunHandshake: () -> Unit,
    onRunStorage: () -> Unit,
    onRunLifecycle: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("poc_no_proxy_verification_card"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Phase 4B.2 — No-Proxy Device Verification Suite",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Device: ${state.deviceLabel}" + if (state.loopbackProbePort > 0) {
                            " · Local Probe 127.0.0.1:${state.loopbackProbePort}"
                        } else {
                            ""
                        },
                        style = MonoCodeStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Explicit scope banner (never claim live proxy verification)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f))
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Filled.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = NoProxyVerificationState.NO_PROXY_SCOPE_BANNER,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Summary Counters
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SummaryBadge(
                    label = "PASS",
                    count = state.passCount,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f)
                )
                SummaryBadge(
                    label = "FAIL",
                    count = state.failCount,
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f)
                )
                SummaryBadge(
                    label = "NOT TESTED",
                    count = state.notTestedCount,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }

            // Primary action & stage controls (minimum 48.dp touch height)
            Button(
                onClick = onRunAll,
                enabled = !state.isRunning,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("poc_run_all_no_proxy_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(if (state.isRunning) "Verification Running…" else "Run All 12 No-Proxy Checks")
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onRunHandshake,
                    enabled = !state.isRunning,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("poc_run_stage_handshake_button")
                ) {
                    Text("1. Handshake")
                }
                OutlinedButton(
                    onClick = onRunStorage,
                    enabled = !state.isRunning,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("poc_run_stage_storage_button")
                ) {
                    Text("2. Storage")
                }
                OutlinedButton(
                    onClick = onRunLifecycle,
                    enabled = !state.isRunning,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("poc_run_stage_lifecycle_button")
                ) {
                    Text("3. Lifecycle")
                }
                OutlinedButton(
                    onClick = onReset,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("poc_reset_no_proxy_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text("Reset")
                }
            }

            if (state.isRunning) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    state.activeStepLabel?.let { step ->
                        Text(
                            text = step,
                            style = MonoCodeStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            } else {
                state.lastRunSummary?.let { summary ->
                    Text(
                        text = summary,
                        style = MonoCodeStyle,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Grouped Check Results
            VerificationCategory.entries.forEach { category ->
                val checksInCategory = NoProxyCheckId.entries.filter { it.category == category }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = category.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    checksInCategory.forEach { checkId ->
                        val result = state.checks[checkId] ?: NoProxyCheckResult(id = checkId)
                        VerificationCheckRow(result = result)
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryBadge(
    label: String,
    count: Int,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = containerColor
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = contentColor
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor
            )
        }
    }
}

@Composable
private fun VerificationCheckRow(result: NoProxyCheckResult) {
    val (statusIcon, statusTint, borderColor) = when (result.status) {
        VerificationStatus.PASS -> Triple(
            Icons.Filled.CheckCircle,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        )
        VerificationStatus.FAIL -> Triple(
            Icons.Filled.Error,
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
        )
        VerificationStatus.RUNNING -> Triple(
            Icons.Filled.HourglassTop,
            MaterialTheme.colorScheme.tertiary,
            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)
        )
        VerificationStatus.NOT_TESTED -> Triple(
            Icons.Filled.RadioButtonUnchecked,
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.outlineVariant
        )
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("poc_check_${result.id.name.lowercase()}"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = result.status.label,
                        tint = statusTint,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = result.id.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    text = "${result.status.label} · ${result.formattedTimestamp()}",
                    style = MonoCodeStyle,
                    color = statusTint
                )
            }

            Text(
                text = "Expected: ${result.id.expectedSummary}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = "Observed: ${result.observedSummary}",
                style = MonoCodeStyle,
                color = MaterialTheme.colorScheme.onSurface
            )

            result.failureExplanation?.let { explanation ->
                Text(
                    text = "Failure: $explanation",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
