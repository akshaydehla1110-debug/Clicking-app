package com.example.vpn

import com.example.data.SecurityGuards
import com.example.data.local.VpnDao
import com.example.data.local.VpnProfileEntity
import com.example.data.local.VpnServerEntity
import com.example.model.ProxyEntry
import com.example.model.ProxyProtocol
import com.example.model.ProxyStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ParsedWireGuardConfig(
    val addressCidr: String,
    val dnsServers: String,
    val mtu: Int,
    val privateKey: String,
    val peerPublicKey: String,
    val endpointHost: String,
    val endpointPort: Int
)

data class ServerDiscoveryOutcome(
    val ok: Boolean,
    val servers: List<VpnServer>,
    val message: String
)

class VpnRepository(
    private val vpnDao: VpnDao
) {
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    val profilesFlow: Flow<List<VpnProfile>> = vpnDao.observeProfiles().map { list ->
        list.map { it.toDomain() }
    }

    val serversFlow: Flow<List<VpnServer>> = vpnDao.observeServers().map { list ->
        list.map { it.toDomain() }
    }

    suspend fun ensureDefaultProfiles() {
        val turboId = "vpn-profile-turbo-non-india"
        if (vpnDao.getProfileById(turboId) == null) {
            val turboDefault = VpnProfile(
                id = turboId,
                name = "Turbo Multi-Country (Non-India)",
                providerType = VpnProviderType.TURBO_FREE_RELAY,
                providerName = "Turbo Foreign Relays",
                protocol = VpnProtocol.HTTPS_RELAY,
                preferredCountryCode = null,
                preferredTier = CountryTier.ALL,
                autoSelectBestServer = true,
                apiBaseUrl = "https://proxylist.geonode.com/api/proxy-list?limit=150&page=1&sort_by=lastChecked&sort_type=desc",
                endpointHost = "",
                endpointPort = 8080,
                tunnelAddressCidr = "10.64.0.2/32",
                dnsServers = "1.1.1.1,9.9.9.9",
                mtu = 1420,
                hasEncryptedCredentials = false
            )
            vpnDao.upsertProfile(turboDefault.toEntity(""))
        }
        if (vpnDao.getProfileById("vpn-profile-mullvad-api") == null) {
            val defaultMullvad = VpnProfile(
                id = "vpn-profile-mullvad-api",
                name = "Mullvad Relay Directory (WG)",
                providerType = VpnProviderType.MULLVAD_API,
                providerName = "Mullvad Public Relay API",
                protocol = VpnProtocol.WIREGUARD,
                preferredCountryCode = "US",
                preferredTier = CountryTier.TIER_1,
                autoSelectBestServer = true,
                apiBaseUrl = "https://api.mullvad.net/www/relays/all/",
                endpointHost = "",
                endpointPort = 51820,
                tunnelAddressCidr = "10.64.0.2/32",
                dnsServers = "1.1.1.1,9.9.9.9",
                mtu = 1420,
                hasEncryptedCredentials = false
            )
            vpnDao.upsertProfile(defaultMullvad.toEntity(""))
        }
        if (vpnDao.getProfileById("vpn-profile-custom-api") == null) {
            val customApiTemplate = VpnProfile(
                id = "vpn-profile-custom-api",
                name = "Custom Provider API",
                providerType = VpnProviderType.CUSTOM_API,
                providerName = "Custom VPN Provider",
                protocol = VpnProtocol.WIREGUARD,
                preferredCountryCode = null,
                preferredTier = CountryTier.ALL,
                autoSelectBestServer = true,
                apiBaseUrl = "",
                endpointHost = "",
                endpointPort = 51820,
                tunnelAddressCidr = "10.8.0.2/32",
                dnsServers = "1.1.1.1,8.8.8.8",
                mtu = 1420,
                hasEncryptedCredentials = false
            )
            vpnDao.upsertProfile(customApiTemplate.toEntity(""))
        }
    }

    suspend fun saveProfile(profile: VpnProfile, rawSecret: String? = null) {
        val existingBlob = vpnDao.getProfileById(profile.id)?.encryptedCredentialsBlob.orEmpty()
        val finalBlob = when {
            rawSecret != null && rawSecret.isNotBlank() -> VpnCredentialCrypto.encrypt(rawSecret.trim())
            rawSecret != null && rawSecret.isEmpty() -> ""
            else -> existingBlob
        }
        val updated = profile.copy(
            hasEncryptedCredentials = finalBlob.isNotBlank(),
            updatedAtMs = System.currentTimeMillis()
        )
        vpnDao.upsertProfile(updated.toEntity(finalBlob))
    }

    suspend fun deleteProfile(profileId: String) {
        vpnDao.deleteProfile(profileId)
    }

    suspend fun getDecryptedSecret(profileId: String): String {
        val blob = vpnDao.getProfileById(profileId)?.encryptedCredentialsBlob.orEmpty()
        return if (blob.isBlank()) "" else VpnCredentialCrypto.decrypt(blob)
    }

    /**
     * Discovers real servers from the selected VPN provider API or imported WireGuard config.
     * Strictly excludes India (IN) when excludeIndia is enabled, and never fabricates servers or IPs.
     */
    suspend fun discoverServers(
        profile: VpnProfile,
        excludeIndia: Boolean = true,
        savedProxies: List<ProxyEntry> = emptyList()
    ): ServerDiscoveryOutcome = withContext(Dispatchers.IO) {
        when (profile.providerType) {
            VpnProviderType.TURBO_FREE_RELAY -> fetchTurboForeignRelays(profile, excludeIndia, savedProxies)
            VpnProviderType.MULLVAD_API -> fetchMullvadRelays(profile, excludeIndia)
            VpnProviderType.CUSTOM_API -> fetchCustomProviderServers(profile, excludeIndia)
            VpnProviderType.WIREGUARD_CONFIG -> registerWireGuardProfileServer(profile, excludeIndia)
        }
    }

    private suspend fun fetchTurboForeignRelays(
        profile: VpnProfile,
        excludeIndia: Boolean,
        savedProxies: List<ProxyEntry>
    ): ServerDiscoveryOutcome = coroutineScope {
        val collected = mutableListOf<VpnServer>()

        // Include user's saved non-India working proxies first (if any)
        savedProxies
            .filter { it.status == ProxyStatus.WORKING }
            .forEach { p ->
                val cc = p.country.trim().uppercase(Locale.US)
                if (cc.length == 2 && !VpnCountryCatalog.isExcludedCountry(cc, excludeIndia)) {
                    val proto = if (p.protocol == ProxyProtocol.SOCKS5) VpnProtocol.SOCKS5 else VpnProtocol.HTTPS_RELAY
                    collected.add(
                        VpnServer(
                            id = "saved-${p.host}-${p.port}",
                            hostname = "${cc.lowercase(Locale.US)}-${p.host}",
                            provider = "Turbo Foreign Relays",
                            countryCode = cc,
                            countryName = VpnCountryCatalog.displayCountryName(cc),
                            city = p.label.ifBlank { "Saved Relay" },
                            region = proto.label,
                            ipv4 = p.host,
                            port = p.port,
                            protocol = proto,
                            tier = VpnCountryCatalog.tierForCountry(cc),
                            isAvailable = true,
                            latencyMs = p.latencyMs,
                            reliabilityScore = p.successRatePct.coerceAtLeast(60.0)
                        )
                    )
                }
            }

        val priorityCountries = listOf("US", "GB", "CA")
        val generalGeoNodeTask = async {
            fetchGeoNodeUrl(
                url = "https://proxylist.geonode.com/api/proxy-list?limit=150&page=1&sort_by=lastChecked&sort_type=desc",
                providerLabel = profile.providerName,
                excludeIndia = excludeIndia
            )
        }
        val priorityGeoNodeTasks = priorityCountries.map { cc ->
            async {
                fetchGeoNodeUrl(
                    url = "https://proxylist.geonode.com/api/proxy-list?limit=35&page=1&country=$cc&sort_by=lastChecked&sort_type=desc",
                    providerLabel = profile.providerName,
                    excludeIndia = excludeIndia
                )
            }
        }
        val priorityProxyScrapeTask = async {
            fetchProxyScrapeUrl(
                url = "https://api.proxyscrape.com/v4/free-proxy-list/get?request=display_proxies&proxy_format=protocolipport&format=json&timeout=5000&country=US,GB,CA",
                providerLabel = profile.providerName,
                excludeIndia = excludeIndia
            )
        }
        val generalProxyScrapeTask = async {
            fetchProxyScrapeUrl(
                url = "https://api.proxyscrape.com/v4/free-proxy-list/get?request=display_proxies&proxy_format=protocolipport&format=json&timeout=5000",
                providerLabel = profile.providerName,
                excludeIndia = excludeIndia
            )
        }

        priorityGeoNodeTasks.forEach { collected.addAll(it.await()) }
        collected.addAll(priorityProxyScrapeTask.await())
        collected.addAll(generalGeoNodeTask.await())
        collected.addAll(generalProxyScrapeTask.await())

        val deduped = collected
            .filter { !VpnCountryCatalog.isExcludedCountry(it.countryCode, excludeIndia) }
            .distinctBy { "${it.ipv4}:${it.port}" }
            .take(240)

        if (deduped.isEmpty()) {
            return@coroutineScope ServerDiscoveryOutcome(
                false,
                emptyList(),
                "Could not fetch live non-India relays right now. Check internet or add proxies/WireGuard."
            )
        }

        vpnDao.deleteServersByProvider(profile.providerName)
        vpnDao.upsertServers(deduped.map { it.toEntity() })
        val countryCount = deduped.map { it.countryCode }.distinct().size
        ServerDiscoveryOutcome(
            true,
            deduped,
            "Synced ${deduped.size} live non-India relays (US/UK/CA boosted) across $countryCount countries."
        )
    }

    /**
     * Fetches fresh live relays specifically for a requested non-India country (e.g., US, GB, CA)
     * across multiple public relay endpoints and merges them into Room without wiping other regions.
     */
    suspend fun discoverCountryRelays(
        countryCode: String,
        excludeIndia: Boolean = true,
        savedProxies: List<ProxyEntry> = emptyList(),
        providerName: String = "Turbo Foreign Relays"
    ): List<VpnServer> = withContext(Dispatchers.IO) {
        val cc = VpnCountryCatalog.normalizeCountryCode(countryCode)
        if (cc.length != 2 || VpnCountryCatalog.isExcludedCountry(cc, excludeIndia)) {
            return@withContext emptyList()
        }
        coroutineScope {
            val collected = mutableListOf<VpnServer>()
            savedProxies
                .filter { it.status == ProxyStatus.WORKING }
                .filter { VpnCountryCatalog.normalizeCountryCode(it.country) == cc }
                .forEach { p ->
                    val proto = if (p.protocol == ProxyProtocol.SOCKS5) VpnProtocol.SOCKS5 else VpnProtocol.HTTPS_RELAY
                    collected.add(
                        VpnServer(
                            id = "saved-${p.host}-${p.port}",
                            hostname = "${cc.lowercase(Locale.US)}-${p.host}",
                            provider = providerName,
                            countryCode = cc,
                            countryName = VpnCountryCatalog.displayCountryName(cc),
                            city = p.label.ifBlank { "Saved Relay" },
                            region = proto.label,
                            ipv4 = p.host,
                            port = p.port,
                            protocol = proto,
                            tier = VpnCountryCatalog.tierForCountry(cc),
                            isAvailable = true,
                            latencyMs = p.latencyMs,
                            reliabilityScore = p.successRatePct.coerceAtLeast(65.0)
                        )
                    )
                }

            val geoTask = async {
                fetchGeoNodeUrl(
                    url = "https://proxylist.geonode.com/api/proxy-list?limit=50&page=1&country=$cc&sort_by=lastChecked&sort_type=desc",
                    providerLabel = providerName,
                    excludeIndia = excludeIndia
                )
            }
            val psJsonTask = async {
                fetchProxyScrapeUrl(
                    url = "https://api.proxyscrape.com/v4/free-proxy-list/get?request=display_proxies&proxy_format=protocolipport&format=json&timeout=5000&country=$cc",
                    providerLabel = providerName,
                    excludeIndia = excludeIndia
                )
            }
            val psTextHttpTask = async {
                fetchProxyScrapePlainText(
                    url = "https://api.proxyscrape.com/v2/?request=displayproxies&protocol=http&timeout=5000&country=$cc&ssl=yes",
                    countryCode = cc,
                    protocol = VpnProtocol.HTTPS_RELAY,
                    providerLabel = providerName
                )
            }
            val psTextSocksTask = async {
                fetchProxyScrapePlainText(
                    url = "https://api.proxyscrape.com/v2/?request=displayproxies&protocol=socks5&timeout=5000&country=$cc",
                    countryCode = cc,
                    protocol = VpnProtocol.SOCKS5,
                    providerLabel = providerName
                )
            }

            collected.addAll(geoTask.await())
            collected.addAll(psJsonTask.await())
            collected.addAll(psTextHttpTask.await())
            collected.addAll(psTextSocksTask.await())

            val deduped = collected
                .filter { !VpnCountryCatalog.isExcludedCountry(it.countryCode, excludeIndia) }
                .distinctBy { "${it.ipv4}:${it.port}" }
                .take(80)

            if (deduped.isNotEmpty()) {
                runCatching { vpnDao.upsertServers(deduped.map { it.toEntity() }) }
            }
            deduped
        }
    }

    private fun fetchGeoNodeUrl(
        url: String,
        providerLabel: String,
        excludeIndia: Boolean
    ): List<VpnServer> = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "TabPulseQA-TurboVPN/1.0")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) emptyList()
            else parseGeoNodeRelaysJson(resp.body?.string().orEmpty(), providerLabel, excludeIndia)
        }
    }.getOrDefault(emptyList())

    private fun fetchProxyScrapeUrl(
        url: String,
        providerLabel: String,
        excludeIndia: Boolean
    ): List<VpnServer> = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "TabPulseQA-TurboVPN/1.0")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) emptyList()
            else parseProxyScrapeJson(resp.body?.string().orEmpty(), providerLabel, excludeIndia)
        }
    }.getOrDefault(emptyList())

    private fun fetchProxyScrapePlainText(
        url: String,
        countryCode: String,
        protocol: VpnProtocol,
        providerLabel: String
    ): List<VpnServer> = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TabPulseQA-TurboVPN/1.0")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use emptyList()
            val body = resp.body?.string().orEmpty()
            val cc = VpnCountryCatalog.normalizeCountryCode(countryCode)
            body.lineSequence()
                .map { it.trim() }
                .filter { it.contains(":") }
                .mapNotNull { line ->
                    val parts = line.split(":")
                    val host = parts.getOrNull(0)?.trim().orEmpty()
                    val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: return@mapNotNull null
                    if (host.isBlank() || port !in 1..65535) return@mapNotNull null
                    VpnServer(
                        id = "ps2-$cc-$host-$port",
                        hostname = "${cc.lowercase(Locale.US)}-$host",
                        provider = providerLabel.ifBlank { "Turbo Foreign Relays" },
                        countryCode = cc,
                        countryName = VpnCountryCatalog.displayCountryName(cc),
                        city = "Public Relay",
                        region = protocol.label,
                        ipv4 = host,
                        port = port,
                        protocol = protocol,
                        tier = VpnCountryCatalog.tierForCountry(cc),
                        isAvailable = true,
                        latencyMs = null,
                        reliabilityScore = 84.0
                    )
                }
                .take(30)
                .toList()
        }
    }.getOrDefault(emptyList())

    private suspend fun fetchMullvadRelays(profile: VpnProfile, excludeIndia: Boolean): ServerDiscoveryOutcome {
        val url = profile.apiBaseUrl.trim().ifBlank { "https://api.mullvad.net/www/relays/all/" }
        val urlCheck = SecurityGuards.validateFeedUrl(url)
        if (!urlCheck.isValid || urlCheck.normalizedUrl == null) {
            return ServerDiscoveryOutcome(false, emptyList(), urlCheck.errorMessage ?: "Invalid API URL")
        }

        return runCatching {
            val req = Request.Builder()
                .url(urlCheck.normalizedUrl)
                .header("Accept", "application/json")
                .header("User-Agent", "TabPulseQA-VpnManager/1.0")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@use ServerDiscoveryOutcome(
                        false,
                        emptyList(),
                        "Provider API returned HTTP ${resp.code}"
                    )
                }
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) {
                    return@use ServerDiscoveryOutcome(false, emptyList(), "Provider returned empty response")
                }

                val parsedServers = parseMullvadRelaysJson(
                    body,
                    profile.providerName.ifBlank { "Mullvad" },
                    excludeIndia = excludeIndia
                )
                if (parsedServers.isEmpty()) {
                    return@use ServerDiscoveryOutcome(false, emptyList(), "No active WireGuard relays parsed from API")
                }
                vpnDao.deleteServersByProvider(profile.providerName.ifBlank { "Mullvad" })
                vpnDao.upsertServers(parsedServers.map { it.toEntity() })
                ServerDiscoveryOutcome(
                    true,
                    parsedServers,
                    "Discovered ${parsedServers.size} real servers across ${parsedServers.map { it.countryCode }.distinct().size} countries."
                )
            }
        }.getOrElse { ex ->
            ServerDiscoveryOutcome(
                false,
                emptyList(),
                VpnCredentialCrypto.redactSecrets(ex.message ?: "Network error contacting VPN provider")
            )
        }
    }

    private suspend fun fetchCustomProviderServers(profile: VpnProfile, excludeIndia: Boolean): ServerDiscoveryOutcome {
        val rawUrl = profile.apiBaseUrl.trim()
        val urlCheck = SecurityGuards.validateFeedUrl(rawUrl)
        if (!urlCheck.isValid || urlCheck.normalizedUrl == null) {
            return ServerDiscoveryOutcome(
                false,
                emptyList(),
                urlCheck.errorMessage ?: "Enter a valid HTTPS VPN provider API URL."
            )
        }
        val secret = getDecryptedSecret(profile.id)

        return runCatching {
            val builder = Request.Builder()
                .url(urlCheck.normalizedUrl)
                .header("Accept", "application/json")
                .header("User-Agent", "TabPulseQA-VpnManager/1.0")
            if (secret.isNotBlank()) {
                builder.header("Authorization", "Bearer $secret")
            }

            httpClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@use ServerDiscoveryOutcome(false, emptyList(), "Custom VPN API HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                val parsed = parseCustomProviderJson(body, profile, excludeIndia = excludeIndia)
                if (parsed.isEmpty()) {
                    return@use ServerDiscoveryOutcome(false, emptyList(), "No valid non-India servers found in provider JSON")
                }
                vpnDao.deleteServersByProvider(profile.providerName)
                vpnDao.upsertServers(parsed.map { it.toEntity() })
                ServerDiscoveryOutcome(
                    true,
                    parsed,
                    "Synced ${parsed.size} servers from ${profile.providerName}."
                )
            }
        }.getOrElse { ex ->
            ServerDiscoveryOutcome(
                false,
                emptyList(),
                VpnCredentialCrypto.redactSecrets(ex.message ?: "Failed to query custom VPN provider")
            )
        }
    }

    private suspend fun registerWireGuardProfileServer(profile: VpnProfile, excludeIndia: Boolean): ServerDiscoveryOutcome {
        val host = profile.endpointHost.trim()
        if (host.isBlank()) {
            return ServerDiscoveryOutcome(false, emptyList(), "WireGuard profile has no endpoint host.")
        }
        val cc = profile.preferredCountryCode?.uppercase(Locale.US)?.takeIf { it.length == 2 } ?: "UN"
        if (VpnCountryCatalog.isExcludedCountry(cc, excludeIndia)) {
            return ServerDiscoveryOutcome(false, emptyList(), "India (IN) server rejected by Non-India VPN policy.")
        }
        val server = VpnServer(
            id = "wg-${profile.id}",
            hostname = host,
            provider = profile.providerName.ifBlank { "WireGuard Peer" },
            countryCode = cc,
            countryName = VpnCountryCatalog.displayCountryName(cc, cc),
            city = "Configured Peer",
            region = profile.protocol.label,
            ipv4 = host,
            port = profile.endpointPort.coerceIn(1, 65535),
            protocol = VpnProtocol.WIREGUARD,
            tier = VpnCountryCatalog.tierForCountry(cc),
            isAvailable = true,
            latencyMs = null,
            reliabilityScore = 100.0
        )
        vpnDao.upsertServers(listOf(server.toEntity()))
        return ServerDiscoveryOutcome(true, listOf(server), "Registered configured WireGuard endpoint $host:${server.port}.")
    }

    suspend fun probeServersLatency(servers: List<VpnServer>, maxCount: Int = 24): List<VpnServer> =
        withContext(Dispatchers.IO) {
            val semaphore = Semaphore(6)
            val targets = servers.take(maxCount)
            val updated = coroutineScope {
                targets.map { server ->
                    async {
                        semaphore.withPermit {
                            probeSingleServer(server)
                        }
                    }
                }.awaitAll()
            }
            if (updated.isNotEmpty()) {
                vpnDao.upsertServers(updated.map { it.toEntity() })
            }
            updated
        }

    suspend fun probeSingleServer(server: VpnServer): VpnServer = withContext(Dispatchers.IO) {
        val port = server.port.coerceIn(1, 65535)
        val probePorts = listOf(port, 443, 80).distinct()
        var measuredMs: Long? = null
        var reachable = false
        for (p in probePorts) {
            val startNs = System.nanoTime()
            val ok = runCatching {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(server.ipv4.ifBlank { server.hostname }, p), 2400)
                }
                true
            }.getOrDefault(false)
            if (ok) {
                measuredMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                reachable = true
                break
            }
        }
        val nextScore = if (reachable) {
            ((server.reliabilityScore * 0.7) + 30.0).coerceIn(0.0, 100.0)
        } else {
            (server.reliabilityScore * 0.7).coerceIn(0.0, 100.0)
        }
        server.copy(
            latencyMs = measuredMs ?: server.latencyMs,
            isAvailable = reachable || server.isAvailable,
            reliabilityScore = nextScore,
            lastCheckedAtMs = System.currentTimeMillis()
        )
    }

    /**
     * Tests real HTTPS tunnel egress AND actual external webpage fetch through a candidate
     * non-India relay and measures round-trip latency. Rejects relays that only answer IP lookup
     * but drop real website HTTPS CONNECT tunnels, or exit from India when excludeIndia is true.
     */
    suspend fun verifyRelayEgress(
        server: VpnServer,
        excludeIndia: Boolean = true
    ): Pair<VpnServer, VpnPublicIpInfo?> = withContext(Dispatchers.IO) {
        val proxy = VpnTunnelRouter.toJavaProxy(server)
        if (proxy == null) {
            val probed = probeSingleServer(server)
            return@withContext probed to null
        }

        val relayClient = OkHttpClient.Builder()
            .proxy(proxy)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        val startNs = System.nanoTime()
        val info = queryPublicIpWithClient(relayClient, viaVpnInterface = true)
        val ipOk = info != null &&
            info.ipAddress.isNotBlank() &&
            !VpnCountryCatalog.isExcludedCountry(info.countryCode, excludeIndia)

        // Ensure the relay can actually tunnel real HTTPS websites (not just ipwho.is)
        val canLoadSites = ipOk && verifyRelayWebPageFetch(relayClient)
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

        val validNonIndia = ipOk && canLoadSites

        val updated = server.copy(
            latencyMs = if (validNonIndia) elapsedMs else server.latencyMs,
            isAvailable = validNonIndia,
            reliabilityScore = if (validNonIndia) {
                ((server.reliabilityScore * 0.6) + 40.0).coerceIn(0.0, 100.0)
            } else {
                (server.reliabilityScore * 0.35).coerceIn(0.0, 100.0)
            },
            lastCheckedAtMs = System.currentTimeMillis()
        )
        runCatching { vpnDao.upsertServers(listOf(updated.toEntity())) }
        updated to if (validNonIndia) info else null
    }

    private fun verifyRelayWebPageFetch(client: OkHttpClient): Boolean {
        val reach204 = listOf(
            "https://www.google.com/generate_204",
            "https://connectivitycheck.gstatic.com/generate_204"
        ).any { url ->
            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                    .build()
                client.newCall(req).execute().use { resp ->
                    resp.code in 200..399
                }
            }.getOrDefault(false)
        }
        if (!reach204) return false

        val testUrls = listOf(
            "https://example.com/",
            "https://www.cloudflare.com/cdn-cgi/trace"
        )
        for (url in testUrls) {
            val ok = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code !in 200..399) return@use false
                    val body = resp.body?.string().orEmpty()
                    body.length >= 20
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    suspend fun markServerAvailability(server: VpnServer, available: Boolean) = withContext(Dispatchers.IO) {
        val updated = server.copy(
            isAvailable = available,
            reliabilityScore = if (available) server.reliabilityScore else (server.reliabilityScore * 0.3).coerceIn(0.0, 100.0),
            lastCheckedAtMs = System.currentTimeMillis()
        )
        runCatching { vpnDao.upsertServers(listOf(updated.toEntity())) }
    }

    /**
     * Queries real external public IP & geo-location endpoints.
     * When viaVpnInterface is true, routes through VpnTunnelRouter's active relay if configured.
     * Returns null if network verification fails (never invents fake IP or country).
     */
    suspend fun fetchLivePublicIpInfo(viaVpnInterface: Boolean): VpnPublicIpInfo? = withContext(Dispatchers.IO) {
        val client = VpnTunnelRouter.buildOkHttpClient(useActiveTunnel = viaVpnInterface, timeoutSeconds = 10L)
        queryPublicIpWithClient(client, viaVpnInterface)
    }

    private fun queryPublicIpWithClient(client: OkHttpClient, viaVpnInterface: Boolean): VpnPublicIpInfo? {
        // 1. ipwho.is (HTTPS JSON with IP, country_code, country, city, region, connection.isp)
        runCatching {
            val req = Request.Builder()
                .url("https://ipwho.is/")
                .header("User-Agent", "TabPulseQA-VpnVerifier/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    val ip = obj.optString("ip", "").trim()
                    if (ip.isNotBlank() && obj.optBoolean("success", true)) {
                        val conn = obj.optJSONObject("connection")
                        val cc = obj.optString("country_code", "").uppercase(Locale.US)
                        return VpnPublicIpInfo(
                            ipAddress = ip,
                            countryCode = cc,
                            countryName = obj.optString("country", VpnCountryCatalog.displayCountryName(cc)),
                            city = obj.optString("city", ""),
                            region = obj.optString("region", ""),
                            isp = conn?.optString("isp", "").orEmpty(),
                            verifiedAtMs = System.currentTimeMillis(),
                            viaVpnInterface = viaVpnInterface
                        )
                    }
                }
            }
        }

        // 2. Fallback: ipapi.co/json/
        runCatching {
            val req = Request.Builder()
                .url("https://ipapi.co/json/")
                .header("User-Agent", "TabPulseQA-VpnVerifier/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    val ip = obj.optString("ip", "").trim()
                    if (ip.isNotBlank()) {
                        val cc = obj.optString("country_code", "").uppercase(Locale.US)
                        return VpnPublicIpInfo(
                            ipAddress = ip,
                            countryCode = cc,
                            countryName = obj.optString("country_name", VpnCountryCatalog.displayCountryName(cc)),
                            city = obj.optString("city", ""),
                            region = obj.optString("region", ""),
                            isp = obj.optString("org", ""),
                            verifiedAtMs = System.currentTimeMillis(),
                            viaVpnInterface = viaVpnInterface
                        )
                    }
                }
            }
        }

        // 3. Fallback: api.ipify.org?format=json (IP only)
        runCatching {
            val req = Request.Builder()
                .url("https://api.ipify.org?format=json")
                .header("User-Agent", "TabPulseQA-VpnVerifier/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    val ip = obj.optString("ip", "").trim()
                    if (ip.isNotBlank()) {
                        return VpnPublicIpInfo(
                            ipAddress = ip,
                            countryCode = "",
                            countryName = "Verified IP",
                            city = "",
                            region = "",
                            isp = "",
                            verifiedAtMs = System.currentTimeMillis(),
                            viaVpnInterface = viaVpnInterface
                        )
                    }
                }
            }
        }
        return null
    }

    fun selectBestServer(
        servers: List<VpnServer>,
        countryCode: String? = null,
        tierFilter: CountryTier = CountryTier.ALL,
        excludeIds: Set<String> = emptySet(),
        excludeIndia: Boolean = true
    ): VpnServer? {
        val cleanCountry = countryCode?.trim()?.uppercase(Locale.US)?.takeIf {
            it.isNotBlank() && it != "ALL" && !VpnCountryCatalog.isExcludedCountry(it, excludeIndia)
        }
        val filtered = servers
            .filter { it.isAvailable }
            .filter { !VpnCountryCatalog.isExcludedCountry(it.countryCode, excludeIndia) }
            .filter { cleanCountry == null || it.countryCode.equals(cleanCountry, ignoreCase = true) }
            .filter { tierFilter == CountryTier.ALL || it.tier == tierFilter }

        val pool = filtered.filter { it.id !in excludeIds }.ifEmpty { filtered }
        return pool.minWithOrNull(
            compareBy<VpnServer> { it.latencyMs ?: Long.MAX_VALUE }
                .thenByDescending { it.reliabilityScore }
                .thenBy { it.hostname }
        )
    }

    fun buildCountryOptions(
        servers: List<VpnServer>,
        tierFilter: CountryTier,
        excludeIndia: Boolean = true
    ): List<VpnCountryOption> {
        return servers
            .filter { !VpnCountryCatalog.isExcludedCountry(it.countryCode, excludeIndia) }
            .filter { tierFilter == CountryTier.ALL || it.tier == tierFilter }
            .groupBy { it.countryCode.uppercase(Locale.US) }
            .map { (code, list) ->
                val sample = list.first()
                VpnCountryOption(
                    countryCode = code,
                    countryName = VpnCountryCatalog.displayCountryName(code, sample.countryName),
                    flagEmoji = VpnCountryCatalog.flagEmoji(code),
                    tier = VpnCountryCatalog.tierForCountry(code),
                    serverCount = list.size,
                    availableCount = list.count { it.isAvailable },
                    bestLatencyMs = list.mapNotNull { it.latencyMs }.minOrNull()
                )
            }
            .sortedWith(
                compareByDescending<VpnCountryOption> { it.availableCount }
                    .thenBy { it.bestLatencyMs ?: Long.MAX_VALUE }
                    .thenBy { it.countryName }
            )
    }

    companion object {
        fun parseWireGuardConf(rawConf: String): ParsedWireGuardConfig? {
            if (rawConf.isBlank()) return null
            var address = "10.64.0.2/32"
            var dns = "1.1.1.1"
            var mtu = 1420
            var privKey = ""
            var pubKey = ""
            var endpointHost = ""
            var endpointPort = 51820

            rawConf.lineSequence().forEach { rawLine ->
                val line = rawLine.substringBefore("#").trim()
                if (line.isBlank() || line.startsWith("[")) return@forEach
                val eq = line.indexOf('=')
                if (eq <= 0) return@forEach
                val key = line.substring(0, eq).trim().lowercase(Locale.US)
                val value = line.substring(eq + 1).trim()
                when (key) {
                    "address" -> address = value.split(",").firstOrNull()?.trim().orEmpty().ifBlank { address }
                    "dns" -> dns = value
                    "mtu" -> mtu = value.toIntOrNull()?.coerceIn(1280, 1500) ?: mtu
                    "privatekey" -> privKey = value
                    "publickey" -> pubKey = value
                    "endpoint" -> {
                        val lastColon = value.lastIndexOf(':')
                        if (lastColon > 0) {
                            endpointHost = value.substring(0, lastColon).trim('[', ']', ' ')
                            endpointPort = value.substring(lastColon + 1).trim().toIntOrNull()?.coerceIn(1, 65535) ?: 51820
                        } else {
                            endpointHost = value
                        }
                    }
                }
            }
            if (endpointHost.isBlank()) return null
            return ParsedWireGuardConfig(
                addressCidr = address,
                dnsServers = dns,
                mtu = mtu,
                privateKey = privKey,
                peerPublicKey = pubKey,
                endpointHost = endpointHost,
                endpointPort = endpointPort
            )
        }

        internal fun parseGeoNodeRelaysJson(
            rawJson: String,
            providerLabel: String,
            excludeIndia: Boolean = true
        ): List<VpnServer> {
            val out = mutableListOf<VpnServer>()
            val arr = runCatching {
                val t = rawJson.trim()
                if (t.startsWith("[")) JSONArray(t) else JSONObject(t).optJSONArray("data") ?: JSONArray()
            }.getOrNull() ?: return emptyList()

            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val ip = item.optString("ip", "").trim()
                val port = item.optString("port", "").toIntOrNull() ?: item.optInt("port", 0)
                val cc = item.optString("country", "").trim().uppercase(Locale.US)
                if (ip.isBlank() || port !in 1..65535 || cc.length != 2) continue
                if (VpnCountryCatalog.isExcludedCountry(cc, excludeIndia)) continue

                val protosArr = item.optJSONArray("protocols")
                val protoList = buildList {
                    if (protosArr != null) {
                        for (j in 0 until protosArr.length()) {
                            add(protosArr.optString(j).lowercase(Locale.US))
                        }
                    }
                }
                val vpnProto = when {
                    "socks5" in protoList -> VpnProtocol.SOCKS5
                    "https" in protoList || "http" in protoList -> VpnProtocol.HTTPS_RELAY
                    else -> continue
                }
                val lat = item.optDouble("latency", -1.0).takeIf { it > 0 }?.toLong()
                val uptime = item.optDouble("upTime", 80.0).coerceIn(10.0, 100.0)
                val city = item.optString("city", "").trim()
                out.add(
                    VpnServer(
                        id = "geonode-$ip-$port",
                        hostname = "${cc.lowercase(Locale.US)}-$ip",
                        provider = providerLabel.ifBlank { "Turbo Foreign Relays" },
                        countryCode = cc,
                        countryName = VpnCountryCatalog.displayCountryName(cc),
                        city = city.ifBlank { "Public Relay" },
                        region = vpnProto.label,
                        ipv4 = ip,
                        port = port,
                        protocol = vpnProto,
                        tier = VpnCountryCatalog.tierForCountry(cc),
                        isAvailable = true,
                        latencyMs = lat,
                        reliabilityScore = uptime
                    )
                )
            }
            return out
        }

        internal fun parseProxyScrapeJson(
            rawJson: String,
            providerLabel: String,
            excludeIndia: Boolean = true
        ): List<VpnServer> {
            val out = mutableListOf<VpnServer>()
            val root = runCatching { JSONObject(rawJson.trim()) }.getOrNull() ?: return emptyList()
            val arr = root.optJSONArray("proxies") ?: return emptyList()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                if (!item.optBoolean("alive", true)) continue
                val ip = item.optString("ip", "").trim()
                val port = item.optInt("port", 0)
                val protoRaw = item.optString("protocol", "").lowercase(Locale.US)
                val vpnProto = when (protoRaw) {
                    "socks5" -> VpnProtocol.SOCKS5
                    "http", "https" -> VpnProtocol.HTTPS_RELAY
                    else -> continue
                }
                val ipData = item.optJSONObject("ip_data")
                val cc = (ipData?.optString("countryCode") ?: item.optString("country", ""))
                    .trim().uppercase(Locale.US)
                if (ip.isBlank() || port !in 1..65535 || cc.length != 2) continue
                if (VpnCountryCatalog.isExcludedCountry(cc, excludeIndia)) continue

                val countryName = ipData?.optString("country", "").orEmpty()
                    .ifBlank { VpnCountryCatalog.displayCountryName(cc) }
                val city = ipData?.optString("city", "").orEmpty()
                val region = ipData?.optString("regionName", "").orEmpty()
                val timeoutMs = item.optDouble("timeout", -1.0).takeIf { it > 0 }?.toLong()

                out.add(
                    VpnServer(
                        id = "ps-$ip-$port",
                        hostname = "${cc.lowercase(Locale.US)}-$ip",
                        provider = providerLabel.ifBlank { "Turbo Foreign Relays" },
                        countryCode = cc,
                        countryName = countryName,
                        city = city.ifBlank { "Public Relay" },
                        region = region.ifBlank { vpnProto.label },
                        ipv4 = ip,
                        port = port,
                        protocol = vpnProto,
                        tier = VpnCountryCatalog.tierForCountry(cc),
                        isAvailable = true,
                        latencyMs = timeoutMs,
                        reliabilityScore = 88.0
                    )
                )
            }
            return out
        }

        internal fun parseMullvadRelaysJson(
            rawJson: String,
            providerLabel: String,
            excludeIndia: Boolean = true
        ): List<VpnServer> {
            val trimmed = rawJson.trim()
            val out = mutableListOf<VpnServer>()

            // Mullvad v1 /www/relays/all/ returns a JSONArray of relay objects
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val active = obj.optBoolean("active", true)
                    val type = obj.optString("type", "wireguard").lowercase(Locale.US)
                    if (type != "wireguard" && type.isNotBlank()) continue
                    val hostname = obj.optString("hostname", "").trim()
                    val ipv4 = obj.optString("ipv4_addr_in", "").trim()
                    val cc = obj.optString("country_code", "").uppercase(Locale.US).trim()
                    if (hostname.isBlank() || ipv4.isBlank() || cc.length != 2) continue
                    if (VpnCountryCatalog.isExcludedCountry(cc, excludeIndia)) continue

                    val countryName = obj.optString("country_name", VpnCountryCatalog.displayCountryName(cc))
                    val cityName = obj.optString("city_name", "")
                    val port = obj.optInt("port", 51820).takeIf { it in 1..65535 } ?: 51820
                    val pubkey = obj.optString("pubkey", "")

                    out.add(
                        VpnServer(
                            id = "mullvad-$hostname",
                            hostname = hostname,
                            provider = providerLabel,
                            countryCode = cc,
                            countryName = countryName,
                            city = cityName,
                            region = obj.optString("provider", providerLabel),
                            ipv4 = ipv4,
                            port = port,
                            protocol = VpnProtocol.WIREGUARD,
                            tier = VpnCountryCatalog.tierForCountry(cc),
                            isAvailable = active,
                            latencyMs = null,
                            reliabilityScore = if (active) 98.0 else 20.0,
                            publicKey = pubkey
                        )
                    )
                }
                return out.take(160)
            }

            // Alternative Mullvad object layout { countries: [...], wireguard: { relays: [...] } }
            val root = JSONObject(trimmed)
            val relays = root.optJSONObject("wireguard")?.optJSONArray("relays") ?: JSONArray()
            for (i in 0 until relays.length()) {
                val obj = relays.optJSONObject(i) ?: continue
                val hostname = obj.optString("hostname", "").trim()
                val ipv4 = obj.optString("ipv4_addr_in", "").trim()
                val location = obj.optString("location", "")
                val cc = location.substringBefore("-").uppercase(Locale.US).takeIf { it.length == 2 } ?: continue
                if (hostname.isBlank() || ipv4.isBlank()) continue
                if (VpnCountryCatalog.isExcludedCountry(cc, excludeIndia)) continue
                out.add(
                    VpnServer(
                        id = "mullvad-$hostname",
                        hostname = hostname,
                        provider = providerLabel,
                        countryCode = cc,
                        countryName = VpnCountryCatalog.displayCountryName(cc),
                        city = location.substringAfter("-", ""),
                        region = providerLabel,
                        ipv4 = ipv4,
                        port = 51820,
                        protocol = VpnProtocol.WIREGUARD,
                        tier = VpnCountryCatalog.tierForCountry(cc),
                        isAvailable = obj.optBoolean("active", true),
                        latencyMs = null,
                        reliabilityScore = 95.0,
                        publicKey = obj.optString("public_key", "")
                    )
                )
            }
            return out.take(160)
        }

        internal fun parseCustomProviderJson(
            rawJson: String,
            profile: VpnProfile,
            excludeIndia: Boolean = true
        ): List<VpnServer> {
            val trimmed = rawJson.trim()
            val arr = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    obj.optJSONArray("servers") ?: obj.optJSONArray("relays") ?: obj.optJSONArray("data") ?: JSONArray()
                }
                else -> return emptyList()
            }
            val out = mutableListOf<VpnServer>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val host = item.optString("hostname", item.optString("name", "")).trim()
                val ipv4 = item.optString("ipv4", item.optString("ip", host)).trim()
                val cc = item.optString("country_code", item.optString("country", "")).uppercase(Locale.US).take(2)
                if (ipv4.isBlank() || cc.length != 2) continue
                if (VpnCountryCatalog.isExcludedCountry(cc, excludeIndia)) continue
                val port = item.optInt("port", profile.endpointPort).coerceIn(1, 65535)
                val lat = if (item.has("latency_ms") && !item.isNull("latency_ms")) item.optLong("latency_ms") else null
                out.add(
                    VpnServer(
                        id = item.optString("id").ifBlank { "${profile.id}-$ipv4-$port" },
                        hostname = host.ifBlank { "$cc-$ipv4" },
                        provider = profile.providerName.ifBlank { "Custom Provider" },
                        countryCode = cc,
                        countryName = item.optString("country_name", VpnCountryCatalog.displayCountryName(cc)),
                        city = item.optString("city", ""),
                        region = item.optString("region", ""),
                        ipv4 = ipv4,
                        port = port,
                        protocol = profile.protocol,
                        tier = VpnCountryCatalog.tierForCountry(cc),
                        isAvailable = item.optBoolean("available", item.optBoolean("active", true)),
                        latencyMs = lat,
                        reliabilityScore = item.optDouble("reliability", 95.0),
                        publicKey = item.optString("public_key", "")
                    )
                )
            }
            return out
        }
    }
}

