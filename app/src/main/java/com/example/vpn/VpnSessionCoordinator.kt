package com.example.vpn

import com.example.data.ProxySelector
import com.example.model.LogSeverity
import com.example.model.ProxyEntry
import com.example.model.ProxySelectionStrategy
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/**
 * Coordinates per-tab VPN profile/country/proxy bindings across multi-tab QA sessions.
 *
 * Android OS strictly allows one active VpnService TUN interface per device at a time.
 * For multiple tabs, TabPulse QA either:
 * 1. Switches the active VPN server country sequentially between tabs when configured, OR
 * 2. Pairs each tab with an explicitly configured, working country-matched proxy from the user's pool
 *    while maintaining the active VPN tunnel — without ever silently spoofing visitor identities.
 */
class VpnSessionCoordinator(
    private val vpnManager: VpnManager,
    private val onAppLog: (LogSeverity, String, String) -> Unit
) {
    private val mutex = Mutex()
    private val bindingsByTabId = linkedMapOf<Int, VpnTabBinding>()

    suspend fun assignTab(
        tabId: Int,
        requestedCountryCode: String?,
        proxies: List<ProxyEntry>,
        strategy: ProxySelectionStrategy,
        recentEndpoints: Set<String>,
        switchVpnCountryIfNeeded: Boolean
    ): VpnTabBinding {
        val stateBefore = vpnManager.state.value
        val excludeIndia = stateBefore.policy.excludeIndia
        val desiredCc = requestedCountryCode?.trim()?.uppercase(Locale.US)
            ?.takeIf { it.length == 2 && !VpnCountryCatalog.isExcludedCountry(it, excludeIndia) }
            ?: stateBefore.selectedCountryCode?.takeIf { !VpnCountryCatalog.isExcludedCountry(it, excludeIndia) }

        if (switchVpnCountryIfNeeded &&
            desiredCc != null &&
            stateBefore.isConnected &&
            stateBefore.selectedServer?.countryCode?.equals(desiredCc, ignoreCase = true) == false
        ) {
            val matchingServer = stateBefore.servers.firstOrNull {
                it.isAvailable && it.countryCode.equals(desiredCc, ignoreCase = true)
            }
            if (matchingServer != null) {
                onAppLog(
                    LogSeverity.PROXY,
                    "VPN_TAB #$tabId",
                    "Switching active VPN tunnel to ${matchingServer.flagEmoji} ${matchingServer.countryName} (${matchingServer.hostname})."
                )
                vpnManager.connect(
                    profileId = stateBefore.activeProfileId,
                    serverId = matchingServer.id,
                    countryCodeOverride = desiredCc
                )
            }
        }

        val stateAfter = vpnManager.state.value
        val eligibleProxies = if (excludeIndia) {
            proxies.filter { !VpnCountryCatalog.isExcludedCountry(it.country, true) }
        } else {
            proxies
        }
        val matchedProxy = if (eligibleProxies.isNotEmpty()) {
            ProxySelector.selectNextForTab(
                proxies = eligibleProxies,
                strategy = strategy,
                countryFilter = desiredCc,
                usedEndpointsInOpenTabs = recentEndpoints
            ) ?: ProxySelector.selectNextForTab(
                proxies = eligibleProxies,
                strategy = strategy,
                countryFilter = null,
                usedEndpointsInOpenTabs = recentEndpoints
            )
        } else {
            null
        }

        val effectiveCountry = desiredCc
            ?: stateAfter.selectedServer?.countryCode?.takeIf { !VpnCountryCatalog.isExcludedCountry(it, excludeIndia) }
            ?: stateAfter.publicIpInfo?.countryCode?.takeIf { !VpnCountryCatalog.isExcludedCountry(it, excludeIndia) }
            ?: matchedProxy?.country?.uppercase(Locale.US)?.takeIf {
                it.length == 2 && !VpnCountryCatalog.isExcludedCountry(it, excludeIndia)
            }
            ?: "UN"

        val binding = VpnTabBinding(
            tabId = tabId,
            profileId = stateAfter.activeProfileId ?: "",
            profileName = stateAfter.activeProfile?.name ?: "Default VPN",
            countryCode = effectiveCountry,
            countryName = VpnCountryCatalog.displayCountryName(effectiveCountry),
            serverHostname = stateAfter.selectedServer?.hostname ?: "Direct / Unbound",
            proxyEndpoint = matchedProxy?.displayEndpoint,
            tunnelStatus = stateAfter.connectionStatus.label
        )

        mutex.withLock {
            bindingsByTabId[tabId] = binding
            vpnManager.updateTabBindings(bindingsByTabId.values.toList())
        }
        return binding
    }

    suspend fun refreshAllTunnelStatuses(statusLabel: String) {
        mutex.withLock {
            bindingsByTabId.keys.toList().forEach { id ->
                bindingsByTabId[id]?.let { existing ->
                    bindingsByTabId[id] = existing.copy(tunnelStatus = statusLabel)
                }
            }
            vpnManager.updateTabBindings(bindingsByTabId.values.toList())
        }
    }

    suspend fun releaseTab(tabId: Int) {
        mutex.withLock {
            bindingsByTabId.remove(tabId)
            vpnManager.updateTabBindings(bindingsByTabId.values.toList())
        }
    }

    suspend fun clearAll() {
        mutex.withLock {
            bindingsByTabId.clear()
            vpnManager.updateTabBindings(emptyList())
        }
    }

    fun getBinding(tabId: Int): VpnTabBinding? = bindingsByTabId[tabId]
}
