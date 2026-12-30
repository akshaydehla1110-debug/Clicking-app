package com.example.ui.screens

import android.widget.FrameLayout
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SaveAs
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.CloudProviderType
import com.example.model.AdTestViewport
import com.example.model.AutomationActionType
import com.example.model.AutomationProfile
import com.example.model.AutomationStep
import com.example.model.EngineRunState
import com.example.model.ProfileCategory
import com.example.model.QaUiState
import com.example.model.RecordedActionEvent
import com.example.model.RepeatMode
import com.example.model.SelectorType
import com.example.ui.components.ActionEditorDialog
import com.example.ui.components.AutoAdTestStrip
import com.example.ui.components.AutomationStepCard
import com.example.ui.components.BuilderLiveRecorderCard
import com.example.ui.components.ClickConfirmationDialog
import com.example.ui.components.ElementInspectorCard
import com.example.ui.components.GlassCard
import com.example.ui.components.MultiTabQueueCard
import com.example.ui.components.ScreenshotPreviewDialog
import com.example.ui.components.SeverityBadge
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanOnContainer
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseContainer
import com.example.ui.theme.RoseError
import com.example.ui.theme.RoseOnContainer
import com.example.ui.theme.VioletInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class StudioSubTab(val label: String) {
    RUNNER("Runner & View"),
    BUILDER("Builder"),
    PROFILES("Profiles"),
    DEVICES("Cloud Devices"),
    HISTORY("History")
}

