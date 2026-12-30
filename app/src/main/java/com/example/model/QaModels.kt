package com.example.model

import androidx.compose.runtime.Immutable
import com.example.data.CloudProviderHealth
import com.example.data.CloudProviderType
import com.example.vpn.VpnBridgeStatus
import com.example.vpn.VpnState
import java.util.UUID

enum class SessionState(val label: String) {
    IDLE("IDLE"),
    RUNNING("RUNNING"),
    PAUSED("PAUSED"),
    STOPPING("STOPPING"),
    ERROR("ERROR")
}

enum class TabLifecycleState(val label: String) {
    OPENING("OPENING"),
    LOADING("LOADING"),
    DWELLING("DWELLING"),
    CLOSING("CLOSING"),
    CLOSED("CLOSED"),
    FAILED("FAILED")
}

enum class ProxyProtocol(val scheme: String, val label: String) {
    HTTP("http", "HTTP"),
    HTTPS("https", "HTTPS"),
    SOCKS5("socks5", "SOCKS5")
}

enum class ProxyStatus(val label: String) {
    UNTESTED("UNTESTED"),
    CHECKING("CHECKING"),
    WORKING("WORKING"),
    FAILED("FAILED")
}

enum class LogSeverity(val label: String) {
    INFO("INFO"),
    CYCLE("CYCLE"),
    PROXY("PROXY"),
    BLOCKED("BLOCKED"),
    WARNING("WARN"),
    ERROR("ERROR")
}

enum class DeviceProfile(
    val id: String,
    val label: String,
    val viewport: String,
    val playwrightDevice: String,
    val userAgentTag: String
) {
    ANDROID_PHONE("android", "Android", "412x915", "Pixel 7", "TabPulseQA-Android/1.0"),
    IOS_PHONE("ios", "iOS", "390x844", "iPhone 14", "TabPulseQA-iOS/1.0"),
    TABLET("tablet", "Tablet", "768x1024", "iPad (gen 7)", "TabPulseQA-Tablet/1.0"),
    DESKTOP("desktop", "Desktop", "1440x900", "Desktop Chrome", "TabPulseQA-Desktop/1.0")
}

data class BotEvalSummary(
    val totalSamples: Int = 0,
    val truePositives: Int = 0,
    val trueNegatives: Int = 0,
    val falsePositives: Int = 0,
    val falseNegatives: Int = 0
) {
    val accuracyPct: Double
        get() = if (totalSamples == 0) 0.0 else ((truePositives + trueNegatives).toDouble() / totalSamples) * 100.0

    val precisionPct: Double
        get() = if (truePositives + falsePositives == 0) 0.0 else (truePositives.toDouble() / (truePositives + falsePositives)) * 100.0

    val recallPct: Double
        get() = if (truePositives + falseNegatives == 0) 0.0 else (truePositives.toDouble() / (truePositives + falseNegatives)) * 100.0
}

data class LedgerEventUi(
    val id: String,
    val ledger: String,
    val eventType: String,
    val creativeId: String,
    val deviceProfile: String,
    val stagingOrigin: String,
    val expected: Boolean,
    val received: Boolean,
    val billable: Boolean,
    val groundTruth: String?,
    val predictedLabel: String?,
    val notes: String,
    val timestampMs: Long
)

enum class AppDestination(val route: String, val label: String) {
    DASHBOARD("dashboard", "Console"),
    AUTOMATION("automation", "Studio"),
    BROWSER("browser", "Browser"),
    AGENT("agent", "Agent"),
    VPN("vpn", "VPN Manager"),
    PROXIES("proxies", "Proxies"),
    LAB("lab", "Lab"),
    LOGS("logs", "Logs"),
    SETUP("setup", "Setup")
}

enum class ProxySortOption(val label: String) {
    STATUS("Status"),
    FASTEST("Fastest"),
    SUCCESS_RATE("Success %"),
    COUNTRY("Country"),
    PROTOCOL("Protocol"),
    RECENT("Recent")
}

enum class ProxySelectionStrategy(val label: String, val subtitle: String) {
    BEST_QUALITY("Best Quality", "Highest success rate, then lowest latency"),
    LOWEST_LATENCY("Fastest", "Lowest measured latency first"),
    ROUND_ROBIN("Rotate / Cycle", "Cycles evenly across working QA proxies")
}

