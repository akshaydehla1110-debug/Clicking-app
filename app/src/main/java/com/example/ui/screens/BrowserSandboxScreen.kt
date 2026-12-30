package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.SecurityGuards
import com.example.model.AdTestViewport
import com.example.model.QaTabRecord
import com.example.model.QaUiState
import com.example.ui.components.AutoAdTestStrip
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseError
import com.example.vpn.VpnConnectionStatus
import com.example.vpn.VpnCountryCatalog
import com.example.vpn.VpnTunnelRouter
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.delay
import java.io.ByteArrayInputStream

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserSandboxScreen(
    state: QaUiState,
    onPageLoaded: (Long, String?) -> Unit,
    onWebViewError: (String) -> Unit,
    onBlockedAdRequest: (String) -> Unit,
    onConsoleMessage: (String) -> Unit,
    onNewTab: () -> Unit,
    onSelectTab: (Int) -> Unit,
    onCloseTab: (Int) -> Unit,
    onToggleTabGrid: (Boolean) -> Unit,
    onNavigateUrl: (String) -> String?,
    onPauseMultiTabQueue: () -> Unit = {},
    onResumeMultiTabQueue: () -> Unit = {},
    onStopMultiTabQueue: () -> Unit = {},
    onToggleAutoAdTest: (Boolean) -> Unit = {},
    onTestWebsiteAds: (String?) -> Unit = {},
    onScanWebsiteAds: (String?) -> Unit = {},
    onSelectAdTestViewport: (AdTestViewport) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val currentBlockAds by rememberUpdatedState(state.blockThirdPartyAds)
    val currentSafeMode by rememberUpdatedState(state.safeTestMode)
    val currentStagingOrigin by rememberUpdatedState(state.stagingAdServerUrl)
    val currentOnPageLoaded by rememberUpdatedState(onPageLoaded)
    val currentOnError by rememberUpdatedState(onWebViewError)
    val currentOnBlocked by rememberUpdatedState(onBlockedAdRequest)
    val currentOnConsole by rememberUpdatedState(onConsoleMessage)

    val selectedManualTab = remember(state.openTabs, state.selectedOpenTabId) {
        state.openTabs.firstOrNull { it.tabId == state.selectedOpenTabId } ?: state.openTabs.firstOrNull()
    }

    val effectiveUrl = remember(state.activeTab, selectedManualTab, state.safeTestMode, state.targetUrl) {
        when {
            state.activeTab != null -> state.activeTab.url
            selectedManualTab != null -> selectedManualTab.url
            state.safeTestMode -> SecurityGuards.SAFE_SANDBOX_ASSET_URL
            else -> SecurityGuards.validateTargetUrl(state.targetUrl).normalizedUrl
                ?: SecurityGuards.SAFE_SANDBOX_ASSET_URL
        }
    }

    var addressInput by remember(effectiveUrl) {
        mutableStateOf(
            if (effectiveUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL) "local://safe_qa_page.html"
            else effectiveUrl
        )
    }
    var addressError by remember { mutableStateOf<String?>(null) }
    var pageProgress by remember { mutableFloatStateOf(0f) }
    var isLoading by remember { mutableStateOf(false) }
    var pageStartTime by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var reloadCounter by remember { mutableStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }

    val webView = remember {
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

    LaunchedEffect(webView, state.blockThirdPartyAds) {
        webView.settings.javaScriptCanOpenWindowsAutomatically = !state.blockThirdPartyAds
        webView.settings.mixedContentMode = if (state.blockThirdPartyAds) {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        } else {
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        runCatching {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, !state.blockThirdPartyAds)
        }
    }

    DisposableEffect(webView) {
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                if (currentBlockAds && SecurityGuards.isBlockedAdRequest(reqUrl, currentStagingOrigin)) {
                    currentOnBlocked(reqUrl)
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked by QA Guard", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val nextUrl = request?.url?.toString() ?: return true
                if (!SecurityGuards.isSafeWebViewNavigation(nextUrl, allowSandboxAsset = currentSafeMode || nextUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL)) {
                    currentOnBlocked("Blocked unsafe navigation scheme: $nextUrl")
                    return true
                }
                if (currentBlockAds && SecurityGuards.isBlockedAdRequest(nextUrl, currentStagingOrigin)) {
                    currentOnBlocked("Blocked outbound ad click: $nextUrl")
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                isLoading = true
                pageStartTime = System.currentTimeMillis()
                canGoBack = view?.canGoBack() ?: false
                canGoForward = view?.canGoForward() ?: false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                isLoading = false
                canGoBack = view?.canGoBack() ?: false
                canGoForward = view?.canGoForward() ?: false
                val elapsed = (System.currentTimeMillis() - pageStartTime).coerceAtLeast(1L)
                currentOnPageLoaded(elapsed, view?.title)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    isLoading = false
                    val code = error?.errorCode ?: -1
                    val desc = error?.description?.toString()?.takeIf { it.isNotBlank() } ?: "Load failed"
                    currentOnError("WebView net::$code ($desc)")
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                val code = errorResponse?.statusCode ?: 0
                if (request?.isForMainFrame == true && VpnTunnelRouter.isProxyHttpFailure(code, VpnTunnelRouter.activeProxyRule != null)) {
                    isLoading = false
                    currentOnError("ERR_PROXY_CONNECTION_FAILED: Proxy returned HTTP $code for ${request.url}")
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                pageProgress = newProgress / 100f
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                consoleMessage?.message()?.let { currentOnConsole(it) }
                return true
            }
        }

        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }

    LaunchedEffect(effectiveUrl, state.webViewReloadToken, reloadCounter) {
        if (SecurityGuards.isSafeWebViewNavigation(effectiveUrl, allowSandboxAsset = true)) {
            webView.loadUrl(effectiveUrl)
        }
    }

    LaunchedEffect(isLoading, effectiveUrl) {
        if (isLoading && VpnTunnelRouter.activeProxyRule != null && !effectiveUrl.startsWith("file:///android_asset")) {
            delay(4_500L)
            if (isLoading && VpnTunnelRouter.activeProxyRule != null) {
                isLoading = false
                webView.stopLoading()
                currentOnError("ERR_PROXY_CONNECTION_FAILED: Relay timed out after 4.5s")
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Browser Chrome: Tab Strip + Navigation & Address Bar (Translucent Liquid Glass)
        Surface(
            color = Color(0x9E0B1324),
            border = BorderStroke(1.dp, Color(0x38FFFFFF))
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Horizontal Browser Tab Strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 4.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        state.openTabs.forEach { tab ->
                            val isSelected = tab.tabId == selectedManualTab?.tabId && state.activeTab == null
                            BrowserTabPill(
                                tab = tab,
                                isSelected = isSelected,
                                onSelect = { onSelectTab(tab.tabId) },
                                onClose = { onCloseTab(tab.tabId) }
                            )
                        }
                        state.activeTab?.let { cycleTab ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = EmeraldContainer,
                                border = BorderStroke(1.dp, EmeraldSuccess.copy(alpha = 0.6f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(Icons.Rounded.Tab, contentDescription = null, tint = EmeraldSuccess, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = "Cycle #${cycleTab.tabId} · ${cycleTab.lifecycleState.label}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EmeraldOnContainer,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    IconButton(
                        onClick = onNewTab,
                        modifier = Modifier.testTag("new_browser_tab_button")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Open new QA tab", tint = CyanPrimary)
                    }
                }

                // Navigation Toolbar + Address Bar + Tab Grid Toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { if (webView.canGoBack()) webView.goBack() },
                        enabled = canGoBack && !state.isTabGridVisible,
                        modifier = Modifier.testTag("browser_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", modifier = Modifier.size(18.dp))
                    }

                    IconButton(
                        onClick = { if (webView.canGoForward()) webView.goForward() },
                        enabled = canGoForward && !state.isTabGridVisible,
                        modifier = Modifier.testTag("browser_forward_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Forward", modifier = Modifier.size(18.dp))
                    }

                    // Address input pill
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.Shield,
                            contentDescription = "Ad guard active",
                            tint = if (effectiveUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL) EmeraldSuccess else CyanPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        BasicTextField(
                            value = addressInput,
                            onValueChange = {
                                addressInput = it
                                addressError = null
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.labelMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(CyanPrimary),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go
                            ),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    addressError = onNavigateUrl(addressInput)
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("browser_address_input")
                        )
                    }

                    IconButton(
                        onClick = {
                            addressError = onNavigateUrl(addressInput)
                            if (addressError == null) reloadCounter++
                        },
                        modifier = Modifier.testTag("sandbox_reload_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Reload QA tab", modifier = Modifier.size(18.dp))
                    }

                    // Tab Count Grid Switcher Button
                    IconButton(
                        onClick = { onToggleTabGrid(!state.isTabGridVisible) },
                        modifier = Modifier.testTag("tab_grid_toggle_button")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (state.isTabGridVisible) CyanPrimary.copy(alpha = 0.22f)
                                    else MaterialTheme.colorScheme.surfaceContainerHigh
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = state.openTabs.size.coerceAtMost(99).toString(),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = if (state.isTabGridVisible) CyanPrimary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                addressError?.let { err ->
                    Text(
                        text = err,
                        color = RoseError,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                    )
                }

                if (isLoading && !state.isTabGridVisible) {
                    LinearProgressIndicator(
                        progress = { pageProgress },
                        modifier = Modifier.fillMaxWidth(),
                        color = CyanPrimary
                    )
                }

                if (state.multiTabQueueStatus.isRunning) {
                    val q = state.multiTabQueueStatus
                    Surface(
                        color = EmeraldContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Cycle #${q.currentCycleNumber} · ${q.currentActionLabel}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = EmeraldOnContainer,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Button(
                                    onClick = if (q.isPaused) onResumeMultiTabQueue else onPauseMultiTabQueue,
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text(if (q.isPaused) "Resume" else "Pause", style = MaterialTheme.typography.labelSmall)
                                }
                                Button(
                                    onClick = onStopMultiTabQueue,
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text("Stop", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }

                // Compact Ad Testing Automation bar inside Browser tab
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        onClick = { onToggleAutoAdTest(!state.autoAdTestEnabled) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (state.autoAdTestEnabled) EmeraldContainer else Color(0x440D1628),
                        border = BorderStroke(
                            1.dp,
                            if (state.autoAdTestEnabled) EmeraldSuccess else Color(0x38FFFFFF)
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("browser_auto_ad_test_chip")
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (state.autoAdTestEnabled) "Auto Ad Test: ON" else "Auto Ad Test: OFF",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.autoAdTestEnabled) EmeraldOnContainer else MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Button(
                        onClick = { onTestWebsiteAds(effectiveUrl) },
                        enabled = !state.isScanningAds && !state.isTestingAds,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("browser_test_ads_button"),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = if (state.isTestingAds) "Testing Ads..." else "Test Ads",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    state.latestAdTestReport?.let { rep ->
                        Text(
                            text = "P:${rep.passedCount} F:${rep.failedCount} Q:${rep.pendingCount}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = if (rep.failedCount > 0) RoseError else EmeraldSuccess,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Main Area: Either Browser Tab Grid Switcher OR Live WebView
        Box(modifier = Modifier.weight(1f)) {
            if (state.isTabGridVisible) {
                BrowserTabGridView(
                    openTabs = state.openTabs,
                    selectedTabId = selectedManualTab?.tabId,
                    activeCycleTab = state.activeTab,
                    historyTabs = state.tabHistory,
                    onSelectTab = onSelectTab,
                    onCloseTab = onCloseTab,
                    onNewTab = onNewTab
                )
            } else {
                AndroidView(
                    factory = { webView },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("sandbox_webview")
                )
            }
        }

        // Bottom Telemetry Footer (VPN + Proxy + Ad Guard)
        val activeTabProxy = state.activeTab?.proxyUsed
            ?: selectedManualTab?.proxyUsed
            ?: state.selectedProxy?.displayEndpoint
        val activeTabCountry = state.activeTab?.vpnCountryCode
            ?: selectedManualTab?.vpnCountryCode
            ?: state.vpnState.publicIpInfo?.countryCode
            ?: state.vpnState.selectedCountryCode
        Surface(
            color = Color(0xAA0B1324),
            border = BorderStroke(1.dp, Color(0x38FFFFFF))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState())
                ) {
                    val vpnUp = state.vpnState.connectionStatus == VpnConnectionStatus.CONNECTED
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (vpnUp) EmeraldContainer else Color(0x441E293B)
                    ) {
                        val flag = activeTabCountry?.let { VpnCountryCatalog.flagEmoji(it) } ?: "🌐"
                        Text(
                            text = if (vpnUp) "$flag VPN ${state.vpnState.publicIpInfo?.ipAddress ?: activeTabCountry ?: "ON"}" else "$flag VPN OFF",
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = if (vpnUp) EmeraldOnContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (effectiveUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL || state.blockThirdPartyAds) {
                            EmeraldContainer
                        } else {
                            AmberWarning.copy(alpha = 0.22f)
                        }
                    ) {
                        Text(
                            text = when {
                                effectiveUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL -> "SAFE SANDBOX"
                                state.blockThirdPartyAds -> "AD GUARD ON"
                                else -> "AD FILTER OFF"
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (effectiveUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL || state.blockThirdPartyAds) {
                                EmeraldOnContainer
                            } else {
                                AmberWarning
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = CyanPrimary.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = if (activeTabProxy != null) "Proxy: $activeTabProxy" else "Direct",
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = CyanPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    (state.activeTab?.loadDurationMs ?: selectedManualTab?.loadDurationMs)?.let { ms ->
                        Text(
                            text = "${ms}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanPrimary
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Block, contentDescription = null, tint = AmberWarning, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${state.totalBlockedAdRequests}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserTabPill(
    tab: QaTabRecord,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit
) {
    val label = tab.title.ifBlank {
        if (tab.isSafeSandbox) "Sandbox #${tab.tabId}" else tab.url.substringAfter("://").substringBefore("/")
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            width = 1.dp,
            color = if (isSelected) CyanPrimary.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clickable(onClick = onSelect)
                .padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (tab.isSafeSandbox) Icons.Rounded.Shield else Icons.Rounded.Language,
                contentDescription = null,
                tint = if (isSelected) CyanPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label.take(16),
                style = MaterialTheme.typography.labelMedium,
                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(onClick = onClose)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "Close tab ${tab.tabId}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun BrowserTabGridView(
    openTabs: List<QaTabRecord>,
    selectedTabId: Int?,
    activeCycleTab: QaTabRecord?,
    historyTabs: List<QaTabRecord>,
    onSelectTab: (Int) -> Unit,
    onCloseTab: (Int) -> Unit,
    onNewTab: () -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 156.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("browser_tab_grid"),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 108.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.GridView, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Open Tabs (${openTabs.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Button(
                    onClick = onNewTab,
                    modifier = Modifier.testTag("grid_new_tab_button"),
                    shape = MaterialTheme.shapes.small,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New Tab", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        if (activeCycleTab != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = EmeraldContainer.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, EmeraldSuccess.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Tab, contentDescription = null, tint = EmeraldSuccess, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Active QA Loop Tab #${activeCycleTab.tabId} (${activeCycleTab.lifecycleState.label})",
                                style = MaterialTheme.typography.labelMedium,
                                color = EmeraldOnContainer,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (activeCycleTab.isSafeSandbox) "local://safe_qa_page.html" else activeCycleTab.url,
                                style = MaterialTheme.typography.labelSmall,
                                color = EmeraldOnContainer.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        items(openTabs, key = { it.tabId }) { tab ->
            val isSelected = tab.tabId == selectedTabId
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tab_card_${tab.tabId}"),
                onClick = { onSelectTab(tab.tabId) },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    width = if (isSelected) 1.5.dp else 1.dp,
                    color = if (isSelected) CyanPrimary else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Column {
                    // Card top header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(start = 10.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (tab.isSafeSandbox) Icons.Rounded.Shield else Icons.Rounded.Language,
                            contentDescription = null,
                            tint = if (tab.isSafeSandbox) EmeraldSuccess else CyanPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = tab.title.ifBlank { "Tab #${tab.tabId}" },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { onCloseTab(tab.tabId) }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close tab", modifier = Modifier.size(16.dp))
                        }
                    }

                    // Card preview body
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (tab.isSafeSandbox) "local://safe_qa_page.html" else tab.url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Proxy: ${tab.proxyUsed ?: "Direct"}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = CyanPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                            ) {
                                Text(
                                    text = if (isSelected) "ACTIVE" else "READY",
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) CyanPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            tab.loadDurationMs?.let { ms ->
                                Text(
                                    text = "${ms}ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CyanPrimary
                                )
                            }
                        }
                    }
                }
            }
        }

        if (historyTabs.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    Text(
                        text = "Recently Closed (${historyTabs.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            items(historyTabs.take(10), key = { "hist_${it.tabId}_${it.closedAtMs}" }) { closed ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "Tab #${closed.tabId} · CLOSED",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (closed.isSafeSandbox) "local://safe_qa_page.html" else closed.url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        closed.loadDurationMs?.let { ms ->
                            Text(
                                text = "Load ${ms}ms · ${closed.blockedRequests} blocked",
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}
