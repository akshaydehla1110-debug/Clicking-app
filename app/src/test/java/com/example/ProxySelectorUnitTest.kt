package com.example

import com.example.data.ProxySelector
import com.example.model.ProxyEntry
import com.example.model.ProxyProtocol
import com.example.model.ProxySelectionStrategy
import com.example.model.ProxyStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProxySelectorUnitTest {

    private fun proxy(
        id: String,
        host: String,
        port: Int = 8080,
        protocol: ProxyProtocol = ProxyProtocol.HTTP,
        country: String = "US",
        status: ProxyStatus = ProxyStatus.WORKING,
        latencyMs: Long? = 120,
        success: Int = 9,
        fail: Int = 1,
        lastUsedAtMs: Long? = null
    ) = ProxyEntry(
        id = id,
        host = host,
        port = port,
        protocol = protocol,
        country = country,
        status = status,
        latencyMs = latencyMs,
        successCount = success,
        failureCount = fail,
        lastUsedAtMs = lastUsedAtMs
    )

    @Test
    fun bestQualityPrefersHighestSuccessRateThenLowestLatency() {
        val pool = listOf(
            proxy("fast-flaky", "10.0.0.1", latencyMs = 30, success = 5, fail = 5),
            proxy("reliable-mid", "10.0.0.2", latencyMs = 150, success = 10, fail = 0),
            proxy("reliable-fast", "10.0.0.3", latencyMs = 90, success = 10, fail = 0),
            proxy("failed", "10.0.0.4", status = ProxyStatus.FAILED, latencyMs = 10, success = 0, fail = 1)
        )
        val picked = ProxySelector.selectNext(pool, strategy = ProxySelectionStrategy.BEST_QUALITY)
        assertEquals("reliable-fast", picked?.id)
    }

    @Test
    fun lowestLatencyIgnoresFailedAndUntested() {
        val pool = listOf(
            proxy("failed", "10.0.0.1", status = ProxyStatus.FAILED, latencyMs = 5),
            proxy("untested", "10.0.0.2", status = ProxyStatus.UNTESTED, latencyMs = 8),
            proxy("slow-ok", "10.0.0.3", status = ProxyStatus.WORKING, latencyMs = 200),
            proxy("fast-ok", "10.0.0.4", status = ProxyStatus.WORKING, latencyMs = 45)
        )
        val picked = ProxySelector.selectNext(pool, strategy = ProxySelectionStrategy.LOWEST_LATENCY)
        assertEquals("fast-ok", picked?.id)
    }

    @Test
    fun roundRobinCyclesDeterministicallyAndWrapsAround() {
        val pool = listOf(
            proxy("b", "b.qa.example"),
            proxy("a", "a.qa.example"),
            proxy("c", "c.qa.example")
        )
        val first = ProxySelector.selectNext(pool, ProxySelectionStrategy.ROUND_ROBIN, currentProxyId = null)
        val second = ProxySelector.selectNext(pool, ProxySelectionStrategy.ROUND_ROBIN, currentProxyId = first?.id)
        val third = ProxySelector.selectNext(pool, ProxySelectionStrategy.ROUND_ROBIN, currentProxyId = second?.id)
        val wrap = ProxySelector.selectNext(pool, ProxySelectionStrategy.ROUND_ROBIN, currentProxyId = third?.id)

        assertEquals("a", first?.id)
        assertEquals("b", second?.id)
        assertEquals("c", third?.id)
        assertEquals("a", wrap?.id)
    }

    @Test
    fun protocolAndCountryFiltersRestrictSelection() {
        val pool = listOf(
            proxy("us-http", "1.1.1.1", protocol = ProxyProtocol.HTTP, country = "US", latencyMs = 40),
            proxy("de-socks", "2.2.2.2", protocol = ProxyProtocol.SOCKS5, country = "DE", latencyMs = 120)
        )
        val picked = ProxySelector.selectNext(
            pool,
            strategy = ProxySelectionStrategy.LOWEST_LATENCY,
            protocolFilter = ProxyProtocol.SOCKS5,
            countryFilter = "DE"
        )
        assertEquals("de-socks", picked?.id)

        val none = ProxySelector.selectNext(
            pool,
            protocolFilter = ProxyProtocol.HTTPS,
            countryFilter = "JP"
        )
        assertNull(none)
    }

    @Test
    fun excludeIdsPerformsFailoverToNextWorkingProxy() {
        val pool = listOf(
            proxy("primary", "10.0.0.1", latencyMs = 20, success = 10, fail = 0),
            proxy("backup", "10.0.0.2", latencyMs = 60, success = 10, fail = 0)
        )
        val failover = ProxySelector.selectNext(
            pool,
            strategy = ProxySelectionStrategy.BEST_QUALITY,
            excludeIds = setOf("primary")
        )
        assertEquals("backup", failover?.id)
    }

    @Test
    fun selectNextForTabRotatesUnusedWorkingProxyPerOpenTab() {
        val p1 = proxy("p1", "10.0.0.1", latencyMs = 30, success = 10, fail = 0)
        val p2 = proxy("p2", "10.0.0.2", latencyMs = 50, success = 10, fail = 0)
        val p3 = proxy("p3", "10.0.0.3", latencyMs = 70, success = 10, fail = 0)
        val pool = listOf(p1, p2, p3)

        val tab1 = ProxySelector.selectNextForTab(pool, usedEndpointsInOpenTabs = emptySet())
        val tab2 = ProxySelector.selectNextForTab(
            pool,
            currentProxyId = tab1?.id,
            usedEndpointsInOpenTabs = setOfNotNull(tab1?.displayEndpoint)
        )
        val tab3 = ProxySelector.selectNextForTab(
            pool,
            currentProxyId = tab2?.id,
            usedEndpointsInOpenTabs = setOfNotNull(tab1?.displayEndpoint, tab2?.displayEndpoint)
        )
        // Once all 3 proxies are in open tabs, opening Tab 4 rotates away from current tab3
        val tab4 = ProxySelector.selectNextForTab(
            pool,
            currentProxyId = tab3?.id,
            usedEndpointsInOpenTabs = setOfNotNull(tab1?.displayEndpoint, tab2?.displayEndpoint, tab3?.displayEndpoint)
        )

        assertEquals("p1", tab1?.id)
        assertEquals("p2", tab2?.id)
        assertEquals("p3", tab3?.id)
        assertEquals("p1", tab4?.id)
    }
}