data class LtStatusUi(
    val state: String = "IDLE",
    val configured: Boolean = false,
    val region: String = "us",
    val currentDevice: String? = null,
    val cycleCount: Int = 0,
    val maxCycles: Int = 3,
    val sessionsUsed: Int = 0,
    val sessionLimit: Int = 5,
    val remainingSeconds: Int = 0,
    val eligibleDeviceCount: Int = 0,
    val quotaRunning: Int? = null,
    val quotaMax: Int? = null,
    val lastError: String? = null
)

data class LtReportUi(
    val id: String,
    val websiteUrl: String,
    val deviceModel: String,
    val osVersion: String,
    val browserVersion: String,
    val adPlacementsDetected: Int,
    val lazyAdsDetected: Int,
    val testAdLoads: Int,
    val testImpressionEvents: Int,
    val adLoadingFailures: Int,
    val adRefreshVerified: Boolean,
    val pageSectionsInspected: Int,
    val jsErrors: Int,
    val sessionDurationSeconds: Double,
    val status: String,
    val createdAt: String
)

data class AgentStatusUi(
    val enabled: Boolean = true,
    val state: String = "IDLE",
    val paused: Boolean = false,
    val configured: Boolean = false,
    val browserStatus: String = "IDLE",
    val currentDevice: String? = null,
    val currentProxy: String? = null,
    val completedLoops: Int = 0,
    val targetLoops: Int = 0,
    val sessionsUsed: Int = 0,
    val maxSessions: Int = 5,
    val remainingBudget: Int = 5,
    val eligibleDeviceCount: Int = 0,
    val healthyProxies: Int = 0,
    val failedProxies: Int = 0,
    val expiredProxies: Int = 0,
    val lastError: String? = null
)

data class AgentSessionUi(
    val id: String,
    val loopIndex: Int,
    val deviceModel: String,
    val osVersion: String,
    val proxyLabel: String,
    val status: String,
    val durationSeconds: Double,
    val sectionsInspected: Int,
    val brokenLinks: Int,
    val adPlacements: Int,
    val jsErrors: Int
)

data class ProxyHealthLogUi(
    val id: String,
    val proxyId: String,
    val endpoint: String,
    val status: ProxyStatus,
    val latencyMs: Long?,
    val errorDetail: String?,
    val checkedAtLabel: String,
    val checkedAtMs: Long
)

data class ProxyEntry(
    val id: String = UUID.randomUUID().toString(),
    val host: String,
    val port: Int,
    val protocol: ProxyProtocol = ProxyProtocol.HTTP,
    val country: String = "UNKNOWN",
    val anonymity: String = "",
    val label: String = "",
    val hasAuth: Boolean = false,
    val source: String = "User List",
    val status: ProxyStatus = ProxyStatus.UNTESTED,
    val latencyMs: Long? = null,
    val avgLatencyMs: Long? = null,
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val lastCheckedAt: String? = null,
    val errorDetail: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastUsedAtMs: Long? = null
) {
    val displayEndpoint: String
        get() = "${protocol.scheme}://$host:$port"

    val totalChecks: Int
        get() = successCount + failureCount

    val successRatePct: Double
        get() = if (totalChecks == 0) 0.0 else (successCount.toDouble() / totalChecks) * 100.0
}

data class QaTabRecord(
    val tabId: Int,
    val url: String,
    val isSafeSandbox: Boolean,
    val lifecycleState: TabLifecycleState,
    val proxyUsed: String?,
    val openedAtMs: Long,
    val closedAtMs: Long? = null,
    val loadDurationMs: Long? = null,
    val blockedRequests: Int = 0,
    val errorMessage: String? = null,
    val title: String = "",
    val vpnCountryCode: String? = null,
    val vpnServerHost: String? = null
)

data class LogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: String,
    val severity: LogSeverity,
    val tag: String,
    val message: String
)

@Immutable
data class AiStepUi(
    val stepIndex: Int,
    val toolName: String,
    val status: String,
    val rationale: String = "",
    val resultSummary: String = "",
    val errorMessage: String? = null
)

