package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AdSectionDetectorJs
import com.example.data.CloudDeviceProviderRegistry
import com.example.data.CloudProviderType
import com.example.data.DeviceAssignmentSelector
import com.example.data.ProxySelector
import com.example.data.SettingsStore
import com.example.data.StoredSettings
import com.example.data.WebViewClickExecutor
import com.example.data.local.AutomationRepository
import com.example.data.local.TabPulseDatabase
import com.example.model.AdTestViewport
import com.example.model.AutomationActionType
import com.example.model.AutomationStepCodec
import com.example.model.CloudDeviceUi
import com.example.model.DeviceAssignmentUi
import com.example.model.ProxyEntry
import com.example.model.ProxyProtocol
import com.example.model.ProxySelectionStrategy
import com.example.model.ProxyStatus
import com.example.model.QaUiState
import com.example.vpn.CountryTier
import com.example.vpn.VpnAutomationBridge
import com.example.vpn.VpnConnectionStatus
import com.example.vpn.VpnCountryCatalog
import com.example.vpn.VpnCredentialCrypto
import com.example.vpn.VpnEventLogger
import com.example.vpn.VpnManager
import com.example.vpn.VpnPlatformAdapter
import com.example.vpn.VpnProfile
import com.example.vpn.VpnProtocol
import com.example.vpn.VpnProviderType
import com.example.vpn.VpnRepository
import com.example.vpn.VpnServer
import com.example.vpn.VpnSessionCoordinator
import com.example.vpn.VpnStartPrepResult
import com.example.vpn.VpnStopBehavior
import com.example.vpn.VpnTunnelRouter
import java.net.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeVpnPlatformAdapter(
    var granted: Boolean = false,
    var tunnelActive: Boolean = false
) : VpnPlatformAdapter {
    var startCount = 0
    var stopCount = 0

    override fun hasVpnPermission(): Boolean = granted
    override fun isOsVpnTransportActive(): Boolean = tunnelActive
    override fun startVpnService(profile: VpnProfile, server: VpnServer): Boolean {
        startCount++
        tunnelActive = true
        return true
    }

    override fun stopVpnService(): Boolean {
        stopCount++
        tunnelActive = false
        return true
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VpnAutomationIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: TabPulseDatabase
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, TabPulseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    @Test
    fun `parses real Mullvad Custom API and WireGuard config accurately`() {
        val mullvadJson = """
            [
              {"hostname":"us-nyc-wg-001","active":true,"owned":true,"country_code":"US","country_name":"United States","city_name":"New York, NY","ipv4_addr_in":"127.0.0.1","port":51820,"pubkey":"abc123pub"},
              {"hostname":"in-bom-wg-001","active":true,"owned":false,"country_code":"IN","country_name":"India","city_name":"Mumbai","ipv4_addr_in":"127.0.0.2","port":51820,"pubkey":"def456pub"}
            ]
        """.trimIndent()
        val parsedNonIndiaOnly = VpnRepository.parseMullvadRelaysJson(mullvadJson, "Mullvad")
        assertEquals(1, parsedNonIndiaOnly.size)
        assertEquals("US", parsedNonIndiaOnly[0].countryCode)
        assertEquals(CountryTier.TIER_1, parsedNonIndiaOnly[0].tier)
        assertEquals("\uD83C\uDDFA\uD83C\uDDF8", parsedNonIndiaOnly[0].flagEmoji)

        val parsedAllRegions = VpnRepository.parseMullvadRelaysJson(mullvadJson, "Mullvad", excludeIndia = false)
        assertEquals(2, parsedAllRegions.size)
        assertEquals(CountryTier.TIER_2, parsedAllRegions[1].tier)

        val customJson = """
            {"servers":[{"id":"srv-de-1","hostname":"de-fra-01","ipv4":"127.0.0.1","country_code":"DE","city":"Frankfurt","port":51820,"latency_ms":24,"available":true}]}
        """.trimIndent()
        val customProfile = VpnProfile(
            name = "Custom QA",
            providerType = VpnProviderType.CUSTOM_API,
            providerName = "CustomQA",
            protocol = VpnProtocol.WIREGUARD,
            apiBaseUrl = "https://vpn.example.com/relays"
        )
        val parsedCustom = VpnRepository.parseCustomProviderJson(customJson, customProfile)
        assertEquals(1, parsedCustom.size)
        assertEquals("DE", parsedCustom[0].countryCode)
        assertEquals(24L, parsedCustom[0].latencyMs)

        val wgConf = """
            [Interface]
            PrivateKey = SUPER_SECRET_WG_KEY_VALUE_123456
            Address = 10.64.0.5/32
            DNS = 1.1.1.1,9.9.9.9
            MTU = 1380

            [Peer]
            PublicKey = PEER_PUBLIC_KEY_XYZ
            Endpoint = 198.51.100.10:51820
        """.trimIndent()
        val parsedWg = VpnRepository.parseWireGuardConf(wgConf)
        assertNotNull(parsedWg)
        assertEquals("198.51.100.10", parsedWg?.endpointHost)
        assertEquals(51820, parsedWg?.endpointPort)
        assertEquals(1380, parsedWg?.mtu)
    }

    @Test
    fun `encrypts credentials and redacts secrets from logs`() {
        val secret = "wg_private_token_top_secret_98765"
        val blob = VpnCredentialCrypto.encrypt(secret)
        assertTrue(blob.isNotBlank())
        assertFalse(blob.contains(secret))
        assertEquals(secret, VpnCredentialCrypto.decrypt(blob))

        val rawLog = "Authorization: Bearer my_secret_token PrivateKey = top_secret_key"
        val redacted = VpnCredentialCrypto.redactSecrets(rawLog)
        assertFalse(redacted.contains("my_secret_token"))
        assertFalse(redacted.contains("top_secret_key"))
        assertTrue(redacted.contains("REDACTED"))
    }

    @Test
    fun `end to end vpn automation bridge gate drop pause reconnect resume and stop policy`() = runBlocking {
        val vpnDao = db.vpnDao()
        val repo = VpnRepository(vpnDao)
        val eventLogger = VpnEventLogger(vpnDao, scope) { _, _, _ -> }
        val settingsStore = SettingsStore(context)
        val adapter = FakeVpnPlatformAdapter(granted = false, tunnelActive = false)

        val vpnManager = VpnManager(
            context = context,
            repository = repo,
            eventLogger = eventLogger,
            settingsStore = settingsStore,
            scope = scope,
            onAppLog = { _, _, _ -> },
            platformAdapter = adapter
        )
        vpnManager.initialize()
        delay(250L)

        // Seed real parsed servers into repository via WireGuard config import
        val wgConf = """
            [Interface]
            PrivateKey = TEST_PRIV_KEY_DO_NOT_LOG
            Address = 10.64.0.2/32
            DNS = 1.1.1.1
            [Peer]
            PublicKey = TEST_PUB_KEY
            Endpoint = 127.0.0.1:51820
        """.trimIndent()
        val imported = vpnManager.importWireGuardConfig("Loopback QA Peer", "US", wgConf)
        assertTrue(imported.isSuccess)
        delay(150L)

        var automationActive = false
        var pausedReasons = mutableListOf<String>()
        var resumedReasons = mutableListOf<String>()

        val bridge = VpnAutomationBridge(
            vpnManager = vpnManager,
            eventLogger = eventLogger,
            scope = scope,
            isAutomationActive = { automationActive },
            onPauseAutomation = { reason ->
                pausedReasons.add(reason)
            },
            onResumeAutomation = { reason ->
                resumedReasons.add(reason)
            },
            onAppLog = { _, _, _ -> }
        )

        vpnManager.updatePolicy {
            it.copy(
                requireVpnBeforeStart = true,
                verifyPublicIpAfterConnect = false, // deterministic offline unit check
                pauseNetworkActionsOnDrop = true,
                autoReconnectOnDrop = true,
                maxReconnectAttempts = 2,
                stopBehavior = VpnStopBehavior.DISCONNECT_ON_STOP,
                bindCountryPerTab = true
            )
        }

        // 1. Pre-start blocks when Android VpnService permission is missing
        val needPerm = bridge.prepareForAutomationStart("Sequential Run")
        assertTrue(needPerm is VpnStartPrepResult.NeedsPermission)

        // 2. Grant permission -> Start establishes tunnel cleanly
        adapter.granted = true
        vpnManager.onPermissionResult(true)
        val ready = bridge.prepareForAutomationStart("Sequential Run")
        assertTrue(ready is VpnStartPrepResult.Ready)
        assertEquals(VpnConnectionStatus.CONNECTED, vpnManager.state.value.connectionStatus)
        assertTrue(vpnManager.state.value.isTunnelInterfaceActive)
        automationActive = true

        // 3. Per-tab coordinator assigns tab country + proxy cleanly
        val coordinator = VpnSessionCoordinator(vpnManager) { _, _, _ -> }
        val proxies = listOf(
            ProxyEntry(
                id = "p-us",
                host = "203.0.113.10",
                port = 8080,
                protocol = ProxyProtocol.HTTP,
                country = "US",
                status = ProxyStatus.WORKING,
                latencyMs = 45
            )
        )
        val binding = coordinator.assignTab(
            tabId = 1,
            requestedCountryCode = "US",
            proxies = proxies,
            strategy = ProxySelectionStrategy.LOWEST_LATENCY,
            recentEndpoints = emptySet(),
            switchVpnCountryIfNeeded = false
        )
        assertEquals("US", binding.countryCode)
        assertEquals("http://203.0.113.10:8080", binding.proxyEndpoint)

        // 4. Simulate tunnel drop -> Bridge pauses automation, reconnects, and resumes
        adapter.tunnelActive = false
        vpnManager.simulateTunnelDropForTest("Simulated network drop")
        bridge.handleTunnelDropDuringAutomation()
        assertEquals(1, pausedReasons.size)
        assertEquals(1, resumedReasons.size)
        assertEquals(VpnConnectionStatus.CONNECTED, vpnManager.state.value.connectionStatus)
        assertFalse(bridge.bridgeStatus.value.pausedForVpnDrop)

        // 5. Automation stop honors DISCONNECT_ON_STOP policy
        automationActive = false
        bridge.notifyAutomationStopped("Sequential Run")
        assertEquals(VpnConnectionStatus.DISCONNECTED, vpnManager.state.value.connectionStatus)
        assertFalse(vpnManager.state.value.isTunnelInterfaceActive)
        assertTrue(VpnCountryCatalog.tierForCountry("CA") == CountryTier.TIER_1)
    }

    @Test
    fun `turbo relay parsers, country selector, and router strictly exclude India and manage tunnel routing`() = runBlocking {
        val geoNodeJson = """
            {"data":[
              {"ip":"198.51.100.11","port":"8080","country":"US","city":"New York","protocols":["https"],"latency":35,"upTime":99.0},
              {"ip":"198.51.100.12","port":"1080","country":"DE","city":"Frankfurt","protocols":["socks5"],"latency":42,"upTime":96.0},
              {"ip":"203.0.113.99","port":"8080","country":"IN","city":"Mumbai","protocols":["https"],"latency":10,"upTime":100.0}
            ]}
        """.trimIndent()
        val parsedGeo = VpnRepository.parseGeoNodeRelaysJson(geoNodeJson, "Turbo Foreign Relays", excludeIndia = true)
        assertEquals(2, parsedGeo.size)
        assertTrue(parsedGeo.none { it.countryCode == "IN" })
        assertEquals(VpnProtocol.HTTPS_RELAY, parsedGeo[0].protocol)
        assertEquals(VpnProtocol.SOCKS5, parsedGeo[1].protocol)

        val proxyScrapeJson = """
            {"proxies":[
              {"alive":true,"ip":"198.51.100.20","port":3128,"protocol":"http","timeout":120.0,"ip_data":{"countryCode":"SG","country":"Singapore","city":"Singapore","regionName":"SG"}},
              {"alive":true,"ip":"203.0.113.55","port":8080,"protocol":"http","timeout":25.0,"ip_data":{"countryCode":"IN","country":"India","city":"Delhi","regionName":"DL"}}
            ]}
        """.trimIndent()
        val parsedPs = VpnRepository.parseProxyScrapeJson(proxyScrapeJson, "Turbo Foreign Relays", excludeIndia = true)
        assertEquals(1, parsedPs.size)
        assertEquals("SG", parsedPs[0].countryCode)

        val vpnDao = db.vpnDao()
        val repo = VpnRepository(vpnDao)
        val combined = parsedGeo + parsedPs + VpnServer(
            id = "srv-in",
            hostname = "in-bom-01",
            provider = "Test",
            countryCode = "IN",
            countryName = "India",
            city = "Mumbai",
            region = "MH",
            ipv4 = "203.0.113.77",
            port = 8080,
            protocol = VpnProtocol.HTTPS_RELAY,
            tier = CountryTier.TIER_2,
            isAvailable = true,
            latencyMs = 5L
        )
        val countries = repo.buildCountryOptions(combined, CountryTier.ALL, excludeIndia = true)
        assertEquals(listOf("US", "DE", "SG"), countries.map { it.countryCode })
        assertTrue(countries.none { it.countryCode == "IN" })

        val eventLogger = VpnEventLogger(vpnDao, scope) { _, _, _ -> }
        val adapter = FakeVpnPlatformAdapter(granted = true, tunnelActive = false)
        val vpnManager = VpnManager(
            context = context,
            repository = repo,
            eventLogger = eventLogger,
            settingsStore = SettingsStore(context),
            scope = scope,
            onAppLog = { _, _, _ -> },
            platformAdapter = adapter
        )
        vpnManager.initialize()
        delay(200L)

        // Strict Non-India blocks IN selection & IN connect attempts
        vpnManager.selectCountry("IN")
        assertTrue(vpnManager.state.value.lastError?.contains("India") == true)
        val rejectedIn = vpnManager.connect(countryCodeOverride = "IN")
        assertTrue(rejectedIn.isFailure)

        // VpnTunnelRouter maps HTTPS_RELAY and SOCKS5 accurately and clears cleanly
        val usRelay = parsedGeo[0]
        assertEquals(Proxy.Type.HTTP, VpnTunnelRouter.toJavaProxy(usRelay)?.type())
        assertEquals("http://198.51.100.11:8080", VpnTunnelRouter.toWebViewProxyRule(usRelay))
        val deSocks = parsedGeo[1]
        assertEquals(Proxy.Type.SOCKS, VpnTunnelRouter.toJavaProxy(deSocks)?.type())
        assertEquals("socks5://198.51.100.12:1080", VpnTunnelRouter.toWebViewProxyRule(deSocks))

        VpnTunnelRouter.applyTunnelRouting(usRelay)
        assertEquals("http://198.51.100.11:8080", VpnTunnelRouter.activeProxyRule)
        assertNotNull(VpnTunnelRouter.activeJavaProxy)

        VpnTunnelRouter.clearTunnelRouting()
        assertEquals(null, VpnTunnelRouter.activeProxyRule)
        assertEquals(null, VpnTunnelRouter.activeJavaProxy)

        // Priority countries US, GB, CA appear first and UK normalizes to GB
        assertEquals(listOf("US", "GB", "CA"), VpnCountryCatalog.TURBO_QUICK_COUNTRIES.take(3))
        assertEquals("GB", VpnCountryCatalog.normalizeCountryCode("uk"))
    }

    @Test
    fun `proxy country normalization, proxy fallback recovery, pin parser, and ad test defaults`() {
        assertEquals("GB", ProxySelector.normalizeCountryCode("uk"))
        assertEquals("US", ProxySelector.normalizeCountryCode(" us "))
        assertEquals(null, ProxySelector.normalizeCountryCode("ALL"))
        assertEquals(null, ProxySelector.normalizeCountryCode(""))

        // Proxy error / HTTP failure detection and direct fallback recovery
        assertTrue(VpnTunnelRouter.isProxyHttpFailure(407, hasActiveProxy = true))
        assertTrue(VpnTunnelRouter.isProxyHttpFailure(502, hasActiveProxy = true))
        assertTrue(VpnTunnelRouter.isProxyHttpFailure(500, hasActiveProxy = true))
        assertFalse(VpnTunnelRouter.isProxyHttpFailure(502, hasActiveProxy = false))
        assertTrue(VpnTunnelRouter.isProxyOrTunnelError("net::ERR_PROXY_CONNECTION_FAILED"))
        assertTrue(VpnTunnelRouter.isProxyOrTunnelError("net::ERR_TUNNEL_CONNECTION_FAILED"))
        assertTrue(VpnTunnelRouter.isProxyOrTunnelError("WebView net::-6 (ERR_CONNECTION_REFUSED)"))
        assertFalse(VpnTunnelRouter.isProxyOrTunnelError(""))

        VpnTunnelRouter.suspendWebViewProxyFallback(lockForSession = true)
        assertTrue(VpnTunnelRouter.isWebViewFallbackDirect)
        assertTrue(VpnTunnelRouter.stickyDirectWebViewForSession)
        assertEquals(null, VpnTunnelRouter.activeProxyRule)
        assertEquals(null, VpnTunnelRouter.activeJavaProxy)
        VpnTunnelRouter.clearSynchronouslyStateOnly()
        assertFalse(VpnTunnelRouter.isWebViewFallbackDirect)
        assertFalse(VpnTunnelRouter.stickyDirectWebViewForSession)

        // Pin X/Y coordinate parser
        assertEquals(50f to 75f, WebViewClickExecutor.parseXyPercent("xy:50%,75%"))
        assertEquals(99f to 1f, WebViewClickExecutor.parseXyPercent("xy:120%,-5%"))
        assertEquals(null, WebViewClickExecutor.parseXyPercent("#submit_btn"))

        // SettingsStore & QaUiState defaults
        val stored = StoredSettings()
        assertTrue(stored.autoMatchProxyToVpnCountry)
        assertFalse(stored.autoAdTestEnabled)
        assertEquals("MOBILE", stored.adTestViewport)

        val ui = QaUiState()
        assertTrue(ui.autoMatchProxyToVpnCountry)
        assertFalse(ui.autoAdTestEnabled)
        assertEquals(AdTestViewport.MOBILE, ui.adTestViewport)
    }

    @Test
    fun `ad-click QA preset, step codec, OEM device auto-assignment, and cloud provider registry`() {
        val presets = AutomationRepository.defaultBuiltInProfiles()
        val adPreset = presets.firstOrNull { it.id == "preset-ad-click-qa" }
        assertNotNull(adPreset)
        assertTrue(adPreset!!.steps.any { it.actionType == AutomationActionType.SCAN_ADS })
        val testAdStep = adPreset.steps.firstOrNull { it.actionType == AutomationActionType.TEST_AD_SLOT }
        assertNotNull(testAdStep)
        assertEquals("ALL", testAdStep?.selectorValue)

        // Deep ad-section detector covers explicit slots, adsense, iframes, sponsored labels, and dedupe
        val js = AdSectionDetectorJs.DETECT_ALL_ADS_JS
        assertTrue(js.contains("[data-ad-slot]"))
        assertTrue(js.contains("ins.adsbygoogle"))
        assertTrue(js.contains("sponsored"))
        assertTrue(js.contains("clickableSelector"))
        assertTrue(js.contains("containerSelector"))

        val roundTrip = AutomationStepCodec.fromJson(AutomationStepCodec.toJson(adPreset.steps))
        assertEquals(adPreset.steps.map { it.actionType }, roundTrip.map { it.actionType })

        // Diverse OEM auto-assignment avoids busy or already-locked manufacturers
        val devices = listOf(
            CloudDeviceUi("Galaxy S24", "Samsung", "14", isAvailable = true, isBusy = false),
            CloudDeviceUi("Pixel 8 Pro", "Google", "14", isAvailable = true, isBusy = false)
        )
        val activeLocks = listOf(
            DeviceAssignmentUi(
                id = "a1",
                automationId = "other-auto",
                automationName = "Other",
                deviceName = "Galaxy S24",
                manufacturer = "Samsung",
                osVersion = "14",
                status = "ASSIGNED"
            )
        )
        val pick = DeviceAssignmentSelector.selectNext(devices, activeLocks, automationIdBeingAssigned = "preset-ad-click-qa")
        assertEquals("Pixel 8 Pro", pick.selectedDevice?.deviceName)

        // All cloud device provider adapters expose explicit backend credentials without mock devices
        CloudProviderType.entries.forEach { providerType ->
            val client = CloudDeviceProviderRegistry.get(providerType)
            assertEquals(providerType, client.providerType)
            assertTrue(providerType.requiredCredentials.isNotBlank())
        }
    }
}
