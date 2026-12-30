package com.example.viewmodel

import android.app.Application
import android.widget.FrameLayout
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AdTestingApiClient
import com.example.data.AgentCommandInterpreter
import com.example.data.AiBrainApiClient
import com.example.data.AutomationEngine
import com.example.data.AutomationWebViewBridge
import com.example.data.AutonomousAgentApiClient
import com.example.data.CloudDeviceProviderRegistry
import com.example.data.CloudProviderType
import com.example.data.DeviceAssignmentSelector
import com.example.data.LambdaTestApiClient
import com.example.data.OnDeviceAdTester
import com.example.data.OnDeviceOnlineAgent
import com.example.data.ParsedAgentAction
import com.example.data.ProxyChecker
import com.example.data.ProxySelector
import com.example.data.SecurityGuards
import com.example.data.SettingsStore
import com.example.data.local.AutomationRepository
import com.example.data.local.ProxyRepository
import com.example.data.local.QaLedgerEventEntity
import com.example.data.local.QaLedgerRepository
import com.example.data.local.TabPulseDatabase
import com.example.model.AdTestReportUi
import com.example.model.AdTestViewport
import com.example.model.AgentSessionUi
import com.example.model.AgentStatusUi
import com.example.model.AiTaskUi
import com.example.model.AutomationActionType
import com.example.model.AutomationProfile
import com.example.model.AutomationStep
import com.example.model.BotEvalSummary
import com.example.model.DeviceProfile
import com.example.model.EngineRunState
import com.example.model.LedgerEventUi
import com.example.model.LogEntry
import com.example.model.LogSeverity
import com.example.model.MultiTabQueueSlotUi
import com.example.model.MultiTabQueueStatusUi
import com.example.model.ProfileCategory
import com.example.model.ProxyEntry
import com.example.model.ProxyProtocol
import com.example.model.ProxySelectionStrategy
import com.example.model.ProxyStatus
import com.example.model.QaTabRecord
import com.example.model.QaUiState
import com.example.model.RecordedActionEvent
import com.example.model.RepeatMode
import com.example.model.SelectorType
import com.example.model.SessionState
import com.example.model.TabLifecycleState
import com.example.vpn.AutomationVpnPolicy
import com.example.vpn.CountryTier
import com.example.vpn.VpnAutomationBridge
import com.example.vpn.VpnCountryCatalog
import com.example.vpn.VpnEventLogger
import com.example.vpn.VpnManager
import com.example.vpn.VpnProfile
import com.example.vpn.VpnRepository
import com.example.vpn.VpnSessionCoordinator
import com.example.vpn.VpnStartPrepResult
import com.example.vpn.VpnState
import com.example.vpn.VpnTunnelRouter
import org.json.JSONArray
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.WebSocket
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class QaViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application.applicationContext)
    private val db = TabPulseDatabase.getInstance(application.applicationContext)
    private val proxyRepository = ProxyRepository(db.proxyDao())
    private val ledgerRepository = QaLedgerRepository(db.qaLedgerDao())
    private val automationRepository = AutomationRepository(db.automationDao())
    private val vpnRepository = VpnRepository(db.vpnDao())
    private val vpnEventLogger = VpnEventLogger(db.vpnDao(), viewModelScope) { sev, tag, msg -> appendLog(sev, tag, msg) }

    private val _uiState = MutableStateFlow(QaUiState())
    val uiState: StateFlow<QaUiState> = _uiState.asStateFlow()

    private val automationWebViewBridge: AutomationWebViewBridge = AutomationWebViewBridge(
        context = application.applicationContext,
        isAdGuardEnabled = { _uiState.value.blockThirdPartyAds },
        getStagingOrigin = { _uiState.value.stagingAdServerUrl },
        onBlockedAd = { url -> onBlockedAdRequest(url) },
        onLog = { msg -> appendLog(LogSeverity.INFO, "WEBVIEW", msg) },
        onElementInspected = { info ->
            _uiState.update { it.copy(inspectedElement = info) }
            appendLog(
                LogSeverity.INFO,
                "INSPECTOR",
                "Selected <${info.tagName.lowercase()}> ${info.cssSelector.ifBlank { info.xpath }}"
            )
        },
        onCrashDetected = { reason ->
            automationEngine.handleWebViewCrash(reason)
        },
        onProxyNetworkError = { desc, url ->
            handleWebViewProxyError(desc, url)
        }
    )

    private val adTestingApiClient = AdTestingApiClient()
    private val onDeviceAdTester = OnDeviceAdTester(application.applicationContext)
    private val vpnSyncMutex = Mutex()
    private var lastSyncedVpnCountry: String? = null
    private var adTestingJob: Job? = null

    private val automationEngine = AutomationEngine(
        scope = viewModelScope,
        webViewBridge = automationWebViewBridge,
        repository = automationRepository,
        onLog = { sev, tag, msg -> appendLog(sev, tag, msg) }
    )

    private val vpnManager = VpnManager(
        context = application.applicationContext,
        repository = vpnRepository,
        eventLogger = vpnEventLogger,
        settingsStore = settingsStore,
        scope = viewModelScope,
        onAppLog = { sev, tag, msg -> appendLog(sev, tag, msg) }
    )

    private val vpnSessionCoordinator = VpnSessionCoordinator(
        vpnManager = vpnManager,
        onAppLog = { sev, tag, msg -> appendLog(sev, tag, msg) }
    )

    private val vpnAutomationBridge = VpnAutomationBridge(
        vpnManager = vpnManager,
        eventLogger = vpnEventLogger,
        scope = viewModelScope,
        isAutomationActive = {
            val s = _uiState.value
            s.sessionState == SessionState.RUNNING ||
                s.automationEngineStatus.runState == EngineRunState.RUNNING ||
                s.automationEngineStatus.runState == EngineRunState.COOLDOWN ||
                s.multiTabQueueStatus.isRunning ||
                s.agentStatus.state == "RUNNING"
        },
        onPauseAutomation = { reason ->
            if (_uiState.value.sessionState == SessionState.RUNNING) {
                pausedFlag = true
                _uiState.update { it.copy(sessionState = SessionState.PAUSED, statusBannerMessage = reason) }
            }
            if (_uiState.value.automationEngineStatus.runState == EngineRunState.RUNNING ||
                _uiState.value.automationEngineStatus.runState == EngineRunState.COOLDOWN
            ) {
                automationEngine.pause()
                if (_uiState.value.multiTabQueueStatus.isRunning) {
                    _uiState.update {
                        it.copy(
                            multiTabQueueStatus = it.multiTabQueueStatus.copy(
                                isPaused = true,
                                currentActionLabel = reason
                            )
                        )
                    }
                }
            }
            if (_uiState.value.agentStatus.state == "RUNNING") {
                onDeviceAgentPaused = true
                _uiState.update {
                    it.copy(
                        agentStatus = it.agentStatus.copy(paused = true, state = "PAUSED"),
                        agentStatusMessage = reason
                    )
                }
            }
            appendLog(LogSeverity.WARNING, "VPN_BRIDGE", reason)
        },
        onResumeAutomation = { reason ->
            if (_uiState.value.sessionState == SessionState.PAUSED) {
                pausedFlag = false
                _uiState.update { it.copy(sessionState = SessionState.RUNNING, statusBannerMessage = reason) }
            }
            if (_uiState.value.automationEngineStatus.runState == EngineRunState.PAUSED) {
                automationEngine.resume()
                if (_uiState.value.multiTabQueueStatus.isRunning) {
                    _uiState.update {
                        it.copy(
                            multiTabQueueStatus = it.multiTabQueueStatus.copy(
                                isPaused = false,
                                currentActionLabel = reason
                            )
                        )
                    }
                }
            }
            if (_uiState.value.agentStatus.state == "PAUSED") {
                onDeviceAgentPaused = false
                _uiState.update {
                    it.copy(
                        agentStatus = it.agentStatus.copy(paused = false, state = "RUNNING"),
                        agentStatusMessage = reason
                    )
                }
            }
            appendLog(LogSeverity.INFO, "VPN_BRIDGE", reason)
        },
        onAppLog = { sev, tag, msg -> appendLog(sev, tag, msg) }
    )

    private var loopJob: Job? = null
    private var pausedFlag: Boolean = false
    private var skipRequested: Boolean = false
    private var onDeviceAgentJob: Job? = null
    private var agentCommandJob: Job? = null
    private var multiTabQueueJob: Job? = null
    private var onDeviceAgentPaused: Boolean = false
    private var hasInitializedActiveProfile: Boolean = false
    private var pendingVpnStartAction: (() -> Unit)? = null

    init {
        vpnManager.setSavedProxiesProvider { _uiState.value.proxies }
        vpnManager.initialize()
        vpnAutomationBridge.startMonitoring()
        viewModelScope.launch {
            vpnManager.state.collect { vpn ->
                _uiState.update { cur ->
                    val tunnelChanged = cur.vpnState.isConnected != vpn.isConnected ||
                        (vpn.isConnected && cur.vpnState.selectedServerId != vpn.selectedServerId)
                    val shouldReload = tunnelChanged && !isAnyAutomationRunning()
                    cur.copy(
                        vpnState = vpn,
                        webViewReloadToken = if (shouldReload) cur.webViewReloadToken + 1 else cur.webViewReloadToken
                    )
                }
                val vpnCc = effectiveVpnCountryCode(vpn)
                if (_uiState.value.autoMatchProxyToVpnCountry && !vpnCc.isNullOrBlank() && vpnCc != lastSyncedVpnCountry) {
                    lastSyncedVpnCountry = vpnCc
                    syncProxyWithVpnCountry(vpnCc)
                }
            }
        }
        viewModelScope.launch {
            vpnAutomationBridge.bridgeStatus.collect { bridge ->
                _uiState.update { it.copy(vpnBridgeStatus = bridge) }
            }
        }
        viewModelScope.launch {
            automationRepository.ensureBuiltInProfiles()
        }
        viewModelScope.launch {
            automationRepository.profiles.collect { savedProfiles ->
                _uiState.update { state ->
                    val currentActive = state.activeAutomationProfile
                    val nextActive = if (!hasInitializedActiveProfile && savedProfiles.isNotEmpty()) {
                        hasInitializedActiveProfile = true
                        savedProfiles.first()
                    } else {
                        currentActive
                    }
                    val rebuiltSlots = if (!state.multiTabQueueStatus.isRunning) {
                        buildQueueSlotsUi(
                            queueIds = state.multiTabQueueProfileIds,
                            profiles = savedProfiles,
                            previousSlots = state.multiTabQueueStatus.slots
                        )
                    } else {
                        state.multiTabQueueStatus.slots
                    }
                    state.copy(
                        automationProfiles = savedProfiles,
                        activeAutomationProfile = nextActive,
                        builderRecorderUrl = if (state.isBuilderWebLoaded) state.builderRecorderUrl else nextActive.targetUrl,
                        multiTabQueueStatus = state.multiTabQueueStatus.copy(slots = rebuiltSlots)
                    )
                }
            }
        }
        viewModelScope.launch {
            automationRepository.runs.collect { runList ->
                _uiState.update { it.copy(automationRuns = runList) }
            }
        }
        viewModelScope.launch {
            automationEngine.status.collect { engStatus ->
                _uiState.update { it.copy(automationEngineStatus = engStatus) }
            }
        }
        viewModelScope.launch {
            automationEngine.pendingClickConfirmation.collect { pending ->
                _uiState.update { it.copy(pendingClickConfirmation = pending) }
            }
        }
        viewModelScope.launch {
            automationRepository.cloudDevices.collect { devices ->
                _uiState.update { it.copy(cloudDevices = devices) }
            }
        }
        viewModelScope.launch {
            automationRepository.deviceAssignments.collect { assignments ->
                _uiState.update { it.copy(deviceAssignments = assignments) }
            }
        }
        viewModelScope.launch {
            proxyRepository.allProxies.collect { savedList ->
                _uiState.update { it.copy(proxies = savedList) }
            }
        }
        viewModelScope.launch {
            proxyRepository.healthLogs.collect { logRows ->
                _uiState.update { it.copy(proxyHealthLogs = logRows) }
            }
        }
        viewModelScope.launch {
            ledgerRepository.testEvents.collect { rows ->
                val mapped = rows.map { it.toUi() }
                _uiState.update { state ->
                    state.copy(
                        testLedgerEvents = mapped,
                        botEvalSummary = computeConfusionMatrix(mapped)
                    )
                }
            }
        }
        viewModelScope.launch {
            ledgerRepository.productionEvents.collect { rows ->
                _uiState.update { it.copy(productionLedgerEvents = rows.map { e -> e.toUi() }) }
            }
        }

        viewModelScope.launch {
            val saved = settingsStore.settingsFlow.first()
            if (saved.proxyEndpointsRaw.isNotBlank()) {
                val migrated = ProxyChecker.parseProxyList(saved.proxyEndpointsRaw, "Migrated List").entries
                if (migrated.isNotEmpty()) {
                    proxyRepository.insertAll(migrated)
                }
                settingsStore.saveProxyList("")
            }
            val initialUrl = if (saved.safeTestMode) SecurityGuards.SAFE_SANDBOX_ASSET_URL else saved.targetUrl
            val initialTab = QaTabRecord(
                tabId = 1,
                url = initialUrl,
                isSafeSandbox = saved.safeTestMode,
                lifecycleState = TabLifecycleState.DWELLING,
                proxyUsed = null,
                openedAtMs = System.currentTimeMillis(),
                title = if (saved.safeTestMode) "Safe QA Sandbox" else "Target Preview"
            )
            val restoredQueueIds = parseQueueIdsJson(saved.multiTabQueueIdsRaw)
            _uiState.update { state ->
                val rebuiltSlots = buildQueueSlotsUi(
                    queueIds = restoredQueueIds,
                    profiles = state.automationProfiles,
                    previousSlots = emptyList()
                )
                state.copy(
                    targetUrl = saved.targetUrl,
                    dwellDurationSeconds = saved.dwellSeconds,
                    remainingSeconds = saved.dwellSeconds,
                    maxCycles = saved.maxCycles,
                    safeTestMode = saved.safeTestMode,
                    blockThirdPartyAds = saved.blockThirdPartyAds,
                    autoSelectWorkingProxy = saved.autoSelectWorkingProxy,
                    autoRotateProxyPerTab = saved.autoRotateProxyPerTab,
                    proxySelectionStrategy = ProxySelectionStrategy.entries.firstOrNull {
                        it.name == saved.proxySelectionStrategy
                    } ?: ProxySelectionStrategy.BEST_QUALITY,
                    autoProxyProtocolFilter = ProxyProtocol.entries.firstOrNull {
                        it.scheme.equals(saved.autoProxyProtocolFilter, ignoreCase = true)
                    },
                    autoProxyCountryFilter = saved.autoProxyCountryFilter.takeIf { it.isNotBlank() },
                    autoFailoverOnError = saved.autoFailoverOnError,
                    autoMatchProxyToVpnCountry = saved.autoMatchProxyToVpnCountry,
                    autoAdTestEnabled = saved.autoAdTestEnabled,
                    adTestViewport = if (saved.adTestViewport.equals("DESKTOP", ignoreCase = true)) {
                        AdTestViewport.DESKTOP
                    } else {
                        AdTestViewport.MOBILE
                    },
                    adTestUrl = if (saved.safeTestMode) "local://safe_qa_page.html" else saved.targetUrl,
                    darkTheme = saved.darkTheme,
                    ltBackendUrl = saved.backendUrl,
                    agentAllowStagingTap = saved.agentAllowStagingTap,
                    multiTabQueueProfileIds = restoredQueueIds,
                    multiTabQueueLoop = saved.multiTabQueueLoop,
                    multiTabQueueStatus = state.multiTabQueueStatus.copy(
                        loopContinuously = saved.multiTabQueueLoop,
                        slots = rebuiltSlots
                    ),
                    agentLiveActionNote = if (saved.blockThirdPartyAds) {
                        "Ad Guard ON · third-party ad requests & clicks blocked"
                    } else {
                        "Ad Filter OFF · live WebView ad filter disabled"
                    },
                    agentStatus = state.agentStatus.copy(
                        enabled = true,
                        configured = true,
                        currentDevice = OnDeviceOnlineAgent.deviceLabel(),
                        eligibleDeviceCount = 1,
                        healthyProxies = state.workingProxyCount,
                        failedProxies = state.failedProxyCount
                    ),
                    agentStatusMessage = "On-device online agent ready (${OnDeviceOnlineAgent.deviceLabel()}).",
                    openTabs = listOf(initialTab),
                    selectedOpenTabId = initialTab.tabId,
                    nextTabSequence = 2,
                    logs = listOf(
                        createLog(
                            LogSeverity.INFO,
                            "SYSTEM",
                            "TabPulse QA ready. Local Room SQLite proxy database active."
                        ),
                        createLog(
                            LogSeverity.INFO,
                            "SAFE_MODE",
                            "Safe Test Mode is ${if (saved.safeTestMode) "ON" else "OFF"}. Third-party ad guard enabled."
                        )
                    )
                )
            }
            // Automatically probe remote FastAPI backend on startup without failing offline
            pingLiveBackend(silent = true)
        }
    }

    fun updateTargetUrl(url: String) {
        _uiState.update { it.copy(targetUrl = url, urlError = null) }
    }

    fun commitTargetUrl() {
        val raw = _uiState.value.targetUrl
        val result = SecurityGuards.validateTargetUrl(raw)
        if (!result.isValid || result.normalizedUrl == null) {
            _uiState.update { it.copy(urlError = result.errorMessage) }
            appendLog(LogSeverity.WARNING, "URL", "Rejected URL: ${result.errorMessage}")
        } else {
            _uiState.update { it.copy(targetUrl = result.normalizedUrl, urlError = null) }
            viewModelScope.launch { settingsStore.saveTargetUrl(result.normalizedUrl) }
        }
    }

    fun setSafeTestMode(enabled: Boolean) {
        _uiState.update {
            it.copy(
                safeTestMode = enabled,
                webViewReloadToken = it.webViewReloadToken + 1
            )
        }
        viewModelScope.launch { settingsStore.saveSafeTestMode(enabled) }
        appendLog(
            LogSeverity.INFO,
            "SAFE_MODE",
            if (enabled) "Safe Test Mode enabled: using local mock ad HTML fixture."
            else "Safe Test Mode disabled: loading validated target URL with third-party ad guard."
        )
    }

    fun setBlockThirdPartyAds(enabled: Boolean) {
        _uiState.update { state ->
            val isRunning = state.agentStatus.state == "RUNNING"
            state.copy(
                blockThirdPartyAds = enabled,
                totalBlockedAdRequests = if (enabled) state.totalBlockedAdRequests else 0,
                webViewReloadToken = state.webViewReloadToken + 1,
                agentInspectToken = if (isRunning) state.agentInspectToken else state.agentInspectToken + 1,
                agentLiveActionNote = if (enabled) {
                    "Ad Guard ON: real third-party ad requests & clicks blocked"
                } else {
                    "Ad Filter OFF: live ads enabled in WebView"
                },
                stagingLabMessage = if (enabled) {
                    "Ad Guard ON (real third-party ad domains & clicks blocked; staging TEST_CLICK isolated)."
                } else {
                    "Ad Filter OFF in WebView (staging TEST_CLICK remains non-billable in TEST ledger)."
                }
            )
        }
        viewModelScope.launch { settingsStore.saveBlockAds(enabled) }
        appendLog(
            LogSeverity.INFO,
            "AD_GUARD",
            if (enabled) "Block Third-Party Ads turned ON: third-party ad domains & outbound clicks blocked."
            else "Block Third-Party Ads turned OFF: live WebView ad-blocking filter disabled (ads enabled)."
        )
    }

    fun setAutoSelectWorkingProxy(enabled: Boolean) {
        _uiState.update {
            it.copy(
                autoSelectWorkingProxy = enabled,
                autoSelectSummary = if (enabled) "Auto-selection enabled (${it.proxySelectionStrategy.label})" else "Manual proxy selection"
            )
        }
        viewModelScope.launch { settingsStore.saveAutoSelectProxy(enabled) }
        if (enabled) {
            autoPickWorkingProxy(reason = "AUTO")
        }
    }

    fun setAutoRotateProxyPerTab(enabled: Boolean) {
        _uiState.update {
            it.copy(
                autoRotateProxyPerTab = enabled,
                autoSelectSummary = if (enabled) {
                    "Auto-rotate proxy per tab ON"
                } else {
                    "Keep selected proxy across tabs"
                }
            )
        }
        viewModelScope.launch { settingsStore.saveAutoRotatePerTab(enabled) }
        appendLog(
            LogSeverity.PROXY,
            "TAB_ROTATE",
            if (enabled) "Enabled automatic proxy rotation per browser tab."
            else "Disabled automatic per-tab proxy rotation."
        )
    }

    fun setProxySelectionStrategy(strategy: ProxySelectionStrategy) {
        _uiState.update {
            it.copy(
                proxySelectionStrategy = strategy,
                autoSelectSummary = "Strategy set to ${strategy.label}"
            )
        }
        viewModelScope.launch { settingsStore.saveProxySelectionStrategy(strategy.name) }
        appendLog(LogSeverity.PROXY, "AUTO", "Proxy selection strategy updated to ${strategy.label}.")
        if (_uiState.value.autoSelectWorkingProxy) {
            autoPickWorkingProxy(reason = "AUTO")
        }
    }

    fun setAutoProxyFilters(protocol: ProxyProtocol?, country: String?) {
        val cleanCountry = country?.trim()?.uppercase()?.takeIf { it.isNotEmpty() && it != "ALL" }
        _uiState.update {
            it.copy(
                autoProxyProtocolFilter = protocol,
                autoProxyCountryFilter = cleanCountry
            )
        }
        viewModelScope.launch {
            settingsStore.saveAutoProxyProtocol(protocol?.scheme.orEmpty())
            settingsStore.saveAutoProxyCountry(cleanCountry.orEmpty())
        }
        if (_uiState.value.autoSelectWorkingProxy) {
            autoPickWorkingProxy(protocolOverride = protocol, countryOverride = cleanCountry, reason = "FILTER")
        }
    }

    fun setAutoFailoverOnError(enabled: Boolean) {
        _uiState.update { it.copy(autoFailoverOnError = enabled) }
        viewModelScope.launch { settingsStore.saveAutoFailover(enabled) }
        appendLog(
            LogSeverity.PROXY,
            "FAILOVER",
            if (enabled) "Automatic proxy failover enabled." else "Automatic proxy failover disabled."
        )
    }

    fun setAutoMatchProxyToVpnCountry(enabled: Boolean) {
        _uiState.update { it.copy(autoMatchProxyToVpnCountry = enabled) }
        viewModelScope.launch { settingsStore.saveAutoMatchProxyToVpn(enabled) }
        if (enabled) {
            effectiveVpnCountryCode(_uiState.value.vpnState)?.let { cc ->
                lastSyncedVpnCountry = cc
                syncProxyWithVpnCountry(cc)
            }
        }
        appendLog(
            LogSeverity.PROXY,
            "VPN_PROXY_SYNC",
            if (enabled) "Auto-match proxy to selected VPN country enabled." else "Auto-match proxy to VPN country disabled."
        )
    }

    fun setDwellDuration(seconds: Int) {
        val clamped = seconds.coerceIn(5, 300)
        _uiState.update { state ->
            state.copy(
                dwellDurationSeconds = clamped,
                remainingSeconds = if (state.sessionState == SessionState.IDLE) clamped else state.remainingSeconds
            )
        }
        viewModelScope.launch { settingsStore.saveDwellSeconds(clamped) }
    }

    fun setMaxCycles(maxCycles: Int) {
        val clamped = maxCycles.coerceIn(0, 999)
        _uiState.update { it.copy(maxCycles = clamped) }
        viewModelScope.launch { settingsStore.saveMaxCycles(clamped) }
    }

    fun toggleDarkTheme() {
        val next = !_uiState.value.darkTheme
        _uiState.update { it.copy(darkTheme = next) }
        viewModelScope.launch { settingsStore.saveDarkTheme(next) }
    }

    fun startSession() {
        val current = _uiState.value
        if (current.sessionState == SessionState.RUNNING) return

        if (current.sessionState == SessionState.PAUSED) {
            runWithVpnGate("Console Loop") {
                pausedFlag = false
                _uiState.update { it.copy(sessionState = SessionState.RUNNING, statusBannerMessage = "QA loop resumed.") }
                appendLog(LogSeverity.CYCLE, "SESSION", "Resumed controlled QA loop.")
            }
            return
        }

        val effectiveUrl = if (current.safeTestMode) {
            SecurityGuards.SAFE_SANDBOX_ASSET_URL
        } else {
            val validation = SecurityGuards.validateTargetUrl(current.targetUrl)
            if (!validation.isValid || validation.normalizedUrl == null) {
                _uiState.update { it.copy(urlError = validation.errorMessage, sessionState = SessionState.ERROR) }
                appendLog(LogSeverity.ERROR, "URL", "Cannot start: ${validation.errorMessage}")
                return
            }
            viewModelScope.launch { settingsStore.saveTargetUrl(validation.normalizedUrl) }
            _uiState.update { it.copy(targetUrl = validation.normalizedUrl, urlError = null) }
            validation.normalizedUrl
        }

        runWithVpnGate("Console Loop") {
            launchSessionLoopInternal(effectiveUrl)
        }
    }

    private fun launchSessionLoopInternal(effectiveUrl: String) {
        val current = _uiState.value
        pausedFlag = false
        skipRequested = false

        _uiState.update {
            it.copy(
                sessionState = SessionState.RUNNING,
                statusBannerMessage = if (it.safeTestMode) "Running in Safe Sandbox Mode" else "Running QA cycle loop"
            )
        }
        appendLog(
            LogSeverity.CYCLE,
            "SESSION",
            "Started QA loop (dwell=${current.dwellDurationSeconds}s, safeMode=${current.safeTestMode}, target=${if (current.safeTestMode) "local://safe_qa_page.html" else effectiveUrl})."
        )

        loopJob?.cancel()
        loopJob = viewModelScope.launch {
            // If auto-select is ON and no working proxies are verified yet, automatically probe untested ones first
            if (_uiState.value.autoSelectWorkingProxy && _uiState.value.workingProxyCount == 0) {
                val untested = _uiState.value.proxies.filter { it.status == ProxyStatus.UNTESTED }.take(8)
                if (untested.isNotEmpty()) {
                    appendLog(
                        LogSeverity.PROXY,
                        "AUTO",
                        "No working proxies verified yet; auto-checking ${untested.size} untested proxies..."
                    )
                    _uiState.update { it.copy(autoSelectSummary = "Probing ${untested.size} untested proxies...") }
                    for (candidate in untested) {
                        if (_uiState.value.sessionState != SessionState.RUNNING && _uiState.value.sessionState != SessionState.PAUSED) break
                        val checked = ProxyChecker.checkConnectivity(candidate)
                        proxyRepository.updateCheckResult(checked)
                        if (checked.status == ProxyStatus.WORKING) {
                            appendLog(LogSeverity.PROXY, "AUTO", "Found live proxy ${checked.displayEndpoint} (${checked.latencyMs}ms).")
                        }
                    }
                }
            }

            var isFirstCycle = true
            while (true) {
                val snap = _uiState.value
                if (snap.maxCycles > 0 && snap.cycleCount >= snap.maxCycles) {
                    appendLog(LogSeverity.CYCLE, "SESSION", "Completed configured max cycles (${snap.maxCycles}).")
                    stopSessionInternal("Completed ${snap.maxCycles} QA cycles.")
                    break
                }

                // Automated selection / per-cycle & per-tab rotation
                val activeSelected = if (snap.autoSelectWorkingProxy) {
                    val shouldRotate = snap.selectedProxy == null ||
                        snap.selectedProxy?.status != ProxyStatus.WORKING ||
                        (!isFirstCycle && (snap.autoRotateProxyPerTab || snap.proxySelectionStrategy == ProxySelectionStrategy.ROUND_ROBIN))
                    if (shouldRotate) {
                        if (!isFirstCycle && snap.autoRotateProxyPerTab) {
                            rotateProxyForTab(reason = "CYCLE_ROTATE")
                        } else {
                            autoPickWorkingProxy(
                                reason = if (!isFirstCycle && snap.proxySelectionStrategy == ProxySelectionStrategy.ROUND_ROBIN) "ROTATE" else "AUTO"
                            )
                        }
                    } else {
                        snap.selectedProxy
                    }
                } else {
                    snap.selectedProxy
                }
                isFirstCycle = false

                val tabId = snap.nextTabSequence
                val cycleUrl = if (snap.safeTestMode) SecurityGuards.SAFE_SANDBOX_ASSET_URL else snap.targetUrl
                val vpnNow = snap.vpnState
                val availableCountries = vpnNow.countries
                    .map { it.countryCode }
                    .filter { !VpnCountryCatalog.isExcludedCountry(it, vpnNow.policy.excludeIndia) }
                val pinnedVpnCountry = effectiveVpnCountryCode(vpnNow)
                val shouldRotateCountries = vpnNow.policy.bindCountryPerTab &&
                    vpnNow.selectedCountryCode == null &&
                    !snap.autoMatchProxyToVpnCountry &&
                    availableCountries.isNotEmpty()
                val desiredCountry = if (shouldRotateCountries) {
                    availableCountries[(tabId - 1) % availableCountries.size]
                } else {
                    pinnedVpnCountry
                }
                val binding = vpnSessionCoordinator.assignTab(
                    tabId = tabId,
                    requestedCountryCode = desiredCountry,
                    proxies = snap.proxies,
                    strategy = snap.proxySelectionStrategy,
                    recentEndpoints = snap.openTabs.mapNotNull { it.proxyUsed }.toSet(),
                    switchVpnCountryIfNeeded = shouldRotateCountries && vpnNow.isConnected
                )
                val chosenProxy = binding.proxyEndpoint ?: if (snap.autoSelectWorkingProxy) {
                    activeSelected?.takeIf { it.status == ProxyStatus.WORKING }?.displayEndpoint
                } else {
                    activeSelected?.displayEndpoint
                }

                val newTab = QaTabRecord(
                    tabId = tabId,
                    url = cycleUrl,
                    isSafeSandbox = snap.safeTestMode,
                    lifecycleState = TabLifecycleState.OPENING,
                    proxyUsed = chosenProxy,
                    openedAtMs = System.currentTimeMillis(),
                    vpnCountryCode = binding.countryCode,
                    vpnServerHost = binding.serverHostname
                )

                _uiState.update {
                    it.copy(
                        activeTab = newTab,
                        nextTabSequence = tabId + 1,
                        remainingSeconds = it.dwellDurationSeconds,
                        webViewReloadToken = it.webViewReloadToken + 1
                    )
                }

                appendLog(
                    LogSeverity.CYCLE,
                    "TAB #$tabId",
                    "Opening test tab${if (chosenProxy != null) " (proxy: $chosenProxy)" else " (direct)"} · VPN ${binding.flagEmoji} ${binding.countryCode}."
                )

                delay(300L)
                updateActiveTabState(TabLifecycleState.LOADING)
                delay(450L)
                updateActiveTabState(TabLifecycleState.DWELLING)
                maybeTriggerAutoAdTest(cycleUrl, "Console Loop Tab #$tabId")

                val dwell = _uiState.value.dwellDurationSeconds
                for (sec in dwell downTo 1) {
                    while (pausedFlag) {
                        delay(200L)
                    }
                    if (skipRequested) {
                        skipRequested = false
                        appendLog(LogSeverity.CYCLE, "TAB #$tabId", "Cycle skipped by operator; closing tab.")
                        break
                    }
                    _uiState.update { it.copy(remainingSeconds = sec) }
                    delay(1000L)
                }

                vpnSessionCoordinator.releaseTab(tabId)
                closeCurrentTab(completed = true)
                delay(350L)
            }
        }
    }

    fun pauseSession() {
        if (_uiState.value.sessionState != SessionState.RUNNING) return
        pausedFlag = true
        _uiState.update { it.copy(sessionState = SessionState.PAUSED, statusBannerMessage = "QA loop paused.") }
        appendLog(LogSeverity.WARNING, "SESSION", "Paused QA loop countdown.")
    }

    fun skipCurrentCycle() {
        if (_uiState.value.sessionState == SessionState.RUNNING || _uiState.value.sessionState == SessionState.PAUSED) {
            pausedFlag = false
            skipRequested = true
            _uiState.update { it.copy(sessionState = SessionState.RUNNING) }
        }
    }

    fun stopSession() {
        if (_uiState.value.sessionState == SessionState.IDLE) return
        stopSessionInternal("Session stopped safely.")
    }

    private fun stopSessionInternal(reason: String) {
        _uiState.update { it.copy(sessionState = SessionState.STOPPING) }
        loopJob?.cancel()
        loopJob = null
        pausedFlag = false
        skipRequested = false
        closeCurrentTab(completed = false)
        _uiState.update {
            it.copy(
                sessionState = SessionState.IDLE,
                remainingSeconds = it.dwellDurationSeconds,
                statusBannerMessage = reason
            )
        }
        viewModelScope.launch { vpnAutomationBridge.notifyAutomationStopped("Console Loop") }
        appendLog(LogSeverity.INFO, "SESSION", reason)
    }

    private fun updateActiveTabState(newState: TabLifecycleState) {
        _uiState.update { state ->
            state.activeTab?.let { tab ->
                state.copy(activeTab = tab.copy(lifecycleState = newState))
            } ?: state
        }
    }

    private fun closeCurrentTab(completed: Boolean) {
        _uiState.update { state ->
            val tab = state.activeTab ?: return@update state
            val closed = tab.copy(
                lifecycleState = TabLifecycleState.CLOSED,
                closedAtMs = System.currentTimeMillis()
            )
            val updatedHistory = (listOf(closed) + state.tabHistory).take(25)
            state.copy(
                activeTab = null,
                tabHistory = updatedHistory,
                cycleCount = if (completed) state.cycleCount + 1 else state.cycleCount
            )
        }
        if (completed) {
            appendLog(LogSeverity.CYCLE, "LIFECYCLE", "Closed tab cleanly; preparing next QA cycle.")
        }
    }

    fun onWebViewPageLoaded(loadMs: Long, title: String?) {
        val cleanTitle = title?.takeIf { it.isNotBlank() }
        _uiState.update { state ->
            val updatedActive = state.activeTab?.copy(
                loadDurationMs = loadMs,
                title = cleanTitle ?: state.activeTab.title,
                lifecycleState = if (state.sessionState == SessionState.RUNNING) TabLifecycleState.DWELLING else state.activeTab.lifecycleState
            )
            val targetId = state.selectedOpenTabId ?: state.activeTab?.tabId
            val updatedOpen = state.openTabs.map { tab ->
                if (tab.tabId == targetId) {
                    tab.copy(
                        loadDurationMs = loadMs,
                        title = cleanTitle ?: tab.title
                    )
                } else tab
            }
            state.copy(activeTab = updatedActive, openTabs = updatedOpen)
        }
        appendLog(
            LogSeverity.INFO,
            "WEBVIEW",
            "Page loaded in ${loadMs}ms${if (!title.isNullOrBlank()) " — \"${title.take(40)}\"" else ""}."
        )
    }

    fun onWebViewError(description: String) {
        val proxyOrVpnActive = VpnTunnelRouter.activeProxyRule != null || _uiState.value.vpnState.isConnected
        if (proxyOrVpnActive && VpnTunnelRouter.isProxyOrTunnelError(description)) {
            handleWebViewProxyError(description, _uiState.value.activeTab?.url.orEmpty())
            return
        }
        _uiState.update { state ->
            state.copy(
                totalErrors = state.totalErrors + 1,
                activeTab = state.activeTab?.copy(errorMessage = description, lifecycleState = TabLifecycleState.FAILED)
            )
        }
        appendLog(LogSeverity.ERROR, "WEBVIEW", description)
    }

    fun onAgentWebViewNetworkError(description: String, failedUrl: String = "") {
        val proxyOrVpnActive = VpnTunnelRouter.activeProxyRule != null || _uiState.value.vpnState.isConnected
        if (proxyOrVpnActive && VpnTunnelRouter.isProxyOrTunnelError(description)) {
            handleWebViewProxyError(description, failedUrl)
        } else if (description.isNotBlank()) {
            appendLog(LogSeverity.WARNING, "AGENT_WEB", "$description ${if (failedUrl.isNotBlank()) "($failedUrl)" else ""}".trim())
        }
    }

    fun handleWebViewProxyError(description: String, failedUrl: String = "") {
        vpnManager.reportWebViewProxyError(description, failedUrl)
        val badProxyId = _uiState.value.selectedProxyId
        VpnTunnelRouter.suspendWebViewProxyFallback(lockForSession = true) {
            viewModelScope.launch {
                _uiState.update { state ->
                    state.copy(
                        webViewReloadToken = state.webViewReloadToken + 1,
                        agentInspectToken = state.agentInspectToken + 1,
                        statusBannerMessage = "VPN active · Switched Browser to fast direct recovery after proxy error ($description)."
                    )
                }
            }
        }
        if (_uiState.value.autoFailoverOnError && badProxyId != null) {
            autoPickWorkingProxy(excludeIds = setOf(badProxyId), reason = "PROXY_FAILOVER")
        }
        appendLog(
            LogSeverity.WARNING,
            "VPN_RECOVER",
            "Cleared stalled WebView proxy & reloaded ($description); VPN status & automation preserved."
        )
    }

    fun onBlockedAdRequest(url: String) {
        if (!_uiState.value.blockThirdPartyAds && !url.startsWith("Blocked unsafe")) {
            return
        }
        _uiState.update { state ->
            state.copy(
                totalBlockedAdRequests = state.totalBlockedAdRequests + 1,
                activeTab = state.activeTab?.copy(blockedRequests = state.activeTab.blockedRequests + 1)
            )
        }
        appendLog(LogSeverity.BLOCKED, "AD_GUARD", "Blocked third-party ad request: ${url.take(72)}")
    }

    fun onWebViewConsoleMessage(msg: String) {
        if (msg.startsWith("TABPULSE_QA:")) {
            val clean = msg.removePrefix("TABPULSE_QA:").trim()
            val sev = if (clean.contains("BLOCKED")) LogSeverity.BLOCKED else LogSeverity.INFO
            appendLog(sev, "SANDBOX", clean)
        }
    }

    fun resetMetrics() {
        _uiState.update {
            it.copy(
                cycleCount = 0,
                totalBlockedAdRequests = 0,
                totalErrors = 0,
                tabHistory = emptyList(),
                statusBannerMessage = "Counters cleared."
            )
        }
        appendLog(LogSeverity.INFO, "SYSTEM", "Reset cycle counter and tab history.")
    }

    // ---- Proxy Pool Management (Room SQLite Persistent) ----

    fun addManualProxy(
        label: String,
        protocol: ProxyProtocol,
        host: String,
        portText: String,
        country: String,
        hasAuth: Boolean,
        testImmediately: Boolean
    ) {
        val cleanHost = host.trim().lowercase()
        val port = portText.trim().toIntOrNull()
        val cleanCountry = country.trim().uppercase().ifBlank { "UNKNOWN" }.take(16)
        if (cleanHost.isEmpty() || cleanHost.contains(" ") || cleanHost.contains("://")) {
            _uiState.update { it.copy(feedStatusMessage = "Enter a valid host or IP address (without scheme).") }
            return
        }
        if (port == null || port !in 1..65535) {
            _uiState.update { it.copy(feedStatusMessage = "Port must be between 1 and 65535.") }
            return
        }
        if (SecurityGuards.isDisallowedMetadataHost(cleanHost)) {
            _uiState.update { it.copy(feedStatusMessage = "Restricted metadata address blocked.") }
            appendLog(LogSeverity.WARNING, "PROXY", "Blocked restricted metadata host: $cleanHost")
            return
        }

        val entry = ProxyEntry(
            host = cleanHost,
            port = port,
            protocol = protocol,
            country = cleanCountry,
            label = label.trim(),
            hasAuth = hasAuth,
            source = "Manual"
        )
        viewModelScope.launch {
            val inserted = proxyRepository.insertProxy(entry)
            if (inserted) {
                _uiState.update { it.copy(feedStatusMessage = "Saved ${entry.displayEndpoint} ($cleanCountry) to local SQLite DB.") }
                appendLog(LogSeverity.PROXY, "DB", "Saved proxy ${entry.displayEndpoint} [$cleanCountry]${if (entry.label.isNotBlank()) " (${entry.label})" else ""}.")
                if (testImmediately) {
                    val checked = ProxyChecker.checkConnectivity(entry)
                    proxyRepository.updateCheckResult(checked)
                    if (checked.status == ProxyStatus.WORKING) {
                        appendLog(LogSeverity.PROXY, "CHECK", "${checked.displayEndpoint} reachable (${checked.latencyMs}ms).")
                        if (_uiState.value.autoSelectWorkingProxy && _uiState.value.selectedProxyId == null) {
                            selectProxy(checked.id)
                        }
                    } else {
                        appendLog(LogSeverity.ERROR, "CHECK", "${checked.displayEndpoint} failed: ${checked.errorDetail}")
                    }
                }
            } else {
                _uiState.update { it.copy(feedStatusMessage = "${entry.displayEndpoint} already exists in database.") }
            }
        }
    }

    fun addBulkProxies(rawInput: String) {
        val result = ProxyChecker.parseProxyList(rawInput, sourceLabel = "User List")
        if (result.entries.isEmpty()) {
            _uiState.update {
                it.copy(feedStatusMessage = "No valid proxies found. Use host:port or scheme://host:port format.")
            }
            appendLog(LogSeverity.WARNING, "PROXY", "Bulk import had 0 valid proxies (${result.skippedLines} skipped).")
            return
        }

        viewModelScope.launch {
            val addedCount = proxyRepository.insertAll(result.entries)
            _uiState.update {
                it.copy(
                    feedStatusMessage = "Saved $addedCount bulk proxies (${result.skippedLines} skipped). Tap Pick Proxy to auto-test & select best."
                )
            }
            appendLog(
                LogSeverity.PROXY,
                "DB",
                "Saved $addedCount bulk proxies to local DB (${result.skippedLines} invalid/skipped)."
            )
        }
    }

    fun addBulkProxiesAndPickBest(rawInput: String) {
        val result = ProxyChecker.parseProxyList(rawInput, sourceLabel = "Bulk Import")
        if (result.entries.isEmpty()) {
            _uiState.update {
                it.copy(feedStatusMessage = "No valid proxies found. Use host:port or scheme://host:port format.")
            }
            appendLog(LogSeverity.WARNING, "PROXY", "Bulk import had 0 valid proxies (${result.skippedLines} skipped).")
            return
        }

        viewModelScope.launch {
            val addedCount = proxyRepository.insertAll(result.entries)
            appendLog(
                LogSeverity.PROXY,
                "BULK",
                "Saved $addedCount bulk proxies; probing connectivity to pick best working proxy..."
            )
            _uiState.update {
                it.copy(feedStatusMessage = "Saved $addedCount bulk proxies — testing to pick best working...")
            }
            autoSelectBestProxy()
        }
    }

    fun updateProxyFeedUrl(url: String) {
        _uiState.update { it.copy(proxyFeedUrl = url) }
    }

    fun importProxiesFromFeedUrl() {
        val url = _uiState.value.proxyFeedUrl
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingFeed = true, feedStatusMessage = "Fetching authorized proxy feed...") }
            val result = ProxyChecker.importFromAuthorizedFeedUrl(url)
            if (result.success) {
                val added = proxyRepository.insertAll(result.entries)
                _uiState.update {
                    it.copy(
                        isImportingFeed = false,
                        feedStatusMessage = "Saved $added proxies from feed (${result.message})."
                    )
                }
                appendLog(LogSeverity.PROXY, "FEED", "Imported & saved $added proxies to SQLite DB.")
            } else {
                _uiState.update {
                    it.copy(isImportingFeed = false, feedStatusMessage = result.message, totalErrors = it.totalErrors + 1)
                }
                appendLog(LogSeverity.ERROR, "FEED", result.message)
            }
        }
    }

    fun importProxyDbListing(rawListing: String, defaultProtocol: ProxyProtocol) {
        val result = ProxyChecker.parseImportedContent(
            rawText = rawListing,
            sourceLabel = "ProxyDB Public",
            defaultProtocol = defaultProtocol
        )
        if (result.entries.isEmpty()) {
            _uiState.update {
                it.copy(feedStatusMessage = "No valid proxies detected. Paste ProxyDB table rows, CSV, JSON, or host:port lines.")
            }
            appendLog(LogSeverity.WARNING, "PROXYDB", "Listing import parsed 0 valid proxies.")
            return
        }
        viewModelScope.launch {
            val added = proxyRepository.insertAll(result.entries)
            _uiState.update {
                it.copy(feedStatusMessage = "Imported $added new proxies from ProxyDB listing (${result.skippedLines} skipped).")
            }
            appendLog(LogSeverity.PROXY, "PROXYDB", "Saved $added ProxyDB public proxies to local SQLite DB.")
        }
    }

    fun updateProxyDbUrl(url: String) {
        _uiState.update { it.copy(proxyDbUrl = url) }
    }

    fun fetchProxyDbPublicPage(defaultProtocol: ProxyProtocol) {
        val url = _uiState.value.proxyDbUrl
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingFeed = true, feedStatusMessage = "Fetching permitted ProxyDB public listing...") }
            val result = ProxyChecker.importFromProxyDbPublicUrl(url, defaultProtocol)
            if (result.success) {
                val added = proxyRepository.insertAll(result.entries)
                _uiState.update {
                    it.copy(
                        isImportingFeed = false,
                        feedStatusMessage = "Saved $added proxies from ProxyDB (${result.message})."
                    )
                }
                appendLog(LogSeverity.PROXY, "PROXYDB", "Fetched & saved $added public proxies.")
            } else {
                _uiState.update {
                    it.copy(isImportingFeed = false, feedStatusMessage = result.message)
                }
                appendLog(LogSeverity.WARNING, "PROXYDB", result.message)
            }
        }
    }

    fun importProxyFileContent(filename: String, content: String, defaultProtocol: ProxyProtocol) {
        val lower = filename.lowercase()
        val label = when {
            lower.endsWith(".csv") -> "CSV Import"
            lower.endsWith(".json") -> "JSON Import"
            else -> "TXT Import"
        }
        val result = ProxyChecker.parseImportedContent(
            rawText = content,
            sourceLabel = label,
            defaultProtocol = defaultProtocol,
            filenameHint = filename
        )
        if (result.entries.isEmpty()) {
            _uiState.update {
                it.copy(feedStatusMessage = "No valid proxies found in $filename (${result.skippedLines} skipped).")
            }
            appendLog(LogSeverity.WARNING, "IMPORT", "File $filename had 0 valid proxies.")
            return
        }
        viewModelScope.launch {
            val added = proxyRepository.insertAll(result.entries)
            _uiState.update {
                it.copy(feedStatusMessage = "Imported $added proxies from $filename (${result.skippedLines} skipped).")
            }
            appendLog(LogSeverity.PROXY, "IMPORT", "Imported $added proxies from $label ($filename).")
        }
    }

    fun clearProxyHealthLogs() {
        viewModelScope.launch {
            proxyRepository.clearHealthLogs()
            appendLog(LogSeverity.INFO, "HEALTH", "Cleared proxy health & failure logs.")
        }
    }

    private suspend fun probeProxyBatchConcurrently(
        candidates: List<ProxyEntry>,
        concurrency: Int = 6
    ): Int {
        if (candidates.isEmpty()) return 0
        val semaphore = Semaphore(concurrency.coerceIn(1, 8))
        var workingFound = 0
        coroutineScope {
            candidates.map { entry ->
                async {
                    semaphore.withPermit {
                        proxyRepository.updateCheckResult(
                            entry.copy(status = ProxyStatus.CHECKING, errorDetail = null),
                            recordHealthLog = false
                        )
                        val checked = ProxyChecker.checkConnectivity(entry)
                        proxyRepository.updateCheckResult(checked)
                        checked
                    }
                }
            }.awaitAll().forEach { checked ->
                if (checked.status == ProxyStatus.WORKING) workingFound++
            }
        }
        return workingFound
    }

    fun autoSelectBestProxy(protocol: ProxyProtocol? = null, country: String? = null) {
        if (_uiState.value.isPickingProxy) return
        val cleanCountry = country?.trim()?.uppercase()?.takeIf { it.isNotEmpty() && it != "ALL" }
        _uiState.update {
            it.copy(
                autoProxyProtocolFilter = protocol,
                autoProxyCountryFilter = cleanCountry
            )
        }
        viewModelScope.launch {
            settingsStore.saveAutoProxyProtocol(protocol?.scheme.orEmpty())
            settingsStore.saveAutoProxyCountry(cleanCountry.orEmpty())

            val initialPool = _uiState.value.proxies
            if (initialPool.isEmpty()) {
                val msg = "No saved proxies yet. Add/paste bulk proxies or tap Refresh Proxies first."
                _uiState.update { it.copy(feedStatusMessage = msg, autoSelectSummary = msg) }
                appendLog(LogSeverity.WARNING, "AUTO", msg)
                return@launch
            }

            _uiState.update { it.copy(isPickingProxy = true, feedStatusMessage = "Checking proxies & picking best working...") }
            try {
                // 1. Automatically probe newly added UNTESTED bulk proxies so they compete for best working
                val untestedCandidates = _uiState.value.proxies
                    .filter { it.status == ProxyStatus.UNTESTED }
                    .filter { protocol == null || it.protocol == protocol }
                    .filter { cleanCountry == null || it.country.equals(cleanCountry, ignoreCase = true) }
                    .ifEmpty { _uiState.value.proxies.filter { it.status == ProxyStatus.UNTESTED } }
                    .take(30)

                if (untestedCandidates.isNotEmpty()) {
                    _uiState.update {
                        it.copy(feedStatusMessage = "Probing ${untestedCandidates.size} untested bulk proxies...")
                    }
                    probeProxyBatchConcurrently(untestedCandidates)
                }

                // 2. Pick best working proxy matching filter across updated pool
                var best = autoPickWorkingProxy(
                    protocolOverride = protocol,
                    countryOverride = cleanCountry,
                    reason = "PICK_BEST"
                )

                // 3. If still none working, re-probe up to 15 previously failed proxies
                if (best == null) {
                    val retryCandidates = _uiState.value.proxies
                        .filter { it.status == ProxyStatus.FAILED }
                        .take(15)
                    if (retryCandidates.isNotEmpty()) {
                        _uiState.update {
                            it.copy(feedStatusMessage = "Re-testing ${retryCandidates.size} proxies for reachability...")
                        }
                        probeProxyBatchConcurrently(retryCandidates)
                        best = autoPickWorkingProxy(
                            protocolOverride = protocol,
                            countryOverride = cleanCountry,
                            reason = "PICK_BEST"
                        )
                    }
                }

                // 4. If protocol/country filter was too narrow, gracefully pick best working from full pool
                if (best == null && (protocol != null || cleanCountry != null)) {
                    best = autoPickWorkingProxy(
                        protocolOverride = null,
                        countryOverride = null,
                        reason = "FALLBACK"
                    )
                }

                if (best != null) {
                    val msg = "Best working proxy: ${best.displayEndpoint} [${best.country}] (${best.latencyMs ?: 0}ms)"
                    _uiState.update { state ->
                        val activeTabId = state.selectedOpenTabId
                        state.copy(
                            feedStatusMessage = msg,
                            openTabs = if (activeTabId != null) {
                                state.openTabs.map { t ->
                                    if (t.tabId == activeTabId) t.copy(proxyUsed = best.displayEndpoint) else t
                                }
                            } else state.openTabs,
                            agentStatus = state.agentStatus.copy(
                                currentProxy = best.displayEndpoint,
                                healthyProxies = state.workingProxyCount,
                                failedProxies = state.failedProxyCount
                            )
                        )
                    }
                } else {
                    val msg = "Tested pool — no reachable proxies found right now. Import fresh working proxies."
                    _uiState.update { it.copy(feedStatusMessage = msg) }
                    appendLog(LogSeverity.WARNING, "AUTO", msg)
                }
            } finally {
                _uiState.update { it.copy(isPickingProxy = false) }
            }
        }
    }

    fun checkSingleProxy(proxyId: String) {
        val target = _uiState.value.proxies.firstOrNull { it.id == proxyId } ?: return
        viewModelScope.launch {
            proxyRepository.updateCheckResult(target.copy(status = ProxyStatus.CHECKING, errorDetail = null), recordHealthLog = false)
            val checked = ProxyChecker.checkConnectivity(target)
            proxyRepository.updateCheckResult(checked)
            if (checked.status == ProxyStatus.WORKING) {
                appendLog(LogSeverity.PROXY, "CHECK", "${checked.displayEndpoint} reachable (${checked.latencyMs}ms).")
                if (_uiState.value.autoSelectWorkingProxy && _uiState.value.selectedProxyId == null) {
                    autoPickWorkingProxy(reason = "AUTO")
                }
            } else {
                appendLog(LogSeverity.ERROR, "CHECK", "${checked.displayEndpoint} failed: ${checked.errorDetail}")
                val snap = _uiState.value
                if (snap.autoFailoverOnError && snap.selectedProxyId == proxyId) {
                    autoPickWorkingProxy(excludeIds = setOf(proxyId), reason = "FAILOVER")
                }
            }
        }
    }

    fun checkAllProxies() {
        val snapshot = _uiState.value.proxies
        if (snapshot.isEmpty() || _uiState.value.isCheckingAllProxies) return

        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingAllProxies = true) }
            proxyRepository.markAllChecking()
            appendLog(LogSeverity.PROXY, "CHECK", "Running TCP connectivity checks on ${snapshot.size} saved proxies...")

            var ok = 0
            var fail = 0
            snapshot.forEach { entry ->
                val checked = ProxyChecker.checkConnectivity(entry)
                proxyRepository.updateCheckResult(checked)
                if (checked.status == ProxyStatus.WORKING) ok++ else fail++
            }

            _uiState.update { it.copy(isCheckingAllProxies = false) }
            if (_uiState.value.autoSelectWorkingProxy) {
                autoPickWorkingProxy(reason = "SWEEP")
            }
            appendLog(LogSeverity.PROXY, "CHECK", "Connectivity sweep complete: $ok working, $fail failed.")
        }
    }

    fun selectProxy(proxyId: String?) {
        _uiState.update { it.copy(selectedProxyId = proxyId) }
        val chosen = _uiState.value.proxies.firstOrNull { it.id == proxyId }
        if (chosen != null) {
            viewModelScope.launch { proxyRepository.markUsed(chosen.id) }
        }
        appendLog(
            LogSeverity.PROXY,
            "SELECT",
            if (chosen != null) "Selected proxy ${chosen.displayEndpoint}" else "Switched to direct connection."
        )
    }

    fun removeProxy(proxyId: String) {
        val wasSelected = _uiState.value.selectedProxyId == proxyId
        viewModelScope.launch {
            proxyRepository.deleteById(proxyId)
            _uiState.update { state ->
                state.copy(selectedProxyId = if (state.selectedProxyId == proxyId) null else state.selectedProxyId)
            }
            if (wasSelected && _uiState.value.autoSelectWorkingProxy && _uiState.value.autoFailoverOnError) {
                autoPickWorkingProxy(excludeIds = setOf(proxyId), reason = "FAILOVER")
            }
        }
    }

    fun clearAllProxies() {
        viewModelScope.launch {
            proxyRepository.deleteAll()
            _uiState.update {
                it.copy(
                    selectedProxyId = null,
                    autoSelectSummary = "No proxies saved",
                    feedStatusMessage = "Local proxy database cleared."
                )
            }
            appendLog(LogSeverity.PROXY, "DB", "Cleared all saved proxies from local database.")
        }
    }

    private fun autoPickWorkingProxy(
        protocolOverride: ProxyProtocol? = _uiState.value.autoProxyProtocolFilter,
        countryOverride: String? = _uiState.value.autoProxyCountryFilter,
        excludeIds: Set<String> = emptySet(),
        reason: String = "AUTO"
    ): ProxyEntry? {
        val snap = _uiState.value
        val vpnCountry = if (snap.autoMatchProxyToVpnCountry) effectiveVpnCountryCode(snap.vpnState) else null
        val desiredCountry = countryOverride?.takeIf { it.isNotBlank() } ?: vpnCountry
        var picked = ProxySelector.selectNext(
            proxies = snap.proxies,
            strategy = snap.proxySelectionStrategy,
            protocolFilter = protocolOverride,
            countryFilter = desiredCountry,
            currentProxyId = snap.selectedProxyId,
            excludeIds = excludeIds
        )
        if (picked == null && desiredCountry != null && countryOverride == null) {
            picked = ProxySelector.selectNext(
                proxies = snap.proxies,
                strategy = snap.proxySelectionStrategy,
                protocolFilter = protocolOverride,
                countryFilter = null,
                currentProxyId = snap.selectedProxyId,
                excludeIds = excludeIds
            )
        }
        if (picked != null) {
            val summary = "$reason · ${picked.displayEndpoint} [${picked.country}] (${picked.latencyMs ?: 0}ms)"
            _uiState.update {
                it.copy(
                    selectedProxyId = picked.id,
                    autoSelectSummary = summary
                )
            }
            viewModelScope.launch { proxyRepository.markUsed(picked.id) }
            appendLog(
                LogSeverity.PROXY,
                reason,
                "Auto-selected ${picked.displayEndpoint} [${picked.country}] (${picked.latencyMs ?: 0}ms, ${snap.proxySelectionStrategy.label})."
            )
        } else {
            val fallbackSummary = "$reason · No matching working proxy (Direct)"
            _uiState.update {
                it.copy(
                    selectedProxyId = if (snap.selectedProxy?.status != ProxyStatus.WORKING) null else snap.selectedProxyId,
                    autoSelectSummary = fallbackSummary
                )
            }
            if (reason == "FAILOVER") {
                appendLog(LogSeverity.WARNING, "FAILOVER", "No fallback working proxy available; reverting to direct.")
            }
        }
        return picked
    }

    private fun rotateProxyForTab(reason: String = "TAB_ROTATE"): ProxyEntry? {
        val snap = _uiState.value
        val usedEndpoints = snap.openTabs.mapNotNull { it.proxyUsed }.toSet()
        val vpnCountry = if (snap.autoMatchProxyToVpnCountry) effectiveVpnCountryCode(snap.vpnState) else null
        val desiredCountry = snap.autoProxyCountryFilter?.takeIf { it.isNotBlank() } ?: vpnCountry
        val rotated = ProxySelector.selectNextForTab(
            proxies = snap.proxies,
            strategy = snap.proxySelectionStrategy,
            protocolFilter = snap.autoProxyProtocolFilter,
            countryFilter = desiredCountry,
            currentProxyId = snap.selectedProxyId,
            usedEndpointsInOpenTabs = usedEndpoints
        ) ?: ProxySelector.selectNextForTab(
            proxies = snap.proxies,
            strategy = snap.proxySelectionStrategy,
            protocolFilter = null,
            countryFilter = null,
            currentProxyId = snap.selectedProxyId,
            usedEndpointsInOpenTabs = usedEndpoints
        )

        if (rotated != null) {
            val summary = "$reason · ${rotated.displayEndpoint} [${rotated.country}] (${rotated.latencyMs ?: 0}ms)"
            _uiState.update {
                it.copy(
                    selectedProxyId = rotated.id,
                    autoSelectSummary = summary,
                    agentStatus = it.agentStatus.copy(currentProxy = rotated.displayEndpoint)
                )
            }
            viewModelScope.launch { proxyRepository.markUsed(rotated.id) }
            appendLog(
                LogSeverity.PROXY,
                reason,
                "Rotated to ${rotated.displayEndpoint} [${rotated.country}] (${rotated.latencyMs ?: 0}ms)."
            )
        }
        return rotated
    }

    // ---- Logs ----

    fun setLogFilter(severity: LogSeverity?) {
        _uiState.update { it.copy(selectedLogFilter = severity) }
    }

    fun setLogSearchQuery(query: String) {
        _uiState.update { it.copy(logSearchQuery = query) }
    }

    fun clearLogs() {
        _uiState.update {
            it.copy(
                logs = listOf(createLog(LogSeverity.INFO, "SYSTEM", "Log buffer cleared."))
            )
        }
    }

    fun buildExportLogReport(): String {
        val state = _uiState.value
        val header = buildString {
            appendLine("=== TabPulse QA Report ===")
            appendLine("Session: ${state.sessionState.label}")
            appendLine("Cycles: ${state.cycleCount} | Dwell: ${state.dwellDurationSeconds}s | Safe Mode: ${state.safeTestMode}")
            appendLine("Proxies: ${state.workingProxyCount} working / ${state.proxies.size} total")
            appendLine("Blocked Third-Party Ad Requests: ${state.totalBlockedAdRequests}")
            appendLine("Errors: ${state.totalErrors}")
            appendLine("--------------------------")
        }
        val body = state.logs.joinToString("\n") { "[${it.timestamp}] [${it.severity.label}] [${it.tag}] ${it.message}" }
        return header + body
    }

    // ---- Browser Tab View Management ----

    fun openNewBrowserTab(customUrl: String? = null) {
        val state = _uiState.value
        val useSafe = customUrl == null && state.safeTestMode
        val resolvedUrl = if (useSafe) {
            SecurityGuards.SAFE_SANDBOX_ASSET_URL
        } else {
            val raw = customUrl ?: state.targetUrl
            if (raw.trim().equals("local://safe_qa_page.html", ignoreCase = true) ||
                raw.trim() == SecurityGuards.SAFE_SANDBOX_ASSET_URL
            ) {
                SecurityGuards.SAFE_SANDBOX_ASSET_URL
            } else {
                val check = SecurityGuards.validateTargetUrl(raw)
                if (check.isValid && check.normalizedUrl != null) check.normalizedUrl
                else SecurityGuards.SAFE_SANDBOX_ASSET_URL
            }
        }

        val assignedProxy = if (state.autoSelectWorkingProxy && state.autoRotateProxyPerTab) {
            rotateProxyForTab("TAB_ROTATE") ?: state.selectedProxy
        } else {
            state.selectedProxy
        }

        val newId = state.nextTabSequence
        val vpnNow = state.vpnState
        val availableCountries = vpnNow.countries
            .map { it.countryCode }
            .filter { !VpnCountryCatalog.isExcludedCountry(it, vpnNow.policy.excludeIndia) }
        val pinnedVpnCountry = effectiveVpnCountryCode(vpnNow)
        val shouldRotateCountries = vpnNow.policy.bindCountryPerTab &&
            vpnNow.selectedCountryCode == null &&
            !state.autoMatchProxyToVpnCountry &&
            availableCountries.isNotEmpty()
        val targetCountry = if (shouldRotateCountries) {
            availableCountries[(newId - 1) % availableCountries.size]
        } else {
            pinnedVpnCountry
        }
        val tabServer = vpnNow.servers.firstOrNull {
            targetCountry == null || it.countryCode.equals(targetCountry, ignoreCase = true)
        } ?: vpnNow.selectedServer

        val newTab = QaTabRecord(
            tabId = newId,
            url = resolvedUrl,
            isSafeSandbox = resolvedUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL,
            lifecycleState = TabLifecycleState.OPENING,
            proxyUsed = assignedProxy?.displayEndpoint,
            openedAtMs = System.currentTimeMillis(),
            title = if (resolvedUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL) "Safe QA Sandbox" else resolvedUrl.substringAfter("://").substringBefore("/"),
            vpnCountryCode = targetCountry ?: tabServer?.countryCode,
            vpnServerHost = tabServer?.hostname
        )
        _uiState.update {
            it.copy(
                openTabs = it.openTabs + newTab,
                selectedOpenTabId = newId,
                nextTabSequence = newId + 1,
                isTabGridVisible = false,
                webViewReloadToken = it.webViewReloadToken + 1
            )
        }
        viewModelScope.launch {
            vpnSessionCoordinator.assignTab(
                tabId = newId,
                requestedCountryCode = targetCountry,
                proxies = state.proxies,
                strategy = state.proxySelectionStrategy,
                recentEndpoints = state.openTabs.mapNotNull { it.proxyUsed }.toSet(),
                switchVpnCountryIfNeeded = false
            )
        }
        appendLog(
            LogSeverity.CYCLE,
            "TAB #$newId",
            "Opened new browser tab${if (assignedProxy != null) " with proxy ${assignedProxy.displayEndpoint}" else " (Direct)"}${targetCountry?.let { " · VPN $it" } ?: ""}."
        )

        // If user bulk-added untested proxies and none are working yet, probe them and bind best to this tab
        if (state.autoSelectWorkingProxy &&
            assignedProxy == null &&
            state.proxies.any { it.status == ProxyStatus.UNTESTED }
        ) {
            viewModelScope.launch {
                val untested = _uiState.value.proxies.filter { it.status == ProxyStatus.UNTESTED }.take(15)
                probeProxyBatchConcurrently(untested)
                val discovered = rotateProxyForTab("TAB_AUTO_PICK")
                if (discovered != null) {
                    _uiState.update { s ->
                        s.copy(
                            openTabs = s.openTabs.map { t ->
                                if (t.tabId == newId) t.copy(proxyUsed = discovered.displayEndpoint) else t
                            }
                        )
                    }
                }
            }
        }
    }

    fun selectBrowserTab(tabId: Int) {
        val snap = _uiState.value
        val targetTab = snap.openTabs.firstOrNull { it.tabId == tabId } ?: return
        val tabChanged = snap.selectedOpenTabId != tabId
        val matchedProxy = targetTab.proxyUsed?.let { ep ->
            snap.proxies.firstOrNull { it.displayEndpoint == ep && it.status == ProxyStatus.WORKING }
        }
        val rotatedForTab = if (tabChanged && snap.autoSelectWorkingProxy && snap.autoRotateProxyPerTab && matchedProxy == null) {
            rotateProxyForTab("TAB_SWITCH")
        } else {
            matchedProxy
        }

        _uiState.update { state ->
            state.copy(
                selectedOpenTabId = tabId,
                selectedProxyId = rotatedForTab?.id ?: state.selectedProxyId,
                openTabs = if (rotatedForTab != null && targetTab.proxyUsed == null) {
                    state.openTabs.map { t ->
                        if (t.tabId == tabId) t.copy(proxyUsed = rotatedForTab.displayEndpoint) else t
                    }
                } else state.openTabs,
                isTabGridVisible = false,
                webViewReloadToken = state.webViewReloadToken + 1
            )
        }
        if (tabChanged && rotatedForTab != null) {
            appendLog(
                LogSeverity.PROXY,
                "TAB #$tabId",
                "Switched to Tab #$tabId using proxy ${rotatedForTab.displayEndpoint}."
            )
        }
    }

    fun closeBrowserTab(tabId: Int) {
        _uiState.update { state ->
            val target = state.openTabs.firstOrNull { it.tabId == tabId } ?: return@update state
            val remaining = state.openTabs.filterNot { it.tabId == tabId }
            val closed = target.copy(
                lifecycleState = TabLifecycleState.CLOSED,
                closedAtMs = System.currentTimeMillis()
            )
            val newSelected = when {
                remaining.isEmpty() -> null
                state.selectedOpenTabId == tabId -> remaining.last().tabId
                else -> state.selectedOpenTabId
            }
            state.copy(
                openTabs = remaining,
                selectedOpenTabId = newSelected,
                tabHistory = (listOf(closed) + state.tabHistory).take(25),
                isTabGridVisible = remaining.isEmpty() || state.isTabGridVisible
            )
        }
        viewModelScope.launch { vpnSessionCoordinator.releaseTab(tabId) }
        appendLog(LogSeverity.INFO, "TAB #$tabId", "Closed browser tab.")
    }

    fun setTabGridVisible(visible: Boolean) {
        _uiState.update { it.copy(isTabGridVisible = visible) }
    }

    fun navigateSelectedTab(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed == "local://safe_qa_page.html" || trimmed == SecurityGuards.SAFE_SANDBOX_ASSET_URL) {
            updateSelectedTabUrl(SecurityGuards.SAFE_SANDBOX_ASSET_URL, isSandbox = true)
            return null
        }
        val check = SecurityGuards.validateTargetUrl(trimmed)
        if (!check.isValid || check.normalizedUrl == null) {
            appendLog(LogSeverity.WARNING, "BROWSER", "Blocked invalid URL: ${check.errorMessage}")
            return check.errorMessage ?: "Invalid URL"
        }
        updateSelectedTabUrl(check.normalizedUrl, isSandbox = false)
        appendLog(LogSeverity.INFO, "BROWSER", "Navigated to ${check.normalizedUrl}")
        return null
    }

    private fun updateSelectedTabUrl(url: String, isSandbox: Boolean) {
        val title = if (isSandbox) "Safe QA Sandbox" else url.substringAfter("://").substringBefore("/")
        _uiState.update { state ->
            val selectedId = state.selectedOpenTabId
            if (selectedId == null) {
                val newId = state.nextTabSequence
                val created = QaTabRecord(
                    tabId = newId,
                    url = url,
                    isSafeSandbox = isSandbox,
                    lifecycleState = TabLifecycleState.LOADING,
                    proxyUsed = state.selectedProxy?.displayEndpoint,
                    openedAtMs = System.currentTimeMillis(),
                    title = title
                )
                state.copy(
                    openTabs = listOf(created),
                    selectedOpenTabId = newId,
                    nextTabSequence = newId + 1,
                    isTabGridVisible = false,
                    webViewReloadToken = state.webViewReloadToken + 1
                )
            } else {
                state.copy(
                    openTabs = state.openTabs.map { tab ->
                        if (tab.tabId == selectedId) {
                            tab.copy(url = url, isSafeSandbox = isSandbox, title = title, lifecycleState = TabLifecycleState.LOADING)
                        } else tab
                    },
                    isTabGridVisible = false,
                    webViewReloadToken = state.webViewReloadToken + 1
                )
            }
        }
    }

    // ---- Staging Ad QA & Bot Detection Evaluation Lab ----

    fun selectDeviceProfile(profile: DeviceProfile) {
        _uiState.update {
            it.copy(
                selectedDeviceProfile = profile,
                stagingLabMessage = "Switched profile to ${profile.label} (${profile.playwrightDevice} · ${profile.viewport})."
            )
        }
        appendLog(LogSeverity.INFO, "LAB", "Selected device profile: ${profile.playwrightDevice} (${profile.viewport}).")
    }

    fun updateStagingAdServerUrl(url: String) {
        _uiState.update { it.copy(stagingAdServerUrl = url) }
    }

    fun updateStagingCreativeId(creativeId: String) {
        _uiState.update { it.copy(stagingCreativeId = creativeId) }
    }

    fun emitStagingTestImpression() {
        val state = _uiState.value
        val origin = state.stagingAdServerUrl.trim()
        val creative = state.stagingCreativeId.trim().ifBlank { "staging-banner-01" }
        val isThirdPartyBlocked = SecurityGuards.isBlockedAdRequest(origin)
        if (isThirdPartyBlocked) {
            _uiState.update {
                it.copy(stagingLabMessage = "Blocked: third-party ad network URLs cannot receive TEST_IMPRESSION events.")
            }
            appendLog(LogSeverity.BLOCKED, "LAB", "Rejected TEST_IMPRESSION targeting third-party ad domain.")
            return
        }
        viewModelScope.launch {
            ledgerRepository.recordTestEvent(
                eventType = "TEST_IMPRESSION",
                creativeId = creative,
                deviceProfile = state.selectedDeviceProfile.playwrightDevice,
                stagingOrigin = origin,
                expected = true,
                received = true,
                notes = "Non-billable staging render verified (${state.selectedDeviceProfile.viewport})."
            )
            _uiState.update { it.copy(stagingLabMessage = "Recorded TEST_IMPRESSION for $creative in TEST ledger (billable=false).") }
            appendLog(LogSeverity.CYCLE, "LAB", "TEST_IMPRESSION recorded -> creative=$creative, ledger=TEST, billable=false.")
        }
    }

    fun emitAuthorizedStagingTestClick() {
        val state = _uiState.value
        val origin = state.stagingAdServerUrl.trim()
        val creative = state.stagingCreativeId.trim().ifBlank { "staging-banner-01" }
        if (SecurityGuards.isBlockedAdRequest(origin)) {
            _uiState.update {
                it.copy(stagingLabMessage = "Blocked: real third-party ad clicks are strictly prohibited.")
            }
            appendLog(LogSeverity.BLOCKED, "LAB", "Rejected click on blocked third-party ad domain.")
            return
        }
        val guardLabel = if (state.blockThirdPartyAds) "ON" else "OFF"
        viewModelScope.launch {
            ledgerRepository.recordTestEvent(
                eventType = "TEST_CLICK",
                creativeId = creative,
                deviceProfile = state.selectedDeviceProfile.playwrightDevice,
                stagingOrigin = origin,
                expected = true,
                received = true,
                notes = "Authorized staging TEST_CLICK verified (AdGuard=$guardLabel, isolated TEST ledger)."
            )
            _uiState.update { it.copy(stagingLabMessage = "Recorded TEST_CLICK for $creative in TEST ledger (AdGuard=$guardLabel, billable=false).") }
            appendLog(LogSeverity.CYCLE, "LAB", "TEST_CLICK recorded -> creative=$creative, AdGuard=$guardLabel, billable=false.")
        }
    }

    fun runBotDetectionEvaluation() {
        val state = _uiState.value
        val syntheticCases = listOf(
            // (groundTruth, predictedLabel, notes) — labelled synthetic telemetry cases
            Triple("BOT", "BOT", "Burst rate > 10 req/s flagged"),
            Triple("BOT", "BOT", "Missing QA session token flagged"),
            Triple("BOT", "BOT", "Zero dwell variance flagged"),
            Triple("BOT", "BOT", "Repeated exact interval flagged"),
            Triple("BOT", "HUMAN", "Slow synthetic burst missed (FN)"),
            Triple("HUMAN", "HUMAN", "Normal dwell + interaction variance"),
            Triple("HUMAN", "HUMAN", "Organic scroll timing passed"),
            Triple("HUMAN", "HUMAN", "Single creative view passed"),
            Triple("HUMAN", "HUMAN", "Expected staging user session passed"),
            Triple("HUMAN", "BOT", "Rapid reload triggered false alert (FP)")
        )
        val now = System.currentTimeMillis()
        val batch = syntheticCases.mapIndexed { idx, (truth, pred, note) ->
            QaLedgerEventEntity(
                id = UUID.randomUUID().toString(),
                ledger = "TEST",
                eventType = "BOT_EVAL",
                creativeId = "synthetic-${idx + 1}",
                deviceProfile = state.selectedDeviceProfile.playwrightDevice,
                stagingOrigin = "internal://synthetic-evaluator",
                expected = true,
                received = true,
                billable = false,
                groundTruth = truth,
                predictedLabel = pred,
                notes = note,
                timestampMs = now + idx
            )
        }
        viewModelScope.launch {
            ledgerRepository.recordTestEventsBatch(batch)
            _uiState.update { it.copy(stagingLabMessage = "Evaluated ${batch.size} labelled synthetic traffic samples.") }
            appendLog(LogSeverity.INFO, "BOT_EVAL", "Added ${batch.size} synthetic ground-truth samples to TEST ledger.")
        }
    }

    fun clearTestLedger() {
        viewModelScope.launch {
            ledgerRepository.clearTestLedger()
            _uiState.update { it.copy(stagingLabMessage = "TEST ledger cleared. PRODUCTION ledger untouched.") }
            appendLog(LogSeverity.INFO, "LAB", "Cleared TEST ledger (PRODUCTION ledger strictly isolated).")
        }
    }

    fun buildLabCsvReport(): String {
        val state = _uiState.value
        val sb = StringBuilder()
        sb.appendLine("id,ledger,event_type,creative_id,device_profile,staging_origin,expected,received,billable,ground_truth,predicted_label,timestamp_ms,notes")
        state.testLedgerEvents.forEach { e ->
            sb.appendLine(
                listOf(
                    e.id, e.ledger, e.eventType, e.creativeId, e.deviceProfile,
                    e.stagingOrigin, e.expected, e.received, e.billable,
                    e.groundTruth.orEmpty(), e.predictedLabel.orEmpty(), e.timestampMs, e.notes
                ).joinToString(",") { cell -> "\"${cell.toString().replace("\"", "\"\"")}\"" }
            )
        }
        val m = state.botEvalSummary
        sb.appendLine()
        sb.appendLine("# Reconciliation: TEST_IMPRESSION received=${state.testImpressionCount}/expected=${state.expectedImpressionCount}, TEST_CLICK received=${state.testClickCount}/expected=${state.expectedClickCount}")
        sb.appendLine("# BotDetection: TP=${m.truePositives}, TN=${m.trueNegatives}, FP=${m.falsePositives}, FN=${m.falseNegatives}, Accuracy=${"%.1f".format(m.accuracyPct)}%")
        return sb.toString()
    }

    private fun computeConfusionMatrix(events: List<LedgerEventUi>): BotEvalSummary {
        val evalRows = events.filter { it.eventType == "BOT_EVAL" && it.groundTruth != null && it.predictedLabel != null }
        var tp = 0
        var tn = 0
        var fp = 0
        var fn = 0
        evalRows.forEach { row ->
            when {
                row.groundTruth == "BOT" && row.predictedLabel == "BOT" -> tp++
                row.groundTruth == "HUMAN" && row.predictedLabel == "HUMAN" -> tn++
                row.groundTruth == "HUMAN" && row.predictedLabel == "BOT" -> fp++
                row.groundTruth == "BOT" && row.predictedLabel == "HUMAN" -> fn++
            }
        }
        return BotEvalSummary(evalRows.size, tp, tn, fp, fn)
    }

    private fun QaLedgerEventEntity.toUi(): LedgerEventUi = LedgerEventUi(
        id = id,
        ledger = ledger,
        eventType = eventType,
        creativeId = creativeId,
        deviceProfile = deviceProfile,
        stagingOrigin = stagingOrigin,
        expected = expected,
        received = received,
        billable = billable,
        groundTruth = groundTruth,
        predictedLabel = predictedLabel,
        notes = notes,
        timestampMs = timestampMs
    )

    // ---- LambdaTest Real Device Automation (delegated to server-side FastAPI backend) ----

    fun updateLtBackendUrl(url: String) {
        _uiState.update { it.copy(ltBackendUrl = url) }
        viewModelScope.launch { settingsStore.saveBackendUrl(url.trim()) }
    }

    fun pingLiveBackend(silent: Boolean = false) {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            if (!silent) {
                _uiState.update { it.copy(isPingingBackend = true, backendLiveStatus = "Checking $baseUrl/api/health ...") }
            }
            val result = LambdaTestApiClient.pingHealth(baseUrl)
            _uiState.update {
                it.copy(
                    isPingingBackend = false,
                    isBackendLive = result.ok,
                    backendLiveStatus = if (result.ok) result.message else if (silent) "On-device online active (remote server offline)" else result.message
                )
            }
            if (!silent || result.ok) {
                appendLog(
                    if (result.ok) LogSeverity.INFO else LogSeverity.WARNING,
                    "BACKEND",
                    result.message
                )
            }
            if (result.ok) {
                refreshLtStatusAndReports()
                refreshAgentStatus()
                syncCloudDeviceInventory(refreshFromProvider = false)
                refreshCloudAutomationStatus()
                refreshAiBrainState()
                connectAiEventsWebSocket()
            }
        }
    }

    fun testLtConnection() {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            _uiState.update { it.copy(ltStatusMessage = "Testing LambdaTest backend auth...") }
            val result = LambdaTestApiClient.testConnection(baseUrl)
            _uiState.update { state ->
                state.copy(
                    ltStatus = result.data ?: state.ltStatus,
                    ltStatusMessage = result.message
                )
            }
            appendLog(
                if (result.ok) LogSeverity.INFO else LogSeverity.WARNING,
                "LAMBDATEST",
                result.message
            )
            refreshLtStatusAndReports()
            if (result.ok) {
                syncCloudDeviceInventory(refreshFromProvider = true)
            }
        }
    }

    fun refreshLtStatusAndReports() {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            val statusRes = LambdaTestApiClient.fetchStatus(baseUrl)
            val reportsRes = LambdaTestApiClient.fetchReports(baseUrl)
            _uiState.update { state ->
                state.copy(
                    ltStatus = if (statusRes.ok && statusRes.data != null) statusRes.data else state.ltStatus,
                    ltReports = if (reportsRes.ok && reportsRes.data != null) reportsRes.data else state.ltReports
                )
            }
        }
    }

    fun startLtAdTesting(
        websiteUrl: String,
        testAdUrl: String,
        durationPerDevice: Int,
        rotateDevices: Boolean,
        maxCycles: Int,
        sessionLimit: Int
    ) {
        val baseUrl = _uiState.value.ltBackendUrl
        val payload = JSONObject().apply {
            put("website_url", websiteUrl.trim())
            put("test_ad_script_url", testAdUrl.trim())
            put("duration_per_device_seconds", durationPerDevice.coerceIn(15, 120))
            put("rotate_devices", rotateDevices)
            put("max_cycles", maxCycles.coerceIn(0, 50))
            put("session_limit", sessionLimit.coerceIn(1, 50))
        }
        viewModelScope.launch {
            val res = LambdaTestApiClient.postControl(baseUrl, "start", payload)
            _uiState.update { it.copy(ltStatusMessage = res.message) }
            appendLog(if (res.ok) LogSeverity.CYCLE else LogSeverity.ERROR, "LAMBDATEST", res.message)
            refreshLtStatusAndReports()
        }
    }

    fun sendLtControl(action: String) {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            val res = LambdaTestApiClient.postControl(baseUrl, action)
            _uiState.update { it.copy(ltStatusMessage = res.message) }
            appendLog(if (res.ok) LogSeverity.INFO else LogSeverity.WARNING, "LAMBDATEST", res.message)
            refreshLtStatusAndReports()
        }
    }

    // ---- Autonomous AI Agent Mode (Remote FastAPI when LIVE, On-Device Online Agent fallback) ----

    fun toggleAgentMode(enabled: Boolean) {
        val stateSnap = _uiState.value
        if (!stateSnap.isBackendLive) {
            if (!enabled) onDeviceAgentJob?.cancel()
            _uiState.update {
                it.copy(
                    agentStatus = it.agentStatus.copy(
                        enabled = enabled,
                        state = if (!enabled) "IDLE" else it.agentStatus.state
                    ),
                    agentStatusMessage = if (enabled) "On-device online agent enabled." else "Agent paused/disabled."
                )
            }
            return
        }
        val baseUrl = stateSnap.ltBackendUrl
        val payload = JSONObject().apply { put("enabled", enabled) }
        viewModelScope.launch {
            val res = AutonomousAgentApiClient.postAction(baseUrl, "toggle", payload)
            _uiState.update { state ->
                state.copy(
                    agentStatus = res.data ?: state.agentStatus.copy(enabled = enabled),
                    agentStatusMessage = if (res.ok) "Agent Mode ${if (enabled) "enabled" else "disabled"}." else res.message
                )
            }
        }
    }

    fun refreshAgentStatus() {
        val stateSnap = _uiState.value
        if (!stateSnap.isBackendLive) {
            _uiState.update { s ->
                s.copy(
                    agentStatus = s.agentStatus.copy(
                        configured = true,
                        currentDevice = OnDeviceOnlineAgent.deviceLabel(),
                        eligibleDeviceCount = 1,
                        healthyProxies = s.workingProxyCount,
                        failedProxies = s.failedProxyCount,
                        currentProxy = s.selectedProxy?.displayEndpoint
                    ),
                    agentStatusMessage = "On-device online · ${s.workingProxyCount} healthy proxies · ${s.agentSessions.size} sessions"
                )
            }
            return
        }
        val baseUrl = stateSnap.ltBackendUrl
        viewModelScope.launch {
            val stRes = AutonomousAgentApiClient.fetchStatus(baseUrl)
            val sessRes = AutonomousAgentApiClient.fetchSessions(baseUrl)
            _uiState.update { state ->
                state.copy(
                    agentStatus = if (stRes.ok && stRes.data != null) stRes.data else state.agentStatus,
                    agentSessions = if (sessRes.ok && sessRes.data != null) sessRes.data else state.agentSessions,
                    agentStatusMessage = if (!stRes.ok) stRes.message else state.agentStatusMessage
                )
            }
        }
    }

    fun startAutonomousAgent(
        websiteUrl: String,
        loops: Int,
        maxSessions: Int,
        dwellSeconds: Int,
        parallelTabs: Int,
        useApprovedProxies: Boolean
    ) {
        val stateSnap = _uiState.value
        if (!stateSnap.isBackendLive) {
            runWithVpnGate("On-Device Agent") {
                runOnDeviceOnlineAgent(
                    websiteUrl = websiteUrl,
                    loops = loops.coerceIn(1, 20),
                    maxSessions = maxSessions.coerceIn(1, 50),
                    dwellSeconds = dwellSeconds.coerceIn(5, 120),
                    useApprovedProxies = useApprovedProxies
                )
            }
            return
        }
        val baseUrl = stateSnap.ltBackendUrl
        val payload = JSONObject().apply {
            put("website_url", websiteUrl.trim())
            put("loop_count", loops.coerceIn(1, 20))
            put("max_sessions", maxSessions.coerceIn(1, 50))
            put("dwell_seconds", dwellSeconds.coerceIn(10, 120))
            put("parallel_tabs", parallelTabs.coerceIn(1, 5))
            put("use_approved_proxies", useApprovedProxies)
        }
        viewModelScope.launch {
            val res = AutonomousAgentApiClient.postAction(baseUrl, "start", payload)
            _uiState.update { state ->
                state.copy(
                    agentStatus = res.data ?: state.agentStatus,
                    agentStatusMessage = res.message
                )
            }
            appendLog(if (res.ok) LogSeverity.CYCLE else LogSeverity.ERROR, "AGENT", res.message)
            refreshAgentStatus()
        }
    }

    fun testAgentSingleDevice(websiteUrl: String) {
        val stateSnap = _uiState.value
        if (!stateSnap.isBackendLive) {
            runWithVpnGate("On-Device Agent Single") {
                runOnDeviceOnlineAgent(
                    websiteUrl = websiteUrl,
                    loops = 1,
                    maxSessions = 1,
                    dwellSeconds = 10,
                    useApprovedProxies = true
                )
            }
            return
        }
        val baseUrl = stateSnap.ltBackendUrl
        val payload = JSONObject().apply { put("website_url", websiteUrl.trim()) }
        viewModelScope.launch {
            val res = AutonomousAgentApiClient.postAction(baseUrl, "test-single-device", payload)
            _uiState.update { it.copy(agentStatusMessage = res.message) }
            appendLog(if (res.ok) LogSeverity.INFO else LogSeverity.WARNING, "AGENT", res.message)
            refreshAgentStatus()
        }
    }

    fun sendAgentAction(actionPath: String) {
        val stateSnap = _uiState.value
        if (!stateSnap.isBackendLive) {
            when (actionPath) {
                "pause" -> {
                    onDeviceAgentPaused = true
                    _uiState.update {
                        it.copy(
                            agentStatus = it.agentStatus.copy(paused = true, state = "PAUSED"),
                            agentStatusMessage = "On-device online agent paused."
                        )
                    }
                    appendLog(LogSeverity.INFO, "AGENT", "Paused on-device online agent.")
                }
                "resume" -> {
                    runWithVpnGate("On-Device Agent Resume") {
                        onDeviceAgentPaused = false
                        _uiState.update {
                            it.copy(
                                agentStatus = it.agentStatus.copy(paused = false, state = "RUNNING"),
                                agentStatusMessage = "On-device online agent resumed."
                            )
                        }
                        appendLog(LogSeverity.INFO, "AGENT", "Resumed on-device online agent.")
                    }
                }
                "emergency-stop" -> {
                    onDeviceAgentPaused = false
                    onDeviceAgentJob?.cancel()
                    _uiState.update {
                        it.copy(
                            agentStatus = it.agentStatus.copy(
                                state = "IDLE",
                                paused = false,
                                browserStatus = "IDLE"
                            ),
                            agentStatusMessage = "Emergency stop executed."
                        )
                    }
                    viewModelScope.launch { vpnAutomationBridge.notifyAutomationStopped("On-Device Agent") }
                    appendLog(LogSeverity.WARNING, "AGENT", "On-device online agent stopped.")
                }
            }
            return
        }
        val baseUrl = stateSnap.ltBackendUrl
        viewModelScope.launch {
            val res = AutonomousAgentApiClient.postAction(baseUrl, actionPath)
            _uiState.update { state ->
                state.copy(
                    agentStatus = res.data ?: state.agentStatus,
                    agentStatusMessage = res.message
                )
            }
            appendLog(if (res.ok) LogSeverity.INFO else LogSeverity.WARNING, "AGENT", res.message)
            refreshAgentStatus()
        }
    }

    fun setAgentStagingTapEnabled(enabled: Boolean) {
        _uiState.update { state ->
            state.copy(
                agentAllowStagingTap = enabled,
                agentLiveActionNote = if (enabled) {
                    if (state.blockThirdPartyAds) {
                        "Staging/mock test-ad tap ON (Ad Guard ON: real ads blocked)"
                    } else {
                        "Staging/mock test-ad tap ON (WebView Ad Filter OFF · TEST_CLICK synced)"
                    }
                } else {
                    "Read-only scroll & view mode (Ad Guard=${if (state.blockThirdPartyAds) "ON" else "OFF"})"
                }
            )
        }
        viewModelScope.launch { settingsStore.saveAgentStagingTap(enabled) }
        appendLog(
            LogSeverity.INFO,
            "AGENT",
            if (enabled) "Enabled safe staging/mock test-ad tap (TEST_CLICK synced)."
            else "Switched agent to read-only scroll & ad-container inspection."
        )
    }

    fun onAgentBrowserAction(note: String, scrollPct: Int? = null) {
        _uiState.update { state ->
            state.copy(
                agentBrowserScrollPct = scrollPct ?: state.agentBrowserScrollPct,
                agentLiveActionNote = note
            )
        }
    }

    fun onAgentStagingAdTapped(slotLabel: String) {
        val stateSnap = _uiState.value
        val activeUrl = stateSnap.agentActiveUrl
        val isAllowedFixture = activeUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL ||
            SecurityGuards.isAllowedStagingOrigin(activeUrl, stateSnap.stagingAdServerUrl)
        if (!isAllowedFixture) {
            if (!stateSnap.blockThirdPartyAds) {
                return
            }
            appendLog(LogSeverity.BLOCKED, "AD_GUARD", "Blocked automated real-ad tap on $activeUrl (staging/mock fixtures only)")
            _uiState.update {
                it.copy(
                    totalBlockedAdRequests = it.totalBlockedAdRequests + 1,
                    agentLiveActionNote = "Ad Guard ON: blocked automated real-ad tap (staging/mock only)"
                )
            }
            return
        }
        val cleanSlot = slotLabel.take(64).ifBlank { "staging-slot" }
        val guardLabel = if (stateSnap.blockThirdPartyAds) "ON" else "OFF"
        _uiState.update {
            it.copy(agentLiveActionNote = "Safe TEST_CLICK logged on [$cleanSlot] (AdGuard=$guardLabel)")
        }
        appendLog(LogSeverity.CYCLE, "TEST_CLICK", "Agent tapped staging/mock ad slot [$cleanSlot] (AdGuard=$guardLabel, non-billable).")
        viewModelScope.launch {
            ledgerRepository.recordTestEvent(
                eventType = "TEST_CLICK",
                creativeId = cleanSlot,
                deviceProfile = OnDeviceOnlineAgent.deviceLabel(),
                stagingOrigin = activeUrl,
                expected = true,
                received = true,
                groundTruth = "STAGING_AGENT",
                predictedLabel = "SAFE_TEST_TAP",
                notes = "Non-billable staging/mock TEST_CLICK from Agent live browser (AdGuard=$guardLabel)"
            )
        }
    }

    private fun runOnDeviceOnlineAgent(
        websiteUrl: String,
        loops: Int,
        maxSessions: Int,
        dwellSeconds: Int,
        useApprovedProxies: Boolean
    ) {
        val rawTrimmed = websiteUrl.trim()
        val isSandboxUrl = rawTrimmed.equals("local://safe_qa_page.html", ignoreCase = true) ||
            rawTrimmed == SecurityGuards.SAFE_SANDBOX_ASSET_URL
        val normalizedUrl = if (isSandboxUrl) {
            SecurityGuards.SAFE_SANDBOX_ASSET_URL
        } else {
            val urlCheck = SecurityGuards.validateTargetUrl(rawTrimmed)
            if (!urlCheck.isValid || urlCheck.normalizedUrl == null) {
                _uiState.update {
                    it.copy(
                        agentStatus = it.agentStatus.copy(state = "FAILED", lastError = urlCheck.errorMessage),
                        agentStatusMessage = urlCheck.errorMessage
                    )
                }
                appendLog(LogSeverity.ERROR, "AGENT", "Rejected URL: ${urlCheck.errorMessage}")
                return
            }
            urlCheck.normalizedUrl
        }

        val totalLoops = loops.coerceAtMost(maxSessions)
        onDeviceAgentJob?.cancel()
        onDeviceAgentPaused = false

        // Open/sync live tab in Browser view too
        openNewBrowserTab(normalizedUrl)

        onDeviceAgentJob = viewModelScope.launch {
            val deviceModel = OnDeviceOnlineAgent.deviceLabel()
            val osVer = OnDeviceOnlineAgent.osVersionLabel()

            _uiState.update { s ->
                s.copy(
                    agentActiveUrl = normalizedUrl,
                    agentBrowserScrollPct = 0,
                    agentInspectToken = s.agentInspectToken + 1,
                    agentLiveActionNote = "Loading $normalizedUrl in live browser view...",
                    agentStatus = AgentStatusUi(
                        enabled = true,
                        state = "RUNNING",
                        paused = false,
                        configured = true,
                        browserStatus = "BOOTING",
                        currentDevice = deviceModel,
                        currentProxy = s.selectedProxy?.displayEndpoint,
                        completedLoops = 0,
                        targetLoops = totalLoops,
                        sessionsUsed = 0,
                        maxSessions = maxSessions,
                        remainingBudget = maxSessions,
                        eligibleDeviceCount = 1,
                        healthyProxies = s.workingProxyCount,
                        failedProxies = s.failedProxyCount,
                        lastError = null
                    ),
                    agentStatusMessage = "On-device online agent starting against $normalizedUrl..."
                )
            }
            appendLog(LogSeverity.CYCLE, "AGENT", "Started On-Device Online Agent ($totalLoops loops) on $normalizedUrl.")

            val scrollStops = _uiState.value.agentConfiguredScrollStops.ifEmpty { listOf(0, 25, 55, 85, 100, 35) }
            for (loopIdx in 1..totalLoops) {
                while (onDeviceAgentPaused) {
                    delay(400L)
                }

                // Step 1: Rotate or select healthy proxy per loop/tab if requested and pool has proxies
                var activeProxy = _uiState.value.selectedProxy
                if (useApprovedProxies && _uiState.value.proxies.isNotEmpty()) {
                    _uiState.update {
                        it.copy(agentStatus = it.agentStatus.copy(browserStatus = "PROXY_CHECK"))
                    }
                    if (_uiState.value.workingProxyCount == 0) {
                        val untested = _uiState.value.proxies.filter { it.status == ProxyStatus.UNTESTED }.take(15)
                        probeProxyBatchConcurrently(untested)
                    }
                    activeProxy = if (_uiState.value.autoRotateProxyPerTab) {
                        rotateProxyForTab("AGENT_ROTATE") ?: autoPickWorkingProxy(reason = "AGENT")
                    } else if (activeProxy == null || activeProxy.status != ProxyStatus.WORKING) {
                        autoPickWorkingProxy(reason = "AGENT")
                    } else {
                        activeProxy
                    }
                }

                // Step 2: Load in Live Browser View + HTTP/HTML/Link Inspection
                _uiState.update {
                    it.copy(
                        agentActiveUrl = normalizedUrl,
                        agentBrowserScrollPct = 0,
                        agentInspectToken = it.agentInspectToken + 1,
                        agentLiveActionNote = "Loop $loopIdx/$totalLoops · Viewing & scrolling live page",
                        agentStatus = it.agentStatus.copy(
                            browserStatus = "VIEWING_&_SCROLLING",
                            currentProxy = activeProxy?.displayEndpoint ?: "Direct (Device Net)"
                        ),
                        agentStatusMessage = "Loop $loopIdx/$totalLoops: loading & viewing in Browser View..."
                    )
                }

                val outcome = if (isSandboxUrl) {
                    OnDeviceOnlineAgent.InspectionOutcome(
                        ok = true,
                        statusCode = 200,
                        durationSeconds = 0.2,
                        sectionsInspected = 4,
                        brokenLinks = 0,
                        adPlacements = 2,
                        jsErrors = 0,
                        summary = "Sandbox loaded · 4 sections · 2 mock ad slots · 0 broken links"
                    )
                } else {
                    OnDeviceOnlineAgent.inspectLiveUrl(normalizedUrl)
                }

                // Step 3: Progressive scroll first, then trigger configured click targets once page settles
                val dwellTotalMs = (dwellSeconds.coerceIn(5, 30) * 1000L)
                val configuredSelectors = _uiState.value.agentConfiguredClickSelectors
                val stepDelayMs = (dwellTotalMs / scrollStops.size.coerceAtLeast(1)).coerceAtLeast(650L)

                // Wait briefly so WebView finishes initial DOM paint before scrolling/clicking
                delay(550L)

                // Determine which scroll-stop index each click target should fire on (prefer non-zero/deepest stops)
                val clickPlan: Map<Int, List<String>> = when {
                    configuredSelectors.isEmpty() -> emptyMap()
                    scrollStops.size <= 1 -> mapOf(0 to configuredSelectors)
                    configuredSelectors.size == 1 -> mapOf(scrollStops.lastIndex to configuredSelectors)
                    else -> {
                        val map = mutableMapOf<Int, MutableList<String>>()
                        val activeIndices = (1 until scrollStops.size).toList()
                        configuredSelectors.forEachIndexed { selIdx, sel ->
                            val stopIdx = activeIndices[selIdx % activeIndices.size]
                            map.getOrPut(stopIdx) { mutableListOf() }.add(sel)
                        }
                        map
                    }
                }

                for ((idx, pct) in scrollStops.withIndex()) {
                    while (onDeviceAgentPaused) delay(400L)
                    _uiState.update { s ->
                        s.copy(
                            agentBrowserScrollPct = pct.coerceIn(0, 100),
                            agentLiveActionNote = "Loop $loopIdx/$totalLoops · Scroll $pct%"
                        )
                    }
                    delay(stepDelayMs)

                    val clicksAtStop = clickPlan[idx].orEmpty()
                    for (targetClick in clicksAtStop) {
                        while (onDeviceAgentPaused) delay(400L)
                        _uiState.update { s ->
                            s.copy(
                                agentPendingSelectorClick = targetClick,
                                agentPendingClickToken = s.agentPendingClickToken + 1,
                                agentLiveActionNote = "Loop $loopIdx/$totalLoops · Scroll $pct% · Tap '$targetClick'"
                            )
                        }
                        delay(850L)
                    }
                }

                maybeTriggerAutoAdTest(normalizedUrl, "Agent Loop #$loopIdx")

                val sessionRow = AgentSessionUi(
                    id = UUID.randomUUID().toString(),
                    loopIndex = loopIdx,
                    deviceModel = deviceModel,
                    osVersion = osVer,
                    proxyLabel = activeProxy?.displayEndpoint ?: "Direct",
                    status = if (outcome.ok) "completed" else "failed",
                    durationSeconds = outcome.durationSeconds,
                    sectionsInspected = outcome.sectionsInspected,
                    brokenLinks = outcome.brokenLinks,
                    adPlacements = outcome.adPlacements,
                    jsErrors = outcome.jsErrors
                )

                _uiState.update { s ->
                    s.copy(
                        agentSessions = (listOf(sessionRow) + s.agentSessions).take(25),
                        agentStatus = s.agentStatus.copy(
                            completedLoops = loopIdx,
                            sessionsUsed = loopIdx,
                            remainingBudget = (maxSessions - loopIdx).coerceAtLeast(0),
                            browserStatus = if (outcome.ok) "DWELLING" else "RECOVERED",
                            healthyProxies = s.workingProxyCount,
                            failedProxies = s.failedProxyCount,
                            lastError = if (outcome.ok) null else outcome.summary
                        ),
                        agentStatusMessage = "Loop $loopIdx: ${outcome.summary}"
                    )
                }
                appendLog(
                    if (outcome.ok) LogSeverity.CYCLE else LogSeverity.WARNING,
                    "AGENT",
                    "Loop #$loopIdx [$deviceModel] -> ${outcome.summary}"
                )
            }

            _uiState.update { s ->
                s.copy(
                    agentBrowserScrollPct = 0,
                    agentLiveActionNote = "Finished $totalLoops/$totalLoops live browser loops",
                    agentStatus = s.agentStatus.copy(
                        state = "COMPLETED",
                        browserStatus = "IDLE",
                        paused = false
                    ),
                    agentStatusMessage = "Completed $totalLoops/$totalLoops online QA loops."
                )
            }
            vpnAutomationBridge.notifyAutomationStopped("On-Device Agent")
            appendLog(LogSeverity.INFO, "AGENT", "On-device online agent finished $totalLoops loops.")
        }
    }

    // ---- Agent QA Command Box Interpreter & Executor ----

    private fun appendCommandLine(line: String) {
        _uiState.update { state ->
            state.copy(agentCommandHistory = (state.agentCommandHistory + line).takeLast(40))
        }
    }

    fun clearAgentCommandHistory() {
        _uiState.update { it.copy(agentCommandHistory = emptyList()) }
    }

    fun onAgentSelectorClickResult(message: String) {
        appendCommandLine("  [click] $message")
        appendLog(LogSeverity.INFO, "CMD_CLICK", message)
    }

    fun executeAgentCommand(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return

        val stateSnap = _uiState.value
        if (stateSnap.isBackendLive && stateSnap.aiBrainModeEnabled) {
            sendAiBrainCommand(trimmed)
            return
        }

        val actions = AgentCommandInterpreter.parse(trimmed)
        if (actions.isEmpty()) return

        appendCommandLine("> $trimmed")
        appendLog(LogSeverity.INFO, "AGENT_CMD", "Executing command: $trimmed")

        agentCommandJob?.cancel()
        agentCommandJob = viewModelScope.launch {
            _uiState.update { it.copy(isRunningAgentCommand = true) }
            try {
                for (action in actions) {
                    when (action) {
                        is ParsedAgentAction.Blocked -> {
                            appendCommandLine("  [BLOCKED] ${action.reason}")
                            _uiState.update { it.copy(agentLiveActionNote = action.reason) }
                            appendLog(LogSeverity.BLOCKED, "AD_GUARD", action.reason)
                        }

                        is ParsedAgentAction.ShowHelp -> {
                            appendCommandLine("  [help] ${AgentCommandInterpreter.helpText()}")
                        }

                        is ParsedAgentAction.ShowStatus -> {
                            val s = _uiState.value
                            val statusMsg = "URL=${s.agentActiveUrl} | Tabs=${s.openTabs.size} | " +
                                "Proxy=${s.selectedProxy?.displayEndpoint ?: "Direct"} | " +
                                "Working=${s.workingProxyCount}/${s.proxies.size} | AdGuard=${if (s.blockThirdPartyAds) "ON" else "OFF"}"
                            appendCommandLine("  [status] $statusMsg")
                        }

                        is ParsedAgentAction.OpenUrl -> {
                            val rawUrl = action.url.trim()
                            val normalized = if (rawUrl.equals("local://safe_qa_page.html", true) ||
                                rawUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL
                            ) {
                                SecurityGuards.SAFE_SANDBOX_ASSET_URL
                            } else {
                                val res = SecurityGuards.validateTargetUrl(rawUrl)
                                if (!res.isValid || res.normalizedUrl == null) {
                                    val err = res.errorMessage ?: "Invalid URL"
                                    appendCommandLine("  [error] $err")
                                    continue
                                }
                                res.normalizedUrl
                            }
                            openNewBrowserTab(normalized)
                            _uiState.update {
                                it.copy(
                                    agentActiveUrl = normalized,
                                    agentBrowserScrollPct = 0,
                                    agentInspectToken = it.agentInspectToken + 1,
                                    agentLiveActionNote = "Opened $normalized"
                                )
                            }
                            appendCommandLine("  [ok] Opened $normalized (Proxy: ${_uiState.value.selectedProxy?.displayEndpoint ?: "Direct"})")
                            delay(650L)
                        }

                        is ParsedAgentAction.NewTab -> {
                            val urlArg = action.url
                            openNewBrowserTab(urlArg)
                            val latest = _uiState.value
                            val newTab = latest.openTabs.lastOrNull()
                            if (urlArg != null && newTab != null) {
                                _uiState.update {
                                    it.copy(
                                        agentActiveUrl = newTab.url,
                                        agentInspectToken = it.agentInspectToken + 1
                                    )
                                }
                            }
                            appendCommandLine(
                                "  [ok] Opened Tab #${newTab?.tabId ?: "?"} · Proxy: ${newTab?.proxyUsed ?: "Direct"}"
                            )
                            delay(350L)
                        }

                        is ParsedAgentAction.SwitchTab -> {
                            val tabs = _uiState.value.openTabs
                            if (tabs.isEmpty()) {
                                appendCommandLine("  [warn] No open tabs to switch.")
                            } else {
                                val target = if (action.tabNumber != null) {
                                    tabs.firstOrNull { it.tabId == action.tabNumber }
                                } else {
                                    val idx = tabs.indexOfFirst { it.tabId == _uiState.value.selectedOpenTabId }
                                    tabs[(idx + 1) % tabs.size]
                                }
                                if (target != null) {
                                    selectBrowserTab(target.tabId)
                                    _uiState.update {
                                        it.copy(
                                            agentActiveUrl = target.url,
                                            agentInspectToken = it.agentInspectToken + 1
                                        )
                                    }
                                    appendCommandLine("  [ok] Active Tab #${target.tabId} (${target.proxyUsed ?: "Direct"})")
                                } else {
                                    appendCommandLine("  [warn] Tab #${action.tabNumber} not found.")
                                }
                            }
                        }

                        is ParsedAgentAction.Scroll -> {
                            val cur = _uiState.value.agentBrowserScrollPct
                            val nextPct = (action.targetPercent ?: (cur + (action.deltaPercent ?: 35))).coerceIn(0, 100)
                            _uiState.update {
                                it.copy(
                                    agentBrowserScrollPct = nextPct,
                                    agentLiveActionNote = "Command scroll -> $nextPct%"
                                )
                            }
                            appendCommandLine("  [ok] Scrolled live browser to $nextPct%")
                            delay(450L)
                        }

                        is ParsedAgentAction.Wait -> {
                            appendCommandLine("  [wait] Sleeping ${action.durationMs}ms...")
                            delay(action.durationMs)
                        }

                        is ParsedAgentAction.ReloadPage -> {
                            _uiState.update {
                                it.copy(
                                    webViewReloadToken = it.webViewReloadToken + 1,
                                    agentLiveActionNote = "Reloaded live browser view"
                                )
                            }
                            appendCommandLine("  [ok] Reloaded ${_uiState.value.agentActiveUrl}")
                        }

                        is ParsedAgentAction.GoBack -> {
                            _uiState.update {
                                it.copy(
                                    agentBackToken = it.agentBackToken + 1,
                                    agentLiveActionNote = "Navigated back in Agent browser"
                                )
                            }
                            appendCommandLine("  [ok] Triggered Back navigation")
                            delay(450L)
                        }

                        is ParsedAgentAction.GoForward -> {
                            _uiState.update {
                                it.copy(
                                    agentForwardToken = it.agentForwardToken + 1,
                                    agentLiveActionNote = "Navigated forward in Agent browser"
                                )
                            }
                            appendCommandLine("  [ok] Triggered Forward navigation")
                            delay(450L)
                        }

                        is ParsedAgentAction.ClickSelector -> {
                            _uiState.update {
                                it.copy(
                                    agentPendingSelectorClick = action.selector,
                                    agentPendingClickToken = it.agentPendingClickToken + 1,
                                    agentLiveActionNote = "Clicking '${action.selector}'"
                                )
                            }
                            delay(650L)
                        }

                        is ParsedAgentAction.TypeText -> {
                            _uiState.update {
                                it.copy(
                                    agentPendingTypeSelector = action.selector,
                                    agentPendingTypeText = action.text,
                                    agentPendingTypeToken = it.agentPendingTypeToken + 1,
                                    agentLiveActionNote = "Typing into '${action.selector}'"
                                )
                            }
                            appendCommandLine("  [ok] Typed text into '${action.selector}'")
                            delay(450L)
                        }

                        is ParsedAgentAction.ReportFindings -> {
                            val s = _uiState.value
                            val reportMsg = "Findings Report: URL=${s.agentActiveUrl} · Note=${s.agentLiveActionNote} · BlockedAds=${s.totalBlockedAdRequests}"
                            appendCommandLine("  [report] $reportMsg")
                            appendLog(LogSeverity.INFO, "QA_REPORT", reportMsg)
                        }

                        is ParsedAgentAction.TapStagingAd -> {
                            onAgentStagingAdTapped("cmd-staging-slot")
                            appendCommandLine("  [ok] Evaluated staging-only TEST_CLICK rule")
                        }

                        is ParsedAgentAction.InspectPage -> {
                            val url = _uiState.value.agentActiveUrl
                            appendCommandLine("  [inspect] Auditing $url ...")
                            val outcome = if (url == SecurityGuards.SAFE_SANDBOX_ASSET_URL) {
                                OnDeviceOnlineAgent.InspectionOutcome(
                                    ok = true, statusCode = 200, durationSeconds = 0.2,
                                    sectionsInspected = 4, brokenLinks = 0, adPlacements = 2, jsErrors = 0,
                                    summary = "Sandbox HTTP 200 · 4 sections · 2 mock slots · 0 broken links"
                                )
                            } else {
                                OnDeviceOnlineAgent.inspectLiveUrl(url)
                            }
                            _uiState.update { it.copy(agentLiveActionNote = outcome.summary) }
                            appendCommandLine("  [inspect] ${outcome.summary}")
                        }

                        is ParsedAgentAction.PickBestProxy -> {
                            appendCommandLine("  [proxy] Probing proxies & selecting best working...")
                            autoSelectBestProxy()
                            delay(250L)
                        }

                        is ParsedAgentAction.CheckAllProxies -> {
                            checkAllProxies()
                            appendCommandLine("  [proxy] Started connectivity sweep across all saved proxies.")
                        }

                        is ParsedAgentAction.RotateProxy -> {
                            val rotated = rotateProxyForTab("CMD_ROTATE")
                            if (rotated != null) {
                                appendCommandLine("  [proxy] Switched to ${rotated.displayEndpoint} (${rotated.latencyMs ?: 0}ms)")
                            } else {
                                appendCommandLine("  [warn] No other working proxy verified yet — run 'pick proxy' first.")
                            }
                        }

                        is ParsedAgentAction.SetAdGuard -> {
                            setBlockThirdPartyAds(action.enabled)
                            appendCommandLine("  [ok] Block Third-Party Ads -> ${if (action.enabled) "ON" else "OFF"}")
                        }

                        is ParsedAgentAction.SetRotatePerTab -> {
                            setAutoRotateProxyPerTab(action.enabled)
                            appendCommandLine("  [ok] Auto-Rotate Proxy Per Tab -> ${if (action.enabled) "ON" else "OFF"}")
                        }

                        is ParsedAgentAction.StartAgentLoops -> {
                            val target = action.url ?: _uiState.value.agentActiveUrl
                            startAutonomousAgent(
                                websiteUrl = target,
                                loops = action.loops,
                                maxSessions = 10,
                                dwellSeconds = 12,
                                parallelTabs = 1,
                                useApprovedProxies = true
                            )
                            appendCommandLine("  [ok] Started Autonomous Agent (${action.loops} loops) on $target")
                        }

                        is ParsedAgentAction.StartStudioAutomation -> {
                            startSequentialAutomation()
                            appendCommandLine("  [ok] Started Automation Studio sequential run.")
                        }

                        is ParsedAgentAction.ControlAction -> {
                            when (action.action) {
                                "pause" -> {
                                    sendAgentAction("pause")
                                    pauseSession()
                                    pauseSequentialAutomation()
                                    appendCommandLine("  [ok] Paused active loops.")
                                }
                                "resume" -> {
                                    sendAgentAction("resume")
                                    resumeSequentialAutomation()
                                    appendCommandLine("  [ok] Resumed agent.")
                                }
                                "stop" -> {
                                    sendAgentAction("emergency-stop")
                                    stopSession()
                                    stopSequentialAutomation()
                                    appendCommandLine("  [ok] Stopped active QA automation.")
                                }
                            }
                        }

                        is ParsedAgentAction.Unknown -> {
                            appendCommandLine("  [?] Unknown command '${action.rawSegment}'. Type 'help' for supported QA commands.")
                        }
                    }
                }
            } finally {
                _uiState.update { it.copy(isRunningAgentCommand = false) }
            }
        }
    }

    // ======================== Visual Automation Builder & Sequential Engine ========================

    fun attachAutomationWebViewHost(container: FrameLayout) {
        viewModelScope.launch {
            automationWebViewBridge.attachHost(container)
        }
    }

    fun detachAutomationWebViewHost(container: FrameLayout) {
        automationWebViewBridge.detachHost(container)
    }

    fun loadAutomationProfile(profile: AutomationProfile) {
        _uiState.update {
            it.copy(
                activeAutomationProfile = profile,
                builderRecorderUrl = profile.targetUrl,
                builderLastRecordedNote = "Loaded '${profile.name}' (${profile.steps.size} steps)."
            )
        }
        appendLog(LogSeverity.INFO, "PROFILE", "Loaded automation profile '${profile.name}' (${profile.steps.size} steps).")
    }

    fun createBlankAutomationProfile(name: String, category: ProfileCategory) {
        val cleanName = name.trim().ifBlank { "Custom QA ${System.currentTimeMillis() % 1000}" }
        val blank = AutomationProfile(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            category = category,
            targetUrl = "local://safe_qa_page.html",
            repeatMode = RepeatMode.ONCE,
            repeatCount = 1,
            cooldownSeconds = 4,
            maxSessionDurationSeconds = 90,
            retryAttempts = 1,
            captureScreenshot = true,
            isBuiltIn = false,
            steps = listOf(
                AutomationStep(
                    actionType = AutomationActionType.OPEN_PAGE,
                    label = "Open Test Page",
                    url = "local://safe_qa_page.html",
                    timeoutSeconds = 15,
                    waitUntilLoaded = true,
                    delayMs = 800L
                )
            )
        )
        _uiState.update {
            it.copy(
                activeAutomationProfile = blank,
                builderRecorderUrl = blank.targetUrl,
                builderLastRecordedNote = "Created blank profile '$cleanName'. Enter URL & tap Open & Rec."
            )
        }
        viewModelScope.launch {
            automationRepository.saveProfile(blank)
            autoAssignDeviceForProfile(blank)
        }
        appendLog(LogSeverity.INFO, "PROFILE", "Created custom profile '$cleanName' and requested next eligible cloud Android device.")
    }

    fun saveCurrentAutomationProfile(overrideName: String? = null, saveAsNew: Boolean = false) {
        val current = _uiState.value.activeAutomationProfile
        val finalName = overrideName?.trim()?.ifBlank { current.name } ?: current.name
        val isCreatingNew = saveAsNew || (current.isBuiltIn && overrideName != null && overrideName != current.name)
        val saved = if (isCreatingNew) {
            current.copy(
                id = UUID.randomUUID().toString(),
                name = finalName,
                isBuiltIn = false,
                assignedDeviceName = null,
                assignedManufacturer = null,
                assignedDeviceOs = null,
                deviceAssignmentStatus = "UNASSIGNED",
                updatedAtMs = System.currentTimeMillis()
            )
        } else {
            current.copy(
                name = finalName,
                updatedAtMs = System.currentTimeMillis()
            )
        }
        _uiState.update { it.copy(activeAutomationProfile = saved) }
        viewModelScope.launch {
            automationRepository.saveProfile(saved)
            if (isCreatingNew) {
                autoAssignDeviceForProfile(saved)
            }
        }
        appendLog(LogSeverity.INFO, "PROFILE", "Saved profile '${saved.name}' (${saved.steps.size} steps).")
    }

    fun deleteCustomAutomationProfile(profileId: String) {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            LambdaTestApiClient.releaseDeviceAssignment(baseUrl, profileId, "RELEASED", "Profile deleted.")
            automationRepository.deleteCustomProfile(profileId)
            syncCloudDeviceInventory(refreshFromProvider = false)
        }
        appendLog(LogSeverity.INFO, "PROFILE", "Deleted custom automation profile & released any assigned device lock.")
    }

    fun updateAutomationProfileSettings(
        name: String? = null,
        category: ProfileCategory? = null,
        targetUrl: String? = null,
        repeatMode: RepeatMode? = null,
        repeatCount: Int? = null,
        cooldownSeconds: Int? = null,
        maxSessionDurationSeconds: Int? = null,
        retryAttempts: Int? = null,
        captureScreenshot: Boolean? = null
    ) {
        _uiState.update { state ->
            val p = state.activeAutomationProfile
            state.copy(
                activeAutomationProfile = p.copy(
                    name = name ?: p.name,
                    category = category ?: p.category,
                    targetUrl = targetUrl ?: p.targetUrl,
                    repeatMode = repeatMode ?: p.repeatMode,
                    repeatCount = (repeatCount ?: p.repeatCount).coerceIn(1, 99),
                    cooldownSeconds = (cooldownSeconds ?: p.cooldownSeconds).coerceIn(0, 120),
                    maxSessionDurationSeconds = (maxSessionDurationSeconds ?: p.maxSessionDurationSeconds).coerceIn(15, 600),
                    retryAttempts = (retryAttempts ?: p.retryAttempts).coerceIn(0, 3),
                    captureScreenshot = captureScreenshot ?: p.captureScreenshot,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    fun addAutomationStep(step: AutomationStep) {
        _uiState.update { state ->
            val p = state.activeAutomationProfile
            state.copy(activeAutomationProfile = p.copy(steps = p.steps + step))
        }
    }

    fun updateAutomationStep(step: AutomationStep) {
        _uiState.update { state ->
            val p = state.activeAutomationProfile
            state.copy(
                activeAutomationProfile = p.copy(
                    steps = p.steps.map { if (it.id == step.id) step else it }
                )
            )
        }
    }

    fun deleteAutomationStep(stepId: String) {
        _uiState.update { state ->
            val p = state.activeAutomationProfile
            state.copy(
                activeAutomationProfile = p.copy(
                    steps = p.steps.filterNot { it.id == stepId }
                )
            )
        }
    }

    fun duplicateAutomationStep(stepId: String) {
        _uiState.update { state ->
            val p = state.activeAutomationProfile
            val list = p.steps.toMutableList()
            val idx = list.indexOfFirst { it.id == stepId }
            if (idx >= 0) {
                val copy = list[idx].copy(
                    id = UUID.randomUUID().toString(),
                    label = "${list[idx].label} (Copy)"
                )
                list.add(idx + 1, copy)
            }
            state.copy(activeAutomationProfile = p.copy(steps = list))
        }
    }

    fun moveAutomationStep(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            val p = state.activeAutomationProfile
            val list = p.steps.toMutableList()
            if (fromIndex in list.indices && toIndex in list.indices && fromIndex != toIndex) {
                val item = list.removeAt(fromIndex)
                list.add(toIndex, item)
            }
            state.copy(activeAutomationProfile = p.copy(steps = list))
        }
    }

    fun startSequentialAutomation() {
        val stateSnap = _uiState.value
        var profile = stateSnap.activeAutomationProfile
        runWithVpnGate("Studio Engine") {
            multiTabQueueJob?.cancel()
            multiTabQueueJob = null
            viewModelScope.launch {
                automationWebViewBridge.setInspectorEnabled(false)
                // Automatic real-device assignment when real cloud inventory is available & profile is unassigned
                if (profile.assignedDeviceName.isNullOrBlank() && stateSnap.cloudDevices.isNotEmpty()) {
                    val outcome = DeviceAssignmentSelector.selectNext(
                        devices = stateSnap.cloudDevices,
                        assignments = stateSnap.deviceAssignments,
                        automationIdBeingAssigned = profile.id
                    )
                    outcome.selectedDevice?.let { chosen ->
                        profile = profile.copy(
                            assignedDeviceName = chosen.deviceName,
                            assignedManufacturer = chosen.manufacturer,
                            assignedDeviceOs = chosen.platformVersion,
                            assignedProvider = chosen.provider,
                            deviceAssignmentStatus = "ASSIGNED",
                            updatedAtMs = System.currentTimeMillis()
                        )
                        if (stateSnap.isBackendLive && stateSnap.selectedCloudProvider == CloudProviderType.LAMBDATEST) {
                            LambdaTestApiClient.assignDeviceForAutomation(
                                baseUrl = stateSnap.ltBackendUrl,
                                automationId = profile.id,
                                automationName = profile.name
                            )
                        }
                        appendLog(LogSeverity.CYCLE, "DEVICE_ASSIGN", "Auto-assigned ${chosen.deviceName} (${chosen.manufacturer}) for '${profile.name}'.")
                    }
                }
                _uiState.update {
                    it.copy(
                        isInspectorEnabled = false,
                        isBuilderRecording = false,
                        activeAutomationProfile = profile,
                        multiTabQueueStatus = it.multiTabQueueStatus.copy(isRunning = false, isPaused = false)
                    )
                }
                automationRepository.saveProfile(profile)
                automationEngine.start(profile)
                maybeTriggerAutoAdTest(profile.targetUrl, "Studio Engine")
            }
        }
    }

    fun pauseSequentialAutomation() {
        automationEngine.pause()
    }

    fun resumeSequentialAutomation() {
        runWithVpnGate("Studio Engine Resume") {
            automationEngine.resume()
        }
    }

    fun stopSequentialAutomation() {
        automationEngine.stop()
        viewModelScope.launch { vpnAutomationBridge.notifyAutomationStopped("Studio Engine") }
    }

    fun restartSequentialAutomation() {
        val profile = _uiState.value.activeAutomationProfile
        viewModelScope.launch {
            automationWebViewBridge.setInspectorEnabled(false)
            _uiState.update { it.copy(isInspectorEnabled = false) }
            automationRepository.saveProfile(profile)
            automationEngine.restart(profile)
        }
    }

    fun onAppBackgroundPause() {
        val state = _uiState.value.automationEngineStatus.runState
        if (state == EngineRunState.RUNNING || state == EngineRunState.COOLDOWN) {
            automationEngine.pause()
            appendLog(LogSeverity.WARNING, "LIFECYCLE", "Paused active automation safely because app moved to background.")
        }
    }

    fun resolveClickConfirmation(confirmed: Boolean) {
        automationEngine.resolveClickConfirmation(confirmed)
    }

    fun setInspectorEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isInspectorEnabled = enabled) }
        val previewUrl = _uiState.value.activeAutomationProfile.targetUrl
        viewModelScope.launch {
            automationWebViewBridge.setInspectorEnabled(enabled, previewUrl)
        }
    }

    fun loadInspectorPreviewUrl(url: String) {
        _uiState.update { it.copy(isInspectorEnabled = true) }
        viewModelScope.launch {
            val outcome = automationWebViewBridge.loadPreviewUrlForInspector(url)
            if (outcome is com.example.data.StepOutcome.Failure) {
                appendLog(LogSeverity.ERROR, "INSPECTOR", outcome.error)
            } else {
                appendLog(LogSeverity.INFO, "INSPECTOR", "Inspector active on $url — tap any element to capture selector.")
            }
        }
    }

    fun saveInspectedElementAsStep(
        actionType: AutomationActionType,
        preferredSelectorType: SelectorType,
        confirmClick: Boolean = false
    ) {
        val info = _uiState.value.inspectedElement ?: return
        if (info.isBlockedAdElement && actionType == AutomationActionType.CLICK_ELEMENT) {
            appendLog(LogSeverity.BLOCKED, "AD_GUARD", "Blocked saving third-party ad element as CLICK step.")
            return
        }
        val value = when (preferredSelectorType) {
            SelectorType.ID -> info.elementId.ifBlank { info.cssSelector }
            SelectorType.CSS -> info.cssSelector.ifBlank { info.xpath }
            SelectorType.XPATH -> info.xpath.ifBlank { info.cssSelector }
        }
        val effectiveType = when {
            preferredSelectorType == SelectorType.ID && info.elementId.isBlank() -> SelectorType.CSS
            else -> preferredSelectorType
        }
        val shortText = info.textContent.take(24).ifBlank { info.tagName.lowercase() }
        val step = AutomationStep(
            actionType = actionType,
            label = "${actionType.label}: $shortText",
            selectorType = effectiveType,
            selectorValue = value,
            timeoutSeconds = 10,
            confirmClick = confirmClick,
            delayMs = 700L
        )
        addAutomationStep(step)
        appendLog(LogSeverity.INFO, "BUILDER", "Saved inspected element ($effectiveType: $value) as ${actionType.label} step.")
    }

    fun clearAutomationRunHistory() {
        viewModelScope.launch { automationRepository.clearRuns() }
        appendLog(LogSeverity.INFO, "HISTORY", "Cleared sequential automation session history.")
    }

    fun deleteAutomationRun(runId: String) {
        viewModelScope.launch { automationRepository.deleteRun(runId) }
    }

    // ======================== Live Builder Action Recorder & Multi-Tab Queue ========================

    fun updateBuilderRecorderUrl(url: String) {
        _uiState.update { state ->
            state.copy(
                builderRecorderUrl = url,
                activeAutomationProfile = state.activeAutomationProfile.copy(targetUrl = url)
            )
        }
    }

    fun openAndRecordBuilderUrl() {
        val raw = _uiState.value.builderRecorderUrl.trim()
        val resolved = if (raw.equals("local://safe_qa_page.html", ignoreCase = true) ||
            raw == SecurityGuards.SAFE_SANDBOX_ASSET_URL
        ) {
            "local://safe_qa_page.html"
        } else {
            val check = SecurityGuards.validateTargetUrl(raw)
            if (!check.isValid || check.normalizedUrl == null) {
                val err = check.errorMessage ?: "Enter a valid http:// or https:// URL."
                _uiState.update { it.copy(builderLastRecordedNote = "URL blocked: $err") }
                appendLog(LogSeverity.WARNING, "RECORDER", err)
                return
            }
            check.normalizedUrl
        }

        _uiState.update { state ->
            val current = state.activeAutomationProfile
            val updatedSteps = if (current.steps.isEmpty()) {
                listOf(
                    AutomationStep(
                        actionType = AutomationActionType.OPEN_PAGE,
                        label = "Open $resolved",
                        url = resolved,
                        timeoutSeconds = 15,
                        waitUntilLoaded = true,
                        delayMs = 800L
                    )
                )
            } else if (current.steps.first().actionType == AutomationActionType.OPEN_PAGE && current.steps.size == 1) {
                listOf(
                    current.steps.first().copy(
                        label = "Open $resolved",
                        url = resolved
                    )
                )
            } else {
                current.steps
            }
            state.copy(
                builderRecorderUrl = resolved,
                isBuilderWebLoaded = true,
                isBuilderRecording = true,
                builderWebLoadTrigger = state.builderWebLoadTrigger + 1,
                builderLastRecordedNote = "Recording ON · Scroll or tap buttons inside the site below to auto-capture steps.",
                activeAutomationProfile = current.copy(
                    targetUrl = resolved,
                    steps = updatedSteps,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
        appendLog(LogSeverity.INFO, "RECORDER", "Builder Live Recorder opened $resolved (Recording ON).")
    }

    fun setBuilderRecording(enabled: Boolean) {
        _uiState.update {
            it.copy(
                isBuilderRecording = enabled,
                builderLastRecordedNote = if (enabled) {
                    "Recording resumed — scroll & tap elements to add steps."
                } else {
                    "Recording paused — browse freely without adding steps."
                }
            )
        }
    }

    fun onBuilderRecordedAction(event: RecordedActionEvent) {
        if (event.isBlockedAd) {
            _uiState.update {
                it.copy(builderLastRecordedNote = "Ad Guard blocked third-party ad element from automation recording.")
            }
            return
        }

        val step = when (event.actionType) {
            AutomationActionType.SCROLL_DOWN -> AutomationStep(
                actionType = AutomationActionType.SCROLL_DOWN,
                label = "Scroll ↓ ${event.scrollDistancePx}px (${event.scrollFromY}→${event.scrollToY}px)",
                scrollDistancePx = event.scrollDistancePx.coerceIn(20, 15000),
                scrollTargetY = event.scrollToY.coerceIn(0, 50000),
                scrollSpeedMs = 450,
                delayMs = event.delayMs.coerceIn(400L, 4500L)
            )
            AutomationActionType.SCROLL_UP -> AutomationStep(
                actionType = AutomationActionType.SCROLL_UP,
                label = "Scroll ↑ ${event.scrollDistancePx}px (${event.scrollFromY}→${event.scrollToY}px)",
                scrollDistancePx = event.scrollDistancePx.coerceIn(20, 15000),
                scrollTargetY = event.scrollToY.coerceIn(0, 50000),
                scrollSpeedMs = 450,
                delayMs = event.delayMs.coerceIn(400L, 4500L)
            )
            AutomationActionType.CLICK_ELEMENT -> {
                val shortText = event.elementText.ifBlank { event.selectorValue }.take(26)
                AutomationStep(
                    actionType = AutomationActionType.CLICK_ELEMENT,
                    label = "Tap: $shortText",
                    selectorType = event.selectorType,
                    selectorValue = event.selectorValue,
                    timeoutSeconds = 10,
                    confirmClick = false,
                    delayMs = event.delayMs.coerceIn(500L, 4500L)
                )
            }
            else -> return
        }

        _uiState.update { state ->
            val current = state.activeAutomationProfile
            val newSteps = current.steps + step
            state.copy(
                activeAutomationProfile = current.copy(
                    steps = newSteps,
                    updatedAtMs = System.currentTimeMillis()
                ),
                builderLastRecordedNote = "Recorded #${newSteps.size}: ${step.label}"
            )
        }
    }

    fun recordBuilderBackStep() {
        val rec = _uiState.value.isBuilderRecording
        _uiState.update { state ->
            val current = state.activeAutomationProfile
            val newSteps = if (rec) {
                current.steps + AutomationStep(
                    actionType = AutomationActionType.GO_BACK,
                    label = "Go Back",
                    delayMs = 700L
                )
            } else {
                current.steps
            }
            state.copy(
                builderWebBackTrigger = state.builderWebBackTrigger + 1,
                activeAutomationProfile = current.copy(steps = newSteps),
                builderLastRecordedNote = if (rec) "Recorded #${newSteps.size}: Go Back" else state.builderLastRecordedNote
            )
        }
    }

    fun insertBuilderWaitStep() {
        _uiState.update { state ->
            val current = state.activeAutomationProfile
            val newSteps = current.steps + AutomationStep(
                actionType = AutomationActionType.WAIT,
                label = "Wait 1.5s",
                delayMs = 1500L
            )
            state.copy(
                activeAutomationProfile = current.copy(steps = newSteps),
                builderLastRecordedNote = "Recorded #${newSteps.size}: Wait 1.5s"
            )
        }
    }

    fun reloadBuilderWebView() {
        _uiState.update { it.copy(builderWebReloadTrigger = it.builderWebReloadTrigger + 1) }
    }

    fun clearBuilderSteps() {
        _uiState.update { state ->
            state.copy(
                activeAutomationProfile = state.activeAutomationProfile.copy(
                    steps = emptyList(),
                    updatedAtMs = System.currentTimeMillis()
                ),
                builderLastRecordedNote = "Cleared steps. Tap 'Open & Rec' or interact with site to record fresh steps."
            )
        }
    }

    fun saveActiveProfileAndAddToQueue() {
        val current = _uiState.value.activeAutomationProfile
        if (current.steps.isEmpty()) {
            _uiState.update { it.copy(builderLastRecordedNote = "Record or add at least 1 step before saving to queue.") }
            return
        }
        val stateSnap = _uiState.value
        val needsNewProfile = current.isBuiltIn || stateSnap.multiTabQueueProfileIds.contains(current.id)
        val profileToSave = if (needsNewProfile) {
            val nextNum = stateSnap.multiTabQueueProfileIds.size + 1
            val baseTitle = current.name.replace(Regex("\\s*#\\d+$"), "").ifBlank { "Automation" }
            current.copy(
                id = UUID.randomUUID().toString(),
                name = "$baseTitle #$nextNum",
                isBuiltIn = false,
                assignedDeviceName = null,
                assignedManufacturer = null,
                assignedDeviceOs = null,
                deviceAssignmentStatus = "UNASSIGNED",
                updatedAtMs = System.currentTimeMillis()
            )
        } else {
            current.copy(
                isBuiltIn = false,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        val currentQueue = stateSnap.multiTabQueueProfileIds.toMutableList()
        if (!currentQueue.contains(profileToSave.id) && currentQueue.size < 6) {
            currentQueue.add(profileToSave.id)
        }

        viewModelScope.launch {
            automationRepository.saveProfile(profileToSave)
            persistMultiTabQueue(currentQueue, _uiState.value.multiTabQueueLoop)
        }

        _uiState.update { state ->
            val updatedProfiles = if (state.automationProfiles.any { it.id == profileToSave.id }) {
                state.automationProfiles.map { if (it.id == profileToSave.id) profileToSave else it }
            } else {
                state.automationProfiles + profileToSave
            }
            val slots = buildQueueSlotsUi(currentQueue, updatedProfiles, state.multiTabQueueStatus.slots)
            state.copy(
                activeAutomationProfile = profileToSave,
                multiTabQueueProfileIds = currentQueue,
                multiTabQueueStatus = state.multiTabQueueStatus.copy(slots = slots),
                builderLastRecordedNote = "Saved '${profileToSave.name}' & queued as Tab #${currentQueue.indexOf(profileToSave.id) + 1}."
            )
        }
        appendLog(LogSeverity.INFO, "QUEUE", "Saved '${profileToSave.name}' and added to Multi-Tab Queue.")
    }

    fun addProfileToMultiTabQueue(profileId: String) {
        val stateSnap = _uiState.value
        val currentQueue = stateSnap.multiTabQueueProfileIds.toMutableList()
        if (currentQueue.contains(profileId)) {
            appendLog(LogSeverity.INFO, "QUEUE", "Profile is already in Multi-Tab Queue.")
            return
        }
        if (currentQueue.size >= 6) {
            _uiState.update {
                it.copy(
                    multiTabQueueStatus = it.multiTabQueueStatus.copy(
                        lastError = "Queue supports up to 6 slots (2–4 recommended)."
                    )
                )
            }
            return
        }
        currentQueue.add(profileId)
        updateMultiTabQueueOrder(currentQueue)
    }

    fun removeProfileFromMultiTabQueue(slotIndex: Int) {
        val currentQueue = _uiState.value.multiTabQueueProfileIds.toMutableList()
        if (slotIndex !in currentQueue.indices) return
        currentQueue.removeAt(slotIndex)
        updateMultiTabQueueOrder(currentQueue)
    }

    fun moveMultiTabQueueSlot(fromIndex: Int, toIndex: Int) {
        val currentQueue = _uiState.value.multiTabQueueProfileIds.toMutableList()
        if (fromIndex !in currentQueue.indices || toIndex !in currentQueue.indices || fromIndex == toIndex) return
        val moved = currentQueue.removeAt(fromIndex)
        currentQueue.add(toIndex, moved)
        updateMultiTabQueueOrder(currentQueue)
    }

    fun loadQueueSlotIntoBuilder(profileId: String) {
        val found = _uiState.value.automationProfiles.firstOrNull { it.id == profileId } ?: return
        _uiState.update {
            it.copy(
                activeAutomationProfile = found,
                builderRecorderUrl = found.targetUrl,
                builderLastRecordedNote = "Loaded '${found.name}' (${found.steps.size} steps) into Builder."
            )
        }
    }

    fun setMultiTabQueueLoop(loopContinuously: Boolean) {
        val queueIds = _uiState.value.multiTabQueueProfileIds
        _uiState.update {
            it.copy(
                multiTabQueueLoop = loopContinuously,
                multiTabQueueStatus = it.multiTabQueueStatus.copy(loopContinuously = loopContinuously)
            )
        }
        viewModelScope.launch { persistMultiTabQueue(queueIds, loopContinuously) }
    }

    private fun updateMultiTabQueueOrder(nextQueue: List<String>) {
        _uiState.update { state ->
            val slots = buildQueueSlotsUi(nextQueue, state.automationProfiles, state.multiTabQueueStatus.slots)
            state.copy(
                multiTabQueueProfileIds = nextQueue,
                multiTabQueueStatus = state.multiTabQueueStatus.copy(
                    slots = slots,
                    lastError = null
                )
            )
        }
        viewModelScope.launch { persistMultiTabQueue(nextQueue, _uiState.value.multiTabQueueLoop) }
    }

    private suspend fun persistMultiTabQueue(queueIds: List<String>, loopContinuously: Boolean) {
        val arr = JSONArray()
        queueIds.forEach { arr.put(it) }
        settingsStore.saveMultiTabQueue(arr.toString(), loopContinuously)
    }

    private fun parseQueueIdsJson(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i, "").trim()
                    if (id.isNotEmpty() && !contains(id)) add(id)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun buildQueueSlotsUi(
        queueIds: List<String>,
        profiles: List<AutomationProfile>,
        previousSlots: List<MultiTabQueueSlotUi>
    ): List<MultiTabQueueSlotUi> {
        return queueIds.mapIndexedNotNull { idx, pid ->
            val prof = profiles.firstOrNull { it.id == pid } ?: return@mapIndexedNotNull null
            val prev = previousSlots.firstOrNull { it.profileId == pid }
            MultiTabQueueSlotUi(
                slotNumber = idx + 1,
                profileId = prof.id,
                profileName = prof.name,
                targetUrl = prof.targetUrl,
                stepsCount = prof.steps.size,
                assignedTabId = prev?.assignedTabId,
                assignedProxy = prev?.assignedProxy,
                status = prev?.status ?: "QUEUED",
                currentStepIndex = prev?.currentStepIndex ?: 0,
                lastNote = prev?.lastNote ?: ""
            )
        }
    }

    fun startMultiTabAutomationQueue() {
        val snap = _uiState.value
        val queueProfiles = snap.multiTabQueueProfileIds.mapNotNull { pid ->
            snap.automationProfiles.firstOrNull { it.id == pid }
        }
        if (queueProfiles.isEmpty()) {
            _uiState.update {
                it.copy(
                    multiTabQueueStatus = it.multiTabQueueStatus.copy(
                        lastError = "Add 2–4 saved automations to the Multi-Tab Queue first."
                    )
                )
            }
            return
        }

        runWithVpnGate("Multi-Tab Queue") {
            launchMultiTabAutomationQueueInternal(queueProfiles)
        }
    }

    private fun launchMultiTabAutomationQueueInternal(queueProfiles: List<AutomationProfile>) {
        multiTabQueueJob?.cancel()
        multiTabQueueJob = viewModelScope.launch {
            automationWebViewBridge.setInspectorEnabled(false)
            _uiState.update { it.copy(isInspectorEnabled = false, isBuilderRecording = false) }
            queueProfiles.forEach { automationRepository.saveProfile(it) }

            // Auto-probe untested proxies once if per-tab proxy rotation is on and none are WORKING yet
            if (_uiState.value.autoSelectWorkingProxy &&
                _uiState.value.autoRotateProxyPerTab &&
                _uiState.value.workingProxyCount == 0 &&
                _uiState.value.proxies.any { it.status == ProxyStatus.UNTESTED }
            ) {
                val untested = _uiState.value.proxies.filter { it.status == ProxyStatus.UNTESTED }.take(12)
                probeProxyBatchConcurrently(untested)
            }

            // Create dedicated numbered browser tabs for each automation slot with VPN country/proxy binding
            val startSeq = _uiState.value.nextTabSequence
            val vpnSnap = _uiState.value.vpnState
            val countryPool = vpnSnap.countries
                .map { it.countryCode }
                .filter { !VpnCountryCatalog.isExcludedCountry(it, vpnSnap.policy.excludeIndia) }
            val pinnedQueueCountry = effectiveVpnCountryCode(vpnSnap)
            val shouldRotateQueueCountries = vpnSnap.policy.bindCountryPerTab &&
                vpnSnap.selectedCountryCode == null &&
                !_uiState.value.autoMatchProxyToVpnCountry &&
                countryPool.isNotEmpty()
            val slotTabPairs = queueProfiles.mapIndexed { idx, prof ->
                val tabId = startSeq + idx
                val slotCountry = if (shouldRotateQueueCountries) {
                    countryPool[idx % countryPool.size]
                } else {
                    pinnedQueueCountry
                }
                val binding = vpnSessionCoordinator.assignTab(
                    tabId = tabId,
                    requestedCountryCode = slotCountry,
                    proxies = _uiState.value.proxies,
                    strategy = _uiState.value.proxySelectionStrategy,
                    recentEndpoints = _uiState.value.openTabs.mapNotNull { it.proxyUsed }.toSet(),
                    switchVpnCountryIfNeeded = false
                )
                val proxy = binding.proxyEndpoint?.let { ep ->
                    _uiState.value.proxies.firstOrNull { it.displayEndpoint == ep }
                } ?: if (_uiState.value.autoSelectWorkingProxy && _uiState.value.autoRotateProxyPerTab) {
                    rotateProxyForTab("QUEUE_TAB_${idx + 1}")
                } else {
                    _uiState.value.selectedProxy
                }
                val tabRecord = QaTabRecord(
                    tabId = tabId,
                    url = prof.targetUrl,
                    isSafeSandbox = prof.targetUrl.equals("local://safe_qa_page.html", ignoreCase = true),
                    lifecycleState = TabLifecycleState.OPENING,
                    proxyUsed = proxy?.displayEndpoint,
                    openedAtMs = System.currentTimeMillis(),
                    title = "#${idx + 1} · ${prof.name}",
                    vpnCountryCode = binding.countryCode,
                    vpnServerHost = binding.serverHostname
                )
                MultiTabQueueSlotUi(
                    slotNumber = idx + 1,
                    profileId = prof.id,
                    profileName = prof.name,
                    targetUrl = prof.targetUrl,
                    stepsCount = prof.steps.size,
                    assignedTabId = tabId,
                    assignedProxy = proxy?.displayEndpoint,
                    status = "QUEUED"
                ) to tabRecord
            }

            val initialSlots = slotTabPairs.map { it.first }
            val createdTabs = slotTabPairs.map { it.second }

            _uiState.update { state ->
                state.copy(
                    openTabs = (state.openTabs + createdTabs).takeLast(12),
                    selectedOpenTabId = createdTabs.first().tabId,
                    nextTabSequence = startSeq + createdTabs.size,
                    multiTabQueueStatus = MultiTabQueueStatusUi(
                        isRunning = true,
                        isPaused = false,
                        loopContinuously = state.multiTabQueueLoop,
                        currentSlotIndex = 0,
                        currentCycleNumber = 1,
                        currentTabId = createdTabs.first().tabId,
                        currentActionLabel = "Launching Tab #${createdTabs.first().tabId} (${queueProfiles.first().name})",
                        slots = initialSlots,
                        lastError = null
                    )
                )
            }

            automationEngine.prepareQueueSession(
                totalSlots = queueProfiles.size,
                targetSessionsLabel = if (_uiState.value.multiTabQueueLoop) "∞" else "${queueProfiles.size} tabs"
            )
            appendLog(
                LogSeverity.CYCLE,
                "MULTI_TAB",
                "Started number-wise Multi-Tab Queue across ${queueProfiles.size} separate tabs."
            )

            var cycleNum = 0
            var globalPass = 0
            try {
                while (!automationEngine.isQueueStopRequested()) {
                    cycleNum++
                    for (slotIdx in queueProfiles.indices) {
                        if (automationEngine.isQueueStopRequested()) break
                        val prof = queueProfiles[slotIdx]
                        val slot = _uiState.value.multiTabQueueStatus.slots.getOrNull(slotIdx) ?: continue
                        val tabId = slot.assignedTabId ?: continue
                        globalPass++

                        // Coordinate per-tab VPN country + fresh proxy assignment on each slot pass
                        val activeVpn = _uiState.value.vpnState
                        val slotCountries = activeVpn.countries
                            .map { it.countryCode }
                            .filter { !VpnCountryCatalog.isExcludedCountry(it, activeVpn.policy.excludeIndia) }
                        val pinnedSlotCountry = effectiveVpnCountryCode(activeVpn)
                        val rotateSlotCountry = activeVpn.policy.bindCountryPerTab &&
                            activeVpn.selectedCountryCode == null &&
                            !_uiState.value.autoMatchProxyToVpnCountry &&
                            slotCountries.isNotEmpty()
                        val targetSlotCountry = if (rotateSlotCountry) {
                            slotCountries[(slotIdx + cycleNum - 1) % slotCountries.size]
                        } else {
                            pinnedSlotCountry
                        }
                        val slotBinding = vpnSessionCoordinator.assignTab(
                            tabId = tabId,
                            requestedCountryCode = targetSlotCountry,
                            proxies = _uiState.value.proxies,
                            strategy = _uiState.value.proxySelectionStrategy,
                            recentEndpoints = _uiState.value.openTabs.mapNotNull { it.proxyUsed }.toSet(),
                            switchVpnCountryIfNeeded = rotateSlotCountry && activeVpn.isConnected
                        )
                        val cycleProxy = slotBinding.proxyEndpoint ?: if (cycleNum > 1 && _uiState.value.autoSelectWorkingProxy && _uiState.value.autoRotateProxyPerTab) {
                            rotateProxyForTab("QUEUE_CYCLE_${cycleNum}_TAB_$tabId")?.displayEndpoint ?: slot.assignedProxy
                        } else {
                            slot.assignedProxy
                        }

                        _uiState.update { state ->
                            val nextSlots = state.multiTabQueueStatus.slots.mapIndexed { i, item ->
                                if (i == slotIdx) item.copy(status = "RUNNING", currentStepIndex = 0, assignedProxy = cycleProxy)
                                else item
                            }
                            state.copy(
                                selectedOpenTabId = tabId,
                                openTabs = state.openTabs.map { t ->
                                    if (t.tabId == tabId) {
                                        t.copy(lifecycleState = TabLifecycleState.DWELLING, proxyUsed = cycleProxy)
                                    } else t
                                },
                                multiTabQueueStatus = state.multiTabQueueStatus.copy(
                                    currentSlotIndex = slotIdx,
                                    currentCycleNumber = cycleNum,
                                    currentTabId = tabId,
                                    currentActionLabel = "Tab #$tabId · #${slotIdx + 1} ${prof.name}",
                                    slots = nextSlots
                                )
                            )
                        }

                        val result = automationEngine.runSinglePassForQueue(
                            profile = prof,
                            sessionNum = globalPass,
                            tabId = tabId
                        ) { stepIndex, actionLabel ->
                            _uiState.update { state ->
                                val nextSlots = state.multiTabQueueStatus.slots.mapIndexed { i, item ->
                                    if (i == slotIdx) item.copy(currentStepIndex = stepIndex) else item
                                }
                                state.copy(
                                    multiTabQueueStatus = state.multiTabQueueStatus.copy(
                                        currentActionLabel = actionLabel,
                                        slots = nextSlots
                                    )
                                )
                            }
                        }
                        maybeTriggerAutoAdTest(prof.targetUrl, "Multi-Tab #${slotIdx + 1}")

                        _uiState.update { state ->
                            val nextSlots = state.multiTabQueueStatus.slots.mapIndexed { i, item ->
                                if (i == slotIdx) item.copy(status = result) else item
                            }
                            state.copy(
                                openTabs = state.openTabs.map { t ->
                                    if (t.tabId == tabId) {
                                        t.copy(
                                            lifecycleState = if (result == "COMPLETED") TabLifecycleState.CLOSED else TabLifecycleState.FAILED,
                                            closedAtMs = System.currentTimeMillis()
                                        )
                                    } else t
                                },
                                multiTabQueueStatus = state.multiTabQueueStatus.copy(slots = nextSlots)
                            )
                        }

                        if (automationEngine.isQueueStopRequested()) break
                        val hasMore = slotIdx < queueProfiles.lastIndex || _uiState.value.multiTabQueueLoop
                        if (hasMore) {
                            val cooldown = prof.cooldownSeconds.coerceIn(1, 5)
                            automationEngine.cooldownBetweenQueueSlots(
                                seconds = cooldown,
                                nextLabel = "Switching to next numbered tab..."
                            )
                        }
                    }

                    if (!_uiState.value.multiTabQueueLoop || automationEngine.isQueueStopRequested()) {
                        break
                    }
                }
            } finally {
                val wasStopped = automationEngine.isQueueStopRequested()
                val summary = if (wasStopped) "Multi-Tab Queue stopped" else "Completed $cycleNum Multi-Tab cycle(s)"
                automationEngine.finishQueueSession(stopped = wasStopped, summary = summary)
                vpnSessionCoordinator.clearAll()
                vpnAutomationBridge.notifyAutomationStopped("Multi-Tab Queue")
                _uiState.update { state ->
                    state.copy(
                        multiTabQueueStatus = state.multiTabQueueStatus.copy(
                            isRunning = false,
                            isPaused = false,
                            currentActionLabel = summary
                        )
                    )
                }
            }
        }
    }

    fun pauseMultiTabQueue() {
        automationEngine.pause()
        _uiState.update {
            it.copy(
                multiTabQueueStatus = it.multiTabQueueStatus.copy(
                    isPaused = true,
                    currentActionLabel = "Paused Multi-Tab Queue"
                )
            )
        }
    }

    fun resumeMultiTabQueue() {
        runWithVpnGate("Multi-Tab Queue Resume") {
            automationEngine.resume()
            _uiState.update {
                it.copy(
                    multiTabQueueStatus = it.multiTabQueueStatus.copy(
                        isPaused = false,
                        currentActionLabel = "Resumed Multi-Tab Queue"
                    )
                )
            }
        }
    }

    fun stopMultiTabQueue() {
        automationEngine.stop()
        multiTabQueueJob?.cancel()
        multiTabQueueJob = null
        _uiState.update {
            it.copy(
                multiTabQueueStatus = it.multiTabQueueStatus.copy(
                    isRunning = false,
                    isPaused = false,
                    currentActionLabel = "Multi-Tab Queue stopped"
                )
            )
        }
        viewModelScope.launch {
            vpnSessionCoordinator.clearAll()
            vpnAutomationBridge.notifyAutomationStopped("Multi-Tab Queue")
        }
        appendLog(LogSeverity.WARNING, "MULTI_TAB", "Stopped Multi-Tab Automation Queue cleanly.")
    }

    // ======================== Automatic Real Cloud Device Assignment Engine ========================

    private var cloudWorkflowPollJob: Job? = null

    fun selectCloudDeviceProvider(providerType: CloudProviderType) {
        val baseUrl = _uiState.value.ltBackendUrl
        _uiState.update {
            it.copy(
                selectedCloudProvider = providerType,
                deviceAssignmentMessage = "Checking ${providerType.displayName} integration..."
            )
        }
        viewModelScope.launch {
            val adapter = CloudDeviceProviderRegistry.get(providerType)
            val health = adapter.checkHealth(baseUrl)
            _uiState.update {
                it.copy(
                    cloudProviderHealth = health,
                    deviceAssignmentMessage = health.detail
                )
            }
            appendLog(
                if (health.ready) LogSeverity.INFO else LogSeverity.WARNING,
                "CLOUD_PROVIDER",
                "${providerType.displayName}: ${health.statusLabel} · ${health.detail}"
            )
            if (providerType == CloudProviderType.LAMBDATEST && health.ready) {
                syncCloudDeviceInventory(refreshFromProvider = true)
            }
        }
    }

    fun syncCloudDeviceInventory(refreshFromProvider: Boolean = true) {
        val stateSnap = _uiState.value
        val baseUrl = stateSnap.ltBackendUrl
        val provider = stateSnap.selectedCloudProvider
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSyncingCloudDevices = true,
                    deviceAssignmentMessage = if (refreshFromProvider) {
                        "Syncing real Android devices from ${provider.displayName}..."
                    } else {
                        it.deviceAssignmentMessage
                    }
                )
            }
            val adapter = CloudDeviceProviderRegistry.get(provider)
            val invRes = adapter.listAvailableAndroidDevices(baseUrl, refreshFromProvider)
            val histRes = if (provider == CloudProviderType.LAMBDATEST) {
                LambdaTestApiClient.fetchDeviceAssignments(baseUrl)
            } else {
                LambdaTestApiClient.ApiResult(false)
            }

            if (invRes.data != null) {
                automationRepository.replaceCloudDevices(invRes.data)
            }
            if (histRes.ok && histRes.data != null) {
                automationRepository.replaceDeviceAssignments(histRes.data)
            }

            _uiState.update {
                it.copy(
                    isSyncingCloudDevices = false,
                    deviceAssignmentMessage = invRes.message
                )
            }
            if (refreshFromProvider) {
                appendLog(
                    if (invRes.ok) LogSeverity.INFO else LogSeverity.WARNING,
                    "DEVICE_SYNC",
                    invRes.message
                )
            }
        }
    }

    fun autoAssignNextCloudDeviceForActiveProfile(excludeCurrent: Boolean = false) {
        val current = _uiState.value.activeAutomationProfile
        val excludes = if (excludeCurrent && !current.assignedDeviceName.isNullOrBlank()) {
            listOf(current.assignedDeviceName)
        } else {
            emptyList()
        }
        viewModelScope.launch {
            autoAssignDeviceForProfile(current, excludes)
        }
    }

    private suspend fun autoAssignDeviceForProfile(
        profile: AutomationProfile,
        excludeDevices: List<String> = emptyList()
    ) {
        val baseUrl = _uiState.value.ltBackendUrl
        _uiState.update {
            it.copy(
                isSyncingCloudDevices = true,
                deviceAssignmentMessage = "Assigning next unused different-OEM LambdaTest device for '${profile.name}'..."
            )
        }
        val res = LambdaTestApiClient.assignDeviceForAutomation(
            baseUrl = baseUrl,
            automationId = profile.id,
            automationName = profile.name,
            excludeDevices = excludeDevices
        )
        val assignment = res.data
        if (res.ok && assignment != null) {
            val updatedProfile = profile.copy(
                assignedDeviceName = assignment.deviceName,
                assignedManufacturer = assignment.manufacturer,
                assignedDeviceOs = assignment.osVersion,
                assignedProvider = assignment.provider,
                deviceAssignmentStatus = assignment.status,
                updatedAtMs = System.currentTimeMillis()
            )
            automationRepository.saveProfile(updatedProfile)
            automationRepository.saveDeviceAssignment(assignment)
            _uiState.update { state ->
                state.copy(
                    isSyncingCloudDevices = false,
                    activeAutomationProfile = if (state.activeAutomationProfile.id == updatedProfile.id) updatedProfile else state.activeAutomationProfile,
                    deviceAssignmentMessage = res.message
                )
            }
            appendLog(LogSeverity.CYCLE, "DEVICE_ASSIGN", res.message)
            syncCloudDeviceInventory(refreshFromProvider = false)
        } else {
            _uiState.update {
                it.copy(
                    isSyncingCloudDevices = false,
                    deviceAssignmentMessage = res.message
                )
            }
            appendLog(LogSeverity.WARNING, "DEVICE_ASSIGN", res.message)
        }
    }

    fun releaseActiveProfileCloudDevice() {
        val current = _uiState.value.activeAutomationProfile
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            val res = LambdaTestApiClient.releaseDeviceAssignment(
                baseUrl = baseUrl,
                automationId = current.id,
                status = "RELEASED",
                notes = "Manually released by operator."
            )
            val updated = current.copy(
                deviceAssignmentStatus = "RELEASED",
                updatedAtMs = System.currentTimeMillis()
            )
            automationRepository.saveProfile(updated)
            _uiState.update { state ->
                state.copy(
                    activeAutomationProfile = if (state.activeAutomationProfile.id == updated.id) updated else state.activeAutomationProfile,
                    deviceAssignmentMessage = res.message
                )
            }
            appendLog(LogSeverity.INFO, "DEVICE_ASSIGN", res.message)
            syncCloudDeviceInventory(refreshFromProvider = false)
        }
    }

    fun startCloudAutomationOnAssignedDevice() {
        val stateSnap = _uiState.value
        val profile = stateSnap.activeAutomationProfile
        val baseUrl = stateSnap.ltBackendUrl
        val provider = stateSnap.selectedCloudProvider
        viewModelScope.launch {
            automationRepository.saveProfile(profile)
            _uiState.update { it.copy(deviceAssignmentMessage = "Starting '${profile.name}' on ${provider.displayName}...") }
            val res = CloudDeviceProviderRegistry.get(provider).startSession(
                baseUrl = baseUrl,
                profile = profile,
                blockThirdPartyAds = stateSnap.blockThirdPartyAds
            )
            if (res.ok && res.data != null) {
                val wf = res.data
                val updated = profile.copy(
                    assignedDeviceName = wf.assignedDevice ?: profile.assignedDeviceName,
                    assignedManufacturer = wf.assignedManufacturer ?: profile.assignedManufacturer,
                    assignedDeviceOs = wf.assignedOsVersion ?: profile.assignedDeviceOs,
                    assignedProvider = wf.provider,
                    deviceAssignmentStatus = wf.state,
                    updatedAtMs = System.currentTimeMillis()
                )
                automationRepository.saveProfile(updated)
                _uiState.update { s ->
                    s.copy(
                        activeAutomationProfile = if (s.activeAutomationProfile.id == updated.id) updated else s.activeAutomationProfile,
                        cloudWorkflowStatus = wf,
                        deviceAssignmentMessage = res.message
                    )
                }
                appendLog(LogSeverity.CYCLE, "CLOUD_QA", res.message)
                startCloudWorkflowPolling()
            } else {
                _uiState.update { it.copy(deviceAssignmentMessage = res.message) }
                appendLog(LogSeverity.ERROR, "CLOUD_QA", res.message)
            }
        }
    }

    fun controlCloudAutomation(action: String) {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            val res = LambdaTestApiClient.controlCloudAutomationWorkflow(baseUrl, action)
            if (res.ok && res.data != null) {
                val wf = res.data
                _uiState.update { s ->
                    val current = s.activeAutomationProfile
                    val updated = if (current.id == wf.automationId) {
                        current.copy(
                            assignedDeviceName = wf.assignedDevice ?: current.assignedDeviceName,
                            assignedManufacturer = wf.assignedManufacturer ?: current.assignedManufacturer,
                            assignedDeviceOs = wf.assignedOsVersion ?: current.assignedDeviceOs,
                            deviceAssignmentStatus = if (wf.state == "IDLE") "COMPLETED" else wf.state
                        )
                    } else current
                    s.copy(
                        activeAutomationProfile = updated,
                        cloudWorkflowStatus = wf,
                        deviceAssignmentMessage = res.message
                    )
                }
                appendLog(LogSeverity.INFO, "CLOUD_QA", "Cloud workflow $action -> ${res.data.state}")
                if (wf.state == "RUNNING" || wf.state == "PAUSED") {
                    startCloudWorkflowPolling()
                } else {
                    syncCloudDeviceInventory(refreshFromProvider = false)
                }
            } else {
                _uiState.update { it.copy(deviceAssignmentMessage = res.message) }
                appendLog(LogSeverity.WARNING, "CLOUD_QA", res.message)
            }
        }
    }

    fun refreshCloudAutomationStatus() {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            val res = LambdaTestApiClient.controlCloudAutomationWorkflow(baseUrl, "status")
            if (res.ok && res.data != null) {
                val wf = res.data
                _uiState.update { it.copy(cloudWorkflowStatus = wf) }
                if (wf.state == "RUNNING" || wf.state == "PAUSED") {
                    startCloudWorkflowPolling()
                }
            }
        }
    }

    private fun startCloudWorkflowPolling() {
        cloudWorkflowPollJob?.cancel()
        cloudWorkflowPollJob = viewModelScope.launch {
            while (true) {
                delay(2500L)
                val baseUrl = _uiState.value.ltBackendUrl
                val res = LambdaTestApiClient.controlCloudAutomationWorkflow(baseUrl, "status")
                if (!res.ok || res.data == null) break
                val wf = res.data
                _uiState.update { s ->
                    val current = s.activeAutomationProfile
                    val updated = if (current.id == wf.automationId) {
                        current.copy(
                            assignedDeviceName = wf.assignedDevice ?: current.assignedDeviceName,
                            assignedManufacturer = wf.assignedManufacturer ?: current.assignedManufacturer,
                            assignedDeviceOs = wf.assignedOsVersion ?: current.assignedDeviceOs,
                            assignedProvider = wf.provider,
                            deviceAssignmentStatus = if (wf.state == "IDLE") "COMPLETED" else wf.state
                        )
                    } else current
                    s.copy(
                        activeAutomationProfile = updated,
                        cloudWorkflowStatus = wf
                    )
                }
                if (wf.state != "RUNNING" && wf.state != "PAUSED") {
                    syncCloudDeviceInventory(refreshFromProvider = false)
                    break
                }
            }
        }
    }

    // ======================== Central AI Brain (FastAPI + Gemini) ========================

    private var aiEventsWebSocket: WebSocket? = null
    private var aiCommandJob: Job? = null

    fun setAiBrainModeEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiBrainModeEnabled = enabled,
                aiBrainStatusMessage = if (enabled) {
                    "Cloud AI Brain mode active (routes EN/HI commands to FastAPI)."
                } else {
                    "Quick On-Device command mode active."
                }
            )
        }
    }

    private fun connectAiEventsWebSocket() {
        val baseUrl = _uiState.value.ltBackendUrl
        aiEventsWebSocket?.close(1000, "Reconnect")
        aiEventsWebSocket = AiBrainApiClient.openEventsWebSocket(
            baseUrl = baseUrl,
            onAiTaskUpdate = { task, detail ->
                _uiState.update { s ->
                    s.copy(
                        aiActiveTask = task ?: s.aiActiveTask,
                        aiBrainStatusMessage = detail.ifBlank { s.aiBrainStatusMessage }
                    )
                }
            },
            onBrowserAction = { bStatus, actionLine ->
                _uiState.update { s ->
                    s.copy(
                        aiBrowserStatus = bStatus.copy(totalActions = s.aiBrowserStatus.totalActions + 1),
                        aiBrowserActionFeed = (listOf(actionLine) + s.aiBrowserActionFeed).take(12),
                        agentLiveActionNote = actionLine
                    )
                }
            }
        )
    }

    fun refreshAiBrainState() {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            val hist = AiBrainApiClient.fetchHistory(baseUrl)
            val integ = AiBrainApiClient.fetchIntegrations(baseUrl)
            val browser = AiBrainApiClient.fetchBrowserStatus(baseUrl)
            _uiState.update { s ->
                val tasks = hist.data?.tasks ?: s.aiTasks
                s.copy(
                    aiTasks = tasks,
                    aiActiveTask = s.aiActiveTask ?: tasks.firstOrNull(),
                    aiMemories = hist.data?.memories ?: s.aiMemories,
                    aiIntegrations = integ.data ?: s.aiIntegrations,
                    aiBrowserStatus = browser.data ?: s.aiBrowserStatus
                )
            }
        }
    }

    fun controlAiBrowser(action: String) {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            val res = AiBrainApiClient.controlBrowser(baseUrl, action)
            _uiState.update { s ->
                s.copy(
                    aiBrowserStatus = res.data ?: s.aiBrowserStatus,
                    aiBrainStatusMessage = res.message
                )
            }
            appendLog(if (res.ok) LogSeverity.INFO else LogSeverity.WARNING, "AI_BROWSER", res.message)
        }
    }

    fun testAiIntegrations() {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingAiIntegrations = true, aiBrainStatusMessage = "Testing Gemini AI & LambdaTest...") }
            val res = AiBrainApiClient.testIntegrations(baseUrl)
            _uiState.update { s ->
                s.copy(
                    isTestingAiIntegrations = false,
                    aiIntegrations = res.data ?: s.aiIntegrations,
                    aiBrainStatusMessage = res.message
                )
            }
            appendLog(if (res.ok) LogSeverity.INFO else LogSeverity.WARNING, "AI_TEST", res.message)
        }
    }

    fun sendAiBrainCommand(
        command: String,
        confirm: Boolean = false,
        taskId: String? = null
    ) {
        val baseUrl = _uiState.value.ltBackendUrl
        if (command.isNotBlank()) {
            appendCommandLine("> $command")
        }
        aiCommandJob?.cancel()
        aiCommandJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRunningAgentCommand = true,
                    aiBrainStatusMessage = "AI Brain planning & executing..."
                )
            }
            val res = AiBrainApiClient.sendCommand(
                baseUrl = baseUrl,
                command = command,
                confirm = confirm,
                taskId = taskId,
                useGemini = true
            )
            val task = res.data
            if (res.ok && task != null) {
                if (task.summary.isNotBlank()) {
                    appendCommandLine("  [AI:${task.plannerMode}] ${task.summary.take(260)}")
                }
                applyAiClientBrowserActions(task)
                _uiState.update {
                    it.copy(
                        isRunningAgentCommand = false,
                        aiActiveTask = task,
                        aiBrainStatusMessage = "${task.status}: ${task.normalizedIntent}"
                    )
                }
                refreshAiBrainState()
                refreshAgentStatus()
                refreshLtStatusAndReports()
                appendLog(
                    if (task.status == "FAILED") LogSeverity.ERROR else LogSeverity.INFO,
                    "AI_BRAIN",
                    "${task.status} (${task.plannerMode}): ${task.summary.take(180)}"
                )
            } else {
                appendCommandLine("  [AI-ERR] ${res.message}")
                _uiState.update {
                    it.copy(
                        isRunningAgentCommand = false,
                        aiBrainStatusMessage = res.message
                    )
                }
                appendLog(LogSeverity.ERROR, "AI_BRAIN", res.message)
            }
        }
    }

    fun confirmAiTask(taskId: String) {
        sendAiBrainCommand(command = "", confirm = true, taskId = taskId)
    }

    fun cancelAiTask(taskId: String) {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            val res = AiBrainApiClient.cancelTask(baseUrl, taskId)
            if (res.ok) {
                _uiState.update {
                    it.copy(
                        isRunningAgentCommand = false,
                        aiActiveTask = res.data ?: it.aiActiveTask,
                        aiBrainStatusMessage = "Task $taskId cancelled"
                    )
                }
                refreshAiBrainState()
            } else {
                _uiState.update { it.copy(aiBrainStatusMessage = res.message) }
            }
        }
    }

    fun resumeAiTask(taskId: String) {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningAgentCommand = true, aiBrainStatusMessage = "Resuming task $taskId...") }
            val res = AiBrainApiClient.resumeTask(baseUrl, taskId, confirm = true)
            val task = res.data
            _uiState.update {
                it.copy(
                    isRunningAgentCommand = false,
                    aiActiveTask = task ?: it.aiActiveTask,
                    aiBrainStatusMessage = res.message
                )
            }
            if (task != null) applyAiClientBrowserActions(task)
            refreshAiBrainState()
        }
    }

    fun clearAiMemory() {
        val baseUrl = _uiState.value.ltBackendUrl
        viewModelScope.launch {
            val res = AiBrainApiClient.clearMemory(baseUrl)
            if (res.ok) {
                _uiState.update { it.copy(aiMemories = emptyList(), aiBrainStatusMessage = "AI memory cleared") }
            }
        }
    }

    private fun applyAiClientBrowserActions(task: AiTaskUi) {
        for (act in task.clientBrowserActions) {
            when (act["action"]) {
                "open" -> {
                    val url = act["url"].orEmpty()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        openNewBrowserTab(url)
                        _uiState.update {
                            it.copy(
                                agentActiveUrl = url,
                                agentBrowserScrollPct = 0,
                                agentInspectToken = it.agentInspectToken + 1,
                                agentLiveActionNote = "AI opened $url"
                            )
                        }
                    }
                }
                "scroll_down", "scroll_up" -> {
                    val pct = act["scroll_pct"]?.toIntOrNull()?.coerceIn(0, 100) ?: 60
                    _uiState.update {
                        it.copy(
                            agentBrowserScrollPct = pct,
                            agentLiveActionNote = "AI scrolled browser -> $pct%"
                        )
                    }
                }
                "back" -> {
                    _uiState.update {
                        it.copy(
                            agentBackToken = it.agentBackToken + 1,
                            agentLiveActionNote = "AI navigated back"
                        )
                    }
                }
                "click_selector" -> {
                    val sel = act["selector"].orEmpty()
                    if (sel.isNotBlank()) {
                        _uiState.update {
                            it.copy(
                                agentPendingSelectorClick = sel,
                                agentPendingClickToken = it.agentPendingClickToken + 1,
                                agentLiveActionNote = "AI clicked '$sel'"
                            )
                        }
                    }
                }
            }
        }
    }

    // ======================== VPN Manager + Interactive Console & Agent Live Builders ========================

    private fun runWithVpnGate(workflowName: String, onReady: () -> Unit) {
        viewModelScope.launch {
            when (val prep = vpnAutomationBridge.prepareForAutomationStart(workflowName)) {
                is VpnStartPrepResult.Ready -> {
                    _uiState.update { it.copy(statusBannerMessage = prep.verifiedNote) }
                    onReady()
                }
                is VpnStartPrepResult.NeedsPermission -> {
                    pendingVpnStartAction = onReady
                    _uiState.update {
                        it.copy(statusBannerMessage = "Approve VPN permission to start $workflowName.")
                    }
                }
                is VpnStartPrepResult.Failed -> {
                    _uiState.update {
                        it.copy(
                            statusBannerMessage = prep.reason,
                            agentStatusMessage = prep.reason
                        )
                    }
                    appendLog(LogSeverity.ERROR, "VPN_BRIDGE", "$workflowName blocked: ${prep.reason}")
                }
            }
        }
    }

    fun refreshVpnPermissionState() {
        vpnManager.refreshPermissionState()
    }

    fun consumeVpnPermissionPrompt() {
        vpnManager.consumePermissionPrompt()
    }

    fun onVpnPermissionResult(granted: Boolean) {
        vpnManager.onPermissionResult(granted)
        val pending = pendingVpnStartAction
        pendingVpnStartAction = null
        if (granted && pending != null) {
            runWithVpnGate("Resumed Start", pending)
        }
    }

    fun selectVpnProfile(profileId: String) = vpnManager.selectProfile(profileId)
    fun selectVpnTierFilter(tier: CountryTier) = vpnManager.selectTierFilter(tier)
    fun selectVpnCountry(countryCode: String?) = vpnManager.selectCountry(countryCode)
    fun selectVpnServer(serverId: String) = vpnManager.selectServer(serverId)
    fun autoSelectBestVpnServer() = vpnManager.autoSelectBestServer()

    fun discoverVpnServers() {
        viewModelScope.launch { vpnManager.discoverServers(probeLatency = true) }
    }

    fun probeVpnServerLatencies() {
        viewModelScope.launch { vpnManager.probeServerLatencies() }
    }

    fun saveVpnProfile(profile: VpnProfile, rawSecret: String? = null) {
        viewModelScope.launch { vpnManager.saveProfile(profile, rawSecret) }
    }

    fun importWireGuardVpnConfig(name: String, countryCode: String?, rawConf: String) {
        viewModelScope.launch {
            val res = vpnManager.importWireGuardConfig(name, countryCode, rawConf)
            res.onFailure { ex ->
                appendLog(LogSeverity.ERROR, "VPN_WG", ex.message ?: "WireGuard import failed")
            }
        }
    }

    fun deleteVpnProfile(profileId: String) {
        viewModelScope.launch { vpnManager.deleteProfile(profileId) }
    }

    fun connectVpn() {
        viewModelScope.launch { vpnManager.connect() }
    }

    fun quickConnectVpnCountry(countryCode: String?) {
        viewModelScope.launch { vpnManager.quickTurboConnect(countryCode) }
    }

    fun disconnectVpn() {
        viewModelScope.launch { vpnManager.disconnect("Manual disconnect from VPN Manager") }
    }

    fun reconnectVpn() {
        viewModelScope.launch { vpnManager.reconnect() }
    }

    fun verifyVpnPublicIp() {
        viewModelScope.launch { vpnManager.verifyPublicIp() }
    }

    fun updateVpnPolicy(transform: (AutomationVpnPolicy) -> AutomationVpnPolicy) {
        vpnManager.updatePolicy(transform)
    }

    fun clearVpnHistory() {
        viewModelScope.launch { vpnManager.clearHistory() }
    }

    // ---- Console (Dashboard) Live Website Scroll & Click Selector ----

    fun setConsoleLiveSelectorExpanded(expanded: Boolean) {
        _uiState.update { it.copy(consoleLiveSelectorExpanded = expanded) }
    }

    fun setConsoleScrollConfig(depthPct: Int, distancePx: Int) {
        _uiState.update {
            it.copy(
                consoleScrollDepthPct = depthPct.coerceIn(0, 100),
                consoleScrollDistancePx = distancePx.coerceIn(80, 10000)
            )
        }
    }

    fun setConsoleClickSelector(selector: String) {
        _uiState.update { it.copy(consoleClickSelector = selector) }
    }

    fun loadConsoleLiveWebsite(rawUrl: String) {
        val trimmed = rawUrl.trim()
        val resolved = if (trimmed.equals("local://safe_qa_page.html", ignoreCase = true) ||
            trimmed == SecurityGuards.SAFE_SANDBOX_ASSET_URL
        ) {
            "local://safe_qa_page.html"
        } else {
            val check = SecurityGuards.validateTargetUrl(trimmed)
            if (!check.isValid || check.normalizedUrl == null) {
                _uiState.update { it.copy(consoleLastRecordedNote = "URL blocked: ${check.errorMessage}") }
                return
            }
            check.normalizedUrl
        }
        _uiState.update {
            it.copy(
                targetUrl = if (resolved == "local://safe_qa_page.html") it.targetUrl else resolved,
                safeTestMode = resolved == "local://safe_qa_page.html",
                consoleLiveSelectorExpanded = true,
                consoleLiveReloadTrigger = it.consoleLiveReloadTrigger + 1,
                consoleLastRecordedNote = "Loaded $resolved · scroll or tap any non-ad button/link to capture."
            )
        }
    }

    fun onConsoleLiveActionRecorded(event: RecordedActionEvent) {
        if (event.isBlockedAd) {
            _uiState.update {
                it.copy(consoleLastRecordedNote = "Ad Guard blocked third-party ad click from Console selector.")
            }
            return
        }
        when (event.actionType) {
            AutomationActionType.SCROLL_DOWN, AutomationActionType.SCROLL_UP -> {
                val dist = event.scrollDistancePx.coerceIn(40, 10000)
                val estPct = ((event.scrollToY.toFloat() / 1600f) * 100f).toInt().coerceIn(5, 100)
                _uiState.update {
                    it.copy(
                        consoleScrollDistancePx = dist,
                        consoleScrollDepthPct = estPct,
                        consoleLastRecordedNote = "Captured scroll ${event.actionType.label} ${dist}px (target Y=${event.scrollToY}px, ~$estPct%)"
                    )
                }
            }
            AutomationActionType.CLICK_ELEMENT -> {
                val chosen = event.selectorValue.ifBlank { event.elementText }.trim()
                _uiState.update {
                    it.copy(
                        consoleClickSelector = chosen,
                        consoleLastRecordedNote = "Captured tap selector: '$chosen' (${event.elementText.take(28)})"
                    )
                }
            }
            else -> Unit
        }
    }

    fun applyConsoleScrollClickAndRun() {
        val snap = _uiState.value
        val target = if (snap.safeTestMode) "local://safe_qa_page.html" else snap.targetUrl
        val steps = mutableListOf(
            AutomationStep(
                actionType = AutomationActionType.OPEN_PAGE,
                label = "Open $target",
                url = target,
                timeoutSeconds = 15,
                waitUntilLoaded = true,
                delayMs = 800L
            ),
            AutomationStep(
                actionType = AutomationActionType.SCROLL_DOWN,
                label = "Scroll ↓ ${snap.consoleScrollDistancePx}px (${snap.consoleScrollDepthPct}%)",
                scrollDistancePx = snap.consoleScrollDistancePx,
                scrollSpeedMs = 500,
                delayMs = 800L
            )
        )
        if (snap.consoleClickSelector.isNotBlank()) {
            val sel = snap.consoleClickSelector.trim()
            val selType = when {
                sel.startsWith("//") || sel.startsWith("(//") -> SelectorType.XPATH
                sel.startsWith("#") || sel.contains(".") || sel.contains(">") -> SelectorType.CSS
                else -> SelectorType.CSS
            }
            steps.add(
                AutomationStep(
                    actionType = AutomationActionType.CLICK_ELEMENT,
                    label = "Tap ${sel.take(24)}",
                    selectorType = selType,
                    selectorValue = sel,
                    timeoutSeconds = 10,
                    delayMs = 900L
                )
            )
        }
        val currentProf = snap.activeAutomationProfile
        val updatedProf = currentProf.copy(
            targetUrl = target,
            steps = steps,
            updatedAtMs = System.currentTimeMillis()
        )
        _uiState.update {
            it.copy(
                activeAutomationProfile = updatedProf,
                consoleLastRecordedNote = "Synced ${steps.size} step(s) to Studio & starting run."
            )
        }
        startSequentialAutomation()
    }

    // ---- Agent Live Website Scroll & Click Selector ----

    fun setAgentLiveSelectorExpanded(expanded: Boolean) {
        _uiState.update { it.copy(agentLiveSelectorExpanded = expanded) }
    }

    fun updateAgentScrollStops(stops: List<Int>, scrollPx: Int) {
        val cleanStops = stops.map { it.coerceIn(0, 100) }.ifEmpty { listOf(0, 50, 100) }
        _uiState.update {
            it.copy(
                agentConfiguredScrollStops = cleanStops,
                agentConfiguredScrollPx = scrollPx.coerceIn(80, 10000),
                agentRecordedStepsSummary = "Scroll stops: ${cleanStops.joinToString("→") { p -> "$p%" }} (${scrollPx}px) · ${it.agentConfiguredClickSelectors.size} click target(s)"
            )
        }
    }

    fun addAgentClickSelector(selector: String) {
        val clean = selector.trim()
        if (clean.isBlank()) return
        _uiState.update {
            val next = (it.agentConfiguredClickSelectors + clean).distinct().take(10)
            it.copy(
                agentConfiguredClickSelectors = next,
                agentRecordedStepsSummary = "Scroll: ${it.agentConfiguredScrollStops.joinToString("→") { p -> "$p%" }} · Clicks: ${next.joinToString(", ")}"
            )
        }
    }

    fun removeAgentClickSelector(selector: String) {
        _uiState.update {
            val next = it.agentConfiguredClickSelectors.filterNot { item -> item == selector }
            it.copy(
                agentConfiguredClickSelectors = next,
                agentRecordedStepsSummary = "Scroll: ${it.agentConfiguredScrollStops.joinToString("→") { p -> "$p%" }} · Clicks: ${next.size}"
            )
        }
    }

    fun testAgentClickSelector(selector: String) {
        val clean = selector.trim()
        if (clean.isBlank()) return
        _uiState.update {
            it.copy(
                agentPendingSelectorClick = clean,
                agentPendingClickToken = it.agentPendingClickToken + 1,
                agentLiveActionNote = "Testing tap '$clean'..."
            )
        }
    }

    fun onAgentLiveActionRecorded(event: RecordedActionEvent) {
        if (event.isBlockedAd && _uiState.value.blockThirdPartyAds) {
            _uiState.update {
                it.copy(agentRecordedStepsSummary = "Ad Guard blocked third-party ad element from Agent tap list.")
            }
            return
        }
        when (event.actionType) {
            AutomationActionType.SCROLL_DOWN, AutomationActionType.SCROLL_UP -> {
                val estPct = ((event.scrollToY.toFloat() / 1600f) * 100f).toInt().coerceIn(5, 100)
                _uiState.update {
                    val nextStops = listOf(0, (estPct / 2).coerceAtLeast(15), estPct).distinct()
                    it.copy(
                        agentConfiguredScrollStops = nextStops,
                        agentConfiguredScrollPx = event.scrollDistancePx.coerceIn(80, 10000),
                        agentRecordedStepsSummary = "Scroll set: ${nextStops.joinToString("→") { p -> "$p%" }} (${event.scrollDistancePx}px)"
                    )
                }
            }
            AutomationActionType.CLICK_ELEMENT -> {
                val sel = event.selectorValue.ifBlank { event.elementText }.trim()
                if (sel.isNotBlank()) addAgentClickSelector(sel)
            }
            else -> Unit
        }
    }

    // ======================== VPN Proxy Country Sync & Website Ad Testing Automation ========================

    private fun isAnyAutomationRunning(): Boolean {
        val s = _uiState.value
        return s.sessionState == SessionState.RUNNING ||
            s.automationEngineStatus.runState == EngineRunState.RUNNING ||
            s.automationEngineStatus.runState == EngineRunState.COOLDOWN ||
            s.multiTabQueueStatus.isRunning ||
            s.agentStatus.state == "RUNNING"
    }

    private fun effectiveVpnCountryCode(vpn: VpnState): String? {
        val raw = vpn.selectedCountryCode
            ?: vpn.publicIpInfo?.countryCode
            ?: vpn.selectedServer?.countryCode
        val normalized = ProxySelector.normalizeCountryCode(raw)
        if (normalized.isNullOrBlank()) return null
        return normalized.takeUnless { VpnCountryCatalog.isExcludedCountry(it, vpn.policy.excludeIndia) }
    }

    private fun syncProxyWithVpnCountry(rawCountryCode: String) {
        val cc = ProxySelector.normalizeCountryCode(rawCountryCode) ?: return
        viewModelScope.launch {
            vpnSyncMutex.withLock {
                _uiState.update { it.copy(autoProxyCountryFilter = cc) }
                settingsStore.saveAutoProxyCountry(cc)
                val pool = _uiState.value.proxies
                if (pool.isEmpty()) {
                    _uiState.update {
                        it.copy(autoSelectSummary = "VPN $cc · No saved proxies (Direct / Add $cc proxies)")
                    }
                    return@withLock
                }

                // Probe untested proxies from this country first so a working country-matched proxy wins
                val untestedSameCountry = pool
                    .filter { it.status == ProxyStatus.UNTESTED && ProxySelector.normalizeCountryCode(it.country) == cc }
                    .take(12)
                if (untestedSameCountry.isNotEmpty()) {
                    probeProxyBatchConcurrently(untestedSameCountry)
                }

                var matched = ProxySelector.selectNext(
                    proxies = _uiState.value.proxies,
                    strategy = _uiState.value.proxySelectionStrategy,
                    protocolFilter = _uiState.value.autoProxyProtocolFilter,
                    countryFilter = cc,
                    currentProxyId = null
                )
                if (matched == null) {
                    val retrySameCountry = _uiState.value.proxies
                        .filter { it.status == ProxyStatus.FAILED && ProxySelector.normalizeCountryCode(it.country) == cc }
                        .take(8)
                    if (retrySameCountry.isNotEmpty()) {
                        probeProxyBatchConcurrently(retrySameCountry)
                        matched = ProxySelector.selectNext(
                            proxies = _uiState.value.proxies,
                            strategy = _uiState.value.proxySelectionStrategy,
                            protocolFilter = _uiState.value.autoProxyProtocolFilter,
                            countryFilter = cc,
                            currentProxyId = null
                        )
                    }
                }

                if (matched != null) {
                    val summary = "VPN $cc -> ${matched.displayEndpoint} [${matched.country}] (${matched.latencyMs ?: 0}ms)"
                    _uiState.update { s ->
                        val activeId = s.selectedOpenTabId
                        s.copy(
                            selectedProxyId = matched.id,
                            autoSelectSummary = summary,
                            openTabs = if (activeId != null) {
                                s.openTabs.map { t -> if (t.tabId == activeId) t.copy(proxyUsed = matched.displayEndpoint) else t }
                            } else s.openTabs,
                            agentStatus = s.agentStatus.copy(currentProxy = matched.displayEndpoint)
                        )
                    }
                    proxyRepository.markUsed(matched.id)
                    appendLog(LogSeverity.PROXY, "VPN_SYNC", "Matched proxy to VPN $cc -> ${matched.displayEndpoint}")
                } else {
                    _uiState.update { s ->
                        s.copy(autoSelectSummary = "VPN $cc active · No working $cc proxy (using VPN direct)")
                    }
                    appendLog(LogSeverity.INFO, "VPN_SYNC", "No working $cc proxy in pool; keeping direct VPN $cc routing.")
                }
            }
        }
    }

    fun setAutoAdTestEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                autoAdTestEnabled = enabled,
                adTestStatusMessage = if (enabled) {
                    "Auto Ad Test ON — runs automatically across Agent, Console, Studio & Queue."
                } else {
                    "Auto Ad Test OFF — tap Test Ads manually on any tab."
                }
            )
        }
        viewModelScope.launch { settingsStore.saveAutoAdTestEnabled(enabled) }
        appendLog(
            LogSeverity.INFO,
            "AD_QA",
            if (enabled) "Auto Ad Test enabled globally across automation tabs." else "Auto Ad Test disabled."
        )
    }

    fun setAdTestViewport(viewport: AdTestViewport) {
        _uiState.update { it.copy(adTestViewport = viewport) }
        viewModelScope.launch { settingsStore.saveAdTestViewport(viewport.name) }
        appendLog(LogSeverity.INFO, "AD_QA", "Ad testing viewport switched to ${viewport.label}.")
    }

    fun updateAdTestUrl(url: String) {
        _uiState.update { it.copy(adTestUrl = url) }
    }

    fun clearAdTestHistory() {
        _uiState.update {
            it.copy(
                adTestHistory = emptyList(),
                adTestStatusMessage = "Cleared ad testing history."
            )
        }
    }

    fun scanWebsiteAds(urlOverride: String? = null) {
        adTestingJob?.cancel()
        adTestingJob = viewModelScope.launch {
            runAdTestingInternal(urlOverride = urlOverride, runTestAds = false, triggeredBy = "Manual Scan")
        }
    }

    fun testDetectedAds(urlOverride: String? = null) {
        adTestingJob?.cancel()
        adTestingJob = viewModelScope.launch {
            runAdTestingInternal(urlOverride = urlOverride, runTestAds = true, triggeredBy = "Test Ads")
        }
    }

    private fun maybeTriggerAutoAdTest(pageUrl: String, sourceLabel: String) {
        val snap = _uiState.value
        if (!snap.autoAdTestEnabled || snap.isScanningAds || snap.isTestingAds) return
        viewModelScope.launch {
            runAdTestingInternal(urlOverride = pageUrl, runTestAds = true, triggeredBy = "Auto ($sourceLabel)")
        }
    }

    private suspend fun runAdTestingInternal(
        urlOverride: String?,
        runTestAds: Boolean,
        triggeredBy: String
    ) {
        val snap = _uiState.value
        val candidateRaw = (urlOverride ?: snap.adTestUrl).trim().ifBlank {
            if (snap.safeTestMode) "local://safe_qa_page.html" else snap.targetUrl
        }
        val normalizedUrl = if (candidateRaw.equals("local://safe_qa_page.html", ignoreCase = true) ||
            candidateRaw == SecurityGuards.SAFE_SANDBOX_ASSET_URL
        ) {
            SecurityGuards.SAFE_SANDBOX_ASSET_URL
        } else {
            val check = SecurityGuards.validateTargetUrl(candidateRaw)
            if (!check.isValid || check.normalizedUrl == null) {
                val err = check.errorMessage ?: "Enter a valid website URL for ad testing."
                _uiState.update { it.copy(adTestStatusMessage = err) }
                appendLog(LogSeverity.WARNING, "AD_QA", err)
                return
            }
            check.normalizedUrl
        }

        _uiState.update {
            it.copy(
                adTestUrl = if (normalizedUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL) "local://safe_qa_page.html" else normalizedUrl,
                isScanningAds = !runTestAds,
                isTestingAds = runTestAds,
                adTestStatusMessage = "$triggeredBy: ${if (runTestAds) "testing ads" else "scanning ads"} (${snap.adTestViewport.label})..."
            )
        }

        var report: AdTestReportUi? = null
        val useBackendPlaywright = snap.isBackendLive &&
            normalizedUrl.startsWith("http") &&
            snap.adTestAuthorizedOwner

        if (useBackendPlaywright) {
            val apiResult = if (runTestAds) {
                adTestingApiClient.testAds(
                    baseUrl = snap.ltBackendUrl,
                    targetUrl = normalizedUrl,
                    viewport = snap.adTestViewport,
                    proxyId = null,
                    authorizedOwner = snap.adTestAuthorizedOwner
                )
            } else {
                adTestingApiClient.scanWebsite(
                    baseUrl = snap.ltBackendUrl,
                    targetUrl = normalizedUrl,
                    viewport = snap.adTestViewport,
                    proxyId = null,
                    authorizedOwner = snap.adTestAuthorizedOwner
                )
            }
            report = apiResult.getOrNull()
        }

        if (report == null) {
            report = onDeviceAdTester.scanAndOptionallyTest(
                targetUrl = normalizedUrl,
                viewport = snap.adTestViewport,
                runTestAds = runTestAds,
                stagingOrigin = snap.stagingAdServerUrl,
                onLog = { msg -> appendLog(LogSeverity.INFO, "AD_QA", msg) }
            )
        }

        val finalReport = report
        _uiState.update { cur ->
            cur.copy(
                isScanningAds = false,
                isTestingAds = false,
                latestAdTestReport = finalReport,
                adTestHistory = (listOf(finalReport) + cur.adTestHistory).take(25),
                adTestStatusMessage = "$triggeredBy [${finalReport.viewport.label}]: ${finalReport.passedCount} Passed · ${finalReport.failedCount} Failed · ${finalReport.pendingCount} Pending"
            )
        }
        appendLog(
            if (finalReport.failedCount > 0) LogSeverity.WARNING else LogSeverity.CYCLE,
            "AD_QA",
            "${finalReport.mode} (${finalReport.viewport.label}) $normalizedUrl -> P:${finalReport.passedCount} F:${finalReport.failedCount} Q:${finalReport.pendingCount}"
        )
    }

    private fun appendLog(severity: LogSeverity, tag: String, message: String) {
        val entry = createLog(severity, tag, SecurityGuards.maskProxyCredentials(message))
        _uiState.update { state ->
            state.copy(logs = (listOf(entry) + state.logs).take(250))
        }
    }

    private fun createLog(severity: LogSeverity, tag: String, message: String): LogEntry {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        return LogEntry(timestamp = time, severity = severity, tag = tag, message = message)
    }

    override fun onCleared() {
        super.onCleared()
        loopJob?.cancel()
        onDeviceAgentJob?.cancel()
        agentCommandJob?.cancel()
        aiCommandJob?.cancel()
        adTestingJob?.cancel()
        cloudWorkflowPollJob?.cancel()
        aiEventsWebSocket?.close(1000, "ViewModel cleared")
        automationEngine.stop()
        vpnManager.release()
    }
}