@Composable
fun AutomationStudioScreen(
    state: QaUiState,
    onAttachWebViewHost: (FrameLayout) -> Unit,
    onDetachWebViewHost: (FrameLayout) -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onResolveClickConfirmation: (Boolean) -> Unit,
    onToggleInspector: (Boolean) -> Unit,
    onLoadInspectorUrl: (String) -> Unit,
    onSaveInspectedStep: (AutomationActionType, SelectorType, Boolean) -> Unit,
    onAddStep: (AutomationStep) -> Unit,
    onUpdateStep: (AutomationStep) -> Unit,
    onDeleteStep: (String) -> Unit,
    onDuplicateStep: (String) -> Unit,
    onMoveStep: (Int, Int) -> Unit,
    onUpdateProfileSettings: (
        name: String?,
        category: ProfileCategory?,
        targetUrl: String?,
        repeatMode: RepeatMode?,
        repeatCount: Int?,
        cooldownSeconds: Int?,
        maxSessionDurationSeconds: Int?,
        retryAttempts: Int?,
        captureScreenshot: Boolean?
    ) -> Unit,
    onSaveProfile: (String?, Boolean) -> Unit,
    onLoadProfile: (AutomationProfile) -> Unit,
    onCreateBlankProfile: (String, ProfileCategory) -> Unit,
    onDeleteCustomProfile: (String) -> Unit,
    onClearHistory: () -> Unit,
    onDeleteRun: (String) -> Unit,
    onOpenAllLogs: () -> Unit,
    onSyncCloudDevices: () -> Unit = {},
    onSelectCloudProvider: (CloudProviderType) -> Unit = {},
    onAutoAssignCloudDevice: (Boolean) -> Unit = {},
    onReleaseCloudDevice: () -> Unit = {},
    onStartCloudWorkflow: () -> Unit = {},
    onControlCloudWorkflow: (String) -> Unit = {},
    onUpdateBuilderUrl: (String) -> Unit = {},
    onOpenAndRecordBuilderUrl: () -> Unit = {},
    onToggleBuilderRecording: (Boolean) -> Unit = {},
    onBuilderActionRecorded: (RecordedActionEvent) -> Unit = {},
    onRecordBuilderBack: () -> Unit = {},
    onInsertBuilderWait: () -> Unit = {},
    onReloadBuilderWebView: () -> Unit = {},
    onClearBuilderSteps: () -> Unit = {},
    onSaveActiveToMultiTabQueue: () -> Unit = {},
    onAddProfileToMultiTabQueue: (String) -> Unit = {},
    onRemoveSlotFromMultiTabQueue: (Int) -> Unit = {},
    onMoveMultiTabQueueSlot: (Int, Int) -> Unit = { _, _ -> },
    onLoadQueueSlotIntoBuilder: (String) -> Unit = {},
    onToggleMultiTabQueueLoop: (Boolean) -> Unit = {},
    onStartMultiTabQueue: () -> Unit = {},
    onPauseMultiTabQueue: () -> Unit = {},
    onResumeMultiTabQueue: () -> Unit = {},
    onStopMultiTabQueue: () -> Unit = {},
    onBlockedAdRequest: (String) -> Unit = {},
    onWebViewProxyError: (String, String) -> Unit = { _, _ -> },
    onToggleAutoAdTest: (Boolean) -> Unit = {},
    onScanWebsiteAds: (String?) -> Unit = {},
    onTestWebsiteAds: (String?) -> Unit = {},
    onSelectAdTestViewport: (AdTestViewport) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var editingStep by remember { mutableStateOf<AutomationStep?>(null) }
    var showAddStepDialog by remember { mutableStateOf(false) }
    var showSaveAsDialog by remember { mutableStateOf(false) }
    var showNewProfileDialog by remember { mutableStateOf(false) }
    var previewScreenshotPath by remember { mutableStateOf<String?>(null) }

    val profile = state.activeAutomationProfile
    val eng = state.automationEngineStatus
    val isRunning = eng.runState == EngineRunState.RUNNING || eng.runState == EngineRunState.COOLDOWN
    val isPaused = eng.runState == EngineRunState.PAUSED
    val isActive = isRunning || isPaused

    val webContainer = remember { FrameLayout(context) }
    DisposableEffect(webContainer) {
        onAttachWebViewHost(webContainer)
        onDispose {
            onDetachWebViewHost(webContainer)
        }
    }

    state.pendingClickConfirmation?.let { pending ->
        ClickConfirmationDialog(
            pending = pending,
            onConfirm = { onResolveClickConfirmation(true) },
            onCancel = { onResolveClickConfirmation(false) }
        )
    }

    if (showAddStepDialog || editingStep != null) {
        ActionEditorDialog(
            initialStep = editingStep,
            defaultUrl = profile.targetUrl,
            inspectedElement = state.inspectedElement,
            onOpenInspector = {
                selectedTab = 0
                onToggleInspector(true)
            },
            onDismiss = {
                showAddStepDialog = false
                editingStep = null
            },
            onSave = { step ->
                if (editingStep == null) onAddStep(step) else onUpdateStep(step)
                showAddStepDialog = false
                editingStep = null
            }
        )
    }

    if (showSaveAsDialog) {
        ProfileNameDialog(
            title = "Save Profile As",
            initialName = "${profile.name} Custom",
            initialCategory = profile.category,
            onDismiss = { showSaveAsDialog = false },
            onConfirm = { name, cat ->
                onUpdateProfileSettings(name, cat, null, null, null, null, null, null, null)
                onSaveProfile(name, true)
                showSaveAsDialog = false
            }
        )
    }

    if (showNewProfileDialog) {
        ProfileNameDialog(
            title = "Create QA Profile",
            initialName = "My QA Flow",
            initialCategory = ProfileCategory.CUSTOM,
            onDismiss = { showNewProfileDialog = false },
            onConfirm = { name, cat ->
                onCreateBlankProfile(name, cat)
                showNewProfileDialog = false
                selectedTab = 1
            }
        )
    }

    previewScreenshotPath?.let { path ->
        ScreenshotPreviewDialog(path = path, onDismiss = { previewScreenshotPath = null })
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 110.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top Header & Sub-Tab Selector
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), tintColor = CyanPrimary) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "QA Automation Studio",
                                    style = MaterialTheme.typography.headlineSmall
                                )
                                Text(
                                    text = "Profile: ${profile.name} · ${profile.steps.size} steps · ${profile.assignedDeviceName?.let { "$it (${profile.assignedManufacturer})" } ?: "No Cloud Device"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            EngineStatePill(eng.runState)
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StudioSubTab.entries.forEachIndexed { idx, tab ->
                                FilterChip(
                                    selected = selectedTab == idx,
                                    onClick = { selectedTab = idx },
                                    label = { Text(tab.label) },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("studio_tab_${tab.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }

            when (StudioSubTab.entries[selectedTab]) {
                StudioSubTab.RUNNER -> {
                    if (state.multiTabQueueStatus.slots.isNotEmpty()) {
                        item {
                            MultiTabQueueCard(
                                queueStatus = state.multiTabQueueStatus,
                                availableProfiles = state.automationProfiles,
                                activeProfileName = profile.name,
                                activeStepsCount = profile.steps.size,
                                loopContinuously = state.multiTabQueueLoop,
                                autoRotateProxyPerTab = state.autoRotateProxyPerTab,
                                onSaveActiveToQueue = onSaveActiveToMultiTabQueue,
                                onAddProfileToQueue = onAddProfileToMultiTabQueue,
                                onRemoveSlot = onRemoveSlotFromMultiTabQueue,
                                onMoveSlot = onMoveMultiTabQueueSlot,
                                onLoadSlotIntoBuilder = { pid ->
                                    onLoadQueueSlotIntoBuilder(pid)
                                    selectedTab = 1
                                },
                                onToggleLoop = onToggleMultiTabQueueLoop,
                                onStartQueue = onStartMultiTabQueue,
                                onPauseQueue = onPauseMultiTabQueue,
                                onResumeQueue = onResumeMultiTabQueue,
                                onStopQueue = onStopMultiTabQueue,
                                showAddControls = false
                            )
                        }
                    }

                    // Assigned Real Cloud Device Runner Card
                    item {
                        val wf = state.cloudWorkflowStatus
                        val wfRunning = wf.state == "RUNNING"
                        val wfPaused = wf.state == "PAUSED"
                        val wfActive = wfRunning || wfPaused
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            tintColor = if (wfRunning) EmeraldSuccess else CyanPrimary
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
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = EmeraldSuccess, modifier = Modifier.size(18.dp))
                                        Text("Assigned Cloud Device Runner", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    }
                                    Surface(shape = RoundedCornerShape(999.dp), color = CyanContainer) {
                                        Text(
                                            text = if (wfActive) wf.state else profile.deviceAssignmentStatus,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = CyanOnContainer,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Text(
                                    text = profile.assignedDeviceName?.let {
                                        "$it · ${profile.assignedManufacturer ?: "Android"} (OS ${profile.assignedDeviceOs ?: "?"}) · ${profile.assignedProvider}"
                                    } ?: "No real cloud device assigned yet. Tap Auto-Assign to pick next unused manufacturer.",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (wfActive || wf.completedSessions > 0 || wf.recoveryCount > 0) {
                                    Text(
                                        text = "Cloud #${wf.currentSessionNumber} · Step ${wf.currentStepIndex}/${wf.totalSteps} (${wf.currentAction}) · Done:${wf.completedSessions} · Failover:${wf.recoveryCount}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                state.deviceAssignmentMessage?.let { msg ->
                                    Text(text = msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!wfActive) {
                                        Button(
                                            onClick = onStartCloudWorkflow,
                                            modifier = Modifier.weight(1f).height(48.dp).testTag("cloud_wf_start_button"),
                                            shape = RoundedCornerShape(12.dp)
                                        ) {
                                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Run Cloud")
                                        }
                                    } else if (wfPaused) {
                                        Button(
                                            onClick = { onControlCloudWorkflow("resume") },
                                            modifier = Modifier.weight(1f).height(48.dp).testTag("cloud_wf_resume_button"),
                                            shape = RoundedCornerShape(12.dp)
                                        ) {
                                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Resume Cloud")
                                        }
                                    } else {
                                        FilledTonalButton(
                                            onClick = { onControlCloudWorkflow("pause") },
                                            modifier = Modifier.weight(1f).height(48.dp).testTag("cloud_wf_pause_button"),
                                            shape = RoundedCornerShape(12.dp)
                                        ) {
                                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Pause Cloud")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { onControlCloudWorkflow("stop") },
                                        enabled = wfActive,
                                        modifier = Modifier.height(48.dp).testTag("cloud_wf_stop_button"),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Icon(Icons.Rounded.Stop, contentDescription = "Stop cloud", modifier = Modifier.size(16.dp))
                                    }
                                    OutlinedButton(
                                        onClick = { onAutoAssignCloudDevice(true) },
                                        enabled = !wfActive && !state.isSyncingCloudDevices,
                                        modifier = Modifier.height(48.dp).testTag("cloud_reassign_button"),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Icon(Icons.Rounded.SwapHoriz, contentDescription = "Assign next OEM device", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                    // Control Panel: START, PAUSE, RESUME, STOP, RESTART + Live Telemetry
                    item {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            tintColor = if (isRunning) EmeraldSuccess else if (isPaused) AmberWarning else VioletInfo
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text("Sequential Engine Controls", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (!isActive) {
                                        Button(
                                            onClick = onStart,
                                            modifier = Modifier.weight(1f).height(48.dp).testTag("engine_start_button"),
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("START")
                                        }
                                    } else if (isPaused) {
                                        Button(
                                            onClick = onResume,
                                            modifier = Modifier.weight(1f).height(48.dp).testTag("engine_resume_button"),
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("RESUME")
                                        }
                                    } else {
                                        FilledTonalButton(
                                            onClick = onPause,
                                            modifier = Modifier.weight(1f).height(48.dp).testTag("engine_pause_button"),
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("PAUSE")
                                        }
                                    }

                                    Button(
                                        onClick = onStop,
                                        enabled = isActive,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = RoseContainer,
                                            contentColor = RoseOnContainer
                                        ),
                                        modifier = Modifier.height(48.dp).testTag("engine_stop_button"),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("STOP")
                                    }

                                    OutlinedButton(
                                        onClick = onRestart,
                                        modifier = Modifier.height(48.dp).testTag("engine_restart_button"),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Rounded.RestartAlt, contentDescription = "Restart automation", modifier = Modifier.size(18.dp))
                                    }
                                }

                                AutoAdTestStrip(
                                    state = state,
                                    activePageUrl = profile.targetUrl.ifBlank { state.targetUrl },
                                    tagPrefix = "studio",
                                    onToggleAutoAdTest = onToggleAutoAdTest,
                                    onTestAdsNow = onTestWebsiteAds,
                                    onScanAdsNow = onScanWebsiteAds,
                                    onSelectViewport = onSelectAdTestViewport
                                )

                                // Live Status & Telemetry Matrix
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        TelemetryLine("Session", "#${eng.currentSessionNumber} / ${eng.targetSessionsLabel} · WebView: ${if (eng.isWebViewSessionOpen) "1 OPEN" else "CLOSED"}")
                                        TelemetryLine("Action", "${eng.currentStepIndex}/${eng.totalSteps} · ${eng.currentActionLabel}")
                                        TelemetryLine("URL", eng.currentUrl.ifBlank { profile.targetUrl })
                                        TelemetryLine("Duration", "${eng.sessionDurationSeconds}s / ${eng.maxSessionDurationSeconds}s" + if (eng.cooldownRemainingSeconds > 0) " · Cooldown ${eng.cooldownRemainingSeconds}s" else "")
                                        TelemetryLine("Totals", "Completed: ${eng.completedSessions} · Failed: ${eng.failedSessions}")
                                        eng.lastError?.let { err ->
                                            Text(
                                                text = "Error: $err",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = RoseError
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Single Live WebView Session & Element Inspector
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), tintColor = CyanPrimary) {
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
                                            text = "Single WebView Viewport",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = if (state.isInspectorEnabled) {
                                                "Element Selector ON · Tap any element in preview"
                                            } else {
                                                "Strict 1-session-at-a-time sequential browser"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (state.isInspectorEnabled) CyanPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Pick Element", style = MaterialTheme.typography.labelSmall)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Switch(
                                            checked = state.isInspectorEnabled,
                                            onCheckedChange = onToggleInspector,
                                            modifier = Modifier.testTag("studio_inspector_switch")
                                        )
                                    }
                                }

                                if (state.isInspectorEnabled && !isActive) {
                                    Button(
                                        onClick = { onLoadInspectorUrl(profile.targetUrl) },
                                        modifier = Modifier.fillMaxWidth().height(48.dp),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Rounded.FindInPage, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Load ${profile.targetUrl.take(28)} in Inspector")
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(290.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (!eng.isWebViewSessionOpen && !state.isInspectorEnabled) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.padding(16.dp)
                                        ) {
                                            Text(
                                                text = if (eng.cooldownRemainingSeconds > 0) {
                                                    "Cooldown: ${eng.cooldownRemainingSeconds}s before next session"
                                                } else {
                                                    "No WebView Session Open"
                                                },
                                                style = MaterialTheme.typography.titleSmall,
                                                color = CyanPrimary
                                            )
                                            Text(
                                                text = "Press START to open a single sequential session or enable Pick Element to inspect selectors.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    } else {
                                        AndroidView(
                                            factory = { webContainer },
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .testTag("studio_single_webview")
                                        )
                                    }
                                }

                                eng.latestScreenshotPath?.let { shot ->
                                    OutlinedButton(
                                        onClick = { previewScreenshotPath = shot },
                                        modifier = Modifier.fillMaxWidth().height(48.dp),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("View Latest Screenshot")
                                    }
                                }
                            }
                        }
                    }

                    state.inspectedElement?.let { inspected ->
                        item {
                            ElementInspectorCard(
                                info = inspected,
                                onSaveStep = { type, selType, confirm ->
                                    onSaveInspectedStep(type, selType, confirm)
                                }
                            )
                        }
                    }

                    // Live Execution Logs Ticker
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), tintColor = VioletInfo) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Rounded.Terminal, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(18.dp))
                                        Text("Live Execution Logs", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    }
                                    TextButton(onClick = onOpenAllLogs, modifier = Modifier.height(48.dp)) {
                                        Text("Open All Logs")
                                    }
                                }
                                if (state.logs.isEmpty()) {
                                    Text("No logs yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    state.logs.take(10).forEach { log ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            SeverityBadge(log.severity)
                                            Text(
                                                text = "[${log.timestamp}] ${log.message}",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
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
                }

                StudioSubTab.BUILDER -> {
                    // 1. Interactive Live Action Recorder (Open URL -> Auto-Record Scroll & Tap Steps)
                    item {
                        BuilderLiveRecorderCard(
                            urlText = state.builderRecorderUrl,
                            isRecording = state.isBuilderRecording,
                            isWebLoaded = state.isBuilderWebLoaded,
                            stepsCount = profile.steps.size,
                            lastRecordedNote = state.builderLastRecordedNote,
                            blockThirdPartyAds = state.blockThirdPartyAds,
                            stagingOrigin = state.stagingAdServerUrl,
                            loadTrigger = state.builderWebLoadTrigger,
                            backTrigger = state.builderWebBackTrigger,
                            reloadTrigger = state.builderWebReloadTrigger,
                            onUrlChange = onUpdateBuilderUrl,
                            onOpenAndRecord = onOpenAndRecordBuilderUrl,
                            onToggleRecording = onToggleBuilderRecording,
                            onActionRecorded = onBuilderActionRecorded,
                            onRecordBack = onRecordBuilderBack,
                            onInsertWaitStep = onInsertBuilderWait,
                            onClearSteps = onClearBuilderSteps,
                            onBlockedAd = onBlockedAdRequest,
                            onWebViewError = onWebViewProxyError,
                            onReloadPreview = onReloadBuilderWebView,
                            onReplayLoopNow = {
                                selectedTab = 0
                                onStart()
                            }
                        )
                    }

                    // 2. Multi-Tab Saved Automations Queue (#1, #2, #3, #4 -> separate tabs)
                    item {
                        MultiTabQueueCard(
                            queueStatus = state.multiTabQueueStatus,
                            availableProfiles = state.automationProfiles,
                            activeProfileName = profile.name,
                            activeStepsCount = profile.steps.size,
                            loopContinuously = state.multiTabQueueLoop,
                            autoRotateProxyPerTab = state.autoRotateProxyPerTab,
                            onSaveActiveToQueue = onSaveActiveToMultiTabQueue,
                            onAddProfileToQueue = onAddProfileToMultiTabQueue,
                            onRemoveSlot = onRemoveSlotFromMultiTabQueue,
                            onMoveSlot = onMoveMultiTabQueueSlot,
                            onLoadSlotIntoBuilder = onLoadQueueSlotIntoBuilder,
                            onToggleLoop = onToggleMultiTabQueueLoop,
                            onStartQueue = {
                                selectedTab = 0
                                onStartMultiTabQueue()
                            },
                            onPauseQueue = onPauseMultiTabQueue,
                            onResumeQueue = onResumeMultiTabQueue,
                            onStopQueue = onStopMultiTabQueue,
                            showAddControls = true
                        )
                    }

                    // 3. Profile URL, Repeat & Safety Configuration
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), tintColor = VioletInfo) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text("Profile & Repeat Settings", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

                                OutlinedTextField(
                                    value = profile.name,
                                    onValueChange = { onUpdateProfileSettings(it, null, null, null, null, null, null, null, null) },
                                    label = { Text("Profile Name") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                OutlinedTextField(
                                    value = profile.targetUrl,
                                    onValueChange = { onUpdateProfileSettings(null, null, it, null, null, null, null, null, null) },
                                    label = { Text("Authorized Website URL") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                                )

                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    RepeatMode.entries.forEach { rm ->
                                        FilterChip(
                                            selected = profile.repeatMode == rm,
                                            onClick = { onUpdateProfileSettings(null, null, null, rm, null, null, null, null, null) },
                                            label = { Text(rm.label) },
                                            modifier = Modifier.height(48.dp)
                                        )
                                    }
                                }

                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (profile.repeatMode == RepeatMode.COUNT) {
                                        OutlinedTextField(
                                            value = profile.repeatCount.toString(),
                                            onValueChange = { v ->
                                                onUpdateProfileSettings(null, null, null, null, v.filter { it.isDigit() }.toIntOrNull() ?: 1, null, null, null, null)
                                            },
                                            label = { Text("Sessions") },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    OutlinedTextField(
                                        value = profile.cooldownSeconds.toString(),
                                        onValueChange = { v ->
                                            onUpdateProfileSettings(null, null, null, null, null, v.filter { it.isDigit() }.toIntOrNull() ?: 0, null, null, null)
                                        },
                                        label = { Text("Cooldown (s)") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = profile.maxSessionDurationSeconds.toString(),
                                        onValueChange = { v ->
                                            onUpdateProfileSettings(null, null, null, null, null, null, v.filter { it.isDigit() }.toIntOrNull() ?: 60, null, null)
                                        },
                                        label = { Text("Max Dur (s)") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = profile.retryAttempts.toString(),
                                        onValueChange = { v ->
                                            onUpdateProfileSettings(null, null, null, null, null, null, null, v.filter { it.isDigit() }.toIntOrNull() ?: 0, null)
                                        },
                                        label = { Text("Retries") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Capture post-session screenshot", style = MaterialTheme.typography.bodySmall)
                                    Switch(
                                        checked = profile.captureScreenshot,
                                        onCheckedChange = { onUpdateProfileSettings(null, null, null, null, null, null, null, null, it) }
                                    )
                                }

                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { onSaveProfile(profile.name, false) },
                                        modifier = Modifier.weight(1f).height(48.dp).testTag("save_profile_button"),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Save Profile")
                                    }
                                    OutlinedButton(
                                        onClick = { showSaveAsDialog = true },
                                        modifier = Modifier.weight(1f).height(48.dp).testTag("save_as_profile_button"),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Rounded.SaveAs, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Save As")
                                    }
                                }
                            }
                        }
                    }

                    // Sequence Header + Add Action Button
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Visual Action Sequence (${profile.steps.size})", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Long-press drag handle or use arrows to reorder",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(
                                onClick = { showAddStepDialog = true },
                                modifier = Modifier.height(48.dp).testTag("add_action_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Add Action")
                            }
                        }
                    }

                    if (profile.steps.isEmpty()) {
                        item {
                            GlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(24.dp).fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Rounded.PlaylistAdd, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(32.dp))
                                    Text("No steps in sequence", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Tap Add Action to configure Open Page, Wait, Scroll, Click, Element Wait, or Screenshot.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    } else {
                        itemsIndexed(profile.steps, key = { _, s -> s.id }) { idx, step ->
                            AutomationStepCard(
                                index = idx,
                                totalCount = profile.steps.size,
                                step = step,
                                isActiveRunningStep = isActive && eng.currentStepIndex == idx + 1,
                                onMoveStep = onMoveStep,
                                onEdit = { editingStep = step },
                                onDuplicate = { onDuplicateStep(step.id) },
                                onDelete = { onDeleteStep(step.id) }
                            )
                        }
                    }
                }

                StudioSubTab.PROFILES -> {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Saved QA Profiles (${state.automationProfiles.size})", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Built-in templates & locally persisted custom suites",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(
                                onClick = { showNewProfileDialog = true },
                                modifier = Modifier.height(48.dp).testTag("new_profile_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("New")
                            }
                        }
                    }

                    items(state.automationProfiles, key = { it.id }) { itemProfile ->
                        val isSelected = itemProfile.id == profile.id
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            tintColor = if (isSelected) CyanPrimary else Color.Transparent
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(itemProfile.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (itemProfile.isBuiltIn) CyanContainer else EmeraldContainer
                                        ) {
                                            Text(
                                                text = if (itemProfile.isBuiltIn) itemProfile.category.label else "CUSTOM",
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (itemProfile.isBuiltIn) CyanOnContainer else EmeraldOnContainer
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${itemProfile.steps.size} steps · ${itemProfile.repeatMode.label} · ${itemProfile.targetUrl}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = itemProfile.assignedDeviceName?.let {
                                            "Device: $it (${itemProfile.assignedManufacturer ?: "Android"}) · ${itemProfile.assignedProvider}"
                                        } ?: "Device: Unassigned (${itemProfile.assignedProvider})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (itemProfile.assignedDeviceName != null) EmeraldSuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    FilledTonalButton(
                                        onClick = {
                                            onLoadProfile(itemProfile)
                                            selectedTab = 1
                                        },
                                        modifier = Modifier.height(48.dp)
                                    ) {
                                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(if (isSelected) "Active" else "Load")
                                    }
                                    if (!itemProfile.isBuiltIn) {
                                        IconButton(onClick = { onDeleteCustomProfile(itemProfile.id) }) {
                                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete profile", tint = RoseError)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                StudioSubTab.DEVICES -> {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), tintColor = EmeraldSuccess) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Automatic Device Assignment Engine", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        Text(
                                            text = "Real LambdaTest Android inventory · Diverse OEM rotation · Zero fake devices",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (state.ltStatus.configured) EmeraldContainer else CyanContainer
                                    ) {
                                        Text(
                                            text = if (state.ltStatus.configured) "LT READY" else if (state.isBackendLive) "LT ENV" else "OFFLINE",
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (state.ltStatus.configured) EmeraldOnContainer else CyanOnContainer,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TelemetryLine("Profile", profile.name)
                                        TelemetryLine(
                                            "Device",
                                            profile.assignedDeviceName?.let {
                                                "$it (Android ${profile.assignedDeviceOs ?: "?"})"
                                            } ?: "Not assigned"
                                        )
                                        TelemetryLine("OEM", profile.assignedManufacturer ?: "-")
                                        TelemetryLine("Provider", profile.assignedProvider)
                                        TelemetryLine("Status", profile.deviceAssignmentStatus)
                                    }
                                }

                                Text("Cloud Device Provider Integration", style = MaterialTheme.typography.labelMedium, color = CyanPrimary)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    CloudProviderType.entries.forEach { cp ->
                                        FilterChip(
                                            selected = state.selectedCloudProvider == cp,
                                            onClick = { onSelectCloudProvider(cp) },
                                            label = { Text(cp.displayName) },
                                            modifier = Modifier
                                                .height(48.dp)
                                                .testTag("cloud_provider_${cp.id}")
                                        )
                                    }
                                }
                                Text(
                                    text = "Required backend secrets (${state.selectedCloudProvider.displayName}): ${state.selectedCloudProvider.requiredCredentials}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                state.deviceAssignmentMessage?.let { msg ->
                                    Text(msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }

                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = onSyncCloudDevices,
                                        enabled = !state.isSyncingCloudDevices,
                                        modifier = Modifier.weight(1f).height(48.dp).testTag("sync_cloud_devices_button"),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(if (state.isSyncingCloudDevices) "Syncing..." else "Sync Devices")
                                    }
                                    FilledTonalButton(
                                        onClick = { onAutoAssignCloudDevice(true) },
                                        enabled = !state.isSyncingCloudDevices,
                                        modifier = Modifier.weight(1f).height(48.dp).testTag("auto_assign_next_oem_button"),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Next OEM")
                                    }
                                    OutlinedButton(
                                        onClick = onReleaseCloudDevice,
                                        enabled = profile.assignedDeviceName != null,
                                        modifier = Modifier.height(48.dp).testTag("release_device_lock_button"),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Text("Release")
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            text = "Unified Real Cloud Inventory (${state.cloudDevices.size})",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    if (state.cloudDevices.isEmpty()) {
                        item {
                            GlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(20.dp).fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("No real LambdaTest devices synced yet", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Connect your TabPulse FastAPI backend with LT_USERNAME and LT_ACCESS_KEY configured, then tap Sync Devices to load real available cloud Android models.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    } else {
                        items(state.cloudDevices, key = { it.deviceName }) { dev ->
                            val badgeColor = when {
                                dev.isBusy -> AmberWarning
                                dev.isAvailable -> EmeraldSuccess
                                else -> RoseError
                            }
                            val badgeLabel = when {
                                dev.isBusy -> "BUSY"
                                dev.isAvailable -> "FREE"
                                else -> "OFFLINE"
                            }
                            GlassCard(modifier = Modifier.fillMaxWidth(), tintColor = badgeColor) {
                                Row(
                                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(dev.deviceName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                            Surface(shape = RoundedCornerShape(6.dp), color = CyanContainer) {
                                                Text(
                                                    text = dev.manufacturer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = CyanOnContainer
                                                )
                                            }
                                        }
                                        Text(
                                            text = "Android ${dev.platformVersion} · ${dev.provider} · Uses:${dev.usageCount} (Cycle ${dev.cycleRound})" +
                                                (dev.assignedAutomationName?.let { " · Lock: $it" } ?: ""),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Surface(shape = RoundedCornerShape(999.dp), color = badgeColor.copy(alpha = 0.2f)) {
                                        Text(
                                            text = badgeLabel,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = badgeColor,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            text = "Device Assignment History (${state.deviceAssignments.size})",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    if (state.deviceAssignments.isEmpty()) {
                        item {
                            Text(
                                "Assignment history will appear here when automations claim and complete real cloud devices.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        items(state.deviceAssignments, key = { it.id }) { itemHist ->
                            val stColor = when (itemHist.status) {
                                "RUNNING", "ASSIGNED", "COMPLETED" -> EmeraldSuccess
                                "PAUSED" -> AmberWarning
                                "DISCONNECTED", "FAILED" -> RoseError
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            GlassCard(modifier = Modifier.fillMaxWidth(), tintColor = stColor) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(
                                            text = "${itemHist.automationName} -> ${itemHist.deviceName}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = itemHist.status,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = stColor,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Text(
                                        text = "${itemHist.manufacturer} · Android ${itemHist.osVersion} · ${itemHist.provider} · Cycle #${itemHist.cycleNumber}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (itemHist.notes.isNotBlank()) {
                                        Text(
                                            text = itemHist.notes,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                StudioSubTab.HISTORY -> {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Session Run History (${state.automationRuns.size})", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Single-session execution outcomes & captured screenshots",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (state.automationRuns.isNotEmpty()) {
                                IconButton(onClick = onClearHistory) {
                                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear history", tint = RoseError)
                                }
                            }
                        }
                    }

                    if (state.automationRuns.isEmpty()) {
                        item {
                            GlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(24.dp).fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Rounded.History, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(32.dp))
                                    Text("No completed sessions yet", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Run a sequential QA automation session from the Runner tab to record history.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    } else {
                        items(state.automationRuns, key = { it.id }) { run ->
                            val statusColor = when (run.status) {
                                "COMPLETED" -> EmeraldSuccess
                                "STOPPED" -> AmberWarning
                                else -> RoseError
                            }
                            val timeStr = remember(run.finishedAtMs) {
                                SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(run.finishedAtMs))
                            }
                            GlassCard(modifier = Modifier.fillMaxWidth(), tintColor = statusColor) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "#${run.sessionNumber} · ${run.profileName}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = statusColor.copy(alpha = 0.2f)
                                        ) {
                                            Text(
                                                text = run.status,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = statusColor,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${run.stepsExecuted}/${run.totalSteps} steps · ${String.format("%.1f", run.durationSeconds)}s · $timeStr · ${run.targetUrl}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    run.errorMessage?.let { err ->
                                        Text(text = err, style = MaterialTheme.typography.labelSmall, color = RoseError)
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        run.screenshotPath?.let { path ->
                                            OutlinedButton(
                                                onClick = { previewScreenshotPath = path },
                                                modifier = Modifier.height(48.dp),
                                                shape = RoundedCornerShape(12.dp)
                                            ) {
                                                Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("Screenshot", style = MaterialTheme.typography.labelSmall)
                                            }
                                        } ?: Spacer(modifier = Modifier.width(1.dp))

                                        IconButton(onClick = { onDeleteRun(run.id) }) {
                                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete run record", tint = RoseError)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineStatePill(state: EngineRunState) {
    val color = when (state) {
        EngineRunState.RUNNING -> EmeraldSuccess
        EngineRunState.COOLDOWN, EngineRunState.PAUSED -> AmberWarning
        EngineRunState.COMPLETED -> CyanPrimary
        EngineRunState.ERROR -> RoseError
        EngineRunState.IDLE, EngineRunState.STOPPING -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.2f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(color))
            Text(
                text = state.label,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun TelemetryLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(68.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ProfileNameDialog(
    title: String,
    initialName: String,
    initialCategory: ProfileCategory,
    onDismiss: () -> Unit,
    onConfirm: (String, ProfileCategory) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var category by remember { mutableStateOf(initialCategory) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Profile Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ProfileCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat.label) },
                            modifier = Modifier.height(48.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.trim().ifBlank { initialName }, category) },
                modifier = Modifier.height(48.dp)
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("Cancel")
            }
        }
    )
}
