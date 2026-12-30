package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.QaUiState
import com.example.model.SessionState
import com.example.model.TabLifecycleState
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VpnLock
import com.example.model.AdTestViewport
import com.example.model.RecordedActionEvent
import com.example.ui.components.AdTestingSuitePanel
import com.example.ui.components.AutoAdTestStrip
import com.example.ui.components.CountdownRing
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassPillBadge
import com.example.ui.components.InlineLiveScrollClickSelector
import com.example.ui.components.MetricTile
import com.example.ui.components.SectionHeader
import com.example.ui.components.SessionStatusPill
import com.example.ui.components.SeverityBadge
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseError
import com.example.ui.theme.VioletInfo
import com.example.vpn.VpnConnectionStatus
import kotlin.math.roundToInt

@Composable
fun DashboardScreen(
    state: QaUiState,
    onUrlChange: (String) -> Unit,
    onCommitUrl: () -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onSkipCycle: () -> Unit,
    onSetDwellDuration: (Int) -> Unit,
    onSetMaxCycles: (Int) -> Unit,
    onToggleSafeMode: (Boolean) -> Unit,
    onToggleAdGuard: (Boolean) -> Unit,
    onOpenSandbox: () -> Unit,
    onOpenProxies: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSetup: () -> Unit,
    onPickProxyNow: () -> Unit = {},
    onOpenAgent: () -> Unit = {},
    onOpenStudio: () -> Unit = {},
    onOpenLab: () -> Unit = {},
    onOpenVpn: () -> Unit = {},
    onAutoAssignDevice: () -> Unit = {},
    onToggleConsoleLiveSelector: (Boolean) -> Unit = {},
    onLoadConsoleLiveWebsite: (String) -> Unit = {},
    onSetConsoleScrollConfig: (Int, Int) -> Unit = { _, _ -> },
    onSetConsoleClickSelector: (String) -> Unit = {},
    onConsoleLiveActionRecorded: (RecordedActionEvent) -> Unit = {},
    onApplyConsoleScrollClickAndRun: () -> Unit = {},
    onBlockedAdRequest: (String) -> Unit = {},
    onWebViewProxyError: (String, String) -> Unit = { _, _ -> },
    onToggleAutoAdTest: (Boolean) -> Unit = {},
    onScanWebsiteAds: (String?) -> Unit = {},
    onTestWebsiteAds: (String?) -> Unit = {},
    onSelectAdTestViewport: (AdTestViewport) -> Unit = {},
    onAdTestUrlChange: (String) -> Unit = {},
    onClearAdTestHistory: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isRunning = state.sessionState == SessionState.RUNNING
    val isPaused = state.sessionState == SessionState.PAUSED
    val isActive = isRunning || isPaused

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Hero Session Card
            item {
                val glowColor = when {
                    isRunning -> EmeraldSuccess.copy(alpha = 0.16f)
                    isPaused -> AmberWarning.copy(alpha = 0.14f)
                    else -> CyanPrimary.copy(alpha = 0.12f)
                }
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = when {
                        isRunning -> EmeraldSuccess
                        isPaused -> AmberWarning
                        else -> CyanPrimary
                    }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "TabPulse QA",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (state.safeTestMode) "Safe Sandbox Loop" else "Controlled Live QA Loop",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SessionStatusPill(state = state.sessionState)
                                IconButton(
                                    onClick = onOpenSetup,
                                    modifier = Modifier.testTag("open_setup_button")
                                ) {
                                    Icon(
                                        Icons.Rounded.Settings,
                                        contentDescription = "Open Setup & Safety Docs",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            CountdownRing(
                                remainingSeconds = state.remainingSeconds,
                                totalSeconds = state.dwellDurationSeconds,
                                isRunning = isRunning,
                                isPaused = isPaused,
                                ringSize = 118.dp
                            )

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                InfoLine(
                                    label = "CYCLE",
                                    value = if (state.maxCycles > 0) "${state.cycleCount} / ${state.maxCycles}" else "${state.cycleCount} (Loop)"
                                )
                                InfoLine(
                                    label = "ACTIVE TAB",
                                    value = state.activeTab?.let { "#${it.tabId} · ${it.lifecycleState.label}" } ?: "None"
                                )
                                InfoLine(
                                    label = "PROXY",
                                    value = state.selectedProxy?.let { "${it.host}:${it.port}" } ?: "Direct (No proxy)"
                                )
                                val vpn = state.vpnState
                                InfoLine(
                                    label = "VPN TUNNEL",
                                    value = "${vpn.activeCountryFlag} ${vpn.connectionStatus.label}" +
                                        (vpn.publicIpInfo?.ipAddress?.let { " · $it" } ?: vpn.selectedServer?.let { " · ${it.hostname}" } ?: "")
                                )
                                val assignedProf = state.activeAutomationProfile
                                InfoLine(
                                    label = "CLOUD DEVICE",
                                    value = assignedProf.assignedDeviceName?.let {
                                        "$it (${assignedProf.assignedManufacturer ?: "Android"})"
                                    } ?: "Unassigned · Sync LambdaTest"
                                )
                                InfoLine(
                                    label = "PROVIDER",
                                    value = "${assignedProf.assignedProvider} · ${assignedProf.deviceAssignmentStatus}"
                                )
                                state.statusBannerMessage?.let { msg ->
                                    Text(
                                        text = msg,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        // Control Buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!isRunning) {
                                Button(
                                    onClick = onStart,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("start_qa_button"),
                                    shape = MaterialTheme.shapes.small,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    )
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (isPaused) "Resume" else "Start Loop", style = MaterialTheme.typography.labelLarge)
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = onPause,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("pause_qa_button"),
                                    shape = MaterialTheme.shapes.small
                                ) {
                                    Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Pause", style = MaterialTheme.typography.labelLarge)
                                }
                            }

                            if (isActive) {
                                OutlinedButton(
                                    onClick = onSkipCycle,
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("skip_cycle_button"),
                                    shape = MaterialTheme.shapes.small,
                                    contentPadding = PaddingValues(horizontal = 12.dp)
                                ) {
                                    Icon(Icons.Rounded.SkipNext, contentDescription = "Skip cycle", modifier = Modifier.size(20.dp))
                                }
                            }

                            OutlinedButton(
                                onClick = onStop,
                                enabled = isActive,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("stop_qa_button"),
                                shape = MaterialTheme.shapes.small,
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = if (isActive) RoseError else MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                border = BorderStroke(
                                    1.dp,
                                    if (isActive) RoseError.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant
                                )
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Stop", style = MaterialTheme.typography.labelLarge)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onPickProxyNow,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("dashboard_pick_proxy_button"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (state.isPickingProxy) "Picking..." else "Pick Proxy Now")
                            }
                            OutlinedButton(
                                onClick = onOpenAgent,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("dashboard_open_agent_button"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("AI Agent")
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onOpenStudio,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("dashboard_open_studio_button"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("QA Studio (${state.activeAutomationProfile.steps.size})")
                            }
                            OutlinedButton(
                                onClick = onOpenLab,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("dashboard_open_lab_button"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Icon(Icons.Rounded.Science, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("QA Lab")
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        FilledTonalButton(
                            onClick = onOpenVpn,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("dashboard_open_vpn_button"),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(Icons.Rounded.VpnLock, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            val vpnBadge = if (state.vpnState.connectionStatus == VpnConnectionStatus.CONNECTED) {
                                "${state.vpnState.activeCountryFlag} VPN Connected (${state.vpnState.publicIpInfo?.ipAddress ?: state.vpnState.selectedServer?.hostname ?: "Active"})"
                            } else {
                                "VPN Manager · ${state.vpnState.connectionStatus.label}"
                            }
                            Text(vpnBadge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            // Assigned Real Cloud Device & Provider Card
            item {
                val activeProf = state.activeAutomationProfile
                val wf = state.cloudWorkflowStatus
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = if (activeProf.assignedDeviceName != null) EmeraldSuccess else AmberWarning
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SectionHeader(
                            title = "Assigned Cloud Device",
                            subtitle = "${activeProf.assignedProvider} · Profile: ${activeProf.name}",
                            trailing = {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (activeProf.assignedDeviceName != null) EmeraldContainer else MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    Text(
                                        text = if (wf.state == "RUNNING" || wf.state == "PAUSED") wf.state else activeProf.deviceAssignmentStatus,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (activeProf.assignedDeviceName != null) EmeraldOnContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        )
                        Text(
                            text = if (activeProf.assignedDeviceName != null) {
                                "${activeProf.assignedDeviceName} · ${activeProf.assignedManufacturer ?: "Android"} (OS ${activeProf.assignedDeviceOs ?: "?"})"
                            } else {
                                "No real cloud device assigned yet (${state.cloudDevices.size} synced)."
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        state.deviceAssignmentMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onAutoAssignDevice,
                                enabled = !state.isSyncingCloudDevices,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("dashboard_assign_device_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text(if (state.isSyncingCloudDevices) "Assigning..." else "Assign Next OEM Device")
                            }
                            OutlinedButton(
                                onClick = onOpenStudio,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("dashboard_studio_devices_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text("Studio")
                            }
                        }
                    }
                }
            }

            // Target URL & Safety Modes Card (Liquid Glass)
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = CyanPrimary
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SectionHeader(
                            title = "Target & Safety Controls",
                            subtitle = "Third-party ad clicks are strictly blocked"
                        )

                        OutlinedTextField(
                            value = state.targetUrl,
                            onValueChange = onUrlChange,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("target_url_input"),
                            enabled = !state.safeTestMode && !isRunning,
                            label = { Text(if (state.safeTestMode) "Sandbox URL Override (Disabled in Safe Mode)" else "Target Website URL") },
                            placeholder = { Text("https://example.com") },
                            leadingIcon = { Icon(Icons.Rounded.Language, contentDescription = null) },
                            isError = state.urlError != null && !state.safeTestMode,
                            supportingText = {
                                if (state.safeTestMode) {
                                    Text("Using local fixture: safe_qa_page.html (mock ad slots)")
                                } else if (state.urlError != null) {
                                    Text(state.urlError)
                                }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(onDone = { onCommitUrl() })
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    tint = EmeraldSuccess,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text("Safe Test Mode", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Local mock ad elements only",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = state.safeTestMode,
                                onCheckedChange = onToggleSafeMode,
                                modifier = Modifier.testTag("safe_mode_switch")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Rounded.Security,
                                    contentDescription = null,
                                    tint = CyanPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text("Block Third-Party Ads", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        if (state.blockThirdPartyAds) {
                                            "ON · Real ad networks & clicks strictly blocked"
                                        } else {
                                            "OFF · Live WebView filter disabled (staging TEST_CLICK synced)"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = state.blockThirdPartyAds,
                                onCheckedChange = onToggleAdGuard,
                                modifier = Modifier.testTag("ad_guard_switch")
                            )
                        }
                    }
                }
            }

            // 2x2 Telemetry Grid
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        MetricTile(
                            title = "CYCLES",
                            value = state.cycleCount.toString(),
                            subtitle = "${state.tabHistory.size} tabs archived",
                            icon = Icons.Rounded.Repeat,
                            accentColor = CyanPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            onClick = onOpenProxies,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("proxy_metric_card"),
                            shape = MaterialTheme.shapes.medium,
                            color = Color.Transparent
                        ) {
                            MetricTile(
                                title = "PROXIES",
                                value = "${state.workingProxyCount}/${state.proxies.size}",
                                subtitle = "Working endpoints",
                                icon = Icons.Rounded.Public,
                                accentColor = VioletInfo,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        MetricTile(
                            title = "BLOCKED ADS",
                            value = state.totalBlockedAdRequests.toString(),
                            subtitle = "Guard interceptions",
                            icon = Icons.Rounded.Block,
                            accentColor = AmberWarning,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            title = "ERRORS",
                            value = state.totalErrors.toString(),
                            subtitle = if (state.totalErrors == 0) "Clean session" else "Check activity logs",
                            icon = Icons.Rounded.ErrorOutline,
                            accentColor = if (state.totalErrors == 0) EmeraldSuccess else RoseError,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Timer & Cycle Configuration Card (Liquid Glass)
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = VioletInfo
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader(
                            title = "Timer & Tab Dwell",
                            subtitle = "Default 60 seconds before closing and cycling tab",
                            trailing = {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Timer,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = "${state.dwellDurationSeconds}s",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        )

                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(10, 30, 60, 120, 180).forEach { preset ->
                                FilterChip(
                                    selected = state.dwellDurationSeconds == preset,
                                    onClick = { onSetDwellDuration(preset) },
                                    label = { Text("${preset}s", fontFamily = JetBrainsMonoFontFamily) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                )
                            }
                        }

                        Slider(
                            value = state.dwellDurationSeconds.toFloat(),
                            onValueChange = { onSetDwellDuration(it.roundToInt()) },
                            valueRange = 5f..300f,
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary
                            )
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("Max Cycles (0 = Continuous)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (state.maxCycles == 0) "Runs until Stop is tapped" else "Stops after ${state.maxCycles} cycles",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { onSetMaxCycles(state.maxCycles - 1) },
                                    modifier = Modifier.testTag("max_cycles_minus")
                                ) {
                                    Icon(Icons.Rounded.Remove, contentDescription = "Decrease max cycles")
                                }
                                Text(
                                    text = if (state.maxCycles == 0) "∞" else state.maxCycles.toString(),
                                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                                IconButton(
                                    onClick = { onSetMaxCycles(state.maxCycles + 1) },
                                    modifier = Modifier.testTag("max_cycles_plus")
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = "Increase max cycles")
                                }
                            }
                        }
                    }
                }
            }

            // Tab Lifecycle Progression + Interactive Live Website Scroll/Click Card (Liquid Glass)
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = CyanPrimary
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SectionHeader(
                            title = "Tab Lifecycle Pipeline",
                            subtitle = state.activeTab?.let { "Tab #${it.tabId} active" } ?: "Idle — ready to spawn Tab #${state.nextTabSequence}",
                            trailing = {
                                TextButton(onClick = onOpenSandbox) {
                                    Text("Open Sandbox")
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(
                                        Icons.AutoMirrored.Rounded.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        )

                        val stages = listOf(
                            TabLifecycleState.OPENING to "OPEN",
                            TabLifecycleState.LOADING to "LOAD",
                            TabLifecycleState.DWELLING to "DWELL",
                            TabLifecycleState.CLOSING to "CLOSE"
                        )
                        val currentOrdinal = when (state.activeTab?.lifecycleState) {
                            TabLifecycleState.OPENING -> 0
                            TabLifecycleState.LOADING -> 1
                            TabLifecycleState.DWELLING -> 2
                            TabLifecycleState.CLOSING, TabLifecycleState.CLOSED -> 3
                            else -> -1
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            stages.forEachIndexed { idx, (_, label) ->
                                val active = idx == currentOrdinal
                                val completed = currentOrdinal > idx
                                val bg = when {
                                    active -> CyanPrimary.copy(alpha = 0.22f)
                                    completed -> EmeraldContainer
                                    else -> Color(0x660B1528)
                                }
                                val fg = when {
                                    active -> CyanPrimary
                                    completed -> EmeraldOnContainer
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Surface(
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    color = bg,
                                    border = BorderStroke(
                                        1.dp,
                                        if (active) CyanPrimary.copy(alpha = 0.65f) else Color(0x1FFFFFFF)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Rounded.Tab,
                                            contentDescription = null,
                                            tint = fg,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = fg,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        // Toggle for Interactive Live Website Scroll & Click Selector directly in Console
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GlassPillBadge(
                                text = "Scroll ${state.consoleScrollDepthPct}% · Click: ${state.consoleClickSelector.ifBlank { "None" }.take(18)}",
                                accentColor = CyanPrimary
                            )
                            FilledTonalButton(
                                onClick = { onToggleConsoleLiveSelector(!state.consoleLiveSelectorExpanded) },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("console_live_selector_toggle"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(if (state.consoleLiveSelectorExpanded) "Hide Live Pick" else "Live Scroll & Click")
                            }
                        }

                        if (state.consoleLiveSelectorExpanded) {
                            InlineLiveScrollClickSelector(
                                title = "Console Live Scroll & Click Selector",
                                initialUrl = if (state.safeTestMode) "local://safe_qa_page.html" else state.targetUrl,
                                scrollDepthPct = state.consoleScrollDepthPct,
                                scrollDistancePx = state.consoleScrollDistancePx,
                                clickSelector = state.consoleClickSelector,
                                lastNote = state.consoleLastRecordedNote,
                                blockThirdPartyAds = state.blockThirdPartyAds,
                                stagingOrigin = state.stagingAdServerUrl,
                                reloadTrigger = state.consoleLiveReloadTrigger,
                                onLoadUrl = onLoadConsoleLiveWebsite,
                                onScrollConfigChange = onSetConsoleScrollConfig,
                                onClickSelectorChange = onSetConsoleClickSelector,
                                onActionRecorded = onConsoleLiveActionRecorded,
                                onBlockedAd = onBlockedAdRequest,
                                onWebViewError = onWebViewProxyError,
                                onApplyAndRun = onApplyConsoleScrollClickAndRun,
                                runButtonLabel = "Sync Scroll/Click & Run Automation",
                                tagPrefix = "console_selector"
                            )
                        }
                    }
                }
            }

            // AI Website Ad Testing Automation (Console Tab Deployment)
            item {
                AutoAdTestStrip(
                    state = state,
                    activePageUrl = if (state.safeTestMode) "local://safe_qa_page.html" else state.targetUrl,
                    tagPrefix = "console",
                    onToggleAutoAdTest = onToggleAutoAdTest,
                    onTestAdsNow = onTestWebsiteAds,
                    onScanAdsNow = onScanWebsiteAds,
                    onSelectViewport = onSelectAdTestViewport
                )
            }

            item {
                AdTestingSuitePanel(
                    state = state,
                    onUrlChange = onAdTestUrlChange,
                    onSelectViewport = onSelectAdTestViewport,
                    onToggleAutoAdTest = onToggleAutoAdTest,
                    onScanAds = onScanWebsiteAds,
                    onTestAds = onTestWebsiteAds,
                    onClearHistory = onClearAdTestHistory,
                    tagPrefix = "console_ad_suite"
                )
            }

            // Recent Activity Preview (Liquid Glass)
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = EmeraldSuccess
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader(
                            title = "Live Activity Stream",
                            subtitle = "${state.logs.size} events captured",
                            trailing = {
                                TextButton(onClick = onOpenLogs) {
                                    Text("View All")
                                }
                            }
                        )
                        val previewLogs = state.logs.take(4)
                        if (previewLogs.isEmpty()) {
                            Text(
                                "No events logged yet. Start a QA loop to monitor live tab activity.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            previewLogs.forEach { entry ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = entry.timestamp,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    SeverityBadge(severity = entry.severity)
                                    Text(
                                        text = entry.message,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