@Immutable
data class AiTaskUi(
    val id: String,
    val command: String,
    val normalizedIntent: String = "",
    val plannerMode: String = "rule_fallback",
    val status: String = "PENDING",
    val currentStepIndex: Int = 0,
    val totalSteps: Int = 0,
    val currentTool: String = "",
    val progressPct: Int = 0,
    val plan: List<AiStepUi> = emptyList(),
    val pendingConfirmationTool: String? = null,
    val pendingConfirmationReason: String? = null,
    val summary: String = "",
    val errorMessage: String? = null,
    val recoveryNote: String? = null,
    val createdAt: String = "",
    val clientBrowserActions: List<Map<String, String>> = emptyList()
)

@Immutable
data class AiMemoryUi(
    val id: String,
    val category: String,
    val summary: String,
    val createdAt: String = ""
)

@Immutable
data class AiIntegrationUi(
    val aiProvider: String = "gemini",
    val aiModel: String = "gemini-2.5-flash",
    val aiConfigured: Boolean = false,
    val aiConnected: Boolean = false,
    val aiStatus: String = "UNCHECKED",
    val aiMessage: String = "Not tested yet.",
    val aiLatencyMs: Int? = null,
    val ltConfigured: Boolean = false,
    val ltConnected: Boolean = false,
    val proxyTotal: Int = 0,
    val proxyWorking: Int = 0
)

@Immutable
data class AiBrowserStatusUi(
    val alive: Boolean = false,
    val paused: Boolean = false,
    val currentUrl: String = "",
    val title: String = "",
    val lastScreenshotFile: String? = null,
    val totalActions: Int = 0
)

