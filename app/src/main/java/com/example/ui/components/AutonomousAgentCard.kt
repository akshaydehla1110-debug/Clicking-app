package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdsClick
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.QaUiState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.minimumInteractiveComponentSize
import com.example.model.RecordedActionEvent
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanOnContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseContainer
import com.example.ui.theme.RoseError
import com.example.ui.theme.RoseOnContainer
import com.example.ui.theme.VioletInfo

@Composable
fun AutonomousAgentCard(
    state: QaUiState,
    onToggleEnabled: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onStart: (websiteUrl: String, loops: Int, maxSessions: Int, dwellSeconds: Int, parallelTabs: Int, useProxies: Boolean) -> Unit,
    onTestSingleDevice: (websiteUrl: String) -> Unit,
    onAction: (String) -> Unit,
    onToggleStagingTap: (Boolean) -> Unit = {},
    onToggleBlockThirdPartyAds: (Boolean) -> Unit = {},
    onToggleLiveSelector: (Boolean) -> Unit = {},
    onUpdateScrollStops: (List<Int>, Int) -> Unit = { _, _ -> },
    onAddClickSelector: (String) -> Unit = {},
    onRemoveClickSelector: (String) -> Unit = {},
    onLiveActionRecorded: (RecordedActionEvent) -> Unit = {},
    onBlockedAdRequest: (String) -> Unit = {},
    onTestClickSelector: (String) -> Unit = {},
    onSyncBrowserUrl: (String) -> Unit = {},
    onWebViewError: (String, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val st = state.agentStatus
    val isActive = st.state !in setOf("IDLE", "COMPLETED", "FAILED")

    var urlInput by rememberSaveable { mutableStateOf("https://example.com") }
    var loopsInput by rememberSaveable { mutableStateOf("2") }
    var maxSessionsInput by rememberSaveable { mutableStateOf("5") }
    var dwellInput by rememberSaveable { mutableStateOf("35") }
    var parallelInput by rememberSaveable { mutableStateOf("1") }
    var useApprovedProxies by rememberSaveable { mutableStateOf(true) }

    var draftSelector by rememberSaveable { mutableStateOf("") }

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        tintColor = CyanPrimary
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Autonomous AI Agent Mode",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Multi-tab free-device QA · Encrypted proxy health · Bounded error recovery",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = st.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("agent_enable_switch")
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(shape = RoundedCornerShape(6.dp), color = EmeraldContainer) {
                    Text(
                        text = if (state.isBackendLive) "REMOTE LIVE" else "ON-DEVICE ONLINE",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = EmeraldOnContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
                Surface(shape = RoundedCornerShape(6.dp), color = CyanContainer) {
                    Text(
                        text = st.state,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = CyanOnContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("Authorized Website URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("agent_url_input"),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    onClick = { urlInput = "https://example.com" },
                    shape = RoundedCornerShape(999.dp),
                    color = if (urlInput.trim() == "https://example.com") CyanContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.height(48.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "example.com",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (urlInput.trim() == "https://example.com") CyanOnContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Surface(
                    onClick = { urlInput = "local://safe_qa_page.html" },
                    shape = RoundedCornerShape(999.dp),
                    color = if (urlInput.trim().equals("local://safe_qa_page.html", ignoreCase = true)) EmeraldContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.height(48.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Safe Mock-Ad Sandbox",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (urlInput.trim().equals("local://safe_qa_page.html", ignoreCase = true)) EmeraldOnContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = loopsInput,
                    onValueChange = { loopsInput = it.filter { c -> c.isDigit() }.take(2) },
                    label = { Text("Loops") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("agent_loops_input")
                )
                OutlinedTextField(
                    value = maxSessionsInput,
                    onValueChange = { maxSessionsInput = it.filter { c -> c.isDigit() }.take(2) },
                    label = { Text("Budget") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("agent_budget_input")
                )
                OutlinedTextField(
                    value = dwellInput,
                    onValueChange = { dwellInput = it.filter { c -> c.isDigit() }.take(3) },
                    label = { Text("Sec") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("agent_dwell_input")
                )
                OutlinedTextField(
                    value = parallelInput,
                    onValueChange = { parallelInput = it.filter { c -> c.isDigit() }.take(1) },
                    label = { Text("Tabs") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("agent_parallel_input")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Use encrypted approved proxy pool",
                    style = MaterialTheme.typography.bodySmall
                )
                Switch(
                    checked = useApprovedProxies,
                    onCheckedChange = { useApprovedProxies = it },
                    modifier = Modifier.testTag("agent_use_proxies_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Block Third-Party Ads",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = if (state.blockThirdPartyAds) {
                            "ON · Real ad networks & clicks strictly blocked"
                        } else {
                            "OFF · WebView ad-blocking filter disabled (staging TEST_CLICK synced)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.blockThirdPartyAds,
                    onCheckedChange = onToggleBlockThirdPartyAds,
                    modifier = Modifier.testTag("agent_card_ad_guard_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-scroll & tap staging/mock ads only",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = if (state.blockThirdPartyAds) {
                            "Syncs TEST_CLICK on staging/mock fixtures; real ads blocked"
                        } else {
                            "Syncs TEST_CLICK on staging/mock fixtures (WebView filter OFF)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.agentAllowStagingTap,
                    onCheckedChange = onToggleStagingTap,
                    modifier = Modifier.testTag("agent_staging_tap_switch")
                )
            }

            // Simple Live Scroll & Click Setup
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
                border = BorderStroke(1.dp, CyanPrimary.copy(alpha = 0.32f))
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Scroll & Click Setup (Simple)",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = state.agentRecordedStepsSummary ?: "Scroll: ${state.agentConfiguredScrollStops.joinToString("→") { "$it%" }} · ${state.agentConfiguredClickSelectors.size} click target(s)",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = CyanPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = { onToggleLiveSelector(!state.agentLiveSelectorExpanded) },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("agent_toggle_live_selector_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (state.agentLiveSelectorExpanded) "Hide Live" else "Pick Live")
                        }
                    }

                    // 1. Simple Scroll Pattern Pills
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "No Scroll" to listOf(0),
                            "Quick 50%" to listOf(0, 50),
                            "Deep 75%" to listOf(0, 40, 75),
                            "Full 0→95%" to listOf(0, 35, 70, 95)
                        ).forEach { (presetLabel, stops) ->
                            FilterChip(
                                selected = state.agentConfiguredScrollStops == stops,
                                onClick = { onUpdateScrollStops(stops, state.agentConfiguredScrollPx) },
                                label = { Text(presetLabel) },
                                modifier = Modifier.height(48.dp)
                            )
                        }
                    }

                    // 2. Click Target Chips (tap any chip to test click immediately; × to remove)
                    if (state.agentConfiguredClickSelectors.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            state.agentConfiguredClickSelectors.forEach { sel ->
                                Surface(
                                    onClick = { onTestClickSelector(sel) },
                                    shape = RoundedCornerShape(999.dp),
                                    color = VioletInfo.copy(alpha = 0.20f),
                                    border = BorderStroke(1.dp, VioletInfo.copy(alpha = 0.45f)),
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 12.dp, end = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = sel.take(28),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        IconButton(
                                            onClick = { onRemoveClickSelector(sel) },
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Icon(
                                                Icons.Rounded.Close,
                                                contentDescription = "Remove click target $sel",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = draftSelector,
                            onValueChange = { draftSelector = it },
                            label = { Text("Click Target (Button Text or CSS)") },
                            placeholder = { Text("e.g. Unlock, a, #inspect-1") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("agent_custom_selector_input")
                        )
                        FilledTonalButton(
                            onClick = {
                                if (draftSelector.isNotBlank()) {
                                    onAddClickSelector(draftSelector)
                                    draftSelector = ""
                                }
                            },
                            enabled = draftSelector.isNotBlank(),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("agent_add_selector_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Add click selector", modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add")
                        }
                        val quickTestTarget = draftSelector.trim().ifBlank {
                            state.agentConfiguredClickSelectors.lastOrNull().orEmpty()
                        }
                        OutlinedButton(
                            onClick = {
                                if (quickTestTarget.isNotBlank()) {
                                    if (draftSelector.isNotBlank()) {
                                        onAddClickSelector(draftSelector)
                                    }
                                    onTestClickSelector(quickTestTarget)
                                }
                            },
                            enabled = quickTestTarget.isNotBlank(),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("agent_test_click_now_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.AdsClick, contentDescription = "Test click on live browser", modifier = Modifier.size(16.dp))
                        }
                    }

                    if (state.agentLiveSelectorExpanded) {
                        InlineLiveScrollClickSelector(
                            title = "Agent Live Website Selector",
                            initialUrl = urlInput,
                            scrollDepthPct = state.agentConfiguredScrollStops.lastOrNull() ?: 65,
                            scrollDistancePx = state.agentConfiguredScrollPx,
                            clickSelector = state.agentConfiguredClickSelectors.lastOrNull() ?: "",
                            lastNote = state.agentRecordedStepsSummary,
                            blockThirdPartyAds = state.blockThirdPartyAds,
                            stagingOrigin = state.stagingAdServerUrl,
                            reloadTrigger = 0,
                            onLoadUrl = { newUrl ->
                                urlInput = newUrl
                                onSyncBrowserUrl(newUrl)
                            },
                            onScrollConfigChange = { pct, px ->
                                val nextStops = if (pct <= 0) listOf(0) else listOf(0, (pct / 2).coerceAtLeast(15), pct)
                                onUpdateScrollStops(nextStops, px)
                            },
                            onClickSelectorChange = { sel ->
                                if (sel.isNotBlank()) onAddClickSelector(sel)
                            },
                            onActionRecorded = onLiveActionRecorded,
                            onBlockedAd = onBlockedAdRequest,
                            onWebViewError = onWebViewError,
                            onApplyAndRun = {
                                onStart(
                                    urlInput.trim(),
                                    (loopsInput.toIntOrNull() ?: 2).coerceIn(1, 20),
                                    (maxSessionsInput.toIntOrNull() ?: 5).coerceIn(1, 50),
                                    (dwellInput.toIntOrNull() ?: 35).coerceIn(10, 120),
                                    (parallelInput.toIntOrNull() ?: 1).coerceIn(1, 5),
                                    useApprovedProxies
                                )
                            },
                            runButtonLabel = "Save & Start Agent Loop",
                            tagPrefix = "agent_inline_selector"
                        )
                    }
                }
            }

            // Live Status & Proxy Health
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Browser: ${st.browserStatus} · Device: ${st.currentDevice ?: "None"}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Loops: ${st.completedLoops}/${st.targetLoops} · Budget left: ${st.remainingBudget} · Free devices: ${st.eligibleDeviceCount}",
                        style = MaterialTheme.typography.labelSmall
                    )
                    Text(
                        text = "Proxies OK: ${st.healthyProxies} · Expired: ${st.expiredProxies} · Down: ${st.failedProxies}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    state.agentStatusMessage?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    st.lastError?.let { err ->
                        Text(
                            text = "Last error: $err",
                            style = MaterialTheme.typography.labelSmall,
                            color = RoseError,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Action Buttons
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onStart(
                            urlInput.trim(),
                            (loopsInput.toIntOrNull() ?: 2).coerceIn(1, 20),
                            (maxSessionsInput.toIntOrNull() ?: 5).coerceIn(1, 50),
                            (dwellInput.toIntOrNull() ?: 35).coerceIn(10, 120),
                            (parallelInput.toIntOrNull() ?: 1).coerceIn(1, 5),
                            useApprovedProxies
                        )
                    },
                    enabled = st.enabled && !isActive,
                    modifier = Modifier.weight(1f).height(48.dp).testTag("agent_start_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Start Agent")
                }
                FilledTonalButton(
                    onClick = { onTestSingleDevice(urlInput.trim()) },
                    enabled = st.enabled && !isActive,
                    modifier = Modifier.height(48.dp).testTag("agent_single_test_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Text("1 Device")
                }
                OutlinedButton(
                    onClick = onRefresh,
                    modifier = Modifier.height(48.dp).testTag("agent_refresh_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh agent status", modifier = Modifier.size(18.dp))
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onAction(if (st.paused) "resume" else "pause") },
                    enabled = isActive,
                    modifier = Modifier.weight(1f).height(48.dp).testTag("agent_pause_resume_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Icon(
                        if (st.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (st.paused) "Resume" else "Pause")
                }
                Button(
                    onClick = { onAction("emergency-stop") },
                    enabled = isActive,
                    colors = ButtonDefaults.buttonColors(containerColor = RoseContainer, contentColor = RoseOnContainer),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("agent_emergency_stop_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Emergency Stop")
                }
            }

            if (state.agentSessions.isNotEmpty()) {
                Text(
                    text = "Recent Autonomous Sessions (${state.agentSessions.size}, no screenshots)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                state.agentSessions.take(4).forEach { s ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    ) {
                        Text(
                            text = "#${s.loopIndex} [${s.status.uppercase()}] ${s.deviceModel} (OS ${s.osVersion}) · ${s.durationSeconds}s · sec=${s.sectionsInspected} broken=${s.brokenLinks} ads=${s.adPlacements} jsErr=${s.jsErrors}",
                            modifier = Modifier.padding(8.dp),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