private fun VpnProfileEntity.toDomain(): VpnProfile = VpnProfile(
    id = id,
    name = name,
    providerType = runCatching { VpnProviderType.valueOf(providerType) }.getOrDefault(VpnProviderType.MULLVAD_API),
    providerName = providerName,
    protocol = runCatching { VpnProtocol.valueOf(protocol) }.getOrDefault(VpnProtocol.WIREGUARD),
    preferredCountryCode = preferredCountryCode,
    preferredTier = runCatching { CountryTier.valueOf(preferredTier) }.getOrDefault(CountryTier.ALL),
    selectedServerId = selectedServerId,
    autoSelectBestServer = autoSelectBestServer,
    apiBaseUrl = apiBaseUrl,
    endpointHost = endpointHost,
    endpointPort = endpointPort,
    tunnelAddressCidr = tunnelAddressCidr,
    dnsServers = dnsServers,
    mtu = mtu,
    hasEncryptedCredentials = encryptedCredentialsBlob.isNotBlank(),
    updatedAtMs = updatedAtMs
)

private fun VpnProfile.toEntity(encryptedBlob: String): VpnProfileEntity = VpnProfileEntity(
    id = id,
    name = name,
    providerType = providerType.name,
    providerName = providerName,
    protocol = protocol.name,
    preferredCountryCode = preferredCountryCode,
    preferredTier = preferredTier.name,
    selectedServerId = selectedServerId,
    autoSelectBestServer = autoSelectBestServer,
    apiBaseUrl = apiBaseUrl,
    endpointHost = endpointHost,
    endpointPort = endpointPort,
    tunnelAddressCidr = tunnelAddressCidr,
    dnsServers = dnsServers,
    mtu = mtu,
    encryptedCredentialsBlob = encryptedBlob,
    updatedAtMs = updatedAtMs
)

private fun VpnServerEntity.toDomain(): VpnServer = VpnServer(
    id = id,
    hostname = hostname,
    provider = provider,
    countryCode = countryCode,
    countryName = countryName,
    city = city,
    region = region,
    ipv4 = ipv4,
    port = port,
    protocol = runCatching { VpnProtocol.valueOf(protocol) }.getOrDefault(VpnProtocol.WIREGUARD),
    tier = runCatching { CountryTier.valueOf(tier) }.getOrDefault(CountryTier.TIER_2),
    isAvailable = isAvailable,
    latencyMs = latencyMs,
    reliabilityScore = reliabilityScore,
    publicKey = publicKey,
    lastCheckedAtMs = lastCheckedAtMs
)

private fun VpnServer.toEntity(): VpnServerEntity = VpnServerEntity(
    id = id,
    hostname = hostname,
    provider = provider,
    countryCode = countryCode,
    countryName = countryName,
    city = city,
    region = region,
    ipv4 = ipv4,
    port = port,
    protocol = protocol.name,
    tier = tier.name,
    isAvailable = isAvailable,
    latencyMs = latencyMs,
    reliabilityScore = reliabilityScore,
    publicKey = publicKey,
    lastCheckedAtMs = lastCheckedAtMs
)
