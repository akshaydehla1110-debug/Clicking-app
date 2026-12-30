package com.example.vpn

import androidx.compose.runtime.Immutable
import java.util.Locale
import java.util.UUID

enum class VpnConnectionStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
    RECONNECTING("Reconnecting"),
    PAUSED_WAITING_NETWORK("Paused (No VPN)"),
    DISCONNECTING("Disconnecting"),
    ERROR("Error")
}

enum class VpnProtocol(val label: String, val wireName: String) {
    WIREGUARD("WireGuard", "wireguard"),
    OPENVPN("OpenVPN", "openvpn"),
    IKEV2("IKEv2 / IPSec", "ikev2"),
    HTTPS_RELAY("HTTPS Tunnel", "https_relay"),
    SOCKS5("SOCKS5 Tunnel", "socks5"),
    ANDROID_TUN("Android TUN", "android_tun")
}

enum class VpnProviderType(val label: String, val subtitle: String) {
    TURBO_FREE_RELAY(
        "Turbo Multi-Country (Non-India)",
        "Live foreign relays (India excluded) with real HTTPS exit-IP & WebView routing"
    ),
    MULLVAD_API(
        "Mullvad Relay API",
        "Real public server & country discovery API; provide WireGuard key to route OS TUN"
    ),
    CUSTOM_API(
        "Custom Provider API",
        "Your authenticated VPN provider REST endpoint returning servers & tunnel config"
    ),
    WIREGUARD_CONFIG(
        "WireGuard (.conf)",
        "Import real WireGuard [Interface] & [Peer] configuration (stored encrypted)"
    )
}

enum class CountryTier(val label: String, val description: String) {
    ALL("All Regions", "All discovered non-India locations"),
    TIER_1("Tier 1", "Primary QA coverage regions (US, GB, CA, AU, DE, FR, NL, JP, SG)"),
    TIER_2("Tier 2", "Secondary & emerging non-India regions")
}

object VpnCountryCatalog {
    private val TIER_1_CODES = setOf(
        "US", "GB", "UK", "CA", "AU", "DE", "FR", "NL", "CH",
        "JP", "SG", "SE", "NO", "DK", "FI", "IE", "NZ", "AT", "BE"
    )

    val TURBO_QUICK_COUNTRIES = listOf(
        "US", "GB", "CA", "DE", "NL", "SG", "JP", "AU", "FR", "CH", "SE", "KR"
    )

    fun normalizeCountryCode(countryCode: String): String {
        val code = countryCode.trim().uppercase(Locale.US)
        return if (code == "UK") "GB" else code
    }

    fun isExcludedCountry(countryCode: String, excludeIndia: Boolean = true): Boolean {
        if (!excludeIndia) return false
        return normalizeCountryCode(countryCode) == "IN"
    }

    fun tierForCountry(countryCode: String): CountryTier {
        return if (countryCode.trim().uppercase(Locale.US) in TIER_1_CODES) {
            CountryTier.TIER_1
        } else {
            CountryTier.TIER_2
        }
    }

    fun flagEmoji(countryCode: String): String {
        val code = countryCode.trim().uppercase(Locale.US)
        if (code.length != 2 || !code[0].isLetter() || !code[1].isLetter()) return "🌐"
        val first = Character.codePointAt(code, 0) - 'A'.code + 0x1F1E6
        val second = Character.codePointAt(code, 1) - 'A'.code + 0x1F1E6
        return String(Character.toChars(first)) + String(Character.toChars(second))
    }

    fun displayCountryName(countryCode: String, fallbackName: String = ""): String {
        if (fallbackName.isNotBlank()) return fallbackName
        val code = countryCode.trim().uppercase(Locale.US)
        if (code.length != 2) return code.ifBlank { "Unknown" }
        return Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.ENGLISH)
            .ifBlank { code }
    }
}

@Immutable
data class VpnServer(
    val id: String,
    val hostname: String,
    val provider: String,
    val countryCode: String,
    val countryName: String,
    val city: String,
    val region: String,
    val ipv4: String,
    val port: Int,
    val protocol: VpnProtocol,
    val tier: CountryTier,
    val isAvailable: Boolean = true,
    val latencyMs: Long? = null,
    val reliabilityScore: Double = 100.0,
    val publicKey: String = "",
    val lastCheckedAtMs: Long? = null
) {
    val flagEmoji: String
        get() = VpnCountryCatalog.flagEmoji(countryCode)
}

