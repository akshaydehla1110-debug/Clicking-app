package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.QaUiState
import com.example.ui.components.SectionHeader
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseError

@Composable
fun SetupDocsScreen(
    state: QaUiState,
    onToggleDarkTheme: () -> Unit,
    onToggleSafeMode: (Boolean) -> Unit,
    onToggleAdGuard: (Boolean) -> Unit,
    onResetMetrics: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Column {
                    Text("Setup & Safety Docs", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Companion full-stack runner & compliance rules",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Preferences
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SectionHeader(title = "Console Preferences")

                        SettingSwitchRow(
                            title = "Dark Console Theme",
                            subtitle = "High-contrast obsidian QA aesthetic",
                            icon = { Icon(Icons.Rounded.DarkMode, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(20.dp)) },
                            checked = state.darkTheme,
                            onCheckedChange = { onToggleDarkTheme() },
                            tag = "theme_switch"
                        )
                        SettingSwitchRow(
                            title = "Safe Test Mode (Default)",
                            subtitle = "Loads bundled mock ad HTML page instead of external sites",
                            icon = { Icon(Icons.Rounded.Shield, contentDescription = null, tint = EmeraldSuccess, modifier = Modifier.size(20.dp)) },
                            checked = state.safeTestMode,
                            onCheckedChange = onToggleSafeMode,
                            tag = "setup_safe_mode_switch"
                        )
                        SettingSwitchRow(
                            title = "Third-Party Ad Guard",
                            subtitle = "Blocks requests & clicks to external ad domains",
                            icon = { Icon(Icons.Rounded.Block, contentDescription = null, tint = RoseError, modifier = Modifier.size(20.dp)) },
                            checked = state.blockThirdPartyAds,
                            onCheckedChange = onToggleAdGuard,
                            tag = "setup_ad_guard_switch"
                        )

                        OutlinedButton(
                            onClick = onResetMetrics,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("reset_metrics_button"),
                            shape = MaterialTheme.shapes.small
                        ) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reset Cycle Counter & History")
                        }
                    }
                }
            }

            // Safety & Ethical QA Boundaries
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader(
                            title = "QA Safeguards & Prohibited Uses",
                            subtitle = "Enforced in both Android & FastAPI/Playwright codebases"
                        )

                        ComplianceRow(
                            allowed = true,
                            text = "Controlled tab open, configurable dwell timer, clean close & reopen QA loop."
                        )
                        ComplianceRow(
                            allowed = true,
                            text = "Local mock ad elements for verifying layout, visibility, and click guards."
                        )
                        ComplianceRow(
                            allowed = true,
                            text = "Authorized user-provided proxy lists with TCP reachability checks."
                        )
                        ComplianceRow(
                            allowed = false,
                            text = "No ad-click generation, click fraud, or automated clicks on real third-party ads."
                        )
                        ComplianceRow(
                            allowed = false,
                            text = "No CAPTCHA bypass, anti-detection evasion, or IP rotation to disguise ad traffic."
                        )
                        ComplianceRow(
                            allowed = false,
                            text = "No invented ProxyDB API endpoints — provide official API docs to integrate."
                        )
                    }
                }
            }

            // Companion Full-Stack Files Guide
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader(
                            title = "Companion Web + FastAPI + Playwright Stack",
                            subtitle = "Included in /fullstack/ inside the exported project"
                        )

                        CodeBlock(
                            label = "1. Backend (Python FastAPI + Playwright)",
                            code = """cd fullstack/backend
python -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
playwright install chromium
cp ../.env.example .env
uvicorn app.main:app --reload --port 8000"""
                        )

                        CodeBlock(
                            label = "2. Frontend (React + TypeScript + Vite)",
                            code = """cd fullstack/frontend
npm install
npm run dev"""
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(Icons.Rounded.Code, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(18.dp))
                            Text(
                                text = "ProxyDB Note: Configure PROXY_LIST_PATH or AUTHORIZED_PROXY_FEED_URL in .env. When you have official ProxyDB API documentation (base URL, auth header, response JSON), add the client inside backend/app/proxy_manager.py.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    icon: @Composable () -> Unit,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            icon()
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}

@Composable
private fun ComplianceRow(allowed: Boolean, text: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = if (allowed) Icons.Rounded.CheckCircleOutline else Icons.Rounded.Block,
            contentDescription = null,
            tint = if (allowed) EmeraldSuccess else RoseError,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun CodeBlock(label: String, code: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = CyanPrimary,
            fontWeight = FontWeight.Bold
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Text(
                text = code,
                modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
