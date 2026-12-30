package com.example.vpn

import com.example.model.LogSeverity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed class VpnStartPrepResult {
    data class Ready(val vpnState: VpnState, val verifiedNote: String) : VpnStartPrepResult()
    data object NeedsPermission : VpnStartPrepResult()
    data class Failed(val reason: String) : VpnStartPrepResult()
}

data class VpnBridgeStatus(
    val activeWorkflow: String? = null,
    val pausedForVpnDrop: Boolean = false,
    val isPreparingStart: Boolean = false,
    val statusNote: String? = null
)

/**
 * Bidirectional bridge connecting VpnManager directly with TabPulse QA's
 * AutomationEngine, Dashboard Loop, Multi-Tab Queue, and On-Device Agent.
 *
 * Enforces:
 * 1. Read policy & selected VPN profile before automation start
 * 2. Check VpnService consent
 * 3. Establish tunnel if required
 * 4. Verify tunnel transport & public IP
 * 5. Pause automation safely on unexpected VPN drop, reconnect, re-verify, and resume
 * 6. Honor stopBehavior on automation stop
 */
class VpnAutomationBridge(
    private val vpnManager: VpnManager,
    private val eventLogger: VpnEventLogger,
    private val scope: CoroutineScope,
    private val isAutomationActive: () -> Boolean,
    private val onPauseAutomation: (reason: String) -> Unit,
    private val onResumeAutomation: (reason: String) -> Unit,
    private val onAppLog: (LogSeverity, String, String) -> Unit
) {
    private val _bridgeStatus = MutableStateFlow(VpnBridgeStatus())
    val bridgeStatus: StateFlow<VpnBridgeStatus> = _bridgeStatus.asStateFlow()

    private val dropRecoveryMutex = Mutex()
    private var monitorJob: Job? = null
    private var pendingAutoResumeFromDrop = false

    fun startMonitoring() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            vpnManager.state.collect { vpn ->
                val policy = vpn.policy
                if (!policy.requireVpnBeforeStart) return@collect
                if (!isAutomationActive()) return@collect

                val lostTunnel = !vpn.isTunnelInterfaceActive &&
                    vpn.connectionStatus != VpnConnectionStatus.CONNECTING &&
                    vpn.connectionStatus != VpnConnectionStatus.RECONNECTING &&
                    vpn.connectionStatus != VpnConnectionStatus.DISCONNECTING &&
                    vpn.connectionStatus != VpnConnectionStatus.PAUSED_WAITING_NETWORK

                if (lostTunnel && !pendingAutoResumeFromDrop && policy.pauseNetworkActionsOnDrop) {
                    handleTunnelDropDuringAutomation()
                }
            }
        }
    }

    suspend fun prepareForAutomationStart(workflowName: String): VpnStartPrepResult {
        val current = vpnManager.state.value
        val policy = current.policy
        _bridgeStatus.update {
            it.copy(
                activeWorkflow = workflowName,
                pausedForVpnDrop = false,
                isPreparingStart = true,
                statusNote = "Checking VPN policy for $workflowName..."
            )
        }

        if (!policy.requireVpnBeforeStart) {
            val note = if (current.isConnected) {
                "VPN active (${current.activeCountryFlag} ${current.selectedServer?.hostname ?: "Tunnel"}) · starting $workflowName."
            } else {
                "VPN optional · starting $workflowName on active network."
            }
            _bridgeStatus.update { it.copy(isPreparingStart = false, statusNote = note) }
            return VpnStartPrepResult.Ready(current, note)
        }

        // Step 1-2: Check Android VPN consent
        if (!vpnManager.refreshPermissionState()) {
            vpnManager.requestVpnPermission()
            _bridgeStatus.update {
                it.copy(
                    isPreparingStart = false,
                    statusNote = "Waiting for Android VPN permission before starting $workflowName."
                )
            }
            onAppLog(LogSeverity.WARNING, "VPN_BRIDGE", "$workflowName paused pre-start: VPN permission required.")
            return VpnStartPrepResult.NeedsPermission
        }

        // Step 3-5: Connect if not already active & verify public IP
        val finalState = if (!current.isConnected) {
            onAppLog(LogSeverity.INFO, "VPN_BRIDGE", "Connecting VPN tunnel before starting $workflowName...")
            val connRes = vpnManager.connect()
            if (connRes.isFailure) {
                val err = connRes.exceptionOrNull()
                if (err is VpnPermissionRequiredException) {
                    _bridgeStatus.update { it.copy(isPreparingStart = false, statusNote = "VPN permission required.") }
                    return VpnStartPrepResult.NeedsPermission
                }
                val msg = VpnCredentialCrypto.redactSecrets(err?.message ?: "VPN failed to connect.")
                _bridgeStatus.update {
                    it.copy(activeWorkflow = null, isPreparingStart = false, statusNote = msg)
                }
                return VpnStartPrepResult.Failed(msg)
            }
            connRes.getOrThrow()
        } else {
            val verified = if (policy.verifyPublicIpAfterConnect) vpnManager.verifyPublicIp() else current.publicIpInfo
            vpnManager.state.value.copy(publicIpInfo = verified ?: current.publicIpInfo)
        }

        if (!finalState.isTunnelInterfaceActive) {
            val msg = "VPN tunnel failed active interface verification."
            _bridgeStatus.update {
                it.copy(activeWorkflow = null, isPreparingStart = false, statusNote = msg)
            }
            return VpnStartPrepResult.Failed(msg)
        }

        val ipSummary = finalState.publicIpInfo?.let {
            "IP ${it.ipAddress} (${it.flagEmoji} ${it.countryCode})"
        } ?: "${finalState.activeCountryFlag} ${finalState.selectedServer?.hostname ?: "Tunnel active"}"

        val readyNote = "VPN verified ($ipSummary) · starting $workflowName."
        _bridgeStatus.update { it.copy(isPreparingStart = false, statusNote = readyNote) }
        eventLogger.logEvent(
            eventType = "AUTO_START",
            status = "VERIFIED",
            serverName = finalState.selectedServer?.hostname.orEmpty(),
            countryCode = finalState.publicIpInfo?.countryCode ?: finalState.selectedCountryCode.orEmpty(),
            publicIp = finalState.publicIpInfo?.ipAddress.orEmpty(),
            details = "Verified VPN before starting $workflowName."
        )
        return VpnStartPrepResult.Ready(finalState, readyNote)
    }

    suspend fun handleTunnelDropDuringAutomation() {
        dropRecoveryMutex.withLock {
            val cur = vpnManager.state.value
            if (!isAutomationActive() || !cur.policy.pauseNetworkActionsOnDrop) return
            if (cur.isTunnelInterfaceActive) return

            pendingAutoResumeFromDrop = true
            _bridgeStatus.update {
                it.copy(
                    pausedForVpnDrop = true,
                    statusNote = "VPN dropped — automation paused safely."
                )
            }
            onPauseAutomation("VPN connection dropped — paused network actions safely.")
            eventLogger.logEvent(
                eventType = "AUTO_PAUSE",
                status = "PAUSED_NO_VPN",
                serverName = cur.selectedServer?.hostname.orEmpty(),
                countryCode = cur.selectedCountryCode.orEmpty(),
                details = "Paused ${_bridgeStatus.value.activeWorkflow ?: "automation"} cleanly after VPN drop."
            )

            if (!cur.policy.autoReconnectOnDrop) {
                pendingAutoResumeFromDrop = false
                return
            }

            val recRes = vpnManager.reconnect(cur.policy.maxReconnectAttempts)
            if (recRes.isSuccess && isAutomationActive()) {
                val restored = recRes.getOrThrow()
                if (restored.isTunnelInterfaceActive) {
                    _bridgeStatus.update {
                        it.copy(
                            pausedForVpnDrop = false,
                            statusNote = "VPN restored (${restored.publicIpInfo?.ipAddress ?: "verified"}) — resumed automation."
                        )
                    }
                    pendingAutoResumeFromDrop = false
                    onResumeAutomation("VPN tunnel verified & restored — resumed automation.")
                    return
                }
            }

            pendingAutoResumeFromDrop = false
            _bridgeStatus.update {
                it.copy(
                    pausedForVpnDrop = true,
                    statusNote = "VPN reconnect failed — automation stays paused safely."
                )
            }
        }
    }

    suspend fun notifyAutomationStopped(workflowName: String) {
        pendingAutoResumeFromDrop = false
        val policy = vpnManager.state.value.policy
        _bridgeStatus.update {
            it.copy(
                activeWorkflow = null,
                pausedForVpnDrop = false,
                isPreparingStart = false,
                statusNote = "Stopped $workflowName."
            )
        }
        if (policy.stopBehavior == VpnStopBehavior.DISCONNECT_ON_STOP && vpnManager.state.value.isConnected) {
            vpnManager.disconnect("Disconnected per automation stop policy ($workflowName).")
        }
    }
}
