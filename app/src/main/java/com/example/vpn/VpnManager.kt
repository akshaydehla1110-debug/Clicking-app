package com.example.vpn

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.example.data.SettingsStore
import com.example.model.LogSeverity
import com.example.model.ProxyEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

class VpnPermissionRequiredException(
    message: String = "Android VPN permission must be granted before connecting."
) : IllegalStateException(message)

interface VpnPlatformAdapter {
    fun hasVpnPermission(): Boolean
    fun isOsVpnTransportActive(): Boolean
    fun startVpnService(profile: VpnProfile, server: VpnServer): Boolean
    fun stopVpnService(): Boolean
}

class AndroidVpnPlatformAdapter(
    private val context: Context
) : VpnPlatformAdapter {

    override fun hasVpnPermission(): Boolean {
        return runCatching { VpnService.prepare(context) == null }.getOrDefault(false)
    }

    override fun isOsVpnTransportActive(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            val active = cm.activeNetwork
            val caps = if (active != null) cm.getNetworkCapabilities(active) else null
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return@runCatching true
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        }.getOrDefault(false)
    }

    override fun startVpnService(profile: VpnProfile, server: VpnServer): Boolean {
        return runCatching {
            val intent = Intent(context, VpnConnectionService::class.java).apply {
                action = VpnConnectionService.ACTION_CONNECT
                putExtra(VpnConnectionService.EXTRA_SESSION_NAME, "${profile.name} · ${server.hostname}")
                putExtra(VpnConnectionService.EXTRA_SERVER_HOST, server.hostname)
                putExtra(VpnConnectionService.EXTRA_SERVER_IP, server.ipv4)
                putExtra(VpnConnectionService.EXTRA_SERVER_PORT, server.port)
                putExtra(VpnConnectionService.EXTRA_COUNTRY_CODE, server.countryCode)
                putExtra(VpnConnectionService.EXTRA_TUNNEL_CIDR, profile.tunnelAddressCidr)
                putExtra(VpnConnectionService.EXTRA_DNS_SERVERS, profile.dnsServers)
                putExtra(VpnConnectionService.EXTRA_MTU, profile.mtu)
            }
            ContextCompat.startForegroundService(context, intent)
            true
        }.getOrDefault(false)
    }

    override fun stopVpnService(): Boolean {
        return runCatching {
            val intent = Intent(context, VpnConnectionService::class.java).apply {
                action = VpnConnectionService.ACTION_DISCONNECT
            }
            context.startService(intent)
            true
        }.getOrDefault(false)
    }
}

/**
 * Central state & lifecycle manager for TabPulse QA's VPN module.
 * Coordinates VpnRepository, Android VpnService, ConnectivityManager callbacks,
 * real server discovery, public IP verification, and encrypted profile credentials.
 */
