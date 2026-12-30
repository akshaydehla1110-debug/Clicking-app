package com.example.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.EngineRunState
import com.example.model.QaUiState
import com.example.model.SessionState
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassPillBadge
import com.example.ui.components.SectionHeader
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanOnContainer
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseContainer
import com.example.ui.theme.RoseError
import com.example.ui.theme.RoseOnContainer
import com.example.ui.theme.VioletInfo
import com.example.vpn.AutomationVpnPolicy
import com.example.vpn.CountryTier
import com.example.vpn.VpnConnectionStatus
import com.example.vpn.VpnCountryCatalog
import com.example.vpn.VpnProfile
import com.example.vpn.VpnProtocol
import com.example.vpn.VpnProviderType
import com.example.vpn.VpnStopBehavior
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun VpnManagerScreen(
    state: QaUiState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
    onVerifyIp: () -> Unit,
    onDiscoverServers: () -> Unit,
    onProbeLatencies: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onSelectTierFilter: (CountryTier) -> Unit,
    onSelectCountry: (String?) -> Unit,
    onSelectServer: (String) -> Unit,
    onAutoBestServer: () -> Unit,
    onSaveProfile: (VpnProfile, String?) -> Unit,
    onImportWireGuard: (name: String, countryCode: String?, rawConf: String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onUpdatePolicy: ((AutomationVpnPolicy) -> AutomationVpnPolicy) -> Unit,
    onClearHistory: () -> Unit,
    onQuickConnectCountry: (String?) -> Unit = {},
    onToggleAutoMatchProxyToVpn: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val vpn = state.vpnState
    val bridge = state.vpnBridgeStatus
    val activeProfile = vpn.activeProfile
    val isAutomationRunning = state.sessionState == SessionState.RUNNING ||
        state.automationEngineStatus.runState == EngineRunState.RUNNING ||
        state.multiTabQueueStatus.isRunning ||
        state.agentStatus.state == "RUNNING"

    var showProfileEditor by rememberSaveable { mutableStateOf(false) }
    var showWgImport by rememberSaveable { mutableStateOf(false) }

    var customName by rememberSaveable { mutableStateOf("Custom VPN API") }
    var customProviderName by rememberSaveable { mutableStateOf("Custom Provider") }
    var customApiUrl by rememberSaveable { mutableStateOf("") }
    var customToken by remember { mutableStateOf("") }
    var customProtocol by rememberSaveable { mutableStateOf(VpnProtocol.WIREGUARD) }

    var wgName by rememberSaveable { mutableStateOf("WireGuard QA Profile") }
    var wgCountry by rememberSaveable { mutableStateOf("US") }
    var wgConfText by remember { mutableStateOf("") }

    val statusAccent = when (vpn.connectionStatus) {
        VpnConnectionStatus.CONNECTED -> EmeraldSuccess
        VpnConnectionStatus.CONNECTING, VpnConnectionStatus.RECONNECTING -> CyanPrimary
        VpnConnectionStatus.PAUSED_WAITING_NETWORK -> AmberWarning
        VpnConnectionStatus.ERROR -> RoseError
        VpnConnectionStatus.DISCONNECTING, VpnConnectionStatus.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val pulseTransition = rememberInfiniteTransition(label = "turbo_orb_pulse")
    val orbPulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (vpn.connectionStatus == VpnConnectionStatus.CONNECTING || vpn.isConnected) 1.07f else 1.01f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_scale"
    )

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Turbo Non-India VPN Hero Quick-Connect Card
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = statusAccent
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(statusAccent.copy(alpha = 0.20f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = vpn.activeCountryFlag,
                                        fontSize = 22.sp
                                    )
                                }
                                Column {
                                    Text(
                                        text = "Turbo VPN Manager",
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (vpn.isConnected) vpn.activeCountryLabel else "Foreign Routing · India Excluded",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            GlassPillBadge(
                                text = vpn.connectionStatus.label.uppercase(Locale.US),
                                accentColor = statusAccent,
                                leadingDot = true
                            )
                        }

                        // Central Turbo Quick-Connect Orb
                        val isBusy = vpn.connectionStatus == VpnConnectionStatus.CONNECTING ||
                            vpn.connectionStatus == VpnConnectionStatus.RECONNECTING
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(134.dp)
                                    .scale(orbPulseScale)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.radialGradient(
                                            colors = listOf(
                                                statusAccent.copy(alpha = 0.36f),
                                                statusAccent.copy(alpha = 0.06f)
                                            )
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    onClick = {
                                        if (vpn.isConnected) onDisconnect()
                                        else if (!isBusy) onConnect()
                                    },
                                    enabled = !isBusy,
                                    shape = CircleShape,
                                    color = if (vpn.isConnected) EmeraldContainer else Color(0xCC0D182D),
                                    border = BorderStroke(2.dp, statusAccent),
                                    modifier = Modifier
                                        .size(110.dp)
                                        .testTag("vpn_turbo_orb_button")
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxSize(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        if (isBusy) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(30.dp),
                                                strokeWidth = 3.dp,
                                                color = CyanPrimary
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.PowerSettingsNew,
                                                contentDescription = if (vpn.isConnected) "Disconnect VPN" else "Tap to connect VPN",
                                                tint = if (vpn.isConnected) EmeraldSuccess else CyanPrimary,
                                                modifier = Modifier.size(34.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = when {
                                                isBusy -> "ROUTING"
                                                vpn.isConnected -> "CONNECTED"
                                                else -> "CONNECT"
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = if (vpn.isConnected) EmeraldSuccess else MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "${vpn.activeCountryFlag} ${vpn.selectedCountryCode ?: "AUTO"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        // Instant 1-Tap Priority Regions right below Turbo Orb (USA / UK / Canada / Auto)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                null to "⚡ Fastest Auto",
                                "US" to "🇺🇸 USA",
                                "GB" to "🇬🇧 UK",
                                "CA" to "🇨🇦 Canada",
                                "DE" to "🇩🇪 Germany",
                                "SG" to "🇸🇬 Singapore",
                                "NL" to "🇳🇱 Netherlands",
                                "JP" to "🇯🇵 Japan"
                            ).forEach { (cc, label) ->
                                val selected = if (cc == null) vpn.selectedCountryCode == null else vpn.selectedCountryCode.equals(cc, ignoreCase = true)
                                Surface(
                                    onClick = { onQuickConnectCountry(cc) },
                                    enabled = !isBusy,
                                    shape = RoundedCornerShape(14.dp),
                                    color = when {
                                        selected && vpn.isConnected -> EmeraldContainer
                                        selected -> CyanContainer
                                        else -> Color(0x660D1628)
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        when {
                                            selected && vpn.isConnected -> EmeraldSuccess
                                            selected -> CyanPrimary
                                            else -> Color(0x28FFFFFF)
                                        }
                                    ),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("vpn_hero_quick_${cc ?: "auto"}")
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = when {
                                                selected && vpn.isConnected -> EmeraldOnContainer
                                                selected -> CyanOnContainer
                                                else -> MaterialTheme.colorScheme.onSurface
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        // Simultaneous Automation + Non-India + Tab status row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GlassPillBadge(
                                text = if (vpn.policy.excludeIndia) "IN EXCLUDED (FOREIGN ONLY)" else "ALL REGIONS",
                                accentColor = if (vpn.policy.excludeIndia) EmeraldSuccess else AmberWarning
                            )
                            GlassPillBadge(
                                text = if (isAutomationRunning) {
                                    "QA: ${bridge.activeWorkflow ?: state.sessionState.label}"
                                } else if (bridge.pausedForVpnDrop) {
                                    "QA PAUSED (NO VPN)"
                                } else {
                                    "QA: ${state.sessionState.label}"
                                },
                                accentColor = if (isAutomationRunning) EmeraldSuccess else CyanPrimary
                            )
                            GlassPillBadge(
                                text = "Tabs: ${vpn.tabBindings.size.coerceAtLeast(state.openTabs.size)}",
                                accentColor = VioletInfo
                            )
                            GlassPillBadge(
                                text = if (vpn.isVpnPermissionGranted) "OS Consent OK" else "Consent Needed",
                                accentColor = if (vpn.isVpnPermissionGranted) EmeraldSuccess else AmberWarning
                            )
                            val proxyLabel = state.selectedProxy?.let {
                                "${it.country.ifBlank { "??" }} ${it.host}:${it.port}"
                            } ?: if (state.autoMatchProxyToVpnCountry) "Proxy Auto-Match" else "No Proxy"
                            GlassPillBadge(
                                text = proxyLabel,
                                accentColor = if (state.selectedProxy != null) EmeraldSuccess else CyanPrimary
                            )
                        }

                        // Live Network Telemetry Grid
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0x66060C1A),
                            border = BorderStroke(1.dp, Color(0x28FFFFFF)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    VpnMetricCell(
                                        label = "PUBLIC IP",
                                        value = vpn.publicIpInfo?.ipAddress ?: "Unverified",
                                        modifier = Modifier.weight(1f)
                                    )
                                    VpnMetricCell(
                                        label = "PROTOCOL",
                                        value = activeProfile?.protocol?.label ?: "WireGuard",
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    VpnMetricCell(
                                        label = "SERVER",
                                        value = vpn.selectedServer?.hostname ?: activeProfile?.endpointHost?.ifBlank { "None" } ?: "None",
                                        modifier = Modifier.weight(1f)
                                    )
                                    VpnMetricCell(
                                        label = "PROVIDER",
                                        value = vpn.selectedServer?.provider ?: activeProfile?.providerName ?: "—",
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    VpnMetricCell(
                                        label = "CITY / REGION",
                                        value = vpn.publicIpInfo?.let {
                                            listOf(it.city, it.region).filter { p -> p.isNotBlank() }.joinToString(", ").ifBlank { it.countryName }
                                        } ?: vpn.selectedServer?.let { "${it.city}, ${it.region}" } ?: "—",
                                        modifier = Modifier.weight(1f)
                                    )
                                    VpnMetricCell(
                                        label = "DURATION",
                                        value = formatDurationHms(vpn.connectionDurationSeconds),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    VpnMetricCell(
                                        label = "TRAFFIC ↓ / ↑",
                                        value = "${formatBytesShort(vpn.rxBytes)} / ${formatBytesShort(vpn.txBytes)}",
                                        modifier = Modifier.weight(1f)
                                    )
                                    VpnMetricCell(
                                        label = "LATENCY / STAB",
                                        value = "${vpn.latencyMs?.let { "${it}ms" } ?: "—"} · ${String.format(Locale.US, "%.0f%%", vpn.stabilityPct)}",
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    VpnMetricCell(
                                        label = "LAST CONNECT",
                                        value = formatTimeOrDash(vpn.lastConnectionTimeMs),
                                        modifier = Modifier.weight(1f)
                                    )
                                    VpnMetricCell(
                                        label = "LAST RECONNECT",
                                        value = formatTimeOrDash(vpn.lastReconnectionTimeMs),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        vpn.statusMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = CyanPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        vpn.lastError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.labelSmall,
                                color = RoseError,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Action Buttons: Connect / Disconnect / Reconnect / Verify IP
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!vpn.isConnected) {
                                Button(
                                    onClick = onConnect,
                                    enabled = vpn.connectionStatus != VpnConnectionStatus.CONNECTING,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("vpn_connect_button"),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Icon(Icons.Rounded.VpnLock, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (vpn.connectionStatus == VpnConnectionStatus.CONNECTING) "Connecting..." else "Connect VPN")
                                }
                            } else {
                                Button(
                                    onClick = onDisconnect,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = RoseContainer,
                                        contentColor = RoseOnContainer
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("vpn_disconnect_button"),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Disconnect")
                                }
                            }

                            FilledTonalButton(
                                onClick = onReconnect,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("vpn_reconnect_button"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Reconnect VPN", modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Reconnect")
                            }
                        }

                        OutlinedButton(
                            onClick = onVerifyIp,
                            enabled = !vpn.isVerifyingIp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("vpn_verify_ip_button"),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            if (vpn.isVerifyingIp) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Verify Real Public IP & Country")
                        }
                    }
                }
            }

            // 2. Security & Compliance Disclosure Banner
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = AmberWarning
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Rounded.Security,
                            contentDescription = null,
                            tint = AmberWarning,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Security & QA Compliance Notice",
                                style = MaterialTheme.typography.titleSmall,
                                color = AmberWarning,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Credentials are encrypted via Android Keystore AES-256-GCM and redacted from logs. VPN tunnels do not guarantee full anonymity or untraceability, must never bypass website anti-fraud systems, and must not be used for artificial ad impressions or clicks. Android OS supports one active VpnService tunnel per device; multi-tab country diversity pairs tabs with your verified proxies.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // 3. Country & Real Server Selection Card
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = CyanPrimary
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SectionHeader(
                            title = "Country & Real Server Selection",
                            subtitle = "${vpn.countries.size} countries · ${vpn.servers.size} real provider servers",
                            trailing = {
                                FilledTonalButton(
                                    onClick = onAutoBestServer,
                                    enabled = vpn.servers.isNotEmpty(),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("vpn_auto_best_button")
                                ) {
                                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Best")
                                }
                            }
                        )

                        // Discover & Probe Buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onDiscoverServers,
                                enabled = !vpn.isDiscoveringServers,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("vpn_discover_servers_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                if (vpn.isDiscoveringServers) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                } else {
                                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Sync Real Servers")
                            }
                            OutlinedButton(
                                onClick = onProbeLatencies,
                                enabled = !vpn.isDiscoveringServers && vpn.servers.isNotEmpty(),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("vpn_probe_latency_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Probe")
                            }
                        }

                        // Turbo 1-Tap Non-India Country Quick-Connect Strip
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "1-Tap Country Connect (India Excluded)",
                                style = MaterialTheme.typography.labelMedium,
                                color = CyanPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                            val quickCountryCodes = remember(vpn.countries, vpn.policy.excludeIndia) {
                                (VpnCountryCatalog.TURBO_QUICK_COUNTRIES + vpn.countries.map { it.countryCode })
                                    .distinct()
                                    .filter { !VpnCountryCatalog.isExcludedCountry(it, vpn.policy.excludeIndia) }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    onClick = { onQuickConnectCountry(null) },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (vpn.selectedCountryCode == null && vpn.isConnected) EmeraldContainer else Color(0x660D1628),
                                    border = BorderStroke(1.dp, CyanPrimary),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("vpn_quick_auto")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text("⚡", fontSize = 15.sp)
                                        Text(
                                            text = "Fastest Auto",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = CyanPrimary
                                        )
                                    }
                                }
                                quickCountryCodes.forEach { cc ->
                                    val opt = vpn.countries.firstOrNull { it.countryCode.equals(cc, ignoreCase = true) }
                                    val isCurrent = vpn.selectedCountryCode.equals(cc, ignoreCase = true)
                                    Surface(
                                        onClick = { onQuickConnectCountry(cc) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = when {
                                            isCurrent && vpn.isConnected -> EmeraldContainer
                                            isCurrent -> CyanContainer
                                            else -> Color(0x660D1628)
                                        },
                                        border = BorderStroke(
                                            1.dp,
                                            when {
                                                isCurrent && vpn.isConnected -> EmeraldSuccess
                                                isCurrent -> CyanPrimary
                                                else -> Color(0x28FFFFFF)
                                            }
                                        ),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("vpn_quick_country_$cc")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(VpnCountryCatalog.flagEmoji(cc), fontSize = 16.sp)
                                            Text(
                                                text = if (opt != null) "$cc (${opt.availableCount})" else cc,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isCurrent) CyanOnContainer else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Tier 1 / Tier 2 QA Coverage Filter Chips
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CountryTier.entries.forEach { tier ->
                                FilterChip(
                                    selected = vpn.selectedTierFilter == tier,
                                    onClick = { onSelectTierFilter(tier) },
                                    label = { Text(tier.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = CyanContainer,
                                        selectedLabelColor = CyanOnContainer
                                    ),
                                    modifier = Modifier.height(48.dp)
                                )
                            }
                        }

                        // Countries horizontal strip with Flags
                        if (vpn.countries.isEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color(0x55060C1A),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Tap any country above or 'Sync Real Servers' to discover live non-India relays (India excluded automatically).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = vpn.selectedCountryCode == null,
                                    onClick = { onSelectCountry(null) },
                                    label = { Text("🌐 All (${vpn.servers.size})") },
                                    modifier = Modifier.height(48.dp)
                                )
                                vpn.countries.forEach { country ->
                                    val selected = vpn.selectedCountryCode.equals(country.countryCode, ignoreCase = true)
                                    Surface(
                                        onClick = { onSelectCountry(country.countryCode) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (selected) CyanContainer else Color(0x660D1628),
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) CyanPrimary else Color(0x28FFFFFF)
                                        ),
                                        modifier = Modifier.height(48.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(country.flagEmoji, fontSize = 16.sp)
                                            Text(
                                                text = "${country.countryCode} (${country.availableCount})",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (selected) CyanOnContainer else MaterialTheme.colorScheme.onSurface,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                            )
                                            country.bestLatencyMs?.let { ms ->
                                                Text(
                                                    text = "${ms}ms",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                                    color = EmeraldSuccess
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Filtered Server List
                        val visibleServers = remember(vpn.servers, vpn.selectedCountryCode, vpn.selectedTierFilter) {
                            vpn.servers
                                .filter { vpn.selectedTierFilter == CountryTier.ALL || it.tier == vpn.selectedTierFilter }
                                .filter {
                                    vpn.selectedCountryCode == null ||
                                        it.countryCode.equals(vpn.selectedCountryCode, ignoreCase = true)
                                }
                                .sortedWith(
                                    compareBy<com.example.vpn.VpnServer> { it.latencyMs ?: Long.MAX_VALUE }
                                        .thenByDescending { it.reliabilityScore }
                                        .thenBy { it.hostname }
                                )
                                .take(12)
                        }

                        if (visibleServers.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                visibleServers.forEach { srv ->
                                    val isSelected = srv.id == vpn.selectedServerId
                                    Surface(
                                        onClick = { onSelectServer(srv.id) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (isSelected) CyanContainer.copy(alpha = 0.65f) else Color(0x55081020),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isSelected) CyanPrimary else Color(0x22FFFFFF)
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text(srv.flagEmoji, fontSize = 18.sp)
                                                Column {
                                                    Text(
                                                        text = "${srv.hostname} · ${srv.countryName}",
                                                        style = MaterialTheme.typography.labelLarge,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = "${srv.city.ifBlank { srv.region }} · ${srv.protocol.label} · ${srv.tier.label}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    text = srv.latencyMs?.let { "${it}ms" } ?: if (srv.isAvailable) "Ready" else "Down",
                                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                                    color = if (srv.isAvailable) EmeraldSuccess else RoseError,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text(
                                                    text = "${String.format(Locale.US, "%.0f%%", srv.reliabilityScore)} stab",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. VPN Profiles & Encrypted Credential Import
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = VioletInfo
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader(
                            title = "VPN Profiles & Providers",
                            subtitle = "Encrypted at rest with Android Keystore AES-256-GCM",
                            trailing = {
                                Icon(Icons.Rounded.Lock, contentDescription = null, tint = EmeraldSuccess, modifier = Modifier.size(18.dp))
                            }
                        )

                        vpn.profiles.forEach { prof ->
                            val selected = prof.id == vpn.activeProfileId
                            Surface(
                                onClick = { onSelectProfile(prof.id) },
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) VioletInfo.copy(alpha = 0.22f) else Color(0x55081020),
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) VioletInfo else Color(0x22FFFFFF)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.VpnKey,
                                            contentDescription = null,
                                            tint = if (selected) EmeraldSuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column {
                                            Text(prof.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                text = "${prof.providerType.label} · ${prof.protocol.label}${if (prof.hasEncryptedCredentials) " · Key Encrypted" else ""}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (!prof.id.startsWith("vpn-profile-")) {
                                        IconButton(onClick = { onDeleteProfile(prof.id) }) {
                                            Icon(
                                                Icons.Rounded.DeleteOutline,
                                                contentDescription = "Delete profile ${prof.name}",
                                                tint = RoseError
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    showWgImport = !showWgImport
                                    if (showWgImport) showProfileEditor = false
                                },
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Text(if (showWgImport) "Hide WG Import" else "Import WireGuard")
                            }
                            OutlinedButton(
                                onClick = {
                                    showProfileEditor = !showProfileEditor
                                    if (showProfileEditor) showWgImport = false
                                },
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Text(if (showProfileEditor) "Hide Custom API" else "Custom API")
                            }
                        }

                        if (showWgImport) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = wgName,
                                    onValueChange = { wgName = it },
                                    label = { Text("Profile Name") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = wgCountry,
                                    onValueChange = { wgCountry = it.take(2).uppercase(Locale.US) },
                                    label = { Text("Country Code (e.g. US, GB, DE)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = wgConfText,
                                    onValueChange = { wgConfText = it },
                                    label = { Text("Paste WireGuard .conf ([Interface] & [Peer])") },
                                    minLines = 4,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    onClick = {
                                        onImportWireGuard(wgName, wgCountry, wgConfText)
                                        wgConfText = ""
                                        showWgImport = false
                                    },
                                    enabled = wgConfText.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth().height(48.dp)
                                ) {
                                    Text("Encrypt & Import WireGuard Profile")
                                }
                            }
                        }

                        if (showProfileEditor) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = customName,
                                    onValueChange = { customName = it },
                                    label = { Text("Profile Name") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = customProviderName,
                                    onValueChange = { customProviderName = it },
                                    label = { Text("Provider Display Name") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = customApiUrl,
                                    onValueChange = { customApiUrl = it },
                                    label = { Text("Provider HTTPS Servers JSON URL") },
                                    placeholder = { Text("https://vpn.example.com/api/servers") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = customToken,
                                    onValueChange = { customToken = it },
                                    label = { Text("Bearer API Token (Encrypted at Rest)") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(VpnProtocol.WIREGUARD, VpnProtocol.OPENVPN, VpnProtocol.IKEV2).forEach { proto ->
                                        FilterChip(
                                            selected = customProtocol == proto,
                                            onClick = { customProtocol = proto },
                                            label = { Text(proto.label) },
                                            modifier = Modifier.height(48.dp)
                                        )
                                    }
                                }
                                Button(
                                    onClick = {
                                        onSaveProfile(
                                            VpnProfile(
                                                name = customName.ifBlank { "Custom VPN API" },
                                                providerType = VpnProviderType.CUSTOM_API,
                                                providerName = customProviderName.ifBlank { "Custom Provider" },
                                                protocol = customProtocol,
                                                apiBaseUrl = customApiUrl.trim()
                                            ),
                                            customToken
                                        )
                                        customToken = ""
                                        showProfileEditor = false
                                    },
                                    enabled = customApiUrl.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth().height(48.dp)
                                ) {
                                    Text("Save Encrypted Provider Profile")
                                }
                            }
                        }
                    }
                }
            }

            // 5. Automation Engine VPN Integration Policy
            item {
                val policy = vpn.policy
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = EmeraldSuccess
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader(
                            title = "Automation Engine VPN Policy",
                            subtitle = "Controls Start, Pause, Reconnect, Stop & Per-Tab Coordination"
                        )

                        PolicyToggleRow(
                            title = "Require VPN before Start Automation",
                            subtitle = "Checks permission, connects & verifies tunnel before browser opens",
                            checked = policy.requireVpnBeforeStart,
                            onCheckedChange = { v -> onUpdatePolicy { it.copy(requireVpnBeforeStart = v) } },
                            testTag = "vpn_policy_require_start"
                        )
                        PolicyToggleRow(
                            title = "Verify Public IP & Country on Connect",
                            subtitle = "Confirms exit IP and country before QA network steps run",
                            checked = policy.verifyPublicIpAfterConnect,
                            onCheckedChange = { v -> onUpdatePolicy { it.copy(verifyPublicIpAfterConnect = v) } },
                            testTag = "vpn_policy_verify_ip"
                        )
                        PolicyToggleRow(
                            title = "Pause Automation on VPN Drop",
                            subtitle = "Safely pauses network QA actions if tunnel drops",
                            checked = policy.pauseNetworkActionsOnDrop,
                            onCheckedChange = { v -> onUpdatePolicy { it.copy(pauseNetworkActionsOnDrop = v) } },
                            testTag = "vpn_policy_pause_drop"
                        )
                        PolicyToggleRow(
                            title = "Auto-Reconnect & Resume on Drop",
                            subtitle = "Bounded reconnect retries before resuming automation",
                            checked = policy.autoReconnectOnDrop,
                            onCheckedChange = { v -> onUpdatePolicy { it.copy(autoReconnectOnDrop = v) } },
                            testTag = "vpn_policy_auto_reconnect"
                        )
                        PolicyToggleRow(
                            title = "Coordinate Country & Proxy Per Tab",
                            subtitle = "Pairs each tab with country-matched proxies or sequential switch",
                            checked = policy.bindCountryPerTab,
                            onCheckedChange = { v -> onUpdatePolicy { it.copy(bindCountryPerTab = v) } },
                            testTag = "vpn_policy_per_tab_country"
                        )
                        PolicyToggleRow(
                            title = "Strict Non-India Mode (Exclude IN)",
                            subtitle = "Blocks India servers & verifies non-India exit IP on every connect",
                            checked = policy.excludeIndia,
                            onCheckedChange = { v -> onUpdatePolicy { it.copy(excludeIndia = v) } },
                            testTag = "vpn_policy_exclude_india"
                        )
                        PolicyToggleRow(
                            title = "Auto-Match Proxy to Selected VPN Country",
                            subtitle = "Automatically selects & probes a proxy from the same country (${vpn.activeCountryFlag} ${vpn.selectedCountryCode ?: "AUTO"})",
                            checked = state.autoMatchProxyToVpnCountry,
                            onCheckedChange = onToggleAutoMatchProxyToVpn,
                            testTag = "vpn_policy_auto_match_proxy"
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Max Reconnect Attempts", style = MaterialTheme.typography.bodyMedium)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { onUpdatePolicy { it.copy(maxReconnectAttempts = (it.maxReconnectAttempts - 1).coerceIn(1, 10)) } }
                                ) {
                                    Icon(Icons.Rounded.Remove, contentDescription = "Decrease reconnect retries")
                                }
                                Text(
                                    text = policy.maxReconnectAttempts.toString(),
                                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                    modifier = Modifier.padding(horizontal = 6.dp)
                                )
                                IconButton(
                                    onClick = { onUpdatePolicy { it.copy(maxReconnectAttempts = (it.maxReconnectAttempts + 1).coerceIn(1, 10)) } }
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = "Increase reconnect retries")
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            VpnStopBehavior.entries.forEach { behavior ->
                                FilterChip(
                                    selected = policy.stopBehavior == behavior,
                                    onClick = { onUpdatePolicy { it.copy(stopBehavior = behavior) } },
                                    label = { Text("On Stop: ${behavior.label}") },
                                    modifier = Modifier.height(48.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 6. Active Tab VPN & Proxy Bindings
            if (vpn.tabBindings.isNotEmpty()) {
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        tintColor = CyanPrimary
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SectionHeader(
                                title = "Per-Tab VPN & Proxy Bindings",
                                subtitle = "${vpn.tabBindings.size} active coordinated tab(s)"
                            )
                            vpn.tabBindings.forEach { binding ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0x55081020),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text(binding.flagEmoji, fontSize = 18.sp)
                                            Column {
                                                Text(
                                                    text = "Tab #${binding.tabId} · ${binding.countryName} (${binding.countryCode})",
                                                    style = MaterialTheme.typography.labelLarge
                                                )
                                                Text(
                                                    text = "VPN: ${binding.serverHostname} · Proxy: ${binding.proxyEndpoint ?: "Direct"}",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Text(
                                            text = binding.tunnelStatus,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = CyanPrimary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 7. Connection & Disconnection History
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = VioletInfo
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SectionHeader(
                            title = "VPN Connection History",
                            subtitle = "${vpn.history.size} recorded event(s)",
                            trailing = {
                                if (vpn.history.isNotEmpty()) {
                                    IconButton(onClick = onClearHistory) {
                                        Icon(
                                            Icons.Rounded.DeleteSweep,
                                            contentDescription = "Clear VPN history",
                                            tint = RoseError
                                        )
                                    }
                                }
                            }
                        )
                        if (vpn.history.isEmpty()) {
                            Text(
                                text = "No VPN connection events yet. Connect or sync real servers to record history.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            vpn.history.take(15).forEach { ev ->
                                val evColor = when (ev.status.uppercase(Locale.US)) {
                                    "CONNECTED", "VERIFIED", "OK", "VPN_ACTIVE" -> EmeraldSuccess
                                    "FAILED", "LOST", "DENIED" -> RoseError
                                    "PAUSED_NO_VPN", "PERMISSION_REQUIRED" -> AmberWarning
                                    else -> CyanPrimary
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color(0x55060C1A),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "${VpnCountryCatalog.flagEmoji(ev.countryCode)} ${ev.eventType} · ${ev.status}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = evColor,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = formatTimeOrDash(ev.timestampMs),
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (ev.serverName.isNotBlank() || ev.publicIp.isNotBlank()) {
                                            Text(
                                                text = listOfNotNull(
                                                    ev.serverName.takeIf { it.isNotBlank() },
                                                    ev.publicIp.takeIf { it.isNotBlank() }?.let { "IP $it" }
                                                ).joinToString(" · "),
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        Text(
                                            text = ev.details,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VpnMetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.padding(end = 8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontFamily = JetBrainsMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PolicyToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

private fun formatDurationHms(sec: Long): String {
    val s = sec.coerceAtLeast(0L)
    val h = s / 3600L
    val m = (s % 3600L) / 60L
    val rem = s % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, rem)
}

private fun formatBytesShort(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    return when {
        b >= 1_073_741_824L -> String.format(Locale.US, "%.2fGB", b / 1_073_741_824.0)
        b >= 1_048_576L -> String.format(Locale.US, "%.1fMB", b / 1_048_576.0)
        b >= 1024L -> String.format(Locale.US, "%.0fKB", b / 1024.0)
        else -> "${b}B"
    }
}

private fun formatTimeOrDash(timestampMs: Long?): String {
    if (timestampMs == null || timestampMs <= 0L) return "—"
    return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))
}