data class QaUiState(
    val targetUrl: String = "https://example.com",
    val urlError: String? = null,
    val safeTestMode: Boolean = true,
    val blockThirdPartyAds: Boolean = true,
    val autoSelectWorkingProxy: Boolean = true,
    val autoRotateProxyPerTab: Boolean = true,
    val proxySelectionStrategy: ProxySelectionStrategy = ProxySelectionStrategy.BEST_QUALITY,
    val autoProxyProtocolFilter: ProxyProtocol? = null,
    val autoProxyCountryFilter: String? = null,
    val autoFailoverOnError: Boolean = true,
    val autoMatchProxyToVpnCountry: Boolean = true,
    val autoSelectSummary: String = "Auto-selection ready",
    val dwellDurationSeconds: Int = 60,
    val maxCycles: Int = 0, // 0 = continuous until stopped
    val sessionState: SessionState = SessionState.IDLE,
    val remainingSeconds: Int = 60,
    val cycleCount: Int = 0,
    val nextTabSequence: Int = 1,
    val activeTab: QaTabRecord? = null,
    val openTabs: List<QaTabRecord> = emptyList(),
    val selectedOpenTabId: Int? = null,
    val isTabGridVisible: Boolean = false,
    val tabHistory: List<QaTabRecord> = emptyList(),
    val totalBlockedAdRequests: Int = 0,
    val totalErrors: Int = 0,
    val proxies: List<ProxyEntry> = emptyList(),
    val proxyHealthLogs: List<ProxyHealthLogUi> = emptyList(),
    val selectedProxyId: String? = null,
    val isCheckingAllProxies: Boolean = false,
    val isPickingProxy: Boolean = false,
    val proxyFeedUrl: String = "",
    val proxyDbUrl: String = "https://proxydb.net/",
    val isImportingFeed: Boolean = false,
    val feedStatusMessage: String? = null,
    val logs: List<LogEntry> = emptyList(),
    val selectedLogFilter: LogSeverity? = null,
    val logSearchQuery: String = "",
    val darkTheme: Boolean = true,
    val statusBannerMessage: String? = null,
    val webViewReloadToken: Int = 0,
    // Staging Ad QA & Fraud Detection Evaluation Lab
    val selectedDeviceProfile: DeviceProfile = DeviceProfile.ANDROID_PHONE,
    val stagingAdServerUrl: String = "http://127.0.0.1:8000/staging-ads/creative",
    val stagingCreativeId: String = "staging-banner-01",
    val stagingLabMessage: String? = null,
    val testLedgerEvents: List<LedgerEventUi> = emptyList(),
    val productionLedgerEvents: List<LedgerEventUi> = emptyList(),
    val botEvalSummary: BotEvalSummary = BotEvalSummary(),
    // LambdaTest Real Device Automation (remote FastAPI backend only; zero creds on device)
    val ltBackendUrl: String = "http://10.0.2.2:8000",
    val isBackendLive: Boolean = false,
    val backendLiveStatus: String? = null,
    val isPingingBackend: Boolean = false,
    val ltStatus: LtStatusUi = LtStatusUi(),
    val ltStatusMessage: String? = null,
    val ltReports: List<LtReportUi> = emptyList(),
    // Autonomous AI Agent Mode (delegated strictly to FastAPI backend; zero creds or screenshots on device)
    val agentStatus: AgentStatusUi = AgentStatusUi(),
    val agentStatusMessage: String? = null,
    val agentSessions: List<AgentSessionUi> = emptyList(),
    val agentActiveUrl: String = "https://example.com",
    val agentBrowserScrollPct: Int = 0,
    val agentInspectToken: Int = 0,
    val agentAllowStagingTap: Boolean = false,
    val agentLiveActionNote: String = "Live browser view ready",
    val agentCommandHistory: List<String> = emptyList(),
    val isRunningAgentCommand: Boolean = false,
    val agentPendingSelectorClick: String? = null,
    val agentPendingClickToken: Int = 0,
    val agentBackToken: Int = 0,
    val agentForwardToken: Int = 0,
    val agentPendingTypeSelector: String? = null,
    val agentPendingTypeText: String? = null,
    val agentPendingTypeToken: Int = 0,
    // Visual Website QA Automation Builder & Sequential Single-WebView Engine
    val automationProfiles: List<AutomationProfile> = emptyList(),
    val activeAutomationProfile: AutomationProfile = AutomationProfile(
        id = "preset-homepage-qa",
        name = "Homepage QA",
        category = ProfileCategory.HOMEPAGE,
        targetUrl = "local://safe_qa_page.html"
    ),
    val automationEngineStatus: AutomationEngineStatus = AutomationEngineStatus(),
    val automationRuns: List<AutomationRunRecord> = emptyList(),
    val isInspectorEnabled: Boolean = false,
    val inspectedElement: InspectedElementInfo? = null,
    val pendingClickConfirmation: PendingClickConfirmation? = null,
    // Live Interactive Action Recorder & Multi-Tab Ordered Automation Queue
    val isBuilderRecording: Boolean = false,
    val isBuilderWebLoaded: Boolean = false,
    val builderRecorderUrl: String = "local://safe_qa_page.html",
    val builderLastRecordedNote: String? = null,
    val builderWebBackTrigger: Int = 0,
    val builderWebReloadTrigger: Int = 0,
    val builderWebLoadTrigger: Int = 0,
    val multiTabQueueProfileIds: List<String> = emptyList(),
    val multiTabQueueLoop: Boolean = true,
    val multiTabQueueStatus: MultiTabQueueStatusUi = MultiTabQueueStatusUi(),
    // Automatic Real Cloud Device Assignment Engine (LambdaTest Real Cloud)
    val cloudDevices: List<CloudDeviceUi> = emptyList(),
    val deviceAssignments: List<DeviceAssignmentUi> = emptyList(),
    val cloudWorkflowStatus: CloudWorkflowStatusUi = CloudWorkflowStatusUi(),
    val deviceAssignmentMessage: String? = null,
    val isSyncingCloudDevices: Boolean = false,
    val selectedCloudProvider: CloudProviderType = CloudProviderType.LAMBDATEST,
    val cloudProviderHealth: CloudProviderHealth? = null,
    // Central AI Brain Orchestrator (delegated strictly to FastAPI backend; zero AI keys on device)
    val aiBrainModeEnabled: Boolean = true,
    val aiActiveTask: AiTaskUi? = null,
    val aiTasks: List<AiTaskUi> = emptyList(),
    val aiMemories: List<AiMemoryUi> = emptyList(),
    val aiIntegrations: AiIntegrationUi = AiIntegrationUi(),
    val aiBrowserStatus: AiBrowserStatusUi = AiBrowserStatusUi(),
    val aiBrowserActionFeed: List<String> = emptyList(),
    val isTestingAiIntegrations: Boolean = false,
    val aiBrainStatusMessage: String? = null,
    // Advanced VPN Manager + Full Automation Bridge
    val vpnState: VpnState = VpnState(),
    val vpnBridgeStatus: VpnBridgeStatus = VpnBridgeStatus(),
    // Console (Dashboard) Live Website Scroll & Click Selector
    val consoleLiveSelectorExpanded: Boolean = false,
    val consoleScrollDepthPct: Int = 65,
    val consoleScrollDistancePx: Int = 450,
    val consoleClickSelector: String = "",
    val consoleLastRecordedNote: String? = null,
    val consoleLiveReloadTrigger: Int = 0,
    // Agent Live Website Scroll & Click Selector
    val agentLiveSelectorExpanded: Boolean = false,
    val agentConfiguredScrollStops: List<Int> = listOf(0, 30, 65, 95, 40),
    val agentConfiguredScrollPx: Int = 480,
    val agentConfiguredClickSelectors: List<String> = emptyList(),
    val agentRecordedStepsSummary: String? = null,
    // AI-Powered Website Ad Testing Automation System (deployed across all tabs)
    val autoAdTestEnabled: Boolean = false,
    val adTestViewport: AdTestViewport = AdTestViewport.MOBILE,
    val adTestUrl: String = "local://safe_qa_page.html",
    val adTestAuthorizedOwner: Boolean = true,
    val isScanningAds: Boolean = false,
    val isTestingAds: Boolean = false,
    val latestAdTestReport: AdTestReportUi? = null,
    val adTestHistory: List<AdTestReportUi> = emptyList(),
    val adTestStatusMessage: String? = null
) {
    val selectedProxy: ProxyEntry?
        get() = proxies.firstOrNull { it.id == selectedProxyId }

    val workingProxyCount: Int
        get() = proxies.count { it.status == ProxyStatus.WORKING }

    val failedProxyCount: Int
        get() = proxies.count { it.status == ProxyStatus.FAILED }

    val untestedProxyCount: Int
        get() = proxies.count { it.status == ProxyStatus.UNTESTED }

    val availableCountries: List<String>
        get() = proxies.map { it.country.uppercase() }.filter { it.isNotBlank() }.distinct().sorted()

    val testImpressionCount: Int
        get() = testLedgerEvents.count { it.eventType == "TEST_IMPRESSION" && it.received }

    val expectedImpressionCount: Int
        get() = testLedgerEvents.count { it.eventType == "TEST_IMPRESSION" && it.expected }

    val testClickCount: Int
        get() = testLedgerEvents.count { it.eventType == "TEST_CLICK" && it.received }

    val expectedClickCount: Int
        get() = testLedgerEvents.count { it.eventType == "TEST_CLICK" && it.expected }
}