class VpnManager(
    private val context: Context,
    private val repository: VpnRepository,
    private val eventLogger: VpnEventLogger,
    private val settingsStore: SettingsStore,
    private val scope: CoroutineScope,
    private val onAppLog: (LogSeverity, String, String) -> Unit,
    private val platformAdapter: VpnPlatformAdapter = AndroidVpnPlatformAdapter(context)
) {
    private val _state = MutableStateFlow(VpnState())
    val state: StateFlow<VpnState> = _state.asStateFlow()

    private var connectivityCallback: ConnectivityManager.NetworkCallback? = null
    private var reconnectingJob: Job? = null
    private var failoverJob: Job? = null
    private val failoverMutex = Mutex()
    @Volatile private var lastWebViewFailoverAtMs: Long = 0L
    @Volatile private var webViewAutoRetryCount: Int = 0
    private var initialized = false
    private var savedProxiesProvider: () -> List<ProxyEntry> = { emptyList() }

    fun setSavedProxiesProvider(provider: () -> List<ProxyEntry>) {
        savedProxiesProvider = provider
    }

    fun initialize() {
        if (initialized) return
        initialized = true

        scope.launch {
            repository.ensureDefaultProfiles()
            val savedSettings = runCatching { settingsStore.settingsFlow.first() }.getOrNull()
            if (savedSettings != null) {
                val restoredStop = runCatching {
                    VpnStopBehavior.valueOf(savedSettings.vpnStopBehavior)
                }.getOrDefault(VpnStopBehavior.KEEP_CONNECTED)
                val restoredPolicy = AutomationVpnPolicy(
                    requireVpnBeforeStart = savedSettings.vpnRequireBeforeStart,
                    verifyPublicIpAfterConnect = savedSettings.vpnVerifyPublicIp,
                    pauseNetworkActionsOnDrop = savedSettings.vpnPauseOnDrop,
                    autoReconnectOnDrop = savedSettings.vpnAutoReconnect,
                    maxReconnectAttempts = savedSettings.vpnMaxRetries,
                    stopBehavior = restoredStop,
                    bindCountryPerTab = savedSettings.vpnBindCountryPerTab,
                    excludeIndia = savedSettings.vpnExcludeIndia
                )
                _state.update {
                    it.copy(
                        activeProfileId = savedSettings.activeVpnProfileId.takeIf { id -> id.isNotBlank() } ?: it.activeProfileId,
                        policy = restoredPolicy,
                        isVpnPermissionGranted = platformAdapter.hasVpnPermission()
                    )
                }
            } else {
                refreshPermissionState()
            }
        }

        scope.launch {
            repository.profilesFlow.collect { list ->
                _state.update { cur ->
                    val resolvedActiveId = cur.activeProfileId?.takeIf { id -> list.any { it.id == id } }
                        ?: list.firstOrNull()?.id
                    cur.copy(
                        profiles = list,
                        activeProfileId = resolvedActiveId
                    )
                }
            }
        }

        scope.launch {
            repository.serversFlow.collect { servers ->
                _state.update { cur ->
                    val excludeIndia = cur.policy.excludeIndia
                    val filteredServers = servers.filter {
                        !VpnCountryCatalog.isExcludedCountry(it.countryCode, excludeIndia)
                    }
                    val sanitizedCountry = cur.selectedCountryCode?.takeIf {
                        !VpnCountryCatalog.isExcludedCountry(it, excludeIndia)
                    }
                    val countries = repository.buildCountryOptions(
                        servers = filteredServers,
                        tierFilter = cur.selectedTierFilter,
                        excludeIndia = excludeIndia
                    )
                    val resolvedServer = cur.selectedServerId?.takeIf { sid -> filteredServers.any { it.id == sid } }
                        ?: cur.activeProfile?.selectedServerId?.takeIf { sid -> filteredServers.any { it.id == sid } }
                        ?: repository.selectBestServer(
                            servers = filteredServers,
                            countryCode = sanitizedCountry ?: cur.activeProfile?.preferredCountryCode,
                            tierFilter = cur.selectedTierFilter,
                            excludeIndia = excludeIndia
                        )?.id
                    cur.copy(
                        servers = filteredServers,
                        countries = countries,
                        selectedCountryCode = sanitizedCountry,
                        selectedServerId = resolvedServer
                    )
                }
            }
        }

        scope.launch {
            eventLogger.historyFlow.collect { history ->
                _state.update { it.copy(history = history) }
            }
        }

        scope.launch {
            VpnConnectionService.serviceState.collect { svc ->
                _state.update { cur ->
                    val osActive = platformAdapter.isOsVpnTransportActive()
                    val tunnelNow = svc.isTunnelOpen || osActive
                    val nextStatus = when {
                        svc.isEstablishing -> VpnConnectionStatus.CONNECTING
                        svc.isTunnelOpen -> VpnConnectionStatus.CONNECTED
                        cur.connectionStatus == VpnConnectionStatus.CONNECTING ||
                            cur.connectionStatus == VpnConnectionStatus.RECONNECTING ||
                            cur.connectionStatus == VpnConnectionStatus.PAUSED_WAITING_NETWORK -> cur.connectionStatus
                        cur.connectionStatus == VpnConnectionStatus.CONNECTED && !tunnelNow ->
                            VpnConnectionStatus.DISCONNECTED
                        else -> cur.connectionStatus
                    }
                    cur.copy(
                        connectionStatus = nextStatus,
                        isTunnelInterfaceActive = tunnelNow,
                        connectedSinceMs = svc.connectedSinceMs ?: cur.connectedSinceMs,
                        connectionDurationSeconds = if (svc.isTunnelOpen) svc.durationSeconds else if (!tunnelNow) 0L else cur.connectionDurationSeconds,
                        rxBytes = if (svc.rxBytes > 0L) svc.rxBytes else cur.rxBytes,
                        txBytes = if (svc.txBytes > 0L) svc.txBytes else cur.txBytes,
                        lastError = svc.lastError ?: cur.lastError
                    )
                }
            }
        }

        registerVpnNetworkCallback()
    }

    private fun registerVpnNetworkCallback() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    _state.update { cur ->
                        cur.copy(
                            isTunnelInterfaceActive = true,
                            connectionStatus = if (cur.connectionStatus == VpnConnectionStatus.CONNECTING ||
                                cur.connectionStatus == VpnConnectionStatus.RECONNECTING ||
                                cur.connectionStatus == VpnConnectionStatus.PAUSED_WAITING_NETWORK
                            ) {
                                VpnConnectionStatus.CONNECTED
                            } else {
                                cur.connectionStatus
                            }
                        )
                    }
                }

                override fun onLost(network: Network) {
                    val stillUp = platformAdapter.isOsVpnTransportActive() ||
                        VpnConnectionService.serviceState.value.isTunnelOpen
                    if (!stillUp) {
                        val curState = _state.value
                        val isIntentionalTransition = curState.connectionStatus == VpnConnectionStatus.CONNECTING ||
                            curState.connectionStatus == VpnConnectionStatus.RECONNECTING ||
                            curState.connectionStatus == VpnConnectionStatus.DISCONNECTING ||
                            curState.connectionStatus == VpnConnectionStatus.DISCONNECTED
                        if (isIntentionalTransition) return

                        val wasConnected = curState.connectionStatus == VpnConnectionStatus.CONNECTED
                        _state.update { cur ->
                            cur.copy(
                                isTunnelInterfaceActive = false,
                                connectionStatus = if (wasConnected) VpnConnectionStatus.ERROR else cur.connectionStatus,
                                lastError = if (wasConnected) "VPN network tunnel lost." else cur.lastError
                            )
                        }
                        if (wasConnected) {
                            scope.launch {
                                val s = _state.value
                                eventLogger.logEvent(
                                    eventType = "DROP",
                                    status = "LOST",
                                    serverName = s.selectedServer?.hostname ?: "",
                                    countryCode = s.selectedServer?.countryCode ?: "",
                                    publicIp = s.publicIpInfo?.ipAddress ?: "",
                                    details = "OS VPN transport dropped unexpectedly."
                                )
                            }
                        }
                    }
                }
            }
            cm.registerNetworkCallback(req, cb)
            connectivityCallback = cb
        }
    }

    fun release() {
        reconnectingJob?.cancel()
        VpnTunnelRouter.clearSynchronouslyStateOnly()
        connectivityCallback?.let { cb ->
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
        connectivityCallback = null
    }

    fun refreshPermissionState(): Boolean {
        val granted = platformAdapter.hasVpnPermission()
        _state.update { it.copy(isVpnPermissionGranted = granted) }
        return granted
    }

    fun requestVpnPermission() {
        _state.update {
            it.copy(
                pendingVpnPermissionRequest = true,
                statusMessage = "Approve Android VPN permission dialog to establish tunnel."
            )
        }
    }

    fun consumePermissionPrompt() {
        _state.update { it.copy(pendingVpnPermissionRequest = false) }
    }

    fun onPermissionResult(granted: Boolean) {
        _state.update {
            it.copy(
                isVpnPermissionGranted = granted,
                pendingVpnPermissionRequest = false,
                lastError = if (granted) null else "VPN permission denied by user.",
                statusMessage = if (granted) "VPN permission granted." else "VPN permission denied."
            )
        }
        scope.launch {
            eventLogger.logEvent(
                eventType = "PERMISSION",
                status = if (granted) "GRANTED" else "DENIED",
                details = if (granted) "Android VpnService consent granted." else "Android VpnService consent denied."
            )
        }
    }

    fun selectProfile(profileId: String) {
        val profile = _state.value.profiles.firstOrNull { it.id == profileId } ?: return
        _state.update { cur ->
            val excludeIndia = cur.policy.excludeIndia
            val prefCountry = profile.preferredCountryCode?.takeIf {
                !VpnCountryCatalog.isExcludedCountry(it, excludeIndia)
            }
            val effectiveCountry = prefCountry ?: cur.selectedCountryCode?.takeIf {
                !VpnCountryCatalog.isExcludedCountry(it, excludeIndia)
            }
            val bestForProfile = profile.selectedServerId?.takeIf { sid -> cur.servers.any { it.id == sid } }
                ?: repository.selectBestServer(
                    servers = cur.servers,
                    countryCode = effectiveCountry,
                    tierFilter = profile.preferredTier,
                    excludeIndia = excludeIndia
                )?.id
            cur.copy(
                activeProfileId = profile.id,
                selectedCountryCode = effectiveCountry,
                selectedTierFilter = profile.preferredTier,
                selectedServerId = bestForProfile,
                countries = repository.buildCountryOptions(cur.servers, profile.preferredTier, excludeIndia = excludeIndia),
                statusMessage = "Selected profile: ${profile.name}"
            )
        }
        scope.launch { settingsStore.saveActiveVpnProfileId(profileId) }
    }

    fun selectTierFilter(tier: CountryTier) {
        _state.update { cur ->
            val excludeIndia = cur.policy.excludeIndia
            val countries = repository.buildCountryOptions(cur.servers, tier, excludeIndia = excludeIndia)
            val best = repository.selectBestServer(
                servers = cur.servers,
                countryCode = cur.selectedCountryCode,
                tierFilter = tier,
                excludeIndia = excludeIndia
            ) ?: repository.selectBestServer(cur.servers, countryCode = null, tierFilter = tier, excludeIndia = excludeIndia)
            cur.copy(
                selectedTierFilter = tier,
                countries = countries,
                selectedServerId = best?.id ?: cur.selectedServerId
            )
        }
    }

    fun selectCountry(countryCode: String?) {
        val clean = countryCode?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotBlank() && it != "ALL" }
        val excludeIndia = _state.value.policy.excludeIndia
        if (clean != null && VpnCountryCatalog.isExcludedCountry(clean, excludeIndia)) {
            _state.update {
                it.copy(
                    lastError = "India (IN) is excluded by Strict Non-India VPN policy.",
                    statusMessage = "India (IN) blocked — select any non-India country (US, GB, DE, NL, SG, JP...)."
                )
            }
            return
        }
        _state.update { cur ->
            val best = repository.selectBestServer(
                servers = cur.servers,
                countryCode = clean,
                tierFilter = cur.selectedTierFilter,
                excludeIndia = excludeIndia
            ) ?: repository.selectBestServer(
                servers = cur.servers,
                countryCode = clean,
                tierFilter = CountryTier.ALL,
                excludeIndia = excludeIndia
            )
            cur.copy(
                selectedCountryCode = clean,
                selectedServerId = best?.id ?: cur.selectedServerId,
                lastError = null,
                statusMessage = if (clean != null) {
                    "Selected ${VpnCountryCatalog.flagEmoji(clean)} ${VpnCountryCatalog.displayCountryName(clean)} (Non-India)"
                } else {
                    "Auto mode: Fastest available Non-India country"
                }
            )
        }
    }

    fun selectServer(serverId: String) {
        val server = _state.value.servers.firstOrNull { it.id == serverId } ?: return
        if (VpnCountryCatalog.isExcludedCountry(server.countryCode, _state.value.policy.excludeIndia)) {
            _state.update {
                it.copy(
                    lastError = "India (IN) servers are blocked by Strict Non-India VPN policy.",
                    statusMessage = "Select a non-India server."
                )
            }
            return
        }
        _state.update { cur ->
            cur.copy(
                selectedServerId = server.id,
                selectedCountryCode = server.countryCode,
                latencyMs = server.latencyMs ?: cur.latencyMs,
                stabilityPct = server.reliabilityScore,
                lastError = null,
                statusMessage = "Selected ${server.flagEmoji} ${server.hostname} (${server.city.ifBlank { server.countryName }})"
            )
        }
    }

    fun autoSelectBestServer(): VpnServer? {
        val cur = _state.value
        val best = repository.selectBestServer(
            servers = cur.servers,
            countryCode = cur.selectedCountryCode,
            tierFilter = cur.selectedTierFilter,
            excludeIndia = cur.policy.excludeIndia
        ) ?: repository.selectBestServer(
            servers = cur.servers,
            countryCode = null,
            tierFilter = CountryTier.ALL,
            excludeIndia = cur.policy.excludeIndia
        )
        if (best != null) {
            selectServer(best.id)
        }
        return best
    }

    suspend fun discoverServers(probeLatency: Boolean = true): ServerDiscoveryOutcome {
        val profile = _state.value.activeProfile
            ?: return ServerDiscoveryOutcome(false, emptyList(), "No active VPN profile configured.")
        val excludeIndia = _state.value.policy.excludeIndia
        _state.update {
            it.copy(
                isDiscoveringServers = true,
                lastError = null,
                statusMessage = "Discovering live non-India servers from ${profile.providerName}..."
            )
        }
        val outcome = repository.discoverServers(
            profile = profile,
            excludeIndia = excludeIndia,
            savedProxies = savedProxiesProvider()
        )
        if (outcome.ok && probeLatency && outcome.servers.isNotEmpty()) {
            val probed = repository.probeServersLatency(outcome.servers, maxCount = 24)
            _state.update { cur ->
                val merged = cur.servers.map { existing ->
                    probed.firstOrNull { it.id == existing.id } ?: existing
                }
                val best = repository.selectBestServer(
                    servers = merged,
                    countryCode = cur.selectedCountryCode ?: profile.preferredCountryCode,
                    tierFilter = cur.selectedTierFilter,
                    excludeIndia = cur.policy.excludeIndia
                )
                cur.copy(
                    isDiscoveringServers = false,
                    selectedServerId = best?.id ?: cur.selectedServerId,
                    latencyMs = best?.latencyMs ?: cur.latencyMs,
                    statusMessage = outcome.message
                )
            }
        } else {
            _state.update { cur ->
                cur.copy(
                    isDiscoveringServers = false,
                    lastError = if (outcome.ok) null else outcome.message,
                    statusMessage = outcome.message
                )
            }
        }
        eventLogger.logEvent(
            eventType = "DISCOVERY",
            status = if (outcome.ok) "OK" else "FAILED",
            serverName = profile.providerName,
            countryCode = _state.value.selectedCountryCode ?: "",
            details = outcome.message
        )
        return outcome
    }

    suspend fun probeServerLatencies() {
        val curState = _state.value
        val targetCountry = curState.selectedCountryCode
        val pool = curState.servers
            .filter { !VpnCountryCatalog.isExcludedCountry(it.countryCode, curState.policy.excludeIndia) }
            .filter { targetCountry == null || it.countryCode.equals(targetCountry, ignoreCase = true) }
            .ifEmpty { curState.servers }
            .take(24)
        if (pool.isEmpty()) {
            discoverServers(probeLatency = true)
            return
        }
        _state.update { it.copy(isDiscoveringServers = true, statusMessage = "Probing ${pool.size} non-India endpoints...") }
        repository.probeServersLatency(pool, maxCount = 24)
        val best = autoSelectBestServer()
        _state.update {
            it.copy(
                isDiscoveringServers = false,
                statusMessage = best?.let { s ->
                    "Fastest reachable: ${s.flagEmoji} ${s.hostname} (${s.latencyMs ?: "?"}ms)"
                } ?: "Latency probe complete."
            )
        }
    }

    suspend fun saveProfile(profile: VpnProfile, rawSecret: String? = null) {
        repository.saveProfile(profile, rawSecret)
        _state.update {
            it.copy(
                activeProfileId = profile.id,
                statusMessage = "Saved VPN profile '${profile.name}' (credentials encrypted)."
            )
        }
        settingsStore.saveActiveVpnProfileId(profile.id)
        eventLogger.logEvent(
            eventType = "PROFILE",
            status = "SAVED",
            serverName = profile.providerName,
            countryCode = profile.preferredCountryCode ?: "",
            details = "Saved profile '${profile.name}' (${profile.protocol.label})."
        )
    }

    suspend fun importWireGuardConfig(
        profileName: String,
        countryCode: String?,
        rawConf: String
    ): Result<VpnProfile> {
        val parsed = VpnRepository.parseWireGuardConf(rawConf)
            ?: return Result.failure(IllegalArgumentException("Invalid WireGuard .conf: missing [Peer] Endpoint."))

        val cleanName = profileName.trim().ifBlank { "WireGuard (${parsed.endpointHost})" }
        val cleanCc = countryCode?.trim()?.uppercase(Locale.US)?.takeIf { it.length == 2 }
        val profile = VpnProfile(
            name = cleanName,
            providerType = VpnProviderType.WIREGUARD_CONFIG,
            providerName = "WireGuard Peer",
            protocol = VpnProtocol.WIREGUARD,
            preferredCountryCode = cleanCc,
            preferredTier = cleanCc?.let { VpnCountryCatalog.tierForCountry(it) } ?: CountryTier.ALL,
            autoSelectBestServer = true,
            apiBaseUrl = "",
            endpointHost = parsed.endpointHost,
            endpointPort = parsed.endpointPort,
            tunnelAddressCidr = parsed.addressCidr,
            dnsServers = parsed.dnsServers,
            mtu = parsed.mtu,
            hasEncryptedCredentials = parsed.privateKey.isNotBlank()
        )
        repository.saveProfile(profile, rawSecret = parsed.privateKey)
        val disc = repository.discoverServers(profile)
        _state.update {
            it.copy(
                activeProfileId = profile.id,
                selectedCountryCode = cleanCc ?: it.selectedCountryCode,
                selectedServerId = disc.servers.firstOrNull()?.id ?: it.selectedServerId,
                statusMessage = "Imported WireGuard profile '${profile.name}'."
            )
        }
        settingsStore.saveActiveVpnProfileId(profile.id)
        eventLogger.logEvent(
            eventType = "IMPORT",
            status = "OK",
            serverName = parsed.endpointHost,
            countryCode = cleanCc ?: "",
            details = "Imported WireGuard .conf endpoint ${parsed.endpointHost}:${parsed.endpointPort} (key encrypted)."
        )
        return Result.success(profile)
    }

    suspend fun deleteProfile(profileId: String) {
        repository.deleteProfile(profileId)
        eventLogger.logEvent(
            eventType = "PROFILE",
            status = "DELETED",
            details = "Deleted VPN profile."
        )
    }

    fun updatePolicy(transform: (AutomationVpnPolicy) -> AutomationVpnPolicy) {
        val rawNext = transform(_state.value.policy)
        val next = rawNext.copy(
            maxReconnectAttempts = rawNext.maxReconnectAttempts.coerceIn(1, 10)
        )
        _state.update { cur ->
            val filteredServers = cur.servers.filter {
                !VpnCountryCatalog.isExcludedCountry(it.countryCode, next.excludeIndia)
            }
            val cleanCountry = cur.selectedCountryCode?.takeIf {
                !VpnCountryCatalog.isExcludedCountry(it, next.excludeIndia)
            }
            val nextCountries = repository.buildCountryOptions(
                servers = filteredServers,
                tierFilter = cur.selectedTierFilter,
                excludeIndia = next.excludeIndia
            )
            val nextServerId = cur.selectedServerId?.takeIf { sid -> filteredServers.any { it.id == sid } }
                ?: repository.selectBestServer(filteredServers, cleanCountry, cur.selectedTierFilter, excludeIndia = next.excludeIndia)?.id
            cur.copy(
                policy = next,
                servers = filteredServers,
                countries = nextCountries,
                selectedCountryCode = cleanCountry,
                selectedServerId = nextServerId
            )
        }
        scope.launch {
            settingsStore.saveVpnPolicy(
                requireBeforeStart = next.requireVpnBeforeStart,
                verifyPublicIp = next.verifyPublicIpAfterConnect,
                pauseOnDrop = next.pauseNetworkActionsOnDrop,
                autoReconnect = next.autoReconnectOnDrop,
                maxRetries = next.maxReconnectAttempts,
                stopBehavior = next.stopBehavior.name,
                bindCountryPerTab = next.bindCountryPerTab,
                excludeIndia = next.excludeIndia
            )
            if (next.excludeIndia && _state.value.isConnected) {
                val activeCc = _state.value.publicIpInfo?.countryCode
                    ?.ifBlank { _state.value.selectedServer?.countryCode.orEmpty() }
                    ?: _state.value.selectedServer?.countryCode.orEmpty()
                if (VpnCountryCatalog.isExcludedCountry(activeCc, true)) {
                    disconnect("Disconnected India server after enabling Strict Non-India VPN policy")
                }
            }
        }
    }

    /**
     * 1-tap Turbo VPN connect/switch for any non-India country (or null = Fastest Auto non-India).
     */
    suspend fun quickTurboConnect(countryCode: String?): Result<VpnState> {
        val excludeIndia = _state.value.policy.excludeIndia
        val cleanCc = countryCode?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotBlank() && it != "ALL" }
        if (cleanCc != null && VpnCountryCatalog.isExcludedCountry(cleanCc, excludeIndia)) {
            val msg = "India (IN) is strictly excluded. Choose US, GB, DE, NL, SG, JP or Fastest Auto."
            _state.update { it.copy(lastError = msg, statusMessage = msg) }
            return Result.failure(IllegalArgumentException(msg))
        }

        // Ensure Turbo Free Relay profile is selected if current profile has no usable relays for quick switch
        val cur = _state.value
        val turboProfile = cur.profiles.firstOrNull { it.providerType == VpnProviderType.TURBO_FREE_RELAY }
        val active = cur.activeProfile
        val useProfileId = if (turboProfile != null && (
                active == null ||
                    active.providerType == VpnProviderType.TURBO_FREE_RELAY ||
                    (active.providerType == VpnProviderType.MULLVAD_API && !active.hasEncryptedCredentials)
                )
        ) {
            turboProfile.id
        } else {
            active?.id
        }

        if (useProfileId != null && useProfileId != cur.activeProfileId) {
            selectProfile(useProfileId)
        }
        selectCountry(cleanCc)

        // Keep any existing tunnel marked as RECONNECTING while probing replacement relays
        // so active automation is never interrupted during a country switch.
        if (_state.value.isConnected) {
            _state.update {
                it.copy(
                    connectionStatus = VpnConnectionStatus.RECONNECTING,
                    lastError = null,
                    statusMessage = "Switching VPN to ${cleanCc?.let { cc -> "${VpnCountryCatalog.flagEmoji(cc)} $cc" } ?: "Fastest Auto"}..."
                )
            }
        }

        return connect(
            profileId = useProfileId,
            serverId = null,
            countryCodeOverride = cleanCc
        )
    }

    private suspend fun findVerifiedForeignRelay(
        candidates: List<VpnServer>,
        excludeIndia: Boolean,
        preferredCountryCode: String? = null
    ): Pair<VpnServer, VpnPublicIpInfo>? = coroutineScope {
        val normPref = preferredCountryCode?.let { VpnCountryCatalog.normalizeCountryCode(it) }
        var fallbackAnyForeign: Pair<VpnServer, VpnPublicIpInfo>? = null
        val batches = candidates.take(42).chunked(6)
        for (batch in batches) {
            val results = batch.map { srv ->
                async {
                    srv to repository.verifyRelayEgress(srv, excludeIndia = excludeIndia)
                }
            }.awaitAll()
            val verified = results.mapNotNull { (_, pair) ->
                val (updatedSrv, ipInfo) = pair
                if (ipInfo != null && !VpnCountryCatalog.isExcludedCountry(ipInfo.countryCode, excludeIndia)) {
                    updatedSrv to ipInfo
                } else {
                    null
                }
            }
            if (normPref != null) {
                val exactMatch = verified
                    .filter { (_, ip) -> VpnCountryCatalog.normalizeCountryCode(ip.countryCode) == normPref }
                    .minByOrNull { it.first.latencyMs ?: Long.MAX_VALUE }
                if (exactMatch != null) return@coroutineScope exactMatch
                if (fallbackAnyForeign == null) {
                    fallbackAnyForeign = verified.minByOrNull { it.first.latencyMs ?: Long.MAX_VALUE }
                }
            } else {
                val fastWinner = verified.minByOrNull { it.first.latencyMs ?: Long.MAX_VALUE }
                if (fastWinner != null) return@coroutineScope fastWinner
            }
        }
        fallbackAnyForeign
    }

    suspend fun connect(
        profileId: String? = null,
        serverId: String? = null,
        countryCodeOverride: String? = null
    ): Result<VpnState> {
        val profile = (profileId?.let { id -> _state.value.profiles.firstOrNull { it.id == id } }
            ?: _state.value.activeProfile)
            ?: return Result.failure(IllegalStateException("No VPN profile configured."))

        val excludeIndia = _state.value.policy.excludeIndia
        val cleanOverride = countryCodeOverride?.trim()?.let { VpnCountryCatalog.normalizeCountryCode(it) }
            ?.takeIf { it.isNotBlank() && it != "ALL" }
        if (cleanOverride != null && VpnCountryCatalog.isExcludedCountry(cleanOverride, excludeIndia)) {
            val msg = "India (IN) is excluded by Non-India VPN policy. Pick a foreign country."
            _state.update { it.copy(connectionStatus = VpnConnectionStatus.ERROR, lastError = msg, statusMessage = msg) }
            return Result.failure(IllegalArgumentException(msg))
        }

        val hasPerm = platformAdapter.hasVpnPermission()
        _state.update { it.copy(isVpnPermissionGranted = hasPerm) }
        if (!hasPerm) {
            requestVpnPermission()
            eventLogger.logEvent(
                eventType = "CONNECT",
                status = "PERMISSION_REQUIRED",
                serverName = profile.providerName,
                details = "Android VpnService consent required."
            )
            return Result.failure(VpnPermissionRequiredException())
        }

        val requestedCountry = (cleanOverride ?: _state.value.selectedCountryCode?.let {
            VpnCountryCatalog.normalizeCountryCode(it)
        })?.takeIf {
            !VpnCountryCatalog.isExcludedCountry(it, excludeIndia)
        }

        val isRelayProfile = profile.providerType == VpnProviderType.TURBO_FREE_RELAY ||
            profile.protocol == VpnProtocol.HTTPS_RELAY ||
            profile.protocol == VpnProtocol.SOCKS5

        // Ensure servers exist for this profile / requested country
        val matchingCached = _state.value.servers
            .filter { !VpnCountryCatalog.isExcludedCountry(it.countryCode, excludeIndia) }
            .filter { !isRelayProfile || it.protocol == VpnProtocol.HTTPS_RELAY || it.protocol == VpnProtocol.SOCKS5 }
            .filter { requestedCountry == null || VpnCountryCatalog.normalizeCountryCode(it.countryCode) == requestedCountry }

        if (_state.value.servers.isEmpty()) {
            val discovery = discoverServers(probeLatency = false)
            if (!discovery.ok && _state.value.servers.isEmpty()) {
                _state.update {
                    it.copy(
                        connectionStatus = VpnConnectionStatus.ERROR,
                        lastError = discovery.message,
                        statusMessage = discovery.message
                    )
                }
                return Result.failure(IllegalStateException(discovery.message))
            }
        }

        var extraCountryRelays: List<VpnServer> = emptyList()
        if (isRelayProfile && requestedCountry != null && matchingCached.size < 8) {
            _state.update {
                it.copy(
                    connectionStatus = VpnConnectionStatus.CONNECTING,
                    statusMessage = "Fetching fresh ${VpnCountryCatalog.flagEmoji(requestedCountry)} ${VpnCountryCatalog.displayCountryName(requestedCountry)} relays..."
                )
            }
            extraCountryRelays = repository.discoverCountryRelays(
                countryCode = requestedCountry,
                excludeIndia = excludeIndia,
                savedProxies = savedProxiesProvider(),
                providerName = profile.providerName
            )
        }

        val currentServers = (_state.value.servers + extraCountryRelays)
            .filter { !VpnCountryCatalog.isExcludedCountry(it.countryCode, excludeIndia) }
            .distinctBy { "${it.ipv4}:${it.port}" }

        // Resolve candidate server
        var targetServer = serverId?.let { sid -> currentServers.firstOrNull { it.id == sid } }
        var verifiedTurboIp: VpnPublicIpInfo? = null

        val useTurboRelayVerification = (targetServer?.let {
            it.protocol == VpnProtocol.HTTPS_RELAY || it.protocol == VpnProtocol.SOCKS5
        } ?: isRelayProfile)

        if (useTurboRelayVerification) {
            val relayPool = currentServers.filter {
                it.protocol == VpnProtocol.HTTPS_RELAY || it.protocol == VpnProtocol.SOCKS5
            }
            val orderedCandidates = buildList {
                if (targetServer != null && (targetServer.protocol == VpnProtocol.HTTPS_RELAY || targetServer.protocol == VpnProtocol.SOCKS5)) {
                    add(targetServer)
                }
                if (requestedCountry != null) {
                    addAll(
                        relayPool
                            .filter { VpnCountryCatalog.normalizeCountryCode(it.countryCode) == requestedCountry && it.id != targetServer?.id }
                            .sortedWith(compareBy<VpnServer> { it.latencyMs ?: Long.MAX_VALUE }.thenByDescending { it.reliabilityScore })
                    )
                } else {
                    addAll(
                        relayPool
                            .filter { it.id != targetServer?.id }
                            .sortedWith(compareBy<VpnServer> { it.latencyMs ?: Long.MAX_VALUE }.thenByDescending { it.reliabilityScore })
                    )
                }
            }.distinctBy { "${it.ipv4}:${it.port}" }

            if (orderedCandidates.isEmpty()) {
                val label = requestedCountry?.let { VpnCountryCatalog.displayCountryName(it) } ?: "Non-India"
                val msg = "No live non-India relays found for $label. Tap Sync Real Servers or pick another country."
                _state.update { it.copy(connectionStatus = VpnConnectionStatus.ERROR, lastError = msg, statusMessage = msg) }
                return Result.failure(IllegalStateException(msg))
            }

            _state.update {
                it.copy(
                    connectionStatus = VpnConnectionStatus.CONNECTING,
                    activeProfileId = profile.id,
                    selectedCountryCode = requestedCountry,
                    lastError = null,
                    statusMessage = "Turbo VPN: verifying live ${requestedCountry?.let { cc -> "${VpnCountryCatalog.flagEmoji(cc)} $cc" } ?: "Non-India"} tunnel egress..."
                )
            }

            var winner = findVerifiedForeignRelay(orderedCandidates, excludeIndia, requestedCountry)
            if (winner == null && requestedCountry != null) {
                val freshBatch = repository.discoverCountryRelays(
                    countryCode = requestedCountry,
                    excludeIndia = excludeIndia,
                    savedProxies = savedProxiesProvider(),
                    providerName = profile.providerName
                ).filterNot { fresh -> orderedCandidates.any { old -> old.ipv4 == fresh.ipv4 && old.port == fresh.port } }
                if (freshBatch.isNotEmpty()) {
                    winner = findVerifiedForeignRelay(freshBatch, excludeIndia, requestedCountry)
                }
            }
            if (winner == null) {
                val label = requestedCountry?.let { VpnCountryCatalog.displayCountryName(it) } ?: "foreign countries"
                val msg = "All tested $label relays timed out or exited from excluded region. Try Fastest Auto or Sync Real Servers."
                _state.update {
                    it.copy(
                        connectionStatus = VpnConnectionStatus.ERROR,
                        isTunnelInterfaceActive = false,
                        lastError = msg,
                        statusMessage = msg
                    )
                }
                eventLogger.logEvent(
                    eventType = "CONNECT",
                    status = "FAILED",
                    serverName = orderedCandidates.first().hostname,
                    countryCode = requestedCountry ?: "",
                    details = msg
                )
                return Result.failure(IllegalStateException(msg))
            }

            targetServer = winner.first
            verifiedTurboIp = winner.second
            webViewAutoRetryCount = 0
            // Route OkHttp + Android WebView (ProxyController) through the verified non-India relay
            VpnTunnelRouter.applyTunnelRouting(targetServer, resetStickyDirect = true)
        } else {
            if (targetServer == null && requestedCountry != null) {
                targetServer = repository.selectBestServer(
                    servers = currentServers,
                    countryCode = requestedCountry,
                    tierFilter = CountryTier.ALL,
                    excludeIndia = excludeIndia
                )
            }
            if (targetServer == null) {
                targetServer = _state.value.selectedServer?.takeIf {
                    !VpnCountryCatalog.isExcludedCountry(it.countryCode, excludeIndia) &&
                        (requestedCountry == null || it.countryCode.equals(requestedCountry, ignoreCase = true))
                }
            }
            if (targetServer == null) {
                targetServer = repository.selectBestServer(
                    servers = currentServers,
                    countryCode = requestedCountry ?: profile.preferredCountryCode,
                    tierFilter = _state.value.selectedTierFilter,
                    excludeIndia = excludeIndia
                ) ?: currentServers.firstOrNull()
            }
        }

        if (targetServer == null) {
            val msg = "No real non-India VPN server available for ${requestedCountry ?: "selection"}."
            _state.update {
                it.copy(
                    connectionStatus = VpnConnectionStatus.ERROR,
                    lastError = msg,
                    statusMessage = msg
                )
            }
            return Result.failure(IllegalStateException(msg))
        }

        if (VpnCountryCatalog.isExcludedCountry(targetServer.countryCode, excludeIndia)) {
            VpnTunnelRouter.clearTunnelRouting()
            val msg = "Blocked India (${targetServer.countryCode}) server per Non-India policy."
            _state.update { it.copy(connectionStatus = VpnConnectionStatus.ERROR, lastError = msg, statusMessage = msg) }
            return Result.failure(IllegalStateException(msg))
        }

        _state.update {
            it.copy(
                connectionStatus = VpnConnectionStatus.CONNECTING,
                activeProfileId = profile.id,
                selectedServerId = targetServer.id,
                selectedCountryCode = targetServer.countryCode,
                lastError = null,
                statusMessage = "Connecting ${targetServer.flagEmoji} ${targetServer.hostname}..."
            )
        }

        val started = platformAdapter.startVpnService(profile, targetServer)
        if (!started) {
            VpnTunnelRouter.clearTunnelRouting()
            val err = "Failed to launch VpnConnectionService."
            _state.update {
                it.copy(
                    connectionStatus = VpnConnectionStatus.ERROR,
                    isTunnelInterfaceActive = false,
                    lastError = err
                )
            }
            eventLogger.logEvent(
                eventType = "CONNECT",
                status = "FAILED",
                serverName = targetServer.hostname,
                countryCode = targetServer.countryCode,
                details = err
            )
            return Result.failure(IllegalStateException(err))
        }

        // Wait up to 4.5s for TUN or OS TRANSPORT_VPN verification
        var tunnelUp = false
        for (attempt in 0 until 15) {
            val svc = VpnConnectionService.serviceState.value
            if (svc.lastError != null && !svc.isEstablishing && !svc.isTunnelOpen) {
                break
            }
            if (svc.isTunnelOpen || platformAdapter.isOsVpnTransportActive()) {
                tunnelUp = true
                break
            }
            delay(300L)
        }

        if (!tunnelUp) {
            VpnTunnelRouter.clearTunnelRouting()
            val err = VpnConnectionService.serviceState.value.lastError
                ?: "VPN tunnel verification timed out."
            _state.update {
                it.copy(
                    connectionStatus = VpnConnectionStatus.ERROR,
                    isTunnelInterfaceActive = false,
                    lastError = err,
                    statusMessage = err
                )
            }
            eventLogger.logEvent(
                eventType = "CONNECT",
                status = "FAILED",
                serverName = targetServer.hostname,
                countryCode = targetServer.countryCode,
                details = err
            )
            return Result.failure(IllegalStateException(err))
        }

        val probedServer = if (verifiedTurboIp != null) targetServer else repository.probeSingleServer(targetServer)
        val ipInfo = verifiedTurboIp ?: if (_state.value.policy.verifyPublicIpAfterConnect) {
            verifyPublicIpInternal(viaVpnInterface = true)
        } else {
            _state.value.publicIpInfo
        }

        if (ipInfo != null && VpnCountryCatalog.isExcludedCountry(ipInfo.countryCode, excludeIndia)) {
            VpnTunnelRouter.clearTunnelRouting()
            platformAdapter.stopVpnService()
            val err = "Exit IP ${ipInfo.ipAddress} resolved to India (IN), which is excluded. Try Turbo Multi-Country."
            _state.update {
                it.copy(
                    connectionStatus = VpnConnectionStatus.ERROR,
                    isTunnelInterfaceActive = false,
                    publicIpInfo = null,
                    lastError = err,
                    statusMessage = err
                )
            }
            eventLogger.logEvent(
                eventType = "CONNECT",
                status = "BLOCKED_IN",
                serverName = targetServer.hostname,
                countryCode = ipInfo.countryCode,
                publicIp = ipInfo.ipAddress,
                details = err
            )
            return Result.failure(IllegalStateException(err))
        }

        val effectiveCountry = ipInfo?.countryCode?.takeIf { it.length == 2 } ?: targetServer.countryCode
        val now = System.currentTimeMillis()
        _state.update { cur ->
            cur.copy(
                connectionStatus = VpnConnectionStatus.CONNECTED,
                isTunnelInterfaceActive = true,
                selectedCountryCode = effectiveCountry,
                connectedSinceMs = cur.connectedSinceMs ?: now,
                lastConnectionTimeMs = now,
                latencyMs = probedServer.latencyMs ?: targetServer.latencyMs,
                stabilityPct = probedServer.reliabilityScore,
                publicIpInfo = ipInfo,
                reconnectAttempts = 0,
                lastError = null,
                statusMessage = buildString {
                    append("Connected: ${VpnCountryCatalog.flagEmoji(effectiveCountry)} ${targetServer.hostname}")
                    ipInfo?.let { info -> append(" · Exit IP ${info.ipAddress} (${info.countryCode})") }
                }
            )
        }

        eventLogger.logEvent(
            eventType = "CONNECT",
            status = "CONNECTED",
            serverName = targetServer.hostname,
            countryCode = effectiveCountry,
            publicIp = ipInfo?.ipAddress.orEmpty(),
            details = "Connected via ${targetServer.protocol.label} (${targetServer.provider}). Latency=${probedServer.latencyMs ?: "?"}ms."
        )
        return Result.success(_state.value)
    }

    suspend fun disconnect(reason: String = "Manual disconnect") {
        val prev = _state.value
        _state.update {
            it.copy(
                connectionStatus = VpnConnectionStatus.DISCONNECTING,
                statusMessage = "Disconnecting VPN tunnel..."
            )
        }
        webViewAutoRetryCount = 0
        VpnTunnelRouter.clearTunnelRouting()
        platformAdapter.stopVpnService()
        delay(200L)
        _state.update {
            it.copy(
                connectionStatus = VpnConnectionStatus.DISCONNECTED,
                isTunnelInterfaceActive = false,
                connectedSinceMs = null,
                connectionDurationSeconds = 0L,
                publicIpInfo = null,
                statusMessage = reason
            )
        }
        eventLogger.logEvent(
            eventType = "DISCONNECT",
            status = "DISCONNECTED",
            serverName = prev.selectedServer?.hostname.orEmpty(),
            countryCode = prev.selectedServer?.countryCode.orEmpty(),
            publicIp = prev.publicIpInfo?.ipAddress.orEmpty(),
            details = reason
        )
    }

    suspend fun reconnect(maxRetriesOverride: Int? = null): Result<VpnState> {
        val maxAttempts = (maxRetriesOverride ?: _state.value.policy.maxReconnectAttempts).coerceIn(1, 10)
        var lastFailure: Throwable = IllegalStateException("Reconnect failed")

        for (attempt in 1..maxAttempts) {
            _state.update {
                it.copy(
                    connectionStatus = VpnConnectionStatus.RECONNECTING,
                    reconnectAttempts = attempt,
                    statusMessage = "Reconnecting VPN ($attempt/$maxAttempts)..."
                )
            }
            platformAdapter.stopVpnService()
            delay(400L)
            val res = connect()
            if (res.isSuccess) {
                val now = System.currentTimeMillis()
                _state.update {
                    it.copy(
                        lastReconnectionTimeMs = now,
                        reconnectAttempts = attempt,
                        statusMessage = "VPN reconnected & verified (attempt $attempt)."
                    )
                }
                eventLogger.logEvent(
                    eventType = "RECONNECT",
                    status = "CONNECTED",
                    serverName = _state.value.selectedServer?.hostname.orEmpty(),
                    countryCode = _state.value.selectedServer?.countryCode.orEmpty(),
                    publicIp = _state.value.publicIpInfo?.ipAddress.orEmpty(),
                    details = "Reconnected cleanly on attempt $attempt/$maxAttempts."
                )
                return res
            }
            lastFailure = res.exceptionOrNull() ?: lastFailure
            if (lastFailure is VpnPermissionRequiredException) {
                return Result.failure(lastFailure)
            }
            delay(1000L * attempt)
        }

        val err = VpnCredentialCrypto.redactSecrets(lastFailure.message ?: "Exhausted $maxAttempts reconnect attempts.")
        _state.update {
            it.copy(
                connectionStatus = VpnConnectionStatus.ERROR,
                lastError = err,
                statusMessage = err
            )
        }
        eventLogger.logEvent(
            eventType = "RECONNECT",
            status = "FAILED",
            serverName = _state.value.selectedServer?.hostname.orEmpty(),
            details = err
        )
        return Result.failure(lastFailure)
    }

    suspend fun verifyPublicIp(): VpnPublicIpInfo? {
        val viaVpn = _state.value.isTunnelInterfaceActive || platformAdapter.isOsVpnTransportActive()
        return verifyPublicIpInternal(viaVpn)
    }

    private suspend fun verifyPublicIpInternal(viaVpnInterface: Boolean): VpnPublicIpInfo? {
        _state.update { it.copy(isVerifyingIp = true) }
        val info = withContext(Dispatchers.IO) {
            repository.fetchLivePublicIpInfo(viaVpnInterface = viaVpnInterface)
        }
        _state.update { cur ->
            cur.copy(
                isVerifyingIp = false,
                publicIpInfo = info ?: cur.publicIpInfo,
                statusMessage = if (info != null) {
                    "Verified IP ${info.ipAddress} (${info.flagEmoji} ${info.countryName.ifBlank { info.countryCode }})"
                } else {
                    "Unable to verify live public IP right now."
                }
            )
        }
        if (info != null) {
            eventLogger.logEvent(
                eventType = "IP_CHECK",
                status = if (viaVpnInterface) "VPN_ACTIVE" else "DIRECT_NET",
                serverName = _state.value.selectedServer?.hostname.orEmpty(),
                countryCode = info.countryCode,
                publicIp = info.ipAddress,
                details = "Verified ${info.city.ifBlank { info.region }} (${info.isp.ifBlank { "ISP" }})."
            )
        }
        return info
    }

    /**
     * Triggered when WebView reports a proxy/tunnel loading error while a Turbo relay override is active.
     * Immediately restores direct browsing fallback so Browser & Automation never hang/stop,
     * and searches in the background for another verified same-country relay.
     */
    fun reportWebViewProxyError(errorDescription: String, failedUrl: String = "") {
        val snap = _state.value
        val activeRelay = VpnTunnelRouter.activeServer ?: snap.selectedServer
        if (VpnTunnelRouter.activeProxyRule == null && !snap.isConnected) return
        if (!VpnTunnelRouter.isProxyOrTunnelError(errorDescription)) return

        // Always keep WebView Direct immediately so sites and automation never freeze
        val shouldLockDirect = webViewAutoRetryCount >= 1
        webViewAutoRetryCount++
        VpnTunnelRouter.suspendWebViewProxyFallback(lockForSession = shouldLockDirect)

        val now = System.currentTimeMillis()
        if (now - lastWebViewFailoverAtMs < 2500L) return
        lastWebViewFailoverAtMs = now

        _state.update {
            it.copy(
                lastError = null,
                statusMessage = "Relay stalled (${activeRelay?.countryCode ?: "VPN"}) — switched Browser & Agent to fast direct connection."
            )
        }
        onAppLog(
            LogSeverity.WARNING,
            "VPN_FAILOVER",
            "WebView proxy error ($errorDescription) on ${activeRelay?.hostname ?: "relay"}; cleared proxy override immediately."
        )

        if (shouldLockDirect) {
            eventLogger.logEvent(
                eventType = "FAILOVER",
                status = "DIRECT_LOCKED",
                serverName = activeRelay?.hostname.orEmpty(),
                countryCode = snap.selectedCountryCode.orEmpty(),
                details = "Kept Browser & Automation on fast direct fallback after repeated relay stall ($errorDescription)."
            )
            return
        }

        failoverJob?.cancel()
        failoverJob = scope.launch {
            failoverMutex.withLock {
                if (activeRelay != null) {
                    repository.markServerAvailability(activeRelay, available = false)
                }
                val latest = _state.value
                if (!latest.isConnected || VpnTunnelRouter.stickyDirectWebViewForSession) return@withLock

                val targetCc = latest.selectedCountryCode
                    ?.let { VpnCountryCatalog.normalizeCountryCode(it) }
                    ?.takeIf { it.length == 2 && !VpnCountryCatalog.isExcludedCountry(it, latest.policy.excludeIndia) }

                val candidates = latest.servers
                    .filter { it.id != activeRelay?.id }
                    .filter { it.protocol == VpnProtocol.HTTPS_RELAY || it.protocol == VpnProtocol.SOCKS5 }
                    .filter { !VpnCountryCatalog.isExcludedCountry(it.countryCode, latest.policy.excludeIndia) }
                    .filter { targetCc == null || VpnCountryCatalog.normalizeCountryCode(it.countryCode) == targetCc }
                    .sortedWith(compareBy<VpnServer> { it.latencyMs ?: Long.MAX_VALUE }.thenByDescending { it.reliabilityScore })

                val replacement = findVerifiedForeignRelay(
                    candidates = candidates,
                    excludeIndia = latest.policy.excludeIndia,
                    preferredCountryCode = targetCc
                )
                if (replacement != null && _state.value.isConnected && !VpnTunnelRouter.stickyDirectWebViewForSession) {
                    val (newSrv, newIp) = replacement
                    VpnTunnelRouter.applyTunnelRouting(newSrv, resetStickyDirect = false)
                    _state.update { cur ->
                        cur.copy(
                            selectedServerId = newSrv.id,
                            publicIpInfo = newIp,
                            latencyMs = newSrv.latencyMs ?: cur.latencyMs,
                            lastError = null,
                            statusMessage = "Switched to verified ${newSrv.flagEmoji} ${newSrv.hostname} (${newIp.ipAddress})"
                        )
                    }
                    eventLogger.logEvent(
                        eventType = "FAILOVER",
                        status = "SWITCHED",
                        serverName = newSrv.hostname,
                        countryCode = newIp.countryCode,
                        publicIp = newIp.ipAddress,
                        details = "Auto-switched after WebView error ($errorDescription)."
                    )
                    onAppLog(LogSeverity.INFO, "VPN_FAILOVER", "Switched to verified relay ${newSrv.hostname} (${newIp.ipAddress}).")
                } else {
                    VpnTunnelRouter.suspendWebViewProxyFallback(lockForSession = true)
                    _state.update { cur ->
                        cur.copy(
                            statusMessage = "VPN active (Direct Browsing Fallback) · sites & automation stay online."
                        )
                    }
                    eventLogger.logEvent(
                        eventType = "FAILOVER",
                        status = "DIRECT_FALLBACK",
                        serverName = activeRelay?.hostname.orEmpty(),
                        countryCode = targetCc.orEmpty(),
                        details = "Kept automation & browser alive via Direct WebView fallback after relay error ($errorDescription)."
                    )
                }
            }
        }
    }

    suspend fun clearHistory() {
        eventLogger.clearHistory()
        onAppLog(LogSeverity.INFO, "VPN", "Cleared VPN connection history.")
    }

    fun updateTabBindings(bindings: List<VpnTabBinding>) {
        _state.update { it.copy(tabBindings = bindings) }
    }

    internal fun simulateTunnelDropForTest(reason: String = "Simulated tunnel drop") {
        _state.update {
            it.copy(
                connectionStatus = VpnConnectionStatus.ERROR,
                isTunnelInterfaceActive = false,
                lastError = reason
            )
        }
    }
}
