package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.ProxyEntry
import com.example.model.ProxyProtocol
import com.example.model.ProxySelectionStrategy
import com.example.model.ProxySortOption
import com.example.model.ProxyStatus
import com.example.model.QaUiState
import com.example.ui.components.SectionHeader
import com.example.ui.components.proxyStatusColors
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanOnContainer
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseError
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletOnContainer
import kotlin.math.ceil

@Composable
fun ProxiesScreen(
    state: QaUiState,
    onAddManualProxy: (label: String, protocol: ProxyProtocol, host: String, port: String, country: String, hasAuth: Boolean, testNow: Boolean) -> Unit,
    onAddBulkProxies: (String) -> Unit,
    onAddBulkProxiesAndPickBest: (String) -> Unit,
    onFeedUrlChange: (String) -> Unit,
    onImportFeed: () -> Unit,
    onProxyDbUrlChange: (String) -> Unit,
    onFetchProxyDb: (ProxyProtocol) -> Unit,
    onImportProxyDbListing: (String, ProxyProtocol) -> Unit,
    onImportFileContent: (filename: String, content: String, defaultProtocol: ProxyProtocol) -> Unit,
    onCheckProxy: (String) -> Unit,
    onCheckAll: () -> Unit,
    onSelectProxy: (String?) -> Unit,
    onAutoAssignBest: (ProxyProtocol?, String?) -> Unit,
    onRemoveProxy: (String) -> Unit,
    onClearAll: () -> Unit,
    onClearHealthLogs: () -> Unit,
    onToggleAutoSelect: (Boolean) -> Unit,
    onToggleAutoRotatePerTab: (Boolean) -> Unit,
    onSelectStrategy: (ProxySelectionStrategy) -> Unit,
    onToggleAutoFailover: (Boolean) -> Unit,
    onToggleAutoMatchVpn: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // Manual form
    var labelInput by rememberSaveable { mutableStateOf("") }
    var hostInput by rememberSaveable { mutableStateOf("") }
    var portInput by rememberSaveable { mutableStateOf("") }
    var countryInput by rememberSaveable { mutableStateOf("US") }
    var selectedProtocol by rememberSaveable { mutableStateOf(ProxyProtocol.HTTP) }
    var requiresAuth by rememberSaveable { mutableStateOf(false) }

    // Imports
    var importDefaultProtocol by rememberSaveable { mutableStateOf(ProxyProtocol.HTTP) }
    var proxyDbPasteText by rememberSaveable { mutableStateOf("") }
    var bulkText by rememberSaveable { mutableStateOf("") }

    // Search, filters, sorting, pagination
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var statusFilter by rememberSaveable { mutableStateOf<ProxyStatus?>(null) }
    var protocolFilter by rememberSaveable { mutableStateOf<ProxyProtocol?>(null) }
    var countryFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var sortOption by rememberSaveable { mutableStateOf(ProxySortOption.STATUS) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    val pageSize = 10

    // Health logs toggle
    var failuresOnlyLogs by rememberSaveable { mutableStateOf(true) }

    // Zero-permission document picker for TXT / CSV / JSON
    val documentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            var filename = "proxies.txt"
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) filename = c.getString(idx) ?: filename
                }
            }
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                val buf = CharArray(250_000)
                val read = reader.read(buf)
                if (read > 0) String(buf, 0, read) else ""
            }.orEmpty()
            if (text.isNotBlank()) {
                onImportFileContent(filename, text, importDefaultProtocol)
                page = 1
            }
        }
    }

    val filteredSortedProxies = remember(
        state.proxies, searchQuery, statusFilter, protocolFilter, countryFilter, sortOption
    ) {
        val q = searchQuery.trim().lowercase()
        val filtered = state.proxies.filter { p ->
            val matchStatus = statusFilter == null || p.status == statusFilter
            val matchProto = protocolFilter == null || p.protocol == protocolFilter
            val matchCountry = countryFilter == null || p.country.equals(countryFilter, ignoreCase = true)
            val matchSearch = q.isEmpty() ||
                p.host.lowercase().contains(q) ||
                p.label.lowercase().contains(q) ||
                p.country.lowercase().contains(q) ||
                p.source.lowercase().contains(q) ||
                p.protocol.label.lowercase().contains(q)
            matchStatus && matchProto && matchCountry && matchSearch
        }
        when (sortOption) {
            ProxySortOption.STATUS -> filtered.sortedWith(
                compareBy<ProxyEntry> {
                    when (it.status) {
                        ProxyStatus.WORKING -> 0
                        ProxyStatus.UNTESTED -> 1
                        ProxyStatus.CHECKING -> 2
                        ProxyStatus.FAILED -> 3
                    }
                }.thenBy { it.latencyMs ?: Long.MAX_VALUE }
            )
            ProxySortOption.FASTEST -> filtered.sortedBy { it.latencyMs ?: Long.MAX_VALUE }
            ProxySortOption.SUCCESS_RATE -> filtered.sortedWith(
                compareByDescending<ProxyEntry> { if (it.totalChecks > 0) it.successRatePct else -1.0 }
                    .thenBy { it.latencyMs ?: Long.MAX_VALUE }
            )
            ProxySortOption.COUNTRY -> filtered.sortedWith(compareBy({ it.country }, { it.latencyMs ?: Long.MAX_VALUE }))
            ProxySortOption.PROTOCOL -> filtered.sortedWith(compareBy({ it.protocol.label }, { it.host }, { it.port }))
            ProxySortOption.RECENT -> filtered.sortedByDescending { it.createdAtMs }
        }
    }

    val totalPages = maxOf(1, ceil(filteredSortedProxies.size.toDouble() / pageSize).toInt())
    val safePage = page.coerceIn(1, totalPages)
    val pagedProxies = remember(filteredSortedProxies, safePage) {
        val from = (safePage - 1) * pageSize
        filteredSortedProxies.drop(from).take(pageSize)
    }

    val displayedHealthLogs = remember(state.proxyHealthLogs, failuresOnlyLogs) {
        if (failuresOnlyLogs) state.proxyHealthLogs.filter { it.status == ProxyStatus.FAILED }
        else state.proxyHealthLogs
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header Banner
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = EmeraldContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, EmeraldSuccess.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Storage, contentDescription = null, tint = EmeraldSuccess, modifier = Modifier.size(20.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Automatic Proxy Manager (Room SQLite)",
                                style = MaterialTheme.typography.titleSmall,
                                color = EmeraldOnContainer,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Authorized HTTP, HTTPS & SOCKS5 pool with latency & success-rate health monitoring. Credentials are redacted from logs & storage.",
                                style = MaterialTheme.typography.bodySmall,
                                color = EmeraldOnContainer.copy(alpha = 0.9f)
                            )
                        }
                    }
                }
            }

            // Working / Failed / Untested / Avg Response Time KPI Row
            item {
                val avgResponseMs = remember(state.proxies) {
                    val workingLatencies = state.proxies
                        .filter { it.status == ProxyStatus.WORKING && it.latencyMs != null }
                        .mapNotNull { it.latencyMs }
                    if (workingLatencies.isEmpty()) null else workingLatencies.average().toLong()
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactKpi("SAVED", "${state.proxies.size}", MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                    CompactKpi("HEALTHY", "${state.workingProxyCount}", EmeraldSuccess, Modifier.weight(1f))
                    CompactKpi("FAILED", "${state.failedProxyCount}", RoseError, Modifier.weight(1f))
                    CompactKpi("UNTESTED", "${state.untestedProxyCount}", MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f))
                    CompactKpi("AVG MS", avgResponseMs?.let { "${it}" } ?: "—", CyanPrimary, Modifier.weight(1f))
                }
            }

            // Manual Add Single Proxy Card
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionHeader(
                            title = "Add Authorized Proxy Manually",
                            subtitle = "Save HTTP, HTTPS, or SOCKS5 with optional country tag"
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ProxyProtocol.entries.forEach { proto ->
                                FilterChip(
                                    selected = selectedProtocol == proto,
                                    onClick = { selectedProtocol = proto },
                                    label = { Text(proto.label, fontFamily = JetBrainsMonoFontFamily) },
                                    modifier = Modifier.testTag("proto_${proto.scheme}")
                                )
                            }
                        }
                        OutlinedTextField(
                            value = labelInput,
                            onValueChange = { labelInput = it },
                            modifier = Modifier.fillMaxWidth().testTag("proxy_label_input"),
                            label = { Text("Label (optional)") },
                            placeholder = { Text("Staging Gateway EU") },
                            singleLine = true
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = hostInput,
                                onValueChange = { hostInput = it },
                                modifier = Modifier.weight(2f).testTag("proxy_host_input"),
                                label = { Text("Host / IP") },
                                placeholder = { Text("proxy.example.com") },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                            )
                            OutlinedTextField(
                                value = portInput,
                                onValueChange = { portInput = it.filter { ch -> ch.isDigit() }.take(5) },
                                modifier = Modifier.weight(1f).testTag("proxy_port_input"),
                                label = { Text("Port") },
                                placeholder = { Text("8080") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                            )
                            OutlinedTextField(
                                value = countryInput,
                                onValueChange = { countryInput = it.uppercase().take(8) },
                                modifier = Modifier.weight(0.9f).testTag("proxy_country_input"),
                                label = { Text("CC") },
                                placeholder = { Text("US") },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Requires auth (metadata only)", style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = requiresAuth, onCheckedChange = { requiresAuth = it })
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val canSaveManual = hostInput.isNotBlank() && portInput.isNotBlank()
                            val passesQuickCheck = hostInput.trim().let { it.isNotEmpty() && !it.contains(" ") && !it.contains("://") } &&
                                (portInput.trim().toIntOrNull()?.let { it in 1..65535 } == true)
                            Button(
                                onClick = {
                                    onAddManualProxy(labelInput, selectedProtocol, hostInput, portInput, countryInput, requiresAuth, true)
                                    if (passesQuickCheck) {
                                        labelInput = ""
                                        hostInput = ""
                                        portInput = ""
                                        requiresAuth = false
                                    }
                                },
                                enabled = canSaveManual,
                                modifier = Modifier.weight(1f).height(48.dp).testTag("save_and_test_proxy_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Save & Test")
                            }
                            FilledTonalButton(
                                onClick = {
                                    onAddManualProxy(labelInput, selectedProtocol, hostInput, portInput, countryInput, requiresAuth, false)
                                    if (passesQuickCheck) {
                                        labelInput = ""
                                        hostInput = ""
                                        portInput = ""
                                        requiresAuth = false
                                    }
                                },
                                enabled = canSaveManual,
                                modifier = Modifier.height(48.dp).testTag("save_proxy_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Save")
                            }
                        }
                        state.feedStatusMessage?.let { msg ->
                            Text(text = msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            // ProxyDB Permitted Import Workflow & File Picker (TXT/CSV/JSON)
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("ProxyDB.net Integration", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "No open JSON/CSV API — browser-rendered table with rate limits. Use rate-limited Refresh or import TXT/CSV/JSON. Custom LambdaTest real-device proxies require LambdaTest Tunnel (verify on backend).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://proxydb.net/")))
                                    }
                                },
                                modifier = Modifier.height(48.dp).testTag("open_proxydb_button")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open ProxyDB website", modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Open")
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ProxyProtocol.entries.forEach { proto ->
                                FilterChip(
                                    selected = importDefaultProtocol == proto,
                                    onClick = { importDefaultProtocol = proto },
                                    label = { Text("Def: ${proto.label}") }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = state.proxyDbUrl,
                            onValueChange = onProxyDbUrlChange,
                            modifier = Modifier.fillMaxWidth().testTag("proxydb_url_input"),
                            label = { Text("Permitted ProxyDB Public Listing URL") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onFetchProxyDb(importDefaultProtocol) },
                                enabled = !state.isImportingFeed,
                                modifier = Modifier.weight(1f).height(48.dp).testTag("fetch_proxydb_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                if (state.isImportingFeed) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Refresh Proxies")
                            }
                            FilledTonalButton(
                                onClick = {
                                    documentPicker.launch(arrayOf("text/plain", "text/csv", "application/json", "*/*"))
                                },
                                modifier = Modifier.weight(1f).height(48.dp).testTag("upload_proxy_file_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("TXT / CSV File")
                            }
                        }

                        OutlinedTextField(
                            value = proxyDbPasteText,
                            onValueChange = { proxyDbPasteText = it },
                            modifier = Modifier.fillMaxWidth().height(92.dp).testTag("proxydb_paste_input"),
                            placeholder = {
                                Text(
                                    "Paste ProxyDB table rows, CSV (ip,port,protocol,country), JSON, or host:port lines...",
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )

                        Button(
                            onClick = {
                                onImportProxyDbListing(proxyDbPasteText, importDefaultProtocol)
                                proxyDbPasteText = ""
                                page = 1
                            },
                            enabled = proxyDbPasteText.isNotBlank(),
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("parse_proxydb_listing_button"),
                            shape = MaterialTheme.shapes.small
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Parse & Save Listing to SQLite")
                        }
                    }
                }
            }

            // Automated Proxy Selection & Batch Controls
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Automated Proxy Selection", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    state.proxySelectionStrategy.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.autoSelectWorkingProxy,
                                onCheckedChange = onToggleAutoSelect,
                                modifier = Modifier.testTag("auto_select_proxy_switch")
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ProxySelectionStrategy.entries.forEach { strategy ->
                                FilterChip(
                                    selected = state.proxySelectionStrategy == strategy,
                                    onClick = { onSelectStrategy(strategy) },
                                    label = { Text(strategy.label) },
                                    modifier = Modifier.height(48.dp).testTag("strategy_chip_${strategy.name.lowercase()}")
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-Rotate Proxy Per Tab", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    "Automatically switch to the next working proxy whenever a new tab opens",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.autoRotateProxyPerTab,
                                onCheckedChange = onToggleAutoRotatePerTab,
                                modifier = Modifier.testTag("auto_rotate_per_tab_switch")
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-Failover on Error", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    "Switch to another working proxy if a check fails or entry is removed",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.autoFailoverOnError,
                                onCheckedChange = onToggleAutoFailover,
                                modifier = Modifier.testTag("auto_failover_switch")
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-Match Proxy to VPN Country", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                val vpnCode = state.vpnState.selectedCountryCode
                                    ?: state.vpnState.publicIpInfo?.countryCode
                                    ?: "AUTO"
                                Text(
                                    "Automatically selects working proxy from ${state.vpnState.activeCountryFlag} $vpnCode when VPN region changes",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.autoMatchProxyToVpnCountry,
                                onCheckedChange = onToggleAutoMatchVpn,
                                modifier = Modifier.testTag("auto_match_vpn_proxy_switch")
                            )
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "Last decision: ${state.autoSelectSummary}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "Preferred filter: ${state.autoProxyProtocolFilter?.label ?: "Any protocol"} · ${state.autoProxyCountryFilter ?: "Any country"} · Authorized QA only",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onCheckAll,
                                enabled = state.proxies.isNotEmpty() && !state.isCheckingAllProxies,
                                modifier = Modifier.weight(1f).height(48.dp).testTag("check_all_proxies_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                if (state.isCheckingAllProxies) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                } else {
                                    Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Check All")
                            }
                            FilledTonalButton(
                                onClick = { onAutoAssignBest(protocolFilter, countryFilter) },
                                enabled = !state.isPickingProxy && !state.isCheckingAllProxies,
                                modifier = Modifier.height(48.dp).testTag("auto_assign_best_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                if (state.isPickingProxy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (state.isPickingProxy) "Picking..." else "Pick Proxy")
                            }
                            OutlinedButton(
                                onClick = onClearAll,
                                enabled = state.proxies.isNotEmpty(),
                                modifier = Modifier.height(48.dp).testTag("clear_proxies_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text("Clear")
                            }
                        }
                    }
                }
            }

            // Search, Filters, Sorting & Pagination Header
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeader(
                        title = "Saved Proxies (${filteredSortedProxies.size}/${state.proxies.size})",
                        subtitle = "Search, filter by protocol/country/status, sort & paginate"
                    )
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = {
                            searchQuery = it
                            page = 1
                        },
                        modifier = Modifier.fillMaxWidth().testTag("proxy_search_input"),
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        placeholder = { Text("Search host, label, country, source...") },
                        singleLine = true
                    )

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = statusFilter == null,
                            onClick = { statusFilter = null; page = 1 },
                            label = { Text("All Status") }
                        )
                        ProxyStatus.entries.forEach { st ->
                            FilterChip(
                                selected = statusFilter == st,
                                onClick = { statusFilter = if (statusFilter == st) null else st; page = 1 },
                                label = { Text(st.label) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = protocolFilter == null,
                            onClick = { protocolFilter = null; page = 1 },
                            label = { Text("All Proto") }
                        )
                        ProxyProtocol.entries.forEach { proto ->
                            FilterChip(
                                selected = protocolFilter == proto,
                                onClick = { protocolFilter = if (protocolFilter == proto) null else proto; page = 1 },
                                label = { Text(proto.label) }
                            )
                        }
                        if (state.availableCountries.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            state.availableCountries.forEach { cc ->
                                FilterChip(
                                    selected = countryFilter == cc,
                                    onClick = { countryFilter = if (countryFilter == cc) null else cc; page = 1 },
                                    label = { Text(cc) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Sort:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        ProxySortOption.entries.forEach { opt ->
                            FilterChip(
                                selected = sortOption == opt,
                                onClick = { sortOption = opt; page = 1 },
                                label = { Text(opt.label) }
                            )
                        }
                    }

                    // Pagination Bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Page $safePage of $totalPages",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { page = (safePage - 1).coerceAtLeast(1) },
                                enabled = safePage > 1,
                                modifier = Modifier.height(48.dp).testTag("proxy_prev_page_button")
                            ) { Text("Prev") }
                            OutlinedButton(
                                onClick = { page = (safePage + 1).coerceAtMost(totalPages) },
                                enabled = safePage < totalPages,
                                modifier = Modifier.height(48.dp).testTag("proxy_next_page_button")
                            ) { Text("Next") }
                        }
                    }
                }
            }

            // Paged Proxy Rows
            if (pagedProxies.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.Public, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
                            Text(if (state.proxies.isEmpty()) "No saved proxies yet" else "No proxies match filters", style = MaterialTheme.typography.titleSmall)
                            Text("Add manually, upload TXT/CSV, or paste ProxyDB public listing rows above.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                items(pagedProxies, key = { it.id }) { proxy ->
                    ProxyRowCard(
                        entry = proxy,
                        isSelected = state.selectedProxyId == proxy.id,
                        onSelect = { onSelectProxy(proxy.id) },
                        onCheck = { onCheckProxy(proxy.id) },
                        onDelete = { onRemoveProxy(proxy.id) }
                    )
                }
            }

            // Health Monitoring & Failure Logs
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Health & Failure Logs (${displayedHealthLogs.size})", style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = failuresOnlyLogs,
                                    onClick = { failuresOnlyLogs = !failuresOnlyLogs },
                                    label = { Text(if (failuresOnlyLogs) "Failures" else "All") }
                                )
                                OutlinedButton(
                                    onClick = onClearHealthLogs,
                                    modifier = Modifier.height(48.dp)
                                ) { Text("Clear") }
                            }
                        }
                        if (displayedHealthLogs.isEmpty()) {
                            Text(
                                "No health check logs recorded yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            displayedHealthLogs.take(15).forEach { log ->
                                Text(
                                    text = "[${log.checkedAtLabel}] [${log.status.label}] ${log.endpoint}" +
                                        (if (log.latencyMs != null) " (${log.latencyMs}ms)" else "") +
                                        (if (!log.errorDetail.isNullOrBlank()) " — ${log.errorDetail}" else ""),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = if (log.status == ProxyStatus.WORKING) EmeraldSuccess else RoseError,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Bulk Paste & Authorized Feed URL
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionHeader(title = "Bulk Paste & Authorized Feed URL", subtitle = "Credentials are stripped automatically")
                        OutlinedTextField(
                            value = bulkText,
                            onValueChange = { bulkText = it },
                            modifier = Modifier.fillMaxWidth().height(84.dp).testTag("proxy_bulk_input"),
                            placeholder = { Text("http://proxy.example.com:8080\nsocks5://198.51.100.12:1080", fontFamily = JetBrainsMonoFontFamily) },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = { onAddBulkProxies(bulkText); bulkText = "" },
                                enabled = bulkText.isNotBlank(),
                                modifier = Modifier.weight(1f).height(48.dp).testTag("add_proxies_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Save Bulk")
                            }
                            Button(
                                onClick = { onAddBulkProxiesAndPickBest(bulkText); bulkText = "" },
                                enabled = bulkText.isNotBlank() && !state.isPickingProxy,
                                modifier = Modifier.weight(1.2f).height(48.dp).testTag("bulk_save_and_pick_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Save & Pick Best")
                            }
                        }
                        OutlinedTextField(
                            value = state.proxyFeedUrl,
                            onValueChange = onFeedUrlChange,
                            modifier = Modifier.fillMaxWidth().testTag("proxy_feed_url_input"),
                            label = { Text("Authorized HTTPS Feed URL") },
                            placeholder = { Text("https://your-provider.example/proxies.csv") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )
                        OutlinedButton(
                            onClick = onImportFeed,
                            enabled = state.proxyFeedUrl.isNotBlank() && !state.isImportingFeed,
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("import_feed_button"),
                            shape = MaterialTheme.shapes.small
                        ) {
                            Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Fetch & Save Feed")
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun CompactKpi(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                color = valueColor
            )
        }
    }
}

@Composable
private fun ProxyRowCard(
    entry: ProxyEntry,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onCheck: () -> Unit,
    onDelete: () -> Unit
) {
    val (bg, fg, dot) = proxyStatusColors(entry.status)
    val (protoBg, protoFg) = when (entry.protocol) {
        ProxyProtocol.HTTP -> CyanContainer to CyanOnContainer
        ProxyProtocol.HTTPS -> EmeraldContainer to EmeraldOnContainer
        ProxyProtocol.SOCKS5 -> VioletContainer to VioletOnContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) CyanPrimary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onSelect, modifier = Modifier.testTag("select_proxy_${entry.port}")) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = if (isSelected) "Selected proxy" else "Select proxy",
                    tint = if (isSelected) CyanPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (entry.label.isNotBlank()) {
                    Text(
                        text = entry.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(shape = RoundedCornerShape(5.dp), color = protoBg) {
                        Text(entry.protocol.label, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = protoFg, fontWeight = FontWeight.Bold)
                    }
                    Surface(shape = RoundedCornerShape(5.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Text(entry.country, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        text = "${entry.host}:${entry.port}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(shape = RoundedCornerShape(5.dp), color = bg) {
                        Text(entry.status.label, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = fg, fontWeight = FontWeight.Bold)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (entry.latencyMs != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Speed, contentDescription = null, tint = dot, modifier = Modifier.size(12.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("${entry.latencyMs}ms", style = MaterialTheme.typography.labelSmall, color = dot)
                        }
                    }
                    if (entry.totalChecks > 0) {
                        Text(
                            text = "${"%.0f".format(entry.successRatePct)}% (${entry.successCount}/${entry.totalChecks})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    entry.errorDetail?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelSmall,
                            color = RoseError,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            IconButton(
                onClick = onCheck,
                enabled = entry.status != ProxyStatus.CHECKING,
                modifier = Modifier.testTag("check_proxy_${entry.port}")
            ) {
                if (entry.status == ProxyStatus.CHECKING) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.NetworkCheck, contentDescription = "Test proxy connectivity", tint = CyanPrimary)
                }
            }

            IconButton(onClick = onDelete, modifier = Modifier.testTag("delete_proxy_${entry.port}")) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove proxy", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
