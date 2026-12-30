package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material.icons.rounded.VpnLock
import com.example.data.SecurityGuards
import com.example.data.WebViewClickExecutor
import com.example.model.AdTestViewport
import com.example.model.QaUiState
import com.example.model.RecordedActionEvent
import com.example.ui.components.AdTestingSuitePanel
import com.example.ui.components.AutoAdTestStrip
import com.example.ui.components.AutonomousAgentCard
import com.example.ui.components.CentralAiBrainSection
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassPillBadge
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanPrimary
import com.example.vpn.VpnConnectionStatus
import com.example.vpn.VpnTunnelRouter
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseError
import com.example.ui.theme.VioletInfo
import kotlinx.coroutines.delay
import java.io.ByteArrayInputStream

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AgentScreen(
    state: QaUiState,
    onBackendUrlChange: (String) -> Unit,
    onPingBackend: () -> Unit,
    onAgentToggle: (Boolean) -> Unit,
    onAgentRefresh: () -> Unit,
    onAgentStart: (websiteUrl: String, loops: Int, maxSessions: Int, dwellSeconds: Int, parallelTabs: Int, useProxies: Boolean) -> Unit,
    onAgentTestSingleDevice: (websiteUrl: String) -> Unit,
    onAgentAction: (String) -> Unit,
    onToggleAdGuard: (Boolean) -> Unit,
    onToggleStagingTap: (Boolean) -> Unit,
    onStagingAdTap: (String) -> Unit,
    onAgentBrowserNote: (String, Int?) -> Unit,
    onBlockedAdRequest: (String) -> Unit,
    onPickProxyNow: () -> Unit,
    onStartLocalQa: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenProxies: () -> Unit,
    onRunCommand: (String) -> Unit,
    onClearCommandHistory: () -> Unit,
    onSelectorClickResult: (String) -> Unit,
    onToggleAiBrainMode: (Boolean) -> Unit,
    onTestAiIntegrations: () -> Unit,
    onRefreshAiState: () -> Unit,
    onConfirmAiTask: (String) -> Unit,
    onCancelAiTask: (String) -> Unit,
    onResumeAiTask: (String) -> Unit,
    onClearAiMemory: () -> Unit,
    onControlAiBrowser: (String) -> Unit = {},
    onToggleAgentLiveSelector: (Boolean) -> Unit = {},
    onUpdateAgentScrollStops: (List<Int>, Int) -> Unit = { _, _ -> },
    onAddAgentClickSelector: (String) -> Unit = {},
    onRemoveAgentClickSelector: (String) -> Unit = {},
    onAgentLiveActionRecorded: (RecordedActionEvent) -> Unit = {},
    onTestClickSelector: (String) -> Unit = {},
    onOpenVpn: () -> Unit = {},
    onAgentWebViewError: (String, String) -> Unit = { _, _ -> },
    onToggleAutoAdTest: (Boolean) -> Unit = {},
    onScanWebsiteAds: (String?) -> Unit = {},
    onTestWebsiteAds: (String?) -> Unit = {},
    onSelectAdTestViewport: (AdTestViewport) -> Unit = {},
    onAdTestUrlChange: (String) -> Unit = {},
    onClearAdTestHistory: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val currentBlockAds by rememberUpdatedState(state.blockThirdPartyAds)
    val currentSafeMode by rememberUpdatedState(state.safeTestMode)
    val currentStagingOrigin by rememberUpdatedState(state.stagingAdServerUrl)
    val currentOnBlocked by rememberUpdatedState(onBlockedAdRequest)
    val currentOnBrowserNote by rememberUpdatedState(onAgentBrowserNote)
    val currentOnAgentWebViewError by rememberUpdatedState(onAgentWebViewError)

    var pageProgress by remember { mutableFloatStateOf(0f) }
    var isWebLoading by remember { mutableStateOf(false) }
    var loadedWebUrl by remember { mutableStateOf("") }
    var detectedSections by remember { mutableIntStateOf(0) }
    var detectedAdContainers by remember { mutableIntStateOf(0) }
    var tappedInspectToken by remember { mutableIntStateOf(-1) }
    var commandInput by rememberSaveable { mutableStateOf("") }

    val agentWebView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadsImagesAutomatically = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportMultipleWindows(false)
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            CookieManager.getInstance().setAcceptCookie(true)
        }
    }

    LaunchedEffect(agentWebView, state.blockThirdPartyAds) {
        agentWebView.settings.javaScriptCanOpenWindowsAutomatically = !state.blockThirdPartyAds
        agentWebView.settings.mixedContentMode = if (state.blockThirdPartyAds) {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        } else {
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        runCatching {
            CookieManager.getInstance().setAcceptThirdPartyCookies(agentWebView, !state.blockThirdPartyAds)
        }
    }

    DisposableEffect(agentWebView) {
        agentWebView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                if (currentBlockAds && SecurityGuards.isBlockedAdRequest(reqUrl, currentStagingOrigin)) {
                    currentOnBlocked(reqUrl)
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        403,
                        "Blocked by QA Guard",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val nextUrl = request?.url?.toString() ?: return true
                if (!SecurityGuards.isSafeWebViewNavigation(
                        nextUrl,
                        allowSandboxAsset = currentSafeMode || nextUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL
                    )
                ) {
                    currentOnBlocked("Blocked unsafe agent navigation: $nextUrl")
                    return true
                }
                if (currentBlockAds && SecurityGuards.isBlockedAdRequest(nextUrl, currentStagingOrigin)) {
                    currentOnBlocked("Blocked outbound real ad click: $nextUrl")
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                isWebLoading = true
                if (!url.isNullOrBlank()) loadedWebUrl = url
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                isWebLoading = false
                if (!url.isNullOrBlank()) loadedWebUrl = url
                view?.evaluateJavascript(
                    """
                    (function() {
                      var secs = document.querySelectorAll('section, article, header, main, div.hero, div.metric').length;
                      var ads = document.querySelectorAll('[data-mock-ad="true"], [data-staging-test-ad="true"], [id*="ad"], [class*="ad-"]').length;
                      return secs + '|' + ads;
                    })();
                    """.trimIndent()
                ) { raw ->
                    val cleaned = raw?.trim('"', ' ') ?: ""
                    val parts = cleaned.split("|")
                    if (parts.size == 2) {
                        detectedSections = parts[0].toIntOrNull() ?: 0
                        detectedAdContainers = parts[1].toIntOrNull() ?: 0
                        currentOnBrowserNote(
                            "Viewed ${loadedWebUrl.ifBlank { "page" }} · $detectedSections sections · $detectedAdContainers ad containers",
                            null
                        )
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    isWebLoading = false
                    val code = error?.errorCode ?: -1
                    val desc = error?.description?.toString()?.takeIf { it.isNotBlank() } ?: "WebView load failed"
                    currentOnAgentWebViewError("net::$code ($desc)", request.url?.toString().orEmpty())
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                val code = errorResponse?.statusCode ?: 0
                if (request?.isForMainFrame == true && VpnTunnelRouter.isProxyHttpFailure(code, VpnTunnelRouter.activeProxyRule != null)) {
                    isWebLoading = false
                    currentOnAgentWebViewError(
                        "ERR_PROXY_CONNECTION_FAILED: Proxy returned HTTP $code",
                        request.url?.toString().orEmpty()
                    )
                }
            }
        }

        agentWebView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                pageProgress = newProgress / 100f
            }
        }

        onDispose {
            agentWebView.stopLoading()
            agentWebView.destroy()
        }
    }

    // Load target page whenever agent starts a loop, target URL changes, or Ad Guard reload triggers
    LaunchedEffect(state.agentActiveUrl, state.agentInspectToken, state.webViewReloadToken) {
        val target = state.agentActiveUrl
        if (SecurityGuards.isSafeWebViewNavigation(target, allowSandboxAsset = true)) {
            agentWebView.loadUrl(target)
        }
    }

    LaunchedEffect(isWebLoading, state.agentActiveUrl) {
        val target = state.agentActiveUrl
        if (isWebLoading && VpnTunnelRouter.activeProxyRule != null && !target.startsWith("file:///android_asset")) {
            delay(4_500L)
            if (isWebLoading && VpnTunnelRouter.activeProxyRule != null) {
                isWebLoading = false
                agentWebView.stopLoading()
                currentOnAgentWebViewError(
                    "ERR_PROXY_CONNECTION_FAILED: Relay timed out after 4.5s",
                    target
                )
            }
        }
    }

    LaunchedEffect(state.agentBackToken) {
        if (state.agentBackToken > 0 && agentWebView.canGoBack()) {
            agentWebView.goBack()
        }
    }

    LaunchedEffect(state.agentForwardToken) {
        if (state.agentForwardToken > 0 && agentWebView.canGoForward()) {
            agentWebView.goForward()
        }
    }

    LaunchedEffect(state.agentPendingTypeToken) {
        val sel = state.agentPendingTypeSelector
        val txt = state.agentPendingTypeText
        if (state.agentPendingTypeToken > 0 && !sel.isNullOrBlank() && txt != null) {
            val escSel = sel.replace("\\", "\\\\").replace("'", "\\'")
            val escTxt = txt.replace("\\", "\\\\").replace("'", "\\'")
            val typeJs = """
                (function() {
                  var q = '$escSel';
                  var v = '$escTxt';
                  var el = null;
                  try { el = document.querySelector(q); } catch(e) {}
                  if (!el) {
                    var needle = q.toLowerCase();
                    var fields = Array.from(document.querySelectorAll('input, textarea, select'));
                    el = fields.find(function(f) {
                      var lbl = (f.getAttribute('aria-label') || f.getAttribute('placeholder') || f.getAttribute('name') || f.id || '').toLowerCase();
                      return lbl === needle || lbl.indexOf(needle) !== -1;
                    });
                  }
                  if (!el) return 'not_found';
                  el.scrollIntoView({ behavior: 'smooth', block: 'center' });
                  el.focus();
                  el.value = v;
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                  return 'typed:' + (el.name || el.id || el.tagName.toLowerCase());
                })();
            """.trimIndent()
            agentWebView.evaluateJavascript(typeJs) { raw ->
                val res = raw?.trim('"', ' ').orEmpty()
                if (res.startsWith("typed:")) {
                    onSelectorClickResult("Filled <${res.removePrefix("typed:")}>")
                } else {
                    onSelectorClickResult("Input field not found for '$sel'")
                }
            }
        }
    }

    LaunchedEffect(state.agentPendingClickToken) {
        val rawSel = state.agentPendingSelectorClick
        if (state.agentPendingClickToken > 0 && !rawSel.isNullOrBlank()) {
            val isStaging = state.agentActiveUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL ||
                SecurityGuards.isAllowedStagingOrigin(state.agentActiveUrl, state.stagingAdServerUrl)
            val outcome = WebViewClickExecutor.performReliableClick(
                webView = agentWebView,
                rawSelector = rawSel,
                allowAdElements = !state.blockThirdPartyAds,
                isStagingFixture = isStaging
            )
            when {
                outcome.clicked -> onSelectorClickResult(outcome.detail)
                outcome.blockedAd -> {
                    onBlockedAdRequest("Blocked selector click on ad element: $rawSel")
                    onSelectorClickResult("Blocked third-party ad click for '$rawSel'")
                }
                else -> onSelectorClickResult("Element not found for '$rawSel'")
            }
        }
    }

    // Smooth auto-scroll & staging/mock-only test-ad interaction inside visible WebView
    LaunchedEffect(state.agentBrowserScrollPct, state.agentStatus.state, state.agentAllowStagingTap) {
        val pct = state.agentBrowserScrollPct.coerceIn(0, 100)
        val scrollJs = """
            (function() {
              var h = Math.max(document.body ? document.body.scrollHeight : 0, document.documentElement ? document.documentElement.scrollHeight : 0) - window.innerHeight;
              var targetY = Math.max(0, Math.round((h > 0 ? h : 480) * ($pct / 100.0)));
              window.scrollTo({ top: targetY, behavior: 'smooth' });
              var secs = document.querySelectorAll('section, article, header, main, div.hero, div.metric').length;
              var ads = document.querySelectorAll('[data-mock-ad="true"], [data-staging-test-ad="true"], [id*="ad"], [class*="ad-"], ins.adsbygoogle, iframe').length;
              return secs + '|' + ads;
            })();
        """.trimIndent()
        agentWebView.evaluateJavascript(scrollJs) { raw ->
            val cleaned = raw?.trim('"', ' ') ?: ""
            val parts = cleaned.split("|")
            if (parts.size == 2) {
                detectedSections = parts[0].toIntOrNull() ?: detectedSections
                detectedAdContainers = parts[1].toIntOrNull() ?: detectedAdContainers
            }
        }

        val currentUrl = state.agentActiveUrl
        val isStagingFixture = currentUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL ||
            SecurityGuards.isAllowedStagingOrigin(currentUrl, state.stagingAdServerUrl)

        if (state.agentAllowStagingTap &&
            state.agentStatus.state == "RUNNING" &&
            pct >= 55 &&
            tappedInspectToken != state.agentInspectToken
        ) {
            tappedInspectToken = state.agentInspectToken
            if (isStagingFixture) {
                val tapJs = """
                    (function() {
                      var btn = document.querySelector('#inspect-1, [data-staging-test-ad="true"], [data-mock-ad="true"] button');
                      if (btn) {
                        btn.scrollIntoView({ behavior: 'smooth', block: 'center' });
                        btn.click();
                        return btn.getAttribute('data-slot-id') || btn.id || 'qa-mock-slot';
                      }
                      return 'none';
                    })();
                """.trimIndent()
                agentWebView.evaluateJavascript(tapJs) { result ->
                    val slot = result?.trim('"', ' ').orEmpty()
                    if (slot.isNotBlank() && slot != "none" && slot != "null") {
                        onStagingAdTap(slot)
                    } else {
                        onStagingAdTap("staging-fixture-slot")
                    }
                }
            } else if (state.blockThirdPartyAds) {
                // Only record Ad Guard block when Block Third-Party Ads is actually ON
                onStagingAdTap("real-site-blocked-check")
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 110.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Hero Glass Header
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = VioletInfo
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(CyanPrimary.copy(alpha = 0.18f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.AutoAwesome,
                                        contentDescription = null,
                                        tint = CyanPrimary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Column {
                                    Text(
                                        text = "AI QA Agent",
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (state.isBackendLive) {
                                            "Remote FastAPI + Live Browser View"
                                        } else {
                                            "On-device live Browser View + Auto-Scroll"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (state.isBackendLive) EmeraldSuccess.copy(alpha = 0.22f) else CyanPrimary.copy(alpha = 0.22f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(if (state.isBackendLive) EmeraldSuccess else CyanPrimary)
                                    )
                                    Text(
                                        text = if (state.isBackendLive) "REMOTE LIVE" else "ONLINE",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (state.isBackendLive) EmeraldSuccess else CyanPrimary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onPickProxyNow,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("agent_pick_proxy_button"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                if (state.isPickingProxy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                } else {
                                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Pick Proxy Now")
                            }
                            FilledTonalButton(
                                onClick = onStartLocalQa,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("agent_local_qa_button"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Run Local QA")
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val vpn = state.vpnState
                            val vpnColor = when (vpn.connectionStatus) {
                                VpnConnectionStatus.CONNECTED -> EmeraldSuccess
                                VpnConnectionStatus.CONNECTING, VpnConnectionStatus.RECONNECTING -> CyanPrimary
                                VpnConnectionStatus.ERROR -> RoseError
                                VpnConnectionStatus.DISCONNECTED,
                                VpnConnectionStatus.PAUSED_WAITING_NETWORK,
                                VpnConnectionStatus.DISCONNECTING -> AmberWarning
                            }
                            GlassPillBadge(
                                text = "VPN: ${vpn.activeCountryFlag} ${vpn.connectionStatus.label}${vpn.publicIpInfo?.ipAddress?.let { " · $it" } ?: ""}",
                                accentColor = vpnColor,
                                leadingDot = true
                            )
                            OutlinedButton(
                                onClick = onOpenVpn,
                                modifier = Modifier.height(48.dp).testTag("agent_open_vpn_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.VpnLock, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("VPN Manager", style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        state.feedStatusMessage?.let { msg ->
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

            // QA Agent Command Box (Execute multi-step browser, tab, proxy & QA commands)
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = EmeraldSuccess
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
                                Icon(
                                    Icons.Rounded.Terminal,
                                    contentDescription = null,
                                    tint = EmeraldSuccess,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column {
                                    Text(
                                        text = "QA Agent Command Box",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "Give any QA command (open, new tab, scroll, pick proxy, inspect, start agent, stop)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (state.agentCommandHistory.isNotEmpty()) {
                                IconButton(
                                    onClick = onClearCommandHistory,
                                    modifier = Modifier.testTag("clear_command_history_button")
                                ) {
                                    Icon(
                                        Icons.Rounded.ClearAll,
                                        contentDescription = "Clear command output"
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = commandInput,
                                onValueChange = { commandInput = it },
                                label = { Text("Enter Command") },
                                placeholder = { Text("open https://example.com; scroll 75%; inspect") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        if (commandInput.isNotBlank()) {
                                            onRunCommand(commandInput)
                                            commandInput = ""
                                        }
                                    }
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("agent_command_input")
                            )
                            Button(
                                onClick = {
                                    if (commandInput.isNotBlank()) {
                                        onRunCommand(commandInput)
                                        commandInput = ""
                                    }
                                },
                                enabled = commandInput.isNotBlank(),
                                modifier = Modifier
                                    .height(52.dp)
                                    .testTag("agent_run_command_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                if (state.isRunningAgentCommand) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                } else {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.Send,
                                        contentDescription = "Run QA command",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                "Check Proxies" to "Check all saved proxies",
                                "Failed Sessions" to "Show me the last failed sessions",
                                "Run QA Lab" to "Run the QA lab",
                                "Fix Errors" to "Explain the errors and fix recoverable problems",
                                "Best Proxy (HI)" to "Best proxy pick kro",
                                "Open + Scroll" to "open https://example.com; scroll 75%; inspect",
                                "New Tab" to "new tab",
                                "Stop All" to "Stop everything"
                            ).forEach { (label, cmd) ->
                                FilterChip(
                                    selected = false,
                                    onClick = { onRunCommand(cmd) },
                                    label = { Text(label) },
                                    modifier = Modifier.height(48.dp)
                                )
                            }
                        }

                        if (state.agentCommandHistory.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    state.agentCommandHistory.takeLast(8).forEach { line ->
                                        val lineColor = when {
                                            line.contains("[BLOCKED]") || line.contains("[error]") -> RoseError
                                            line.contains("[ok]") || line.contains("[inspect]") -> EmeraldSuccess
                                            line.contains("[proxy]") -> CyanPrimary
                                            line.startsWith(">") -> MaterialTheme.colorScheme.onSurface
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                        Text(
                                            text = line,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                            color = lineColor,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Central AI Brain Orchestrator Panel
            item {
                CentralAiBrainSection(
                    state = state,
                    onToggleAiBrainMode = onToggleAiBrainMode,
                    onTestIntegrations = onTestAiIntegrations,
                    onRefreshAiState = onRefreshAiState,
                    onConfirmTask = onConfirmAiTask,
                    onCancelTask = onCancelAiTask,
                    onResumeTask = onResumeAiTask,
                    onClearMemory = onClearAiMemory,
                    onControlAiBrowser = onControlAiBrowser
                )
            }

            // Live Embedded Agent Browser View (Always visible when working in Agent tab)
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = CyanPrimary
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
                                Icon(
                                    Icons.Rounded.Visibility,
                                    contentDescription = null,
                                    tint = CyanPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column {
                                    Text(
                                        text = "Live Agent Browser View",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = if (state.agentActiveUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL) {
                                            "local://safe_qa_page.html"
                                        } else {
                                            state.agentActiveUrl
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = onOpenBrowser,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("agent_open_full_browser_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Full Browser", style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        // Telemetry pills: Scroll %, Detected Sections & Ad Containers, Ad Guard
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = CyanPrimary.copy(alpha = 0.18f)
                            ) {
                                Text(
                                    text = "Scroll: ${state.agentBrowserScrollPct}%",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = CyanPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = VioletInfo.copy(alpha = 0.18f)
                            ) {
                                Text(
                                    text = "Sections: $detectedSections · Ad Slots: $detectedAdContainers",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = CyanPrimary.copy(alpha = 0.16f)
                            ) {
                                Text(
                                    text = "Proxy: ${state.selectedProxy?.displayEndpoint ?: "Direct"}",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = CyanPrimary
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (state.blockThirdPartyAds) EmeraldSuccess.copy(alpha = 0.18f) else AmberWarning.copy(alpha = 0.22f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Shield,
                                        contentDescription = null,
                                        tint = if (state.blockThirdPartyAds) EmeraldSuccess else AmberWarning,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = if (state.blockThirdPartyAds) "Ad Guard: ON" else "Ad Filter: OFF",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (state.blockThirdPartyAds) EmeraldSuccess else AmberWarning,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        // Manual Block Third-Party Ads Switch synced across Console, Agent, Browser & DataStore
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Block Third-Party Ads",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (state.blockThirdPartyAds) {
                                            "Strict blocking ON · real ad requests & clicks blocked"
                                        } else {
                                            "Filter OFF in live WebView · staging TEST_CLICK synced"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = state.blockThirdPartyAds,
                                    onCheckedChange = onToggleAdGuard,
                                    modifier = Modifier.testTag("agent_ad_guard_switch")
                                )
                            }
                        }

                        if (isWebLoading) {
                            LinearProgressIndicator(
                                progress = { pageProgress },
                                modifier = Modifier.fillMaxWidth(),
                                color = CyanPrimary
                            )
                        }

                        // Embedded Live WebView Viewport
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(270.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                        ) {
                            AndroidView(
                                factory = { agentWebView },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("agent_live_webview")
                            )
                        }

                        // Live action bar + blocked ad counter
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = state.agentLiveActionNote,
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (state.blockThirdPartyAds) {
                                    "${state.totalBlockedAdRequests} blocked"
                                } else {
                                    "Ads Live"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = if (state.blockThirdPartyAds) AmberWarning else EmeraldSuccess,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Full Autonomous AI Agent Control Card (On-Device Online + LambdaTest)
            item {
                AutonomousAgentCard(
                    state = state,
                    onToggleEnabled = onAgentToggle,
                    onRefresh = onAgentRefresh,
                    onStart = onAgentStart,
                    onTestSingleDevice = onAgentTestSingleDevice,
                    onAction = onAgentAction,
                    onToggleStagingTap = onToggleStagingTap,
                    onToggleBlockThirdPartyAds = onToggleAdGuard,
                    onToggleLiveSelector = onToggleAgentLiveSelector,
                    onUpdateScrollStops = onUpdateAgentScrollStops,
                    onAddClickSelector = onAddAgentClickSelector,
                    onRemoveClickSelector = onRemoveAgentClickSelector,
                    onLiveActionRecorded = onAgentLiveActionRecorded,
                    onBlockedAdRequest = onBlockedAdRequest,
                    onTestClickSelector = onTestClickSelector,
                    onSyncBrowserUrl = { url -> onAgentBrowserNote("Agent live URL synced -> $url", null) },
                    onWebViewError = onAgentWebViewError
                )
            }

            // AI Website Ad Testing Automation (Agent Tab Deployment)
            item {
                AutoAdTestStrip(
                    state = state,
                    activePageUrl = state.agentActiveUrl,
                    tagPrefix = "agent",
                    onToggleAutoAdTest = onToggleAutoAdTest,
                    onTestAdsNow = onTestWebsiteAds,
                    onScanAdsNow = onScanWebsiteAds,
                    onSelectViewport = onSelectAdTestViewport
                )
            }

            item {
                AdTestingSuitePanel(
                    state = state,
                    onUrlChange = onAdTestUrlChange,
                    onSelectViewport = onSelectAdTestViewport,
                    onToggleAutoAdTest = onToggleAutoAdTest,
                    onScanAds = onScanWebsiteAds,
                    onTestAds = onTestWebsiteAds,
                    onClearHistory = onClearAdTestHistory,
                    tagPrefix = "agent_ad_suite"
                )
            }

            // Live FastAPI Backend Connection Glass Card
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tintColor = if (state.isBackendLive) EmeraldSuccess else CyanPrimary
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (state.isBackendLive) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                                contentDescription = null,
                                tint = if (state.isBackendLive) EmeraldSuccess else CyanPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Remote Cloud Backend (Optional)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Agent works online right on this device. Optionally connect your hosted FastAPI server (Dockerfile / render.yaml) for LambdaTest real devices.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        OutlinedTextField(
                            value = state.ltBackendUrl,
                            onValueChange = onBackendUrlChange,
                            label = { Text("Backend Base URL") },
                            placeholder = { Text("http://10.0.2.2:8000") },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("backend_url_input")
                        )

                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                "Emulator" to "http://10.0.2.2:8000",
                                "Localhost" to "http://127.0.0.1:8000"
                            ).forEach { (label, preset) ->
                                FilterChip(
                                    selected = state.ltBackendUrl.trim().trimEnd('/') == preset,
                                    onClick = { onBackendUrlChange(preset) },
                                    label = { Text(label) },
                                    modifier = Modifier.height(48.dp)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onPingBackend,
                                enabled = !state.isPingingBackend,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("ping_backend_button"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                if (state.isPingingBackend) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                } else {
                                    Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Check Live Backend")
                            }
                            OutlinedButton(
                                onClick = onOpenProxies,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("agent_open_proxies_button"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Proxies")
                            }
                        }

                        state.backendLiveStatus?.let { status ->
                            Text(
                                text = status,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = if (state.isBackendLive) EmeraldSuccess else MaterialTheme.colorScheme.onSurfaceVariant,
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