enum class AdTestStatus(val label: String) {
    PENDING("Pending"),
    PASSED("Passed"),
    FAILED("Failed")
}

enum class AdTestViewport(val label: String, val apiValue: String) {
    MOBILE("Mobile", "mobile"),
    DESKTOP("Desktop", "desktop")
}

data class DetectedAdUi(
    val id: String,
    val slotId: String,
    val title: String,
    val imageUrl: String = "",
    val destinationUrl: String = "",
    val clickableSelector: String = "",
    val x: Int = 0,
    val y: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val isVisible: Boolean = true,
    val isClickable: Boolean = true,
    val isSandboxOrMock: Boolean = false,
    val isThirdPartyAdNetwork: Boolean = false,
    val screenshotPath: String? = null,
    val screenshotUrl: String? = null,
    val status: AdTestStatus = AdTestStatus.PENDING,
    val httpStatus: Int? = null,
    val safetyMode: String = "PENDING_SCAN",
    val notes: String = ""
)

data class AdTestReportUi(
    val runId: String,
    val url: String,
    val viewport: AdTestViewport,
    val mode: String = "SCAN",
    val pageTitle: String = "",
    val fullScreenshotPath: String? = null,
    val fullScreenshotUrl: String? = null,
    val totalDetected: Int = 0,
    val passedCount: Int = 0,
    val failedCount: Int = 0,
    val pendingCount: Int = 0,
    val aiSummary: String = "",
    val items: List<DetectedAdUi> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis()
)

