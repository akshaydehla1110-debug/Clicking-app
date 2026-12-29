package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.LtReportUi
import com.example.model.QaUiState
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberOnContainer
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanOnContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseError

@Composable
fun LambdaTestCard(
    state: QaUiState,
    onBackendUrlChange: (String) -> Unit,
    onTestConnection: () -> Unit,
    onRefreshStatus: () -> Unit,
    onStart: (websiteUrl: String, testAdUrl: String, dwellSeconds: Int, rotate: Boolean, maxCycles: Int, sessionLimit: Int) -> Unit,
    onControl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var websiteUrl by rememberSaveable { mutableStateOf("https://example.com") }
    var testAdUrl by rememberSaveable { mutableStateOf("") }
    var rotateDevices by rememberSaveable { mutableStateOf(true) }
    var dwellText by rememberSaveable { mutableStateOf("40") }
    var maxCyclesText by rememberSaveable { mutableStateOf("3") }
    var sessionLimitText by rememberSaveable { mutableStateOf("5") }

    val lt = state.ltStatus

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                    Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = EmeraldSuccess, modifier = Modifier.size(20.dp))
                    Column {
                        Text("LambdaTest Ad Testing Mode", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "Real Android Chrome · Server-side credentials only",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(shape = RoundedCornerShape(6.dp), color = EmeraldContainer) {
                    Text(
                        text = "NO SCREENSHOTS",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = EmeraldOnContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(shape = RoundedCornerShape(6.dp), color = CyanContainer) {
                    Text(
                        text = "STATE: ${lt.state}",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = CyanOnContainer
                    )
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (lt.configured) EmeraldContainer else AmberContainer
                ) {
                    Text(
                        text = if (lt.configured) "CREDS: OK (${lt.region.uppercase()})" else "CREDS: SERVER .ENV",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = if (lt.configured) EmeraldOnContainer else AmberOnContainer
                    )
                }
            }

            OutlinedTextField(
                value = state.ltBackendUrl,
                onValueChange = onBackendUrlChange,
                modifier = Modifier.fillMaxWidth().testTag("lt_backend_url_input"),
                label = { Text("TabPulse FastAPI Backend URL") },
                placeholder = { Text("http://10.0.2.2:8000") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = onTestConnection,
                    modifier = Modifier.weight(1f).height(48.dp).testTag("lt_test_auth_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Test Auth")
                }
                OutlinedButton(
                    onClick = onRefreshStatus,
                    modifier = Modifier.height(48.dp).testTag("lt_refresh_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh status", modifier = Modifier.size(18.dp))
                }
            }

            state.ltStatusMessage?.let { msg ->
                Text(msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }

            if (lt.currentDevice != null || lt.remainingSeconds > 0 || lt.sessionsUsed > 0) {
                Text(
                    text = "Device: ${lt.currentDevice ?: "Idle"} · ${lt.remainingSeconds}s · Cycle ${lt.cycleCount}/${lt.maxCycles} · Quota ${lt.quotaRunning ?: "-"}/${lt.quotaMax ?: "-"}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            OutlinedTextField(
                value = websiteUrl,
                onValueChange = { websiteUrl = it },
                modifier = Modifier.fillMaxWidth().testTag("lt_website_url_input"),
                label = { Text("Authorized Website URL") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
            )
            OutlinedTextField(
                value = testAdUrl,
                onValueChange = { testAdUrl = it },
                modifier = Modifier.fillMaxWidth().testTag("lt_test_ad_url_input"),
                label = { Text("Approved Test Ad URL (optional)") },
                placeholder = { Text("https://staging.example.com/test-ad.html") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = dwellText,
                    onValueChange = { dwellText = it.filter(Char::isDigit).take(3) },
                    modifier = Modifier.weight(1f),
                    label = { Text("Sec/Dev") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = maxCyclesText,
                    onValueChange = { maxCyclesText = it.filter(Char::isDigit).take(2) },
                    modifier = Modifier.weight(1f),
                    label = { Text("Cycles") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = sessionLimitText,
                    onValueChange = { sessionLimitText = it.filter(Char::isDigit).take(2) },
                    modifier = Modifier.weight(1f),
                    label = { Text("Limit") },
                    singleLine = true
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Rotate eligible free Android devices (~40s)", style = MaterialTheme.typography.bodySmall)
                Switch(checked = rotateDevices, onCheckedChange = { rotateDevices = it })
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = {
                        onStart(
                            websiteUrl,
                            testAdUrl,
                            (dwellText.toIntOrNull() ?: 40).coerceIn(15, 120),
                            rotateDevices,
                            (maxCyclesText.toIntOrNull() ?: 3).coerceIn(0, 50),
                            (sessionLimitText.toIntOrNull() ?: 5).coerceIn(1, 50)
                        )
                    },
                    enabled = lt.state != "RUNNING",
                    modifier = Modifier.weight(1f).height(48.dp).testTag("lt_start_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(if (lt.state == "PAUSED") "Resume" else "Start")
                }
                OutlinedButton(
                    onClick = { onControl("pause") },
                    enabled = lt.state == "RUNNING",
                    modifier = Modifier.height(48.dp).testTag("lt_pause_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Icon(Icons.Rounded.Pause, contentDescription = "Pause", modifier = Modifier.size(16.dp))
                }
                OutlinedButton(
                    onClick = { onControl("stop") },
                    enabled = lt.state != "IDLE",
                    modifier = Modifier.height(48.dp).testTag("lt_stop_button"),
                    shape = MaterialTheme.shapes.small
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = "Stop", modifier = Modifier.size(16.dp))
                }
            }

            if (state.ltReports.isNotEmpty()) {
                Text(
                    text = "Recent Real-Device Reports (${state.ltReports.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                state.ltReports.take(5).forEach { r ->
                    LtReportRow(r)
                }
            }
        }
    }
}

@Composable
private fun LtReportRow(report: LtReportUi) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "${report.deviceModel} (OS ${report.osVersion}) · ${report.browserVersion}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${report.sessionDurationSeconds}s",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = if (report.status == "passed") EmeraldSuccess else RoseError
                )
            }
            Text(
                text = report.websiteUrl,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Ads:${report.adPlacementsDetected} (lazy:${report.lazyAdsDetected}) · Loads:${report.testAdLoads} · Impr:${report.testImpressionEvents} · Fail:${report.adLoadingFailures} · Sec:${report.pageSectionsInspected} · JS:${report.jsErrors}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily)
            )
        }
    }
}
