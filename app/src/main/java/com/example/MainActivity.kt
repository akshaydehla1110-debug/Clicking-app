package com.example

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.AppDestination
import com.example.ui.components.LiquidGlassBackdrop
import com.example.ui.components.LiquidGlassBottomBar
import com.example.ui.screens.AgentScreen
import com.example.ui.screens.AutomationStudioScreen
import com.example.ui.screens.BrowserSandboxScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.FraudLabScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.ProxiesScreen
import com.example.ui.screens.SetupDocsScreen
import com.example.ui.screens.VpnManagerScreen
import com.example.ui.theme.TabPulseTheme
import com.example.viewmodel.QaViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: QaViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            TabPulseTheme(darkTheme = state.darkTheme) {
                TabPulseApp(viewModel = viewModel)
            }
        }
    }
}

private fun destinationIcon(dest: AppDestination, selected: Boolean): ImageVector = when (dest) {
    AppDestination.DASHBOARD -> if (selected) Icons.Rounded.Dashboard else Icons.Outlined.Dashboard
    AppDestination.AUTOMATION -> if (selected) Icons.Rounded.Tune else Icons.Outlined.Tune
    AppDestination.BROWSER -> if (selected) Icons.Rounded.Tab else Icons.Outlined.Tab
    AppDestination.AGENT -> if (selected) Icons.Rounded.AutoAwesome else Icons.Outlined.AutoAwesome
    AppDestination.VPN -> if (selected) Icons.Rounded.VpnLock else Icons.Outlined.VpnLock
    AppDestination.PROXIES -> if (selected) Icons.Rounded.Public else Icons.Outlined.Public
    AppDestination.LAB -> if (selected) Icons.Rounded.Science else Icons.Outlined.Science
    AppDestination.LOGS -> if (selected) Icons.Rounded.Article else Icons.Outlined.Article
    AppDestination.SETUP -> if (selected) Icons.Rounded.Settings else Icons.Outlined.Settings
}

private val PRIMARY_NAV_DESTINATIONS = listOf(
    AppDestination.DASHBOARD,
    AppDestination.AUTOMATION,
    AppDestination.BROWSER,
    AppDestination.AGENT,
    AppDestination.VPN,
    AppDestination.PROXIES
)