@Immutable
data class VpnCountryOption(
    val countryCode: String,
    val countryName: String,
    val flagEmoji: String,
    val tier: CountryTier,
    val serverCount: Int,
    val availableCount: Int,
    val bestLatencyMs: Long?
)

@Immutable
data class VpnProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val providerType: VpnProviderType = VpnProviderType.MULLVAD_API,
    val providerName: String = "Mullvad Relay Directory",
    val protocol: VpnProtocol = VpnProtocol.WIREGUARD,
    val preferredCountryCode: String? = null,
    val preferredTier: CountryTier = CountryTier.ALL,
    val selectedServerId: String? = null,
    val autoSelectBestServer: Boolean = true,
    val apiBaseUrl: String = "https://api.mullvad.net/www/relays/all/",
    val endpointHost: String = "",
    val endpointPort: Int = 51820,
    val tunnelAddressCidr: String = "10.64.0.2/32",
    val dnsServers: String = "1.1.1.1,9.9.9.9",
    val mtu: Int = 1420,
    val hasEncryptedCredentials: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Immutable
data class VpnPublicIpInfo(
    val ipAddress: String,
    val countryCode: String,
    val countryName: String,
    val city: String,
    val region: String,
    val isp: String = "",
    val verifiedAtMs: Long = System.currentTimeMillis(),
    val viaVpnInterface: Boolean = false
) {
    val flagEmoji: String
        get() = VpnCountryCatalog.flagEmoji(countryCode)
}

@Immutable
data class VpnHistoryEvent(
    val id: String = UUID.randomUUID().toString(),
    val eventType: String,
    val status: String,
    val serverName: String,
    val countryCode: String,
    val publicIp: String,
    val details: String,
    val timestampMs: Long = System.currentTimeMillis()
)

@Immutable
data class VpnTabBinding(
    val tabId: Int,
    val profileId: String,
    val profileName: String,
    val countryCode: String,
    val countryName: String,
    val serverHostname: String,
    val proxyEndpoint: String? = null,
    val tunnelStatus: String,
    val assignedAtMs: Long = System.currentTimeMillis()
) {
    val flagEmoji: String
        get() = VpnCountryCatalog.flagEmoji(countryCode)
}

@Immutable
data class VpnState(
    val connectionStatus: VpnConnectionStatus = VpnConnectionStatus.DISCONNECTED,
    val profiles: List<VpnProfile> = emptyList(),
    val activeProfileId: String? = null,
    val servers: List<VpnServer> = emptyList(),
    val selectedServerId: String? = null,
    val countries: List<VpnCountryOption> = emptyList(),
    val selectedCountryCode: String? = null,
    val selectedTierFilter: CountryTier = CountryTier.ALL,
    val publicIpInfo: VpnPublicIpInfo? = null,
    val isVpnPermissionGranted: Boolean = false,
    val pendingVpnPermissionRequest: Boolean = false,
    val isTunnelInterfaceActive: Boolean = false,
    val connectedSinceMs: Long? = null,
    val connectionDurationSeconds: Long = 0L,
    val lastConnectionTimeMs: Long? = null,
    val lastReconnectionTimeMs: Long? = null,
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val latencyMs: Long? = null,
    val stabilityPct: Double = 100.0,
    val reconnectAttempts: Int = 0,
    val lastError: String? = null,
    val statusMessage: String? = null,
    val isDiscoveringServers: Boolean = false,
    val isVerifyingIp: Boolean = false,
    val tabBindings: List<VpnTabBinding> = emptyList(),
    val history: List<VpnHistoryEvent> = emptyList(),
    val policy: AutomationVpnPolicy = AutomationVpnPolicy()
) {
    val activeProfile: VpnProfile?
        get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()

    val selectedServer: VpnServer?
        get() = servers.firstOrNull { it.id == selectedServerId }

    val activeCountryFlag: String
        get() = publicIpInfo?.flagEmoji
            ?: selectedServer?.flagEmoji
            ?: selectedCountryCode?.let { VpnCountryCatalog.flagEmoji(it) }
            ?: "🌐"

    val activeCountryLabel: String
        get() = publicIpInfo?.let {
            listOfNotNull(
                it.countryName.takeIf { s -> s.isNotBlank() },
                it.city.takeIf { s -> s.isNotBlank() },
                it.region.takeIf { s -> s.isNotBlank() }
            ).joinToString(" · ")
        } ?: selectedServer?.let { "${it.countryName} · ${it.city}" } ?: "Not verified"

    val isConnected: Boolean
        get() = connectionStatus == VpnConnectionStatus.CONNECTED && isTunnelInterfaceActive
}
