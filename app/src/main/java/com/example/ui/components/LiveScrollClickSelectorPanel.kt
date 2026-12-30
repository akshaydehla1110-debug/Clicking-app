package com.example.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdsClick
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.AdSectionDetectorJs
import com.example.data.SecurityGuards
import com.example.data.WebViewClickExecutor
import com.example.model.AutomationActionType
import com.example.model.RecordedActionEvent
import com.example.model.SelectorType
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseContainer
import com.example.ui.theme.RoseError
import com.example.ui.theme.RoseOnContainer
import com.example.ui.theme.VioletInfo
import com.example.vpn.VpnTunnelRouter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt

private data class DiscoveredClickTarget(
    val label: String,
    val kind: String,
    val selector: String,
    val xyFallback: String
)

/**
 * Effortless interactive live website Scroll & Click selector shared by Console & Agent.
 * Supports:
 * 1. Pick Mode: Tap any element in the preview to capture & highlight WITHOUT navigating away.
 * 2. Scan Page Buttons/Links: 1-tap list of all visible buttons, links, CTAs, and ad frames.
 * 3. Pin X/Y Visual Target: Tap anywhere on screen (even cross-origin iframes/canvas) to save xy:X%,Y%.
 * 4. Browse Mode: Interact/scroll/dismiss banners freely.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun InlineLiveScrollClickSelector(
    title: String,
    initialUrl: String,
    scrollDepthPct: Int,
    scrollDistancePx: Int,
    clickSelector: String,
    lastNote: String?,
    blockThirdPartyAds: Boolean,
    stagingOrigin: String,
    reloadTrigger: Int,
    onLoadUrl: (String) -> Unit,
    onScrollConfigChange: (depthPct: Int, distancePx: Int) -> Unit,
    onClickSelectorChange: (String) -> Unit,
    onActionRecorded: (RecordedActionEvent) -> Unit,
    onBlockedAd: (String) -> Unit,
    onWebViewError: (String, String) -> Unit = { _, _ -> },
    onApplyAndRun: (() -> Unit)? = null,
    runButtonLabel: String = "Sync & Run",
    tagPrefix: String = "inline_selector",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl) }
    var webLoaded by remember { mutableStateOf(false) }
    var isWebLoading by remember { mutableStateOf(false) }
    var webLoadError by remember { mutableStateOf<String?>(null) }
    var lastTs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var previewTestFeedback by remember { mutableStateOf<String?>(null) }
    var pickerMode by remember { mutableStateOf("PICK") } // PICK | PIN | BROWSE
    var pinXPct by remember { mutableFloatStateOf(-1f) }
    var pinYPct by remember { mutableFloatStateOf(-1f) }
    var discoveredTargets by remember { mutableStateOf<List<DiscoveredClickTarget>>(emptyList()) }

    val currentBlockAds by rememberUpdatedState(blockThirdPartyAds)
    val currentStagingOrigin by rememberUpdatedState(stagingOrigin)
    val currentOnActionRecorded by rememberUpdatedState(onActionRecorded)
    val currentOnBlockedAd by rememberUpdatedState(onBlockedAd)
    val currentOnWebViewError by rememberUpdatedState(onWebViewError)
    val currentPickerMode by rememberUpdatedState(pickerMode)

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

            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
        }
    }

    fun scanVisibleClickables() {
        if (!webLoaded) return
        webView.evaluateJavascript(SCAN_CLICKABLES_JS) { raw ->
            val unquoted = if (raw != null && raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                runCatching { JSONObject("{\"v\":$raw}").getString("v") }.getOrElse { raw.trim('"') }
            } else {
                raw ?: "[]"
            }
            val parsed = runCatching {
                val arr = JSONArray(unquoted)
                buildList {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val sel = item.optString("selector", "").trim()
                        val xy = item.optString("xy", "").trim()
                        val label = item.optString("label", "").trim().ifBlank { sel.ifBlank { xy } }
                        val kind = item.optString("kind", "BTN")
                        if (sel.isNotBlank() || xy.isNotBlank()) {
                            add(
                                DiscoveredClickTarget(
                                    label = label,
                                    kind = kind,
                                    selector = sel.ifBlank { xy },
                                    xyFallback = xy
                                )
                            )
                        }
                    }
                }
            }.getOrDefault(emptyList())
            discoveredTargets = parsed
            previewTestFeedback = if (parsed.isNotEmpty()) {
                "Found ${parsed.size} clickable buttons/links — tap any chip below to select."
            } else {
                "No visible DOM buttons found — use 'Pin X/Y' to tap any visual banner or iframe!"
            }
        }
    }

    suspend fun scanAndClickAllAdSections() {
        if (!webLoaded) return
        previewTestFeedback = "Scanning full page for all ad sections..."
        for (pct in listOf(0.45f, 0.88f, 0.0f)) {
            withContext(Dispatchers.Main) {
                webView.evaluateJavascript(
                    "window.scrollTo(0, Math.round(Math.max(0, document.documentElement.scrollHeight - window.innerHeight) * $pct));",
                    null
                )
            }
            delay(180L)
        }
        val jsDeferred = CompletableDeferred<String>()
        withContext(Dispatchers.Main) {
            webView.evaluateJavascript(AdSectionDetectorJs.DETECT_ALL_ADS_JS) { raw ->
                val unquoted = if (raw != null && raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                    runCatching { JSONObject("{\"v\":$raw}").getString("v") }.getOrElse { raw.trim('"') }
                } else {
                    raw ?: "[]"
                }
                jsDeferred.complete(unquoted)
            }
        }
        val rawArr = withTimeoutOrNull(4500L) { jsDeferred.await() } ?: "[]"
        val arr = runCatching { JSONArray(rawArr) }.getOrNull() ?: JSONArray()
        if (arr.length() == 0) {
            previewTestFeedback = "No ad sections detected on page — try 'Pin X/Y' or open a page with ad containers."
            return
        }

        val adTargets = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val sel = obj.optString("clickableSelector", "").ifBlank { obj.optString("containerSelector", "") }
                val label = obj.optString("title", "").ifBlank { obj.optString("slotId", "Ad #${i + 1}") }
                if (sel.isNotBlank()) {
                    add(DiscoveredClickTarget(label = label, kind = "AD", selector = sel, xyFallback = ""))
                }
            }
        }
        discoveredTargets = (adTargets + discoveredTargets.filter { it.kind != "AD" }).take(28)
        onClickSelectorChange("ALL")

        val isStaging = urlInput.trim().equals("local://safe_qa_page.html", ignoreCase = true) ||
            urlInput.contains("127.0.0.1") ||
            urlInput.contains("localhost") ||
            urlInput.contains("/ad-testing/sandbox") ||
            SecurityGuards.isAllowedStagingOrigin(urlInput, currentStagingOrigin)

        var clickedCount = 0
        var guardedCount = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val sel = obj.optString("clickableSelector", "").ifBlank { obj.optString("containerSelector", "") }
            val containerSel = obj.optString("containerSelector", sel)
            val destUrl = obj.optString("destinationUrl", "").trim()
            val slotIsMock = obj.optBoolean("isMock", false)
            val isThirdParty = destUrl.isNotBlank() &&
                SecurityGuards.isBlockedAdRequest(destUrl, currentStagingOrigin)

            // Highlight every detected ad box in amber/cyan
            if (containerSel.isNotBlank()) {
                val esc = JSONObject.quote(containerSel)
                withContext(Dispatchers.Main) {
                    webView.evaluateJavascript(
                        "(function(){try{var e=document.querySelector($esc);if(e){e.style.outline='2px solid #f59e0b';}}catch(err){}})();",
                        null
                    )
                }
            }

            if ((isStaging || slotIsMock) && !isThirdParty && sel.isNotBlank()) {
                val outcome = WebViewClickExecutor.performReliableClick(
                    webView = webView,
                    rawSelector = sel,
                    allowAdElements = !currentBlockAds || isStaging || slotIsMock,
                    isStagingFixture = true
                )
                if (outcome.clicked) clickedCount++
                delay(240L)
            } else {
                guardedCount++
            }
        }

        previewTestFeedback = buildString {
            append("Detected ${arr.length()} ad section(s): ")
            append("$clickedCount clicked")
            if (guardedCount > 0) append(", $guardedCount live ad(s) verified safely (IVT guard)")
        }
    }

    LaunchedEffect(webView, blockThirdPartyAds, webLoaded) {
        webView.settings.javaScriptCanOpenWindowsAutomatically = !blockThirdPartyAds
        webView.settings.mixedContentMode = if (blockThirdPartyAds) {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        } else {
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        runCatching {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, !blockThirdPartyAds)
        }
        if (webLoaded) {
            webView.evaluateJavascript("window.__tpBlockAds = ${if (blockThirdPartyAds) "true" else "false"};", null)
        }
    }

    LaunchedEffect(pickerMode, webLoaded) {
        if (webLoaded) {
            webView.evaluateJavascript("window.__tpPickerMode = '$pickerMode';", null)
        }
    }

    // Load-stall watchdog: if Chromium hangs on a slow free relay for >4.5s, fall back to Direct and reload cleanly
    LaunchedEffect(isWebLoading, urlInput) {
        if (isWebLoading && VpnTunnelRouter.activeProxyRule != null) {
            delay(4500L)
            if (isWebLoading && VpnTunnelRouter.activeProxyRule != null) {
                isWebLoading = false
                webLoadError = "Relay stalled — switched WebView to Direct & retrying"
                VpnTunnelRouter.suspendWebViewProxyFallback(lockForSession = true) {
                    currentOnWebViewError("ERR_TIMED_OUT: Relay stalled", urlInput)
                    val resolved = resolveSelectorUrl(urlInput)
                    if (resolved != null) {
                        webView.stopLoading()
                        webView.loadUrl(resolved)
                    }
                }
            }
        }
    }

    val bridge = remember {
        object {
            @JavascriptInterface
            fun onRecordedEvent(jsonStr: String) {
                runCatching {
                    val obj = JSONObject(jsonStr)
                    val kind = obj.optString("kind", "")
                    val now = System.currentTimeMillis()
                    val elapsed = (now - lastTs).coerceIn(300L, 4500L)
                    lastTs = now
                    when (kind) {
                        "SCROLL" -> {
                            val dist = obj.optInt("distancePx", 0)
                            val fromY = obj.optInt("fromY", 0)
                            val toY = obj.optInt("toY", 0)
                            val dir = obj.optString("direction", "DOWN")
                            if (dist >= 20) {
                                currentOnActionRecorded(
                                    RecordedActionEvent(
                                        actionType = if (dir == "UP") AutomationActionType.SCROLL_UP else AutomationActionType.SCROLL_DOWN,
                                        scrollDistancePx = dist,
                                        scrollFromY = fromY,
                                        scrollToY = toY,
                                        delayMs = elapsed
                                    )
                                )
                            }
                        }
                        "CLICK" -> {
                            val isBlockedAd = obj.optBoolean("isBlockedAdElement", false) && currentBlockAds
                            val elementId = obj.optString("elementId", "").trim()
                            val cssSelector = obj.optString("cssSelector", "").trim()
                            val xpath = obj.optString("xpath", "").trim()
                            val textContent = obj.optString("textContent", "").trim()
                            val href = obj.optString("href", "").trim()
                            if (isBlockedAd) {
                                currentOnBlockedAd("Blocked third-party ad click in live selector: ${href.ifBlank { cssSelector }}")
                                currentOnActionRecorded(
                                    RecordedActionEvent(
                                        actionType = AutomationActionType.CLICK_ELEMENT,
                                        elementText = textContent,
                                        isBlockedAd = true
                                    )
                                )
                            } else {
                                val (selType, selVal) = when {
                                    elementId.isNotBlank() -> SelectorType.ID to "#$elementId"
                                    cssSelector.isNotBlank() -> SelectorType.CSS to cssSelector
                                    xpath.isNotBlank() -> SelectorType.XPATH to xpath
                                    else -> SelectorType.CSS to textContent
                                }
                                if (selVal.isNotBlank()) {
                                    currentOnActionRecorded(
                                        RecordedActionEvent(
                                            actionType = AutomationActionType.CLICK_ELEMENT,
                                            selectorType = selType,
                                            selectorValue = selVal,
                                            elementText = textContent,
                                            delayMs = elapsed
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    DisposableEffect(webView) {
        webView.addJavascriptInterface(bridge, "TabPulseRecorder")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                if (currentBlockAds && SecurityGuards.isBlockedAdRequest(reqUrl, currentStagingOrigin)) {
                    currentOnBlockedAd(reqUrl)
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked by QA Guard", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val nextUrl = request?.url?.toString() ?: return true
                if (!SecurityGuards.isSafeWebViewNavigation(nextUrl, allowSandboxAsset = nextUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL)) {
                    currentOnBlockedAd("Blocked unsafe URL: $nextUrl")
                    return true
                }
                if (currentBlockAds && SecurityGuards.isBlockedAdRequest(nextUrl, currentStagingOrigin)) {
                    currentOnBlockedAd("Blocked third-party ad click navigation: $nextUrl")
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                isWebLoading = true
                webLoadError = null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                isWebLoading = false
                webLoadError = null
                webLoaded = true
                view?.evaluateJavascript(
                    "window.__tpBlockAds = ${if (currentBlockAds) "true" else "false"}; window.__tpPickerMode = '$currentPickerMode';",
                    null
                )
                view?.evaluateJavascript(INLINE_RECORDER_JS, null)
                scanVisibleClickables()
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    isWebLoading = false
                    val code = error?.errorCode ?: -1
                    val desc = error?.description?.toString()?.takeIf { it.isNotBlank() } ?: "Page load error"
                    webLoadError = desc
                    currentOnWebViewError("net::$code ($desc)", request.url?.toString().orEmpty())
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                val status = errorResponse?.statusCode ?: return
                if (request?.isForMainFrame == true &&
                    VpnTunnelRouter.isProxyHttpFailure(status, VpnTunnelRouter.activeProxyRule != null)
                ) {
                    isWebLoading = false
                    val desc = "HTTP $status proxy tunnel error"
                    webLoadError = desc
                    currentOnWebViewError(desc, request.url?.toString().orEmpty())
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {}
        onDispose {
            runCatching {
                webView.stopLoading()
                webView.removeJavascriptInterface("TabPulseRecorder")
                webView.destroy()
            }
        }
    }

    LaunchedEffect(reloadTrigger) {
        if (reloadTrigger > 0) {
            val resolved = resolveSelectorUrl(urlInput)
            if (resolved != null) {
                webLoaded = true
                isWebLoading = true
                webLoadError = null
                webView.loadUrl(resolved)
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color(0x660B1324),
        border = BorderStroke(1.dp, CyanPrimary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                    Icon(Icons.Rounded.TouchApp, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(18.dp))
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Pick tap, Scan Buttons, or Pin X/Y anywhere (even ads/iframes)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (blockThirdPartyAds) AmberWarning.copy(alpha = 0.16f) else EmeraldSuccess.copy(alpha = 0.18f)
                ) {
                    Text(
                        text = if (blockThirdPartyAds) "Ad Guard ON" else "Ads Live",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (blockThirdPartyAds) AmberWarning else EmeraldSuccess,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Step 1: URL + Load
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("Website URL") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        val resolved = resolveSelectorUrl(urlInput)
                        if (resolved != null) {
                            webLoaded = true
                            isWebLoading = true
                            webLoadError = null
                            webView.loadUrl(resolved)
                        }
                        onLoadUrl(urlInput)
                    }),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("${tagPrefix}_url_input")
                )
                FilledTonalButton(
                    onClick = {
                        val resolved = resolveSelectorUrl(urlInput)
                        if (resolved != null) {
                            webLoaded = true
                            isWebLoading = true
                            webLoadError = null
                            webView.loadUrl(resolved)
                        }
                        onLoadUrl(urlInput)
                    },
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("${tagPrefix}_load_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Load")
                }
            }

            // Mode Switcher Bar: Pick Element / Pin X,Y / Browse + Scan Page
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(
                    "PICK" to "🎯 Pick Element",
                    "PIN" to "📍 Pin X/Y Spot",
                    "BROWSE" to "🌐 Free Browse"
                ).forEach { (modeKey, label) ->
                    FilterChip(
                        selected = pickerMode == modeKey,
                        onClick = { pickerMode = modeKey },
                        label = { Text(label) },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("${tagPrefix}_mode_${modeKey.lowercase()}")
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (!webLoaded) {
                            val resolved = resolveSelectorUrl(urlInput)
                            if (resolved != null) {
                                webLoaded = true
                                isWebLoading = true
                                webView.loadUrl(resolved)
                            }
                        } else {
                            scanVisibleClickables()
                        }
                    },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("${tagPrefix}_scan_buttons"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Radar, contentDescription = "Scan clickable buttons", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Scan Buttons")
                }
                FilledTonalButton(
                    onClick = {
                        if (!webLoaded) {
                            val resolved = resolveSelectorUrl(urlInput)
                            if (resolved != null) {
                                webLoaded = true
                                isWebLoading = true
                                webView.loadUrl(resolved)
                            }
                            previewTestFeedback = "Loading page — tap 'Scan & Click Ads' once rendered."
                        } else {
                            scope.launch { scanAndClickAllAdSections() }
                        }
                    },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("${tagPrefix}_scan_click_ads"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.AdsClick, contentDescription = "Detect and click all ad sections", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Scan & Click Ads")
                }
            }

            if (isWebLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = CyanPrimary)
            }

            webLoadError?.let { err ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = RoseContainer.copy(alpha = 0.72f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Load notice: $err",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = RoseOnContainer
                    )
                }
            }

            // Live Interactive WebView Viewport + Optional Pin X/Y Crosshair Overlay
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(250.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                contentAlignment = Alignment.Center
            ) {
                val boxWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                val boxHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

                if (!webLoaded) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Language, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(28.dp))
                        Text(
                            text = "Tap 'Load' to open live website",
                            style = MaterialTheme.typography.labelLarge,
                            color = CyanPrimary
                        )
                        Text(
                            text = "In 'Pick Element' mode, tapping highlights targets without navigating away. Or use 'Pin X/Y' for banners & iframes.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    AndroidView(
                        factory = { webView },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("${tagPrefix}_webview")
                    )

                    if (pickerMode == "PIN") {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(CyanPrimary.copy(alpha = 0.05f))
                                .pointerInput(boxWidthPx, boxHeightPx) {
                                    detectTapGestures { tapOffset ->
                                        val xPct = ((tapOffset.x / boxWidthPx) * 100f).coerceIn(2f, 98f)
                                        val yPct = ((tapOffset.y / boxHeightPx) * 100f).coerceIn(2f, 98f)
                                        pinXPct = xPct
                                        pinYPct = yPct
                                        val pinSelector = "xy:${xPct.roundToInt()},${yPct.roundToInt()}"
                                        onClickSelectorChange(pinSelector)
                                        previewTestFeedback = "Pinned target '$pinSelector' — works on buttons, links, ads & iframes!"
                                    }
                                }
                                .testTag("${tagPrefix}_pin_overlay")
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xBB071122),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 6.dp)
                            ) {
                                Text(
                                    text = "Tap anywhere on the page to Pin X/Y target",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CyanPrimary
                                )
                            }
                        }
                    }

                    if (pinXPct in 0f..100f && pinYPct in 0f..100f) {
                        val markerSizePx = with(androidx.compose.ui.platform.LocalDensity.current) { 28.dp.toPx() }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .offset {
                                    IntOffset(
                                        x = ((pinXPct / 100f) * boxWidthPx - markerSizePx / 2f).roundToInt(),
                                        y = ((pinYPct / 100f) * boxHeightPx - markerSizePx / 2f).roundToInt()
                                    )
                                }
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(CyanPrimary.copy(alpha = 0.28f))
                                .border(2.dp, CyanPrimary, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.GpsFixed,
                                contentDescription = "Pinned click coordinates",
                                tint = CyanPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // Discovered Clickable Buttons / Links / Ad Boxes Chips
            if (discoveredTargets.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Detected Buttons & Links (${discoveredTargets.size}) — 1-Tap Select:",
                        style = MaterialTheme.typography.labelSmall,
                        color = CyanPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        discoveredTargets.forEach { item ->
                            val isSelected = clickSelector == item.selector ||
                                (item.xyFallback.isNotBlank() && clickSelector == item.xyFallback)
                            val accent = when (item.kind) {
                                "AD" -> AmberWarning
                                "LINK" -> CyanPrimary
                                else -> EmeraldSuccess
                            }
                            Surface(
                                onClick = {
                                    val chosen = if (item.kind == "AD" && item.xyFallback.isNotBlank()) {
                                        item.xyFallback
                                    } else {
                                        item.selector
                                    }
                                    onClickSelectorChange(chosen)
                                    val pin = WebViewClickExecutor.parseXyPercent(item.xyFallback)
                                    if (pin != null) {
                                        pinXPct = pin.first
                                        pinYPct = pin.second
                                    }
                                    previewTestFeedback = "Selected [${item.kind}] '${item.label}' -> $chosen"
                                    val esc = JSONObject.quote(item.selector)
                                    webView.evaluateJavascript(
                                        "(function(){ try { var e = document.querySelector($esc); if(e){ e.scrollIntoView({behavior:'smooth', block:'center'}); var prev=e.style.outline; e.style.outline='3px solid #22d3ee'; setTimeout(function(){e.style.outline=prev||'';}, 1100); } } catch(err){} })();",
                                        null
                                    )
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) accent.copy(alpha = 0.24f) else Color(0x660B1528),
                                border = BorderStroke(1.dp, if (isSelected) accent else accent.copy(alpha = 0.42f)),
                                modifier = Modifier.height(48.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = item.kind,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = accent,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = item.label.take(24),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Step 2: Simple Scroll Adjustment (% + Quick Pills + Slider)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Scroll Depth: $scrollDepthPct% (${scrollDistancePx}px)",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = CyanPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedButton(
                        onClick = {
                            if (webLoaded) {
                                webView.evaluateJavascript(
                                    "window.scrollTo({top: Math.round(Math.max(0, document.documentElement.scrollHeight - window.innerHeight) * ($scrollDepthPct/100.0)), behavior:'smooth'});",
                                    null
                                )
                            } else {
                                val resolved = resolveSelectorUrl(urlInput)
                                if (resolved != null) {
                                    webLoaded = true
                                    isWebLoading = true
                                    webView.loadUrl(resolved)
                                }
                            }
                        },
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text("Preview Scroll", style = MaterialTheme.typography.labelSmall)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0 to "Top 0%", 25 to "25%", 50 to "Half 50%", 75 to "75%", 100 to "Bottom 100%").forEach { (pct, label) ->
                        FilterChip(
                            selected = scrollDepthPct == pct,
                            onClick = {
                                val px = (pct * 16).coerceAtLeast(120)
                                onScrollConfigChange(pct, px)
                                if (webLoaded) {
                                    webView.evaluateJavascript(
                                        "window.scrollTo({top: Math.round(Math.max(0, document.documentElement.scrollHeight - window.innerHeight) * ($pct/100.0)), behavior:'smooth'});",
                                        null
                                    )
                                }
                            },
                            label = { Text(label) },
                            modifier = Modifier.height(48.dp)
                        )
                    }
                }

                Slider(
                    value = scrollDepthPct.toFloat(),
                    onValueChange = { pct ->
                        val p = pct.roundToInt().coerceIn(0, 100)
                        onScrollConfigChange(p, (p * 16).coerceAtLeast(120))
                    },
                    valueRange = 0f..100f
                )
            }

            // Step 3: Click Target (Tap preview, Scan chip, Pin X/Y, Button Text, or CSS) + Test Click Now
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = clickSelector,
                    onValueChange = onClickSelectorChange,
                    label = { Text("Click Target (Button Text, CSS or xy:X,Y)") },
                    placeholder = { Text("e.g. Unlock, a, #btn, xy:50,45") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("${tagPrefix}_click_selector_input")
                )
                FilledTonalButton(
                    onClick = {
                        val targetSel = clickSelector.trim()
                        if (targetSel.isBlank()) {
                            previewTestFeedback = "Select a scanned button, Pin X/Y, or type text first."
                            return@FilledTonalButton
                        }
                        if (!webLoaded) {
                            val resolved = resolveSelectorUrl(urlInput)
                            if (resolved != null) {
                                webLoaded = true
                                isWebLoading = true
                                webView.loadUrl(resolved)
                            }
                            previewTestFeedback = "Loaded preview — tap Test again once page renders."
                            return@FilledTonalButton
                        }
                        scope.launch {
                            if (targetSel.equals("ALL", ignoreCase = true)) {
                                scanAndClickAllAdSections()
                                return@launch
                            }
                            val isStaging = urlInput.trim().equals("local://safe_qa_page.html", ignoreCase = true) ||
                                SecurityGuards.isAllowedStagingOrigin(urlInput, stagingOrigin)
                            val outcome = WebViewClickExecutor.performReliableClick(
                                webView = webView,
                                rawSelector = targetSel,
                                allowAdElements = !currentBlockAds,
                                isStagingFixture = isStaging
                            )
                            previewTestFeedback = outcome.detail
                            if (outcome.blockedAd) {
                                currentOnBlockedAd(outcome.detail)
                            }
                        }
                    },
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("${tagPrefix}_test_click_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.AdsClick, contentDescription = "Test click target", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Test")
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    "All Ads" to "ALL",
                    "First Link" to "a",
                    "Any Button" to "button",
                    "Center Pin" to "xy:50,50",
                    "Mock Ad" to "#inspect-1"
                ).forEach { (label, preset) ->
                    FilterChip(
                        selected = clickSelector == preset,
                        onClick = { onClickSelectorChange(preset) },
                        label = { Text(label) },
                        modifier = Modifier.height(48.dp)
                    )
                }
            }

            (previewTestFeedback ?: lastNote)?.let { note ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = EmeraldContainer.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = note,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = EmeraldOnContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (onApplyAndRun != null) {
                Button(
                    onClick = onApplyAndRun,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("${tagPrefix}_run_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(runButtonLabel)
                }
            }
        }
    }
}

private fun resolveSelectorUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.equals("local://safe_qa_page.html", ignoreCase = true) ||
        trimmed == SecurityGuards.SAFE_SANDBOX_ASSET_URL
    ) {
        return SecurityGuards.SAFE_SANDBOX_ASSET_URL
    }
    val res = SecurityGuards.validateTargetUrl(trimmed)
    return if (res.isValid) res.normalizedUrl else null
}

private val SCAN_CLICKABLES_JS = """
    (function() {
      var out = [];
      var seen = {};
      var vw = window.innerWidth || 1;
      var vh = window.innerHeight || 1;
      var nodes = Array.from(document.querySelectorAll(
        'a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], [onclick], ins.adsbygoogle, iframe, [data-mock-ad="true"], [data-staging-test-ad="true"]'
      ));
      for (var i = 0; i < nodes.length && out.length < 22; i++) {
        var el = nodes[i];
        var st = window.getComputedStyle(el);
        if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') === 0) continue;
        var r = el.getBoundingClientRect();
        if (r.width < 12 || r.height < 12) continue;
        var tag = (el.tagName || '').toLowerCase();
        var href = el.getAttribute('href') || '';
        var cls = (el.className || '').toString().toLowerCase();
        var idLow = (el.id || '').toLowerCase();
        var isAd = tag === 'iframe' || tag === 'ins' || cls.indexOf('ad') !== -1 || idLow.indexOf('ad') !== -1 ||
                   el.hasAttribute('data-mock-ad') || el.hasAttribute('data-staging-test-ad') ||
                   /doubleclick|googlesyndication|adsterra/i.test(href);
        var kind = isAd ? 'AD' : (tag === 'a' ? 'LINK' : 'BTN');
        var rawLabel = (el.innerText || el.value || el.getAttribute('aria-label') || el.getAttribute('title') || '').trim().replace(/\s+/g, ' ');
        var label = rawLabel.slice(0, 28) || (el.id ? '#' + el.id : (tag === 'iframe' ? 'Ad Frame ' + Math.round(r.width) + 'x' + Math.round(r.height) : tag));
        var sel = '';
        if (el.id) {
          sel = '#' + CSS.escape(el.id);
        } else if (el.getAttribute('data-testid')) {
          sel = '[data-testid="' + CSS.escape(el.getAttribute('data-testid')) + '"]';
        } else if (tag === 'a' && href && href.length <= 70) {
          sel = 'a[href="' + href.replace(/"/g, '\\"') + '"]';
        } else if (rawLabel.length > 0 && rawLabel.length <= 36) {
          sel = 'TEXT:' + rawLabel.slice(0, 36);
        } else {
          sel = tag;
        }
        var cx = Math.min(98, Math.max(2, Math.round(((r.left + r.width / 2) / vw) * 100)));
        var cy = Math.min(98, Math.max(2, Math.round(((r.top + r.height / 2) / vh) * 100)));
        var xy = 'xy:' + cx + ',' + cy;
        var dedupeKey = label + '|' + sel;
        if (seen[dedupeKey]) continue;
        seen[dedupeKey] = true;
        out.push({ label: label, kind: kind, selector: sel, xy: xy });
      }
      return JSON.stringify(out);
    })();
""".trimIndent()

private val INLINE_RECORDER_JS = """
    (function() {
      if (window.__tabpulseRecorderActive) return 'ALREADY_ACTIVE';
      window.__tabpulseRecorderActive = true;
      window.__tpLastScrollY = Math.round(window.scrollY || window.pageYOffset || 0);
      window.__tpScrollTimer = null;
      window.__tpLastClickTs = 0;

      function isUnique(sel) {
        try { return sel && document.querySelectorAll(sel).length === 1; } catch(e) { return false; }
      }

      function computeCss(el) {
        if (!el || el.nodeType !== 1) return '';
        if (el.id) {
          var idSel = '#' + CSS.escape(el.id);
          if (isUnique(idSel)) return idSel;
        }
        var testId = el.getAttribute('data-testid') || el.getAttribute('data-slot-id');
        if (testId) {
          var tSel = '[data-testid="' + CSS.escape(testId) + '"]';
          if (isUnique(tSel)) return tSel;
        }
        var aria = el.getAttribute('aria-label');
        if (aria && aria.length <= 40) {
          var aSel = el.tagName.toLowerCase() + '[aria-label="' + aria.replace(/"/g, '\\"') + '"]';
          if (isUnique(aSel)) return aSel;
        }
        var href = el.getAttribute('href');
        if (href && href.length > 1 && href.length <= 90 && el.tagName === 'A') {
          var hSel = 'a[href="' + href.replace(/"/g, '\\"') + '"]';
          if (isUnique(hSel)) return hSel;
        }

        var parts = [];
        var cur = el;
        var depth = 0;
        while (cur && cur.nodeType === 1 && cur.tagName.toLowerCase() !== 'html' && depth < 4) {
          var seg = cur.tagName.toLowerCase();
          if (cur.id) {
            seg = '#' + CSS.escape(cur.id);
            parts.unshift(seg);
            break;
          }
          var sib = cur, nth = 1;
          while ((sib = sib.previousElementSibling) != null) {
            if (sib.tagName === cur.tagName) nth++;
          }
          if (nth > 1) seg += ':nth-of-type(' + nth + ')';
          parts.unshift(seg);
          var candidate = parts.join(' > ');
          if (isUnique(candidate)) return candidate;
          cur = cur.parentElement;
          depth++;
        }

        var full = parts.join(' > ');
        if (isUnique(full)) return full;

        var txt = (el.innerText || el.value || '').trim().replace(/\s+/g, ' ').slice(0, 40);
        if (txt) return 'TEXT:' + txt;
        return full;
      }

      window.__tpScrollListener = function() {
        if (!window.__tabpulseRecorderActive) return;
        if (window.__tpScrollTimer) clearTimeout(window.__tpScrollTimer);
        window.__tpScrollTimer = setTimeout(function() {
          if (!window.__tabpulseRecorderActive) return;
          var curY = Math.round(window.scrollY || window.pageYOffset || 0);
          var prevY = window.__tpLastScrollY || 0;
          var diff = curY - prevY;
          if (Math.abs(diff) >= 24) {
            window.__tpLastScrollY = curY;
            var payload = JSON.stringify({
              kind: 'SCROLL',
              direction: diff > 0 ? 'DOWN' : 'UP',
              distancePx: Math.abs(diff),
              fromY: prevY,
              toY: curY
            });
            if (window.TabPulseRecorder && window.TabPulseRecorder.onRecordedEvent) {
              window.TabPulseRecorder.onRecordedEvent(payload);
            }
          }
        }, 380);
      };

      window.__tpClickListener = function(e) {
        if (!window.__tabpulseRecorderActive) return;
        var mode = window.__tpPickerMode || 'PICK';
        var now = Date.now();
        if (now - (window.__tpLastClickTs || 0) < 180) return;
        window.__tpLastClickTs = now;

        var rawEl = e.target;
        if (!rawEl || rawEl.nodeType !== 1) return;
        var el = rawEl.closest('button, a, [role="button"], input[type="submit"], input[type="button"], summary, [onclick]') || rawEl;

        var href = el.getAttribute('href') || (el.closest('a') ? el.closest('a').getAttribute('href') : '') || '';
        var cls = (el.className || '').toString().toLowerCase();
        var idLower = (el.id || '').toLowerCase();
        var isAd = el.hasAttribute('data-ad-client') || el.hasAttribute('data-ad-slot') ||
                   cls.indexOf('adsbygoogle') !== -1 || idLower.indexOf('google_ads') !== -1 ||
                   /doubleclick\.net|googlesyndication\.com|googleadservices\.com|taboola\.com|outbrain\.com|criteo\.|adsterra\.com|highperformanceformat\.com|effectivegatecpm\.com|profitablegatecpm\.com|topcreativeformat\.com|\/aclk\?|\/pagead\//i.test(href);

        var enforceBlock = isAd && (window.__tpBlockAds !== false);
        // In PICK mode, NEVER navigate away when tapping to select the target!
        if (mode === 'PICK' || enforceBlock) {
          e.preventDefault();
          e.stopPropagation();
        }
        if (!enforceBlock) {
          var prevOut = el.style.outline;
          el.style.outline = '3px solid #22d3ee';
          setTimeout(function() { el.style.outline = prevOut || ''; }, 800);
        }

        var payload = JSON.stringify({
          kind: 'CLICK',
          elementId: el.id || '',
          cssSelector: computeCss(el),
          xpath: '',
          textContent: (el.innerText || el.textContent || el.value || el.getAttribute('aria-label') || '').trim().replace(/\s+/g, ' ').slice(0, 60),
          href: href,
          isBlockedAdElement: enforceBlock
        });
        if (window.TabPulseRecorder && window.TabPulseRecorder.onRecordedEvent) {
          window.TabPulseRecorder.onRecordedEvent(payload);
        }
      };

      window.addEventListener('scroll', window.__tpScrollListener, { passive: true });
      document.addEventListener('click', window.__tpClickListener, true);
      return 'RECORDER_BOUND';
    })();
""".trimIndent()