@Composable
fun TabPulseApp(viewModel: QaViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var currentDestination by rememberSaveable { mutableStateOf(AppDestination.DASHBOARD) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Foreground VPN works regardless; notification shows if granted */ }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val granted = result.resultCode == Activity.RESULT_OK
        viewModel.onVpnPermissionResult(granted)
        if (granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!notifGranted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(state.vpnState.pendingVpnPermissionRequest) {
        if (state.vpnState.pendingVpnPermissionRequest) {
            viewModel.consumeVpnPermissionPrompt()
            val prepareIntent = runCatching { VpnService.prepare(context) }.getOrNull()
            if (prepareIntent == null) {
                viewModel.onVpnPermissionResult(true)
            } else {
                vpnPermissionLauncher.launch(prepareIntent)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshVpnPermissionState()
            } else if (event == Lifecycle.Event.ON_STOP) {
                viewModel.onAppBackgroundPause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (currentDestination != AppDestination.DASHBOARD) {
        BackHandler {
            currentDestination = AppDestination.DASHBOARD
        }
    }

    LiquidGlassBackdrop(darkTheme = state.darkTheme) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavRail = maxWidth >= 600.dp

            if (useNavRail) {
                Scaffold(
                    containerColor = Color.Transparent,
                    contentWindowInsets = WindowInsets.safeDrawing
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        NavigationRail(
                            containerColor = Color(0x880B1324)
                        ) {
                            AppDestination.entries.forEach { dest ->
                                val selected = currentDestination == dest
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { currentDestination = dest },
                                    icon = {
                                        Icon(
                                            imageVector = destinationIcon(dest, selected),
                                            contentDescription = dest.label
                                        )
                                    },
                                    label = { Text(dest.label) },
                                    modifier = Modifier.testTag("nav_${dest.route}")
                                )
                            }
                        }

                        AppScreenContent(
                            destination = currentDestination,
                            viewModel = viewModel,
                            onNavigate = { currentDestination = it },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            } else {
                // Edge-to-edge content scrolling cleanly beneath the floating Liquid Glass pill bar
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                ) {
                    AppScreenContent(
                        destination = currentDestination,
                        viewModel = viewModel,
                        onNavigate = { currentDestination = it },
                        modifier = Modifier.fillMaxSize()
                    )

                    LiquidGlassBottomBar(
                        destinations = PRIMARY_NAV_DESTINATIONS,
                        currentDestination = currentDestination,
                        iconFor = ::destinationIcon,
                        onSelect = { currentDestination = it },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }
            }
        }
    }
}

@Composable
private fun AppScreenContent(
    destination: AppDestination,
    viewModel: QaViewModel,
    onNavigate: (AppDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    when (destination) {
        AppDestination.DASHBOARD -> DashboardScreen(
            state = state,
            onUrlChange = viewModel::updateTargetUrl,
            onCommitUrl = viewModel::commitTargetUrl,
            onStart = viewModel::startSession,
            onPause = viewModel::pauseSession,
            onStop = viewModel::stopSession,
            onSkipCycle = viewModel::skipCurrentCycle,
            onSetDwellDuration = viewModel::setDwellDuration,
            onSetMaxCycles = viewModel::setMaxCycles,
            onToggleSafeMode = viewModel::setSafeTestMode,
            onToggleAdGuard = viewModel::setBlockThirdPartyAds,
            onOpenSandbox = { onNavigate(AppDestination.BROWSER) },
            onOpenProxies = { onNavigate(AppDestination.PROXIES) },
            onOpenLogs = { onNavigate(AppDestination.LOGS) },
            onOpenSetup = { onNavigate(AppDestination.SETUP) },
            onPickProxyNow = { viewModel.autoSelectBestProxy() },
            onOpenAgent = { onNavigate(AppDestination.AGENT) },
            onOpenStudio = { onNavigate(AppDestination.AUTOMATION) },
            onOpenLab = { onNavigate(AppDestination.LAB) },
            onOpenVpn = { onNavigate(AppDestination.VPN) },
            onAutoAssignDevice = { viewModel.autoAssignNextCloudDeviceForActiveProfile(excludeCurrent = true) },
            onToggleConsoleLiveSelector = viewModel::setConsoleLiveSelectorExpanded,
            onLoadConsoleLiveWebsite = viewModel::loadConsoleLiveWebsite,
            onSetConsoleScrollConfig = viewModel::setConsoleScrollConfig,
            onSetConsoleClickSelector = viewModel::setConsoleClickSelector,
            onConsoleLiveActionRecorded = viewModel::onConsoleLiveActionRecorded,
            onApplyConsoleScrollClickAndRun = viewModel::applyConsoleScrollClickAndRun,
            onBlockedAdRequest = viewModel::onBlockedAdRequest,
            onWebViewProxyError = viewModel::handleWebViewProxyError,
            onToggleAutoAdTest = viewModel::setAutoAdTestEnabled,
            onScanWebsiteAds = viewModel::scanWebsiteAds,
            onTestWebsiteAds = viewModel::testDetectedAds,
            onSelectAdTestViewport = viewModel::setAdTestViewport,
            onAdTestUrlChange = viewModel::updateAdTestUrl,
            onClearAdTestHistory = viewModel::clearAdTestHistory,
            modifier = modifier
        )

        AppDestination.AUTOMATION -> AutomationStudioScreen(
            state = state,
            onAttachWebViewHost = viewModel::attachAutomationWebViewHost,
            onDetachWebViewHost = viewModel::detachAutomationWebViewHost,
            onStart = viewModel::startSequentialAutomation,
            onPause = viewModel::pauseSequentialAutomation,
            onResume = viewModel::resumeSequentialAutomation,
            onStop = viewModel::stopSequentialAutomation,
            onRestart = viewModel::restartSequentialAutomation,
            onResolveClickConfirmation = viewModel::resolveClickConfirmation,
            onToggleInspector = viewModel::setInspectorEnabled,
            onLoadInspectorUrl = viewModel::loadInspectorPreviewUrl,
            onSaveInspectedStep = viewModel::saveInspectedElementAsStep,
            onAddStep = viewModel::addAutomationStep,
            onUpdateStep = viewModel::updateAutomationStep,
            onDeleteStep = viewModel::deleteAutomationStep,
            onDuplicateStep = viewModel::duplicateAutomationStep,
            onMoveStep = viewModel::moveAutomationStep,
            onUpdateProfileSettings = viewModel::updateAutomationProfileSettings,
            onSaveProfile = viewModel::saveCurrentAutomationProfile,
            onLoadProfile = viewModel::loadAutomationProfile,
            onCreateBlankProfile = viewModel::createBlankAutomationProfile,
            onDeleteCustomProfile = viewModel::deleteCustomAutomationProfile,
            onClearHistory = viewModel::clearAutomationRunHistory,
            onDeleteRun = viewModel::deleteAutomationRun,
            onOpenAllLogs = { onNavigate(AppDestination.LOGS) },
            onSyncCloudDevices = { viewModel.syncCloudDeviceInventory(refreshFromProvider = true) },
            onSelectCloudProvider = viewModel::selectCloudDeviceProvider,
            onAutoAssignCloudDevice = viewModel::autoAssignNextCloudDeviceForActiveProfile,
            onReleaseCloudDevice = viewModel::releaseActiveProfileCloudDevice,
            onStartCloudWorkflow = viewModel::startCloudAutomationOnAssignedDevice,
            onControlCloudWorkflow = viewModel::controlCloudAutomation,
            onUpdateBuilderUrl = viewModel::updateBuilderRecorderUrl,
            onOpenAndRecordBuilderUrl = viewModel::openAndRecordBuilderUrl,
            onToggleBuilderRecording = viewModel::setBuilderRecording,
            onBuilderActionRecorded = viewModel::onBuilderRecordedAction,
            onRecordBuilderBack = viewModel::recordBuilderBackStep,
            onInsertBuilderWait = viewModel::insertBuilderWaitStep,
            onReloadBuilderWebView = viewModel::reloadBuilderWebView,
            onClearBuilderSteps = viewModel::clearBuilderSteps,
            onSaveActiveToMultiTabQueue = viewModel::saveActiveProfileAndAddToQueue,
            onAddProfileToMultiTabQueue = viewModel::addProfileToMultiTabQueue,
            onRemoveSlotFromMultiTabQueue = viewModel::removeProfileFromMultiTabQueue,
            onMoveMultiTabQueueSlot = viewModel::moveMultiTabQueueSlot,
            onLoadQueueSlotIntoBuilder = viewModel::loadQueueSlotIntoBuilder,
            onToggleMultiTabQueueLoop = viewModel::setMultiTabQueueLoop,
            onStartMultiTabQueue = viewModel::startMultiTabAutomationQueue,
            onPauseMultiTabQueue = viewModel::pauseMultiTabQueue,
            onResumeMultiTabQueue = viewModel::resumeMultiTabQueue,
            onStopMultiTabQueue = viewModel::stopMultiTabQueue,
            onBlockedAdRequest = viewModel::onBlockedAdRequest,
            onWebViewProxyError = viewModel::handleWebViewProxyError,
            onToggleAutoAdTest = viewModel::setAutoAdTestEnabled,
            onScanWebsiteAds = viewModel::scanWebsiteAds,
            onTestWebsiteAds = viewModel::testDetectedAds,
            onSelectAdTestViewport = viewModel::setAdTestViewport,
            modifier = modifier
        )

        AppDestination.BROWSER -> BrowserSandboxScreen(
            state = state,
            onPageLoaded = viewModel::onWebViewPageLoaded,
            onWebViewError = viewModel::onWebViewError,
            onBlockedAdRequest = viewModel::onBlockedAdRequest,
            onConsoleMessage = viewModel::onWebViewConsoleMessage,
            onNewTab = { viewModel.openNewBrowserTab() },
            onSelectTab = viewModel::selectBrowserTab,
            onCloseTab = viewModel::closeBrowserTab,
            onToggleTabGrid = viewModel::setTabGridVisible,
            onNavigateUrl = viewModel::navigateSelectedTab,
            onPauseMultiTabQueue = viewModel::pauseMultiTabQueue,
            onResumeMultiTabQueue = viewModel::resumeMultiTabQueue,
            onStopMultiTabQueue = viewModel::stopMultiTabQueue,
            onToggleAutoAdTest = viewModel::setAutoAdTestEnabled,
            onTestWebsiteAds = viewModel::testDetectedAds,
            onScanWebsiteAds = viewModel::scanWebsiteAds,
            onSelectAdTestViewport = viewModel::setAdTestViewport,
            modifier = modifier
        )

        AppDestination.AGENT -> AgentScreen(
            state = state,
            onBackendUrlChange = viewModel::updateLtBackendUrl,
            onPingBackend = viewModel::pingLiveBackend,
            onAgentToggle = viewModel::toggleAgentMode,
            onAgentRefresh = viewModel::refreshAgentStatus,
            onAgentStart = viewModel::startAutonomousAgent,
            onAgentTestSingleDevice = viewModel::testAgentSingleDevice,
            onAgentAction = viewModel::sendAgentAction,
            onToggleAdGuard = viewModel::setBlockThirdPartyAds,
            onToggleStagingTap = viewModel::setAgentStagingTapEnabled,
            onStagingAdTap = viewModel::onAgentStagingAdTapped,
            onAgentBrowserNote = viewModel::onAgentBrowserAction,
            onBlockedAdRequest = viewModel::onBlockedAdRequest,
            onPickProxyNow = { viewModel.autoSelectBestProxy() },
            onStartLocalQa = {
                viewModel.startSession()
                onNavigate(AppDestination.BROWSER)
            },
            onOpenBrowser = { onNavigate(AppDestination.BROWSER) },
            onOpenProxies = { onNavigate(AppDestination.PROXIES) },
            onRunCommand = viewModel::executeAgentCommand,
            onClearCommandHistory = viewModel::clearAgentCommandHistory,
            onSelectorClickResult = viewModel::onAgentSelectorClickResult,
            onToggleAiBrainMode = viewModel::setAiBrainModeEnabled,
            onTestAiIntegrations = viewModel::testAiIntegrations,
            onRefreshAiState = viewModel::refreshAiBrainState,
            onConfirmAiTask = viewModel::confirmAiTask,
            onCancelAiTask = viewModel::cancelAiTask,
            onResumeAiTask = viewModel::resumeAiTask,
            onClearAiMemory = viewModel::clearAiMemory,
            onControlAiBrowser = viewModel::controlAiBrowser,
            onToggleAgentLiveSelector = viewModel::setAgentLiveSelectorExpanded,
            onUpdateAgentScrollStops = viewModel::updateAgentScrollStops,
            onAddAgentClickSelector = viewModel::addAgentClickSelector,
            onRemoveAgentClickSelector = viewModel::removeAgentClickSelector,
            onAgentLiveActionRecorded = viewModel::onAgentLiveActionRecorded,
            onTestClickSelector = viewModel::testAgentClickSelector,
            onOpenVpn = { onNavigate(AppDestination.VPN) },
            onAgentWebViewError = viewModel::onAgentWebViewNetworkError,
            onToggleAutoAdTest = viewModel::setAutoAdTestEnabled,
            onScanWebsiteAds = viewModel::scanWebsiteAds,
            onTestWebsiteAds = viewModel::testDetectedAds,
            onSelectAdTestViewport = viewModel::setAdTestViewport,
            onAdTestUrlChange = viewModel::updateAdTestUrl,
            onClearAdTestHistory = viewModel::clearAdTestHistory,
            modifier = modifier
        )

        AppDestination.VPN -> VpnManagerScreen(
            state = state,
            onConnect = viewModel::connectVpn,
            onDisconnect = viewModel::disconnectVpn,
            onReconnect = viewModel::reconnectVpn,
            onVerifyIp = viewModel::verifyVpnPublicIp,
            onDiscoverServers = viewModel::discoverVpnServers,
            onProbeLatencies = viewModel::probeVpnServerLatencies,
            onSelectProfile = viewModel::selectVpnProfile,
            onSelectTierFilter = viewModel::selectVpnTierFilter,
            onSelectCountry = viewModel::selectVpnCountry,
            onSelectServer = viewModel::selectVpnServer,
            onAutoBestServer = viewModel::autoSelectBestVpnServer,
            onSaveProfile = viewModel::saveVpnProfile,
            onImportWireGuard = viewModel::importWireGuardVpnConfig,
            onDeleteProfile = viewModel::deleteVpnProfile,
            onUpdatePolicy = viewModel::updateVpnPolicy,
            onClearHistory = viewModel::clearVpnHistory,
            onQuickConnectCountry = viewModel::quickConnectVpnCountry,
            onToggleAutoMatchProxyToVpn = viewModel::setAutoMatchProxyToVpnCountry,
            modifier = modifier
        )

        AppDestination.LAB -> FraudLabScreen(
            state = state,
            onSelectDevice = viewModel::selectDeviceProfile,
            onStagingUrlChange = viewModel::updateStagingAdServerUrl,
            onCreativeIdChange = viewModel::updateStagingCreativeId,
            onEmitImpression = viewModel::emitStagingTestImpression,
            onEmitClick = viewModel::emitAuthorizedStagingTestClick,
            onRunBotEval = viewModel::runBotDetectionEvaluation,
            onClearTestLedger = viewModel::clearTestLedger,
            onBuildCsvReport = viewModel::buildLabCsvReport,
            onLtBackendUrlChange = viewModel::updateLtBackendUrl,
            onLtTestConnection = viewModel::testLtConnection,
            onLtRefresh = viewModel::refreshLtStatusAndReports,
            onLtStart = viewModel::startLtAdTesting,
            onLtControl = viewModel::sendLtControl,
            onAgentToggle = viewModel::toggleAgentMode,
            onAgentRefresh = viewModel::refreshAgentStatus,
            onAgentStart = viewModel::startAutonomousAgent,
            onAgentTestSingleDevice = viewModel::testAgentSingleDevice,
            onAgentAction = viewModel::sendAgentAction,
            onToggleAdGuard = viewModel::setBlockThirdPartyAds,
            onToggleStagingTap = viewModel::setAgentStagingTapEnabled,
            onToggleAutoAdTest = viewModel::setAutoAdTestEnabled,
            onScanWebsiteAds = viewModel::scanWebsiteAds,
            onTestWebsiteAds = viewModel::testDetectedAds,
            onSelectAdTestViewport = viewModel::setAdTestViewport,
            onAdTestUrlChange = viewModel::updateAdTestUrl,
            onClearAdTestHistory = viewModel::clearAdTestHistory,
            modifier = modifier
        )

        AppDestination.PROXIES -> ProxiesScreen(
            state = state,
            onAddManualProxy = viewModel::addManualProxy,
            onAddBulkProxies = viewModel::addBulkProxies,
            onAddBulkProxiesAndPickBest = viewModel::addBulkProxiesAndPickBest,
            onFeedUrlChange = viewModel::updateProxyFeedUrl,
            onImportFeed = viewModel::importProxiesFromFeedUrl,
            onProxyDbUrlChange = viewModel::updateProxyDbUrl,
            onFetchProxyDb = viewModel::fetchProxyDbPublicPage,
            onImportProxyDbListing = viewModel::importProxyDbListing,
            onImportFileContent = viewModel::importProxyFileContent,
            onCheckProxy = viewModel::checkSingleProxy,
            onCheckAll = viewModel::checkAllProxies,
            onSelectProxy = viewModel::selectProxy,
            onAutoAssignBest = viewModel::autoSelectBestProxy,
            onRemoveProxy = viewModel::removeProxy,
            onClearAll = viewModel::clearAllProxies,
            onClearHealthLogs = viewModel::clearProxyHealthLogs,
            onToggleAutoSelect = viewModel::setAutoSelectWorkingProxy,
            onToggleAutoRotatePerTab = viewModel::setAutoRotateProxyPerTab,
            onSelectStrategy = viewModel::setProxySelectionStrategy,
            onToggleAutoFailover = viewModel::setAutoFailoverOnError,
            onToggleAutoMatchVpn = viewModel::setAutoMatchProxyToVpnCountry,
            modifier = modifier
        )

        AppDestination.LOGS -> LogsScreen(
            state = state,
            onSelectFilter = viewModel::setLogFilter,
            onSearchChange = viewModel::setLogSearchQuery,
            onClearLogs = viewModel::clearLogs,
            onBuildExportReport = viewModel::buildExportLogReport,
            modifier = modifier
        )

        AppDestination.SETUP -> SetupDocsScreen(
            state = state,
            onToggleDarkTheme = viewModel::toggleDarkTheme,
            onToggleSafeMode = viewModel::setSafeTestMode,
            onToggleAdGuard = viewModel::setBlockThirdPartyAds,
            onResetMetrics = viewModel::resetMetrics,
            modifier = modifier
        )
    }
}
