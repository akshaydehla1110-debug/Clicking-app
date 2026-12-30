package com.example.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdsClick
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.AdTestReportUi
import com.example.model.AdTestStatus
import com.example.model.AdTestViewport
import com.example.model.DetectedAdUi
import com.example.model.QaUiState
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberOnContainer
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseContainer
import com.example.ui.theme.RoseError
import com.example.ui.theme.RoseOnContainer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Compact Ad Testing automation bar deployed inside Console, Studio, Browser, Agent & Lab tabs.
 * Gives 1-tap "Auto Ad Test" toggle (auto-runs whenever any Agent/QA automation runs)
 * and a direct "Test Ads" button for the active tab/section URL.
 */
@Composable
fun AutoAdTestStrip(
    state: QaUiState,
    activePageUrl: String,
    tagPrefix: String,
    onToggleAutoAdTest: (Boolean) -> Unit,
    onTestAdsNow: (String?) -> Unit,
    onScanAdsNow: (String?) -> Unit = {},
    onSelectViewport: (AdTestViewport) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val latest = state.latestAdTestReport
    val busy = state.isScanningAds || state.isTestingAds
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        tintColor = if (state.autoAdTestEnabled) EmeraldSuccess else CyanPrimary
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AdsClick,
                        contentDescription = null,
                        tint = if (state.autoAdTestEnabled) EmeraldSuccess else CyanPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "Auto Ad Test",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (state.autoAdTestEnabled) {
                                "ON · Runs automatically with Agent, Console & Studio QA"
                            } else {
                                "OFF · Tap Test Ads manually or enable auto mode"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Switch(
                    checked = state.autoAdTestEnabled,
                    onCheckedChange = onToggleAutoAdTest,
                    modifier = Modifier.testTag("${tagPrefix}_auto_ad_test_switch")
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onTestAdsNow(activePageUrl.takeIf { it.isNotBlank() }) },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldSuccess, contentColor = Color(0xFF04101D)),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("${tagPrefix}_test_ads_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (state.isTestingAds) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF04101D))
                    } else {
                        Icon(Icons.Rounded.AdsClick, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.isTestingAds) "Testing..." else "Test Ads", fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = { onScanAdsNow(activePageUrl.takeIf { it.isNotBlank() }) },
                    enabled = !busy,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("${tagPrefix}_scan_ads_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.FindInPage, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (state.isScanningAds) "Scanning" else "Scan")
                }

                FilterChip(
                    selected = state.adTestViewport == AdTestViewport.MOBILE,
                    onClick = { onSelectViewport(AdTestViewport.MOBILE) },
                    label = { Text("Mobile") },
                    leadingIcon = { Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    modifier = Modifier.height(48.dp)
                )
                FilterChip(
                    selected = state.adTestViewport == AdTestViewport.DESKTOP,
                    onClick = { onSelectViewport(AdTestViewport.DESKTOP) },
                    label = { Text("Desktop") },
                    leadingIcon = { Icon(Icons.Rounded.DesktopWindows, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    modifier = Modifier.height(48.dp)
                )
            }

            if (latest != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassPillBadge(text = "Passed: ${latest.passedCount}", accentColor = EmeraldSuccess)
                    GlassPillBadge(text = "Failed: ${latest.failedCount}", accentColor = RoseError)
                    GlassPillBadge(text = "Pending: ${latest.pendingCount}", accentColor = AmberWarning)
                }
            }
            state.adTestStatusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = CyanPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Full AI Website Ad Testing Automation Dashboard card:
 * - Authorized Website URL input + Safe Ad Sandbox preset
 * - Desktop / Mobile screen selector
 * - Scan Ads & Test Ads actions + Auto Ad Test switch
 * - Per-ad detected cards with real PNG screenshot thumbnails, coords, destination, clickable selector, and status
 * - Passed / Failed / Pending report + Testing History
 */
@Composable
fun AdTestingSuitePanel(
    state: QaUiState,
    onUrlChange: (String) -> Unit,
    onSelectViewport: (AdTestViewport) -> Unit,
    onToggleAutoAdTest: (Boolean) -> Unit,
    onScanAds: (String?) -> Unit,
    onTestAds: (String?) -> Unit,
    onClearHistory: () -> Unit,
    tagPrefix: String = "ad_suite",
    modifier: Modifier = Modifier
) {
    val report = state.latestAdTestReport
    val busy = state.isScanningAds || state.isTestingAds
    var showHistory by rememberSaveable { mutableStateOf(true) }

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        tintColor = CyanPrimary
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(20.dp))
                    Column {
                        Text(
                            text = "AI Website Ad Testing Automation",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Detects every ad section on the page, captures screenshots & verifies/clicks all safe placements",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = state.autoAdTestEnabled,
                    onCheckedChange = onToggleAutoAdTest,
                    modifier = Modifier.testTag("${tagPrefix}_auto_switch")
                )
            }

            OutlinedTextField(
                value = state.adTestUrl,
                onValueChange = onUrlChange,
                label = { Text("Authorized Website URL") },
                placeholder = { Text("https://your-site.example or local://safe_qa_page.html") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${tagPrefix}_url_input")
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = state.adTestViewport == AdTestViewport.MOBILE,
                    onClick = { onSelectViewport(AdTestViewport.MOBILE) },
                    label = { Text("Mobile (390x844)") },
                    leadingIcon = { Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.height(48.dp)
                )
                FilterChip(
                    selected = state.adTestViewport == AdTestViewport.DESKTOP,
                    onClick = { onSelectViewport(AdTestViewport.DESKTOP) },
                    label = { Text("Desktop (1366x900)") },
                    leadingIcon = { Icon(Icons.Rounded.DesktopWindows, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.height(48.dp)
                )
                FilterChip(
                    selected = state.adTestUrl == "local://safe_qa_page.html",
                    onClick = { onUrlChange("local://safe_qa_page.html") },
                    label = { Text("Safe Sandbox Page") },
                    modifier = Modifier.height(48.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onScanAds(state.adTestUrl) },
                    enabled = !busy && state.adTestUrl.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("${tagPrefix}_scan_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (state.isScanningAds) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.FindInPage, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.isScanningAds) "Scanning..." else "Scan All Ads")
                }

                Button(
                    onClick = { onTestAds(state.adTestUrl) },
                    enabled = !busy && state.adTestUrl.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldSuccess, contentColor = Color(0xFF04101D)),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("${tagPrefix}_test_ads_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (state.isTestingAds) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF04101D))
                    } else {
                        Icon(Icons.Rounded.AdsClick, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.isTestingAds) "Testing..." else "Test & Click Ads", fontWeight = FontWeight.Bold)
                }
            }

            state.adTestStatusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = CyanPrimary
                )
            }

            if (report != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AdStatChip(label = "Detected", value = report.totalDetected.toString(), modifier = Modifier.weight(1f))
                    AdStatChip(label = "Passed", value = report.passedCount.toString(), modifier = Modifier.weight(1f), accentColor = EmeraldSuccess)
                    AdStatChip(label = "Failed", value = report.failedCount.toString(), modifier = Modifier.weight(1f), accentColor = RoseError)
                    AdStatChip(label = "Pending", value = report.pendingCount.toString(), modifier = Modifier.weight(1f), accentColor = AmberWarning)
                }

                if (report.aiSummary.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0x66081326),
                        border = BorderStroke(1.dp, CyanPrimary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = report.aiSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (report.items.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        report.items.forEach { ad ->
                            DetectedAdResultCard(ad = ad)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(16.dp))
                    Text(
                        text = "Testing History (${state.adTestHistory.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(
                        onClick = { showHistory = !showHistory },
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text(if (showHistory) "Hide" else "Show")
                    }
                    if (state.adTestHistory.isNotEmpty()) {
                        IconButton(onClick = onClearHistory) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear ad test history", tint = RoseError)
                        }
                    }
                }
            }

            if (showHistory && state.adTestHistory.isNotEmpty()) {
                val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.adTestHistory.take(8).forEach { run ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0x55060B18),
                            border = BorderStroke(1.dp, Color(0x28FFFFFF)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${run.viewport.label} · ${run.mode} · ${fmt.format(Date(run.timestampMs))}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = CyanPrimary
                                    )
                                    Text(
                                        text = run.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "P:${run.passedCount} F:${run.failedCount} Q:${run.pendingCount}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = if (run.failedCount > 0) RoseError else EmeraldSuccess,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetectedAdResultCard(ad: DetectedAdUi) {
    val (bg, fg, icon) = when (ad.status) {
        AdTestStatus.PASSED -> Triple(EmeraldContainer, EmeraldOnContainer, Icons.Rounded.CheckCircle)
        AdTestStatus.FAILED -> Triple(RoseContainer, RoseOnContainer, Icons.Rounded.ErrorOutline)
        AdTestStatus.PENDING -> Triple(AmberContainer, AmberOnContainer, Icons.Rounded.Schedule)
    }

    val localBitmap = remember(ad.screenshotPath) {
        ad.screenshotPath?.let { path ->
            val file = File(path)
            if (file.exists() && file.length() > 0) BitmapFactory.decodeFile(path) else null
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0x66060C1A),
        border = BorderStroke(1.dp, fg.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = ad.title.ifBlank { ad.slotId },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Pos (${ad.x},${ad.y}) · ${ad.width}x${ad.height}px · ${ad.safetyMode}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = bg
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(icon, contentDescription = ad.status.label, tint = fg, modifier = Modifier.size(13.dp))
                        Text(
                            text = ad.status.label.uppercase(Locale.US),
                            style = MaterialTheme.typography.labelSmall,
                            color = fg,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (localBitmap != null) {
                Image(
                    bitmap = localBitmap.asImageBitmap(),
                    contentDescription = "Captured ad screenshot for ${ad.title}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF020612))
                )
            }

            if (ad.destinationUrl.isNotBlank()) {
                Text(
                    text = "Dest: ${ad.destinationUrl}${ad.httpStatus?.let { " (HTTP $it)" } ?: ""}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = CyanPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (ad.clickableSelector.isNotBlank()) {
                Text(
                    text = "Clickable: ${ad.clickableSelector}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (ad.notes.isNotBlank()) {
                Text(
                    text = ad.notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ad.status == AdTestStatus.FAILED) RoseError else MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun AdStatChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    accentColor: Color = CyanPrimary
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Color(0x66081326),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = accentColor
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}
