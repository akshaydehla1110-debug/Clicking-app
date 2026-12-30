package com.example.data

import com.example.model.ProxyEntry
import com.example.model.ProxyProtocol
import com.example.model.ProxySelectionStrategy
import com.example.model.ProxyStatus

import java.util.Locale

/**
 * Pure, deterministic proxy selection engine for authorized website QA
 * and network connectivity testing.
 *
 * Always selects strictly from verified WORKING proxies and never falls
 * back to FAILED or UNTESTED entries.
 */
object ProxySelector {

    fun normalizeCountryCode(raw: String?): String? {
        val clean = raw?.trim()?.uppercase(Locale.US) ?: return null
        if (clean.isBlank() || clean == "ALL" || clean == "UNKNOWN") return null
        return if (clean == "UK") "GB" else clean
    }

    fun selectNext(
        proxies: List<ProxyEntry>,
        strategy: ProxySelectionStrategy = ProxySelectionStrategy.BEST_QUALITY,
        protocolFilter: ProxyProtocol? = null,
        countryFilter: String? = null,
        currentProxyId: String? = null,
        excludeIds: Set<String> = emptySet()
    ): ProxyEntry? {
        val normalizedCountry = normalizeCountryCode(countryFilter)

        val eligible = proxies
            .filter { it.status == ProxyStatus.WORKING }
            .filter { protocolFilter == null || it.protocol == protocolFilter }
            .filter { normalizedCountry == null || normalizeCountryCode(it.country) == normalizedCountry }

        if (eligible.isEmpty()) return null

        val nonExcluded = eligible.filter { it.id !in excludeIds }
        val pool = if (nonExcluded.isNotEmpty()) nonExcluded else eligible

        return when (strategy) {
            ProxySelectionStrategy.BEST_QUALITY -> pool.minWithOrNull(
                compareByDescending<ProxyEntry> { it.successRatePct }
                    .thenBy { it.latencyMs ?: Long.MAX_VALUE }
                    .thenBy { it.lastUsedAtMs ?: 0L }
                    .thenBy { it.host }
                    .thenBy { it.port }
            )

            ProxySelectionStrategy.LOWEST_LATENCY -> pool.minWithOrNull(
                compareBy<ProxyEntry> { it.latencyMs ?: Long.MAX_VALUE }
                    .thenByDescending { it.successRatePct }
                    .thenBy { it.lastUsedAtMs ?: 0L }
                    .thenBy { it.host }
                    .thenBy { it.port }
            )

            ProxySelectionStrategy.ROUND_ROBIN -> {
                val ordered = pool.sortedWith(
                    compareBy<ProxyEntry> { it.host }
                        .thenBy { it.port }
                        .thenBy { it.protocol.scheme }
                        .thenBy { it.id }
                )
                if (currentProxyId == null) {
                    ordered.firstOrNull()
                } else {
                    val idx = ordered.indexOfFirst { it.id == currentProxyId }
                    if (idx == -1) ordered.firstOrNull() else ordered[(idx + 1) % ordered.size]
                }
            }
        }
    }

    /**
     * Picks the next working proxy whenever a new/different browser tab is opened so each
     * tab automatically rotates to a different healthy proxy when multiple working proxies exist.
     */
    fun selectNextForTab(
        proxies: List<ProxyEntry>,
        strategy: ProxySelectionStrategy = ProxySelectionStrategy.BEST_QUALITY,
        protocolFilter: ProxyProtocol? = null,
        countryFilter: String? = null,
        currentProxyId: String? = null,
        usedEndpointsInOpenTabs: Set<String> = emptySet()
    ): ProxyEntry? {
        val normalizedCountry = normalizeCountryCode(countryFilter)

        val working = proxies
            .filter { it.status == ProxyStatus.WORKING }
            .filter { protocolFilter == null || it.protocol == protocolFilter }
            .filter { normalizedCountry == null || normalizeCountryCode(it.country) == normalizedCountry }

        if (working.isEmpty()) return null

        // Prefer working proxies not already assigned to open tabs and different from the current proxy
        val unusedByTabs = working.filter { it.displayEndpoint !in usedEndpointsInOpenTabs }
        val nonCurrent = working.filter { it.id != currentProxyId }
        val excludeForSelect = when {
            unusedByTabs.isNotEmpty() -> working.filter { it.displayEndpoint in usedEndpointsInOpenTabs }.map { it.id }.toSet()
            nonCurrent.isNotEmpty() && currentProxyId != null -> setOf(currentProxyId)
            else -> emptySet()
        }

        return selectNext(
            proxies = working,
            strategy = strategy,
            protocolFilter = protocolFilter,
            countryFilter = normalizedCountry,
            currentProxyId = currentProxyId,
            excludeIds = excludeForSelect
        )
    }
}

