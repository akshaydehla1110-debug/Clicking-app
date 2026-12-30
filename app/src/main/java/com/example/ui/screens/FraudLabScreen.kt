package com.example.ui.screens

import android.content.Intent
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tablet
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.AdTestViewport
import com.example.model.DeviceProfile
import com.example.model.LedgerEventUi
import com.example.model.QaUiState
import com.example.ui.components.AdTestingSuitePanel
import com.example.ui.components.AutonomousAgentCard
import com.example.ui.components.LambdaTestCard
import com.example.ui.components.MetricTile
import com.example.ui.components.SectionHeader
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberOnContainer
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun FraudLabScreen(
    state: QaUiState,
    onSelectDevice: (DeviceProfile) -> Unit,
    onStagingUrlChange: (String) -> Unit,
    onCreativeIdChange: (String) -> Unit,
    onEmitImpression: () -> Unit,
    onEmitClick: () -> Unit,
    onRunBotEval: () -> Unit,
    onClearTestLedger: () -> Unit,
    onBuildCsvReport: () -> String,
    onLtBackendUrlChange: (String) -> Unit,
    onLtTestConnection: () -> Unit,
    onLtRefresh: () -> Unit,
    onLtStart: (websiteUrl: String, testAdUrl: String, dwellSeconds: Int, rotate: Boolean, maxCycles: Int, sessionLimit: Int) -> Unit,
    onLtControl: (String) -> Unit,
    onAgentToggle: (Boolean) -> Unit,
    onAgentRefresh: () -> Unit,
    onAgentStart: (websiteUrl: String, loops: Int, maxSessions: Int, dwellSeconds: Int, parallelTabs: Int, useProxies: Boolean) -> Unit,
    onAgentTestSingleDevice: (websiteUrl: String) -> Unit,
    onAgentAction: (String) -> Unit,
    onToggleAdGuard: (Boolean) -> Unit = {},
    onToggleStagingTap: (Boolean) -> Unit = {},
    onToggleAutoAdTest: (Boolean) -> Unit = {},
    onScanWebsiteAds: (String?) -> Unit = {},
    onTestWebsiteAds: (String?) -> Unit = {},
    onSelectAdTestViewport: (AdTestViewport) -> Unit = {},
    onAdTestUrlChange: (String) -> Unit = {},
    onClearAdTestHistory: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showProductionLedger by rememberSaveable { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header & Staging Allowlist Banner
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = EmeraldContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, EmeraldSuccess.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = EmeraldSuccess,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "Staging Ad QA Lab · Third-Party Blocker Locked ON",
                                style = MaterialTheme.typography.titleSmall,
                                color = EmeraldOnContainer,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Only your allowlisted staging ad server is exempted. Real third-party ad networks stay blocked. All lab events are written to the isolated, non-billable TEST ledger.",
                                style = MaterialTheme.typography.bodySmall,
                                color = EmeraldOnContainer.copy(alpha = 0.9f)
                            )
                        }
                    }
                }
            }

            // AI-Powered Website Ad Testing Automation System (Fraud Lab Deployment)
            item {
                AdTestingSuitePanel(
                    state = state,
                    onUrlChange = onAdTestUrlChange,
                    onSelectViewport = onSelectAdTestViewport,
                    onToggleAutoAdTest = onToggleAutoAdTest,
                    onScanAds = onScanWebsiteAds,
                    onTestAds = onTestWebsiteAds,
                    onClearHistory = onClearAdTestHistory,
                    tagPrefix = "lab_ad_suite"
                )
            }

            // Device Profile Matrix
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader(
                            title = "Device Emulation Profile",
                            subtitle = "Playwright backend maps selection to official device presets"
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DeviceProfile.entries.forEach { profile ->
                                val icon = when (profile) {
                                    DeviceProfile.ANDROID_PHONE -> Icons.Rounded.PhoneAndroid
                                    DeviceProfile.IOS_PHONE -> Icons.Rounded.PhoneIphone
                                    DeviceProfile.TABLET -> Icons.Rounded.Tablet
                                    DeviceProfile.DESKTOP -> Icons.Rounded.DesktopWindows
                                }
                                FilterChip(
                                    selected = state.selectedDeviceProfile == profile,
                                    onClick = { onSelectDevice(profile) },
                                    leadingIcon = {
                                        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    label = { Text(profile.label) },
                                    modifier = Modifier.testTag("device_${profile.id}")
                                )
                            }
                        }
                        Text(
                            text = "Active: ${state.selectedDeviceProfile.playwrightDevice} · ${state.selectedDeviceProfile.viewport} · UA tag: ${state.selectedDeviceProfile.userAgentTag}",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanPrimary
                        )
                    }
                }
            }

            // Staging Ad Server Controls + Expected vs Received
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader(
                            title = "Staging Ad Event Verification",
                            subtitle = "Emit non-billable TEST_IMPRESSION & authorized TEST_CLICK events"
                        )

                        OutlinedTextField(
                            value = state.stagingAdServerUrl,
                            onValueChange = onStagingUrlChange,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("staging_ad_url_input"),
                            label = { Text("Allowlisted Staging Ad Endpoint") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )

                        OutlinedTextField(
                            value = state.stagingCreativeId,
                            onValueChange = onCreativeIdChange,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("staging_creative_id_input"),
                            label = { Text("Creative ID") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onEmitImpression,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("emit_test_impression_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("TEST_IMPRESSION", style = MaterialTheme.typography.labelMedium)
                            }
                            FilledTonalButton(
                                onClick = onEmitClick,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("emit_test_click_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("TEST_CLICK", style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        state.stagingLabMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Expected vs Received Reconciliation Grid
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricTile(
                        title = "TEST IMPRESSIONS",
                        value = "${state.testImpressionCount}/${state.expectedImpressionCount}",
                        subtitle = "Received / Expected",
                        icon = Icons.Rounded.Visibility,
                        accentColor = CyanPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        title = "TEST CLICKS",
                        value = "${state.testClickCount}/${state.expectedClickCount}",
                        subtitle = "Authorized staging only",
                        icon = Icons.Rounded.TouchApp,
                        accentColor = EmeraldSuccess,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Bot Detection Accuracy Confusion Matrix
            item {
                val m = state.botEvalSummary
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader(
                            title = "Bot Detection Accuracy Lab",
                            subtitle = "Evaluates labelled synthetic traffic against staging rules"
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MatrixCell("TP", "${m.truePositives}", EmeraldContainer, EmeraldOnContainer, Modifier.weight(1f))
                            MatrixCell("FP", "${m.falsePositives}", AmberContainer, AmberOnContainer, Modifier.weight(1f))
                            MatrixCell("FN", "${m.falseNegatives}", RoseContainer, RoseOnContainer, Modifier.weight(1f))
                            MatrixCell("TN", "${m.trueNegatives}", CyanContainer, CyanOnContainer, Modifier.weight(1f))
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Accuracy: ${"%.1f".format(m.accuracyPct)}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = EmeraldSuccess,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Precision: ${"%.1f".format(m.precisionPct)}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = CyanPrimary
                            )
                            Text(
                                text = "Recall: ${"%.1f".format(m.recallPct)}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = VioletInfo
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onRunBotEval,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("run_bot_eval_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Icon(Icons.Rounded.Assessment, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Run Synthetic Eval")
                            }

                            OutlinedButton(
                                onClick = {
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/csv"
                                        putExtra(Intent.EXTRA_SUBJECT, "TabPulse QA Lab Report.csv")
                                        putExtra(Intent.EXTRA_TEXT, onBuildCsvReport())
                                    }
                                    context.startActivity(Intent.createChooser(sendIntent, "Export CSV Report"))
                                },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("export_csv_button"),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("CSV")
                            }
                        }
                    }
                }
            }

            // Separate TEST vs PRODUCTION Ledgers
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !showProductionLedger,
                            onClick = { showProductionLedger = false },
                            label = { Text("TEST Ledger (${state.testLedgerEvents.size})") }
                        )
                        FilterChip(
                            selected = showProductionLedger,
                            onClick = { showProductionLedger = true },
                            label = { Text("PROD Ledger (${state.productionLedgerEvents.size})") }
                        )
                    }
                    if (!showProductionLedger && state.testLedgerEvents.isNotEmpty()) {
                        IconButton(
                            onClick = onClearTestLedger,
                            modifier = Modifier.testTag("clear_test_ledger_button")
                        ) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear TEST ledger", tint = RoseError)
                        }
                    }
                }
            }

            val rows = if (showProductionLedger) state.productionLedgerEvents else state.testLedgerEvents
            if (rows.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                if (showProductionLedger) Icons.Rounded.CheckCircle else Icons.Rounded.Science,
                                contentDescription = null,
                                tint = EmeraldSuccess,
                                modifier = Modifier.size(30.dp)
                            )
                            Text(
                                if (showProductionLedger) "Production Ledger Isolated & Clean" else "No TEST ledger events yet",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                if (showProductionLedger)
                                    "Test events are never written to production invoices or publisher earnings."
                                else
                                    "Trigger TEST_IMPRESSION, TEST_CLICK, or Synthetic Eval above to populate non-billable records.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(rows.take(40), key = { it.id }) { event ->
                    LedgerEventRow(event)
                }
            }

            item {
                LambdaTestCard(
                    state = state,
                    onBackendUrlChange = onLtBackendUrlChange,
                    onTestConnection = onLtTestConnection,
                    onRefreshStatus = onLtRefresh,
                    onStart = onLtStart,
                    onControl = onLtControl
                )
            }

            item {
                AutonomousAgentCard(
                    state = state,
                    onToggleEnabled = onAgentToggle,
                    onRefresh = onAgentRefresh,
                    onStart = onAgentStart,
                    onTestSingleDevice = onAgentTestSingleDevice,
                    onAction = onAgentAction,
                    onToggleStagingTap = onToggleStagingTap,
                    onToggleBlockThirdPartyAds = onToggleAdGuard
                )
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun MatrixCell(
    label: String,
    value: String,
    bg: Color,
    fg: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = bg
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = fg, fontWeight = FontWeight.Bold)
            Text(
                value,
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                color = fg
            )
        }
    }
}

@Composable
private fun LedgerEventRow(event: LedgerEventUi) {
    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(event.timestampMs))
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = RoundedCornerShape(5.dp), color = AmberContainer) {
                        Text(
                            text = if (event.billable) "BILLABLE" else "NON-BILLABLE",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberOnContainer,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = event.eventType,
                        style = MaterialTheme.typography.labelMedium,
                        color = CyanPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(timeStr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                text = "${event.creativeId} · ${event.deviceProfile}" +
                    (event.groundTruth?.let { " · truth=$it pred=${event.predictedLabel}" } ?: ""),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (event.notes.isNotBlank()) {
                Text(
                    text = event.notes,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
