package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.QaUiState
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseError
import com.example.ui.theme.VioletInfo

@Composable
fun CentralAiBrainSection(
    state: QaUiState,
    onToggleAiBrainMode: (Boolean) -> Unit,
    onTestIntegrations: () -> Unit,
    onRefreshAiState: () -> Unit,
    onConfirmTask: (String) -> Unit,
    onCancelTask: (String) -> Unit,
    onResumeTask: (String) -> Unit,
    onClearMemory: () -> Unit,
    onControlAiBrowser: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val active = state.aiActiveTask
    val integ = state.aiIntegrations

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        tintColor = CyanPrimary
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header + Mode Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = CyanPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Central AI Brain (EN / HI)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (state.isBackendLive && state.aiBrainModeEnabled) {
                                "FastAPI + Gemini tool calling active"
                            } else {
                                "On-device interpreter fallback active"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = state.aiBrainModeEnabled,
                    onCheckedChange = onToggleAiBrainMode,
                    modifier = Modifier.testTag("ai_brain_mode_switch")
                )
            }

            // Integration Status Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val aiColor = when {
                    integ.aiConnected -> EmeraldSuccess
                    integ.aiConfigured -> AmberWarning
                    else -> RoseError
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = aiColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, aiColor.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = "Gemini: ${integ.aiStatus}",
                        style = MaterialTheme.typography.labelSmall,
                        color = aiColor,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                val ltColor = if (integ.ltConnected) EmeraldSuccess else if (integ.ltConfigured) AmberWarning else MaterialTheme.colorScheme.onSurfaceVariant
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = ltColor.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "LT: ${if (integ.ltConnected) "OK" else if (integ.ltConfigured) "SET" else "OFF"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ltColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = VioletInfo.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "Proxies: ${integ.proxyWorking}/${integ.proxyTotal}",
                        style = MaterialTheme.typography.labelSmall,
                        color = VioletInfo,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            // Test Integrations + Refresh row (48dp touch targets)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = onTestIntegrations,
                    enabled = state.isBackendLive && !state.isTestingAiIntegrations,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("test_ai_integrations_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (state.isTestingAiIntegrations) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Test AI & Integrations", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(
                    onClick = onRefreshAiState,
                    enabled = state.isBackendLive,
                    modifier = Modifier.testTag("refresh_ai_state_button")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh AI Brain state")
                }
            }

            state.aiBrainStatusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = CyanPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Confirmation Prompt when a destructive step awaits approval
            if (active != null && active.status == "AWAITING_CONFIRMATION") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = AmberWarning.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, AmberWarning.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = AmberWarning, modifier = Modifier.size(18.dp))
                            Text(
                                text = "Confirm Action: ${active.pendingConfirmationTool ?: "Destructive Step"}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = AmberWarning
                            )
                        }
                        Text(
                            text = active.pendingConfirmationReason ?: "This operation deletes saved data.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onConfirmTask(active.id) },
                                colors = ButtonDefaults.buttonColors(containerColor = RoseError),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("confirm_ai_task_button")
                            ) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Confirm")
                            }
                            OutlinedButton(
                                onClick = { onCancelTask(active.id) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("decline_ai_task_button")
                            ) {
                                Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Cancel")
                            }
                        }
                    }
                }
            }

            // Active / Latest AI Task Card
            if (active != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${active.status} · ${active.progressPct}% · ${active.plannerMode}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                fontWeight = FontWeight.Bold,
                                color = when (active.status) {
                                    "COMPLETED" -> EmeraldSuccess
                                    "FAILED" -> RoseError
                                    "AWAITING_CONFIRMATION" -> AmberWarning
                                    else -> CyanPrimary
                                }
                            )
                            Row {
                                if (active.status in setOf("RUNNING", "PLANNING", "PENDING")) {
                                    IconButton(
                                        onClick = { onCancelTask(active.id) },
                                        modifier = Modifier.testTag("cancel_ai_task_button")
                                    ) {
                                        Icon(Icons.Rounded.Cancel, contentDescription = "Cancel AI task", tint = RoseError)
                                    }
                                } else if (active.status in setOf("FAILED", "PAUSED")) {
                                    IconButton(
                                        onClick = { onResumeTask(active.id) },
                                        modifier = Modifier.testTag("resume_ai_task_button")
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume AI task", tint = EmeraldSuccess)
                                    }
                                }
                            }
                        }

                        if (active.status in setOf("RUNNING", "PLANNING")) {
                            LinearProgressIndicator(
                                progress = { (active.progressPct / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (active.summary.isNotBlank()) {
                            Text(
                                text = active.summary,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        active.plan.take(5).forEach { step ->
                            Text(
                                text = "#${step.stepIndex} [${step.status}] ${step.toolName}" +
                                    (step.errorMessage?.let { " — $it" } ?: ""),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = if (step.status == "FAILED") RoseError else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Persistent Playwright Browser Session Monitor & Controls
            val browser = state.aiBrowserStatus
            if (state.isBackendLive || browser.alive || state.aiBrowserActionFeed.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        1.dp,
                        if (browser.alive) CyanPrimary.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                val statusBadge = when {
                                    browser.paused -> "PAUSED"
                                    browser.alive -> "ALIVE"
                                    else -> "CLOSED"
                                }
                                Text(
                                    text = "Playwright Browser · $statusBadge",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = when {
                                        browser.paused -> AmberWarning
                                        browser.alive -> EmeraldSuccess
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                if (browser.currentUrl.isNotBlank()) {
                                    Text(
                                        text = browser.currentUrl,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = CyanPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (browser.alive) {
                                Row {
                                    IconButton(
                                        onClick = { onControlAiBrowser(if (browser.paused) "resume" else "pause") },
                                        modifier = Modifier.testTag("ai_browser_pause_resume_button")
                                    ) {
                                        Icon(
                                            imageVector = if (browser.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                            contentDescription = if (browser.paused) "Resume Playwright browser" else "Pause Playwright browser",
                                            tint = if (browser.paused) EmeraldSuccess else AmberWarning
                                        )
                                    }
                                    IconButton(
                                        onClick = { onControlAiBrowser("close") },
                                        modifier = Modifier.testTag("ai_browser_close_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Close Playwright browser",
                                            tint = RoseError
                                        )
                                    }
                                }
                            }
                        }
                        state.aiBrowserActionFeed.take(3).forEach { actLine ->
                            Text(
                                text = "• $actLine",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Recent Memories
            if (state.aiMemories.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "AI Memory (${state.aiMemories.size})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(
                        onClick = onClearMemory,
                        modifier = Modifier.testTag("clear_ai_memory_button")
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear AI memory")
                    }
                }
                state.aiMemories.take(3).forEach { mem ->
                    Text(
                        text = "• [${mem.category}] ${mem.summary}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
