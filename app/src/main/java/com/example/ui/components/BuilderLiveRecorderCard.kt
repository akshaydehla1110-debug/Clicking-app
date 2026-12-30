package com.example.ui.components

import android.annotation.SuppressLint
import android.view.MotionEvent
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.SecurityGuards
import com.example.model.AutomationActionType
import com.example.model.RecordedActionEvent
import com.example.model.SelectorType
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
import com.example.vpn.VpnTunnelRouter
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt

/**
 * Interactive Live Action Recorder embedded inside Studio -> Builder.
 * Opens the user's URL inside a touch-friendly WebView and automatically records:
 * 1. Initial OPEN_PAGE step
 * 2. Scroll gestures with exact distance (px) and Y position (from -> to)
 * 3. Button/Link taps with exact ID/CSS/XPath selector & element label (while navigating naturally)
 * 4. Back navigation & manual Wait insertions
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun BuilderLiveRecorderCard(
    urlText: String,
    isRecording: Boolean,
    isWebLoaded: Boolean,
    stepsCount: Int,
    lastRecordedNote: String?,
    blockThirdPartyAds: Boolean,
    stagingOrigin: String,
    loadTrigger: Int,
    backTrigger: Int,
    reloadTrigger: Int,
    onUrlChange: (String) -> Unit,
    onOpenAndRecord: () -> Unit,
    onToggleRecording: (Boolean) -> Unit,
    onActionRecorded: (RecordedActionEvent) -> Unit,
    onRecordBack: () -> Unit,
    onInsertWaitStep: () -> Unit,
    onClearSteps: () -> Unit,
    onBlockedAd: (String) -> Unit,
    onReloadPreview: () -> Unit,
    onReplayLoopNow: () -> Unit,
    onWebViewError: (String, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val currentIsRecording by rememberUpdatedState(isRecording)
    val currentBlockAds by rememberUpdatedState(blockThirdPartyAds)
    val currentStagingOrigin by rememberUpdatedState(stagingOrigin)
    val currentOnActionRecorded by rememberUpdatedState(onActionRecorded)
    val currentOnBlockedAd by rememberUpdatedState(onBlockedAd)
    val currentOnWebViewError by rememberUpdatedState(onWebViewError)

    var lastActionTimestamp by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var canGoBack by remember { mutableStateOf(false) }
    var isWebLoading by remember { mutableStateOf(false) }
    var webLoadError by remember { mutableStateOf<String?>(null) }
    var pinModeEnabled by remember { mutableStateOf(false) }
    var pinXPct by remember { mutableFloatStateOf(-1f) }
    var pinYPct by remember { mutableFloatStateOf(-1f) }
    var scannedTargets by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }

    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportMultipleWindows(false)
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true

            // Keep vertical scroll inside WebView smooth without outer LazyColumn stealing drags
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                false
            }
        }
    }

    val bridge = remember {
        object {
            @JavascriptInterface
            fun onRecordedEvent(jsonStr: String) {
                if (!currentIsRecording) return
                runCatching {
                    val obj = JSONObject(jsonStr)
                    val kind = obj.optString("kind", "")
                    val now = System.currentTimeMillis()
                    val elapsed = (now - lastActionTimestamp).coerceIn(400L, 4500L)
                    lastActionTimestamp = now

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
                            val isBlockedAd = obj.optBoolean("isBlockedAdElement", false)
                            val elementId = obj.optString("elementId", "").trim()
                            val cssSelector = obj.optString("cssSelector", "").trim()
                            val xpath = obj.optString("xpath", "").trim()
                            val textContent = obj.optString("textContent", "").trim()
                            val href = obj.optString("href", "").trim()

                            if (isBlockedAd) {
                                currentOnBlockedAd("Blocked ad element click in Builder Recorder: ${href.ifBlank { cssSelector }}")
                                currentOnActionRecorded(
                                    RecordedActionEvent(
                                        actionType = AutomationActionType.CLICK_ELEMENT,
                                        elementText = textContent,
                                        isBlockedAd = true
                                    )
                                )
                            } else {
                                val (selType, selVal) = when {
                                    elementId.isNotBlank() -> SelectorType.ID to elementId
                                    cssSelector.isNotBlank() -> SelectorType.CSS to cssSelector
                                    else -> SelectorType.XPATH to xpath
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
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                if (currentBlockAds && SecurityGuards.isBlockedAdRequest(reqUrl, currentStagingOrigin)) {
                    currentOnBlockedAd(reqUrl)
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked by TabPulse Ad Guard", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val nextUrl = request?.url?.toString() ?: return true
                if (!SecurityGuards.isSafeWebViewNavigation(nextUrl, allowSandboxAsset = nextUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL)) {
                    currentOnBlockedAd("Blocked unsafe URL scheme: $nextUrl")
                    return true
                }
                if (currentBlockAds && SecurityGuards.isBlockedAdRequest(nextUrl, currentStagingOrigin)) {
                    currentOnBlockedAd("Blocked outbound third-party ad navigation: $nextUrl")
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                isWebLoading = true
                webLoadError = null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                isWebLoading = false
                webLoadError = null
                canGoBack = view?.canGoBack() ?: false
                if (view != null && currentIsRecording) {
                    view.evaluateJavascript("window.__tpBlockAds = ${if (currentBlockAds) "true" else "false"};", null)
                    view.evaluateJavascript(RECORDER_JS_SCRIPT, null)
                }
                view?.evaluateJavascript(BUILDER_SCAN_JS) { raw ->
                    val unquoted = if (raw != null && raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                        runCatching { JSONObject("{\"v\":$raw}").getString("v") }.getOrElse { raw.trim('"') }
                    } else {
                        raw ?: "[]"
                    }
                    scannedTargets = runCatching {
                        val arr = JSONArray(unquoted)
                        buildList {
                            for (i in 0 until arr.length()) {
                                val item = arr.optJSONObject(i) ?: continue
                                val lbl = item.optString("label", "")
                                val kind = item.optString("kind", "BTN")
                                val sel = item.optString("selector", "")
                                if (sel.isNotBlank()) add(Triple(lbl.ifBlank { sel }, kind, sel))
                            }
                        }
                    }.getOrDefault(emptyList())
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    isWebLoading = false
                    val desc = error?.description?.toString() ?: "Page load error"
                    webLoadError = desc
                    currentOnWebViewError(desc, request.url?.toString().orEmpty())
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

    LaunchedEffect(isWebLoading, urlText) {
        if (isWebLoading && VpnTunnelRouter.activeProxyRule != null) {
            delay(4500L)
            if (isWebLoading && VpnTunnelRouter.activeProxyRule != null) {
                isWebLoading = false
                webLoadError = "Relay stalled — switched WebView to Direct & retrying"
                VpnTunnelRouter.suspendWebViewProxyFallback(lockForSession = true) {
                    currentOnWebViewError("ERR_TIMED_OUT: Relay stalled", urlText)
                    val resolved = resolveBuilderSafeUrl(urlText)
                    if (resolved != null) {
                        webView.stopLoading()
                        webView.loadUrl(resolved)
                    }
                }
            }
        }
    }

    LaunchedEffect(loadTrigger) {
        if (loadTrigger > 0) {
            val resolved = resolveBuilderSafeUrl(urlText)
            if (resolved != null) {
                lastActionTimestamp = System.currentTimeMillis()
                isWebLoading = true
                webLoadError = null
                webView.loadUrl(resolved)
            }
        }
    }

    LaunchedEffect(blockThirdPartyAds, isWebLoaded) {
        if (isWebLoaded) {
            webView.evaluateJavascript("window.__tpBlockAds = ${if (blockThirdPartyAds) "true" else "false"};", null)
        }
    }

    LaunchedEffect(isRecording, isWebLoaded) {
        if (isWebLoaded) {
            if (isRecording) {
                lastActionTimestamp = System.currentTimeMillis()
                webView.evaluateJavascript("window.__tpBlockAds = ${if (currentBlockAds) "true" else "false"};", null)
                webView.evaluateJavascript(RECORDER_JS_SCRIPT, null)
            } else {
                webView.evaluateJavascript(DISABLE_RECORDER_JS_SCRIPT, null)
            }
        }
    }

    LaunchedEffect(backTrigger) {
        if (backTrigger > 0 && webView.canGoBack()) {
            webView.goBack()
        }
    }

    LaunchedEffect(reloadTrigger) {
        if (reloadTrigger > 0 && isWebLoaded) {
            webView.reload()
        }
    }

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        tintColor = if (isRecording) RoseError else CyanPrimary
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
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (isRecording) RoseError else CyanPrimary)
                        )
                        Text(
                            text = "Live Action Recorder Builder",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "Open any URL, scroll & tap buttons on the live page — every movement auto-saves as a numbered step.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isRecording) RoseContainer else CyanContainer
                ) {
                    Text(
                        text = if (isRecording) "REC · $stepsCount" else "STEPS · $stepsCount",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = if (isRecording) RoseOnContainer else CyanOnContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // URL Input + Open & Record Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = urlText,
                    onValueChange = onUrlChange,
                    label = { Text("Enter Website URL") },
                    placeholder = { Text("https://example.com or local://safe_qa_page.html") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go
                    ),
                    keyboardActions = KeyboardActions(onGo = { onOpenAndRecord() }),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("builder_url_input"),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                )

                Button(
                    onClick = onOpenAndRecord,
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("builder_open_record_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FiberManualRecord,
                        contentDescription = "Open and record",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Open & Rec")
                }
            }

            if (isWebLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = CyanPrimary)
            }

            webLoadError?.let { err ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = RoseContainer.copy(alpha = 0.7f),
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

            // Live Interactive Recording WebView Viewport + Optional Pin X/Y Overlay
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                contentAlignment = Alignment.Center
            ) {
                val boxWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                val boxHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
                if (!isWebLoaded) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Language,
                            contentDescription = null,
                            tint = CyanPrimary,
                            modifier = Modifier.size(34.dp)
                        )
                        Text(
                            text = "Tap 'Open & Rec' to load your website here",
                            style = MaterialTheme.typography.titleSmall,
                            color = CyanPrimary
                        )
                        Text(
                            text = "Scroll, tap Scanned Buttons below, or use 'Pin X/Y' to add any visual button/ad click step reliably.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    AndroidView(
                        factory = { webView },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("builder_recorder_webview")
                    )

                    if (pinModeEnabled) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(CyanPrimary.copy(alpha = 0.06f))
                                .pointerInput(boxWidthPx, boxHeightPx) {
                                    detectTapGestures { offset ->
                                        val xPct = ((offset.x / boxWidthPx) * 100f).coerceIn(2f, 98f)
                                        val yPct = ((offset.y / boxHeightPx) * 100f).coerceIn(2f, 98f)
                                        pinXPct = xPct
                                        pinYPct = yPct
                                        val pinSel = "xy:${xPct.roundToInt()},${yPct.roundToInt()}"
                                        onActionRecorded(
                                            RecordedActionEvent(
                                                actionType = AutomationActionType.CLICK_ELEMENT,
                                                selectorType = SelectorType.CSS,
                                                selectorValue = pinSel,
                                                elementText = "Pin ${xPct.roundToInt()}%,${yPct.roundToInt()}%",
                                                delayMs = 900L
                                            )
                                        )
                                        pinModeEnabled = false
                                    }
                                }
                                .testTag("builder_pin_xy_overlay")
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xBB071122),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 6.dp)
                            ) {
                                Text(
                                    text = "Tap spot to record visual Pin X/Y click step",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CyanPrimary
                                )
                            }
                        }
                    }

                    if (pinXPct in 0f..100f && pinYPct in 0f..100f) {
                        val markerSizePx = with(LocalDensity.current) { 28.dp.toPx() }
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
                            Icon(Icons.Rounded.GpsFixed, contentDescription = "Pinned step marker", tint = CyanPrimary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            if (scannedTargets.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    scannedTargets.forEach { (lbl, kind, sel) ->
                        val accent = when (kind) {
                            "AD" -> AmberWarning
                            "LINK" -> CyanPrimary
                            else -> EmeraldSuccess
                        }
                        Surface(
                            onClick = {
                                onActionRecorded(
                                    RecordedActionEvent(
                                        actionType = AutomationActionType.CLICK_ELEMENT,
                                        selectorType = if (sel.startsWith("#")) SelectorType.ID else SelectorType.CSS,
                                        selectorValue = sel,
                                        elementText = lbl,
                                        delayMs = 900L
                                    )
                                )
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0x660B1528),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text("+$kind", style = MaterialTheme.typography.labelSmall, color = accent, fontWeight = FontWeight.Bold)
                                Text(lbl.take(22), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                            }
                        }
                    }
                }
            }

            // Last Recorded Feedback Pill
            lastRecordedNote?.let { note ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = EmeraldContainer.copy(alpha = 0.7f),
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

            // Live Recorder Action Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isRecording) {
                    FilledTonalButton(
                        onClick = { onToggleRecording(false) },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("builder_pause_record_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Pause Rec")
                    }
                } else {
                    Button(
                        onClick = {
                            if (!isWebLoaded) onOpenAndRecord() else onToggleRecording(true)
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("builder_resume_record_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.FiberManualRecord, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Record")
                    }
                }

                OutlinedButton(
                    onClick = onRecordBack,
                    enabled = isWebLoaded && canGoBack,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("builder_record_back_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back and record step", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Back")
                }

                OutlinedButton(
                    onClick = onInsertWaitStep,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("builder_insert_wait_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Timer, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("+Wait 1.5s")
                }

                OutlinedButton(
                    onClick = { pinModeEnabled = !pinModeEnabled },
                    enabled = isWebLoaded,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("builder_pin_xy_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.GpsFixed, contentDescription = "Pin click position", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (pinModeEnabled) "Cancel Pin" else "+Pin X/Y")
                }

                IconButton(
                    onClick = onReloadPreview,
                    enabled = isWebLoaded,
                    modifier = Modifier.testTag("builder_reload_webview_button")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Reload page", modifier = Modifier.size(20.dp))
                }

                IconButton(
                    onClick = onClearSteps,
                    enabled = stepsCount > 0,
                    modifier = Modifier.testTag("builder_clear_steps_button")
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear recorded steps", tint = RoseError, modifier = Modifier.size(20.dp))
                }

                Button(
                    onClick = onReplayLoopNow,
                    enabled = stepsCount > 0,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("builder_replay_now_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Run Loop")
                }
            }
        }
    }
}

private val BUILDER_SCAN_JS = """
    (function() {
      var out = [];
      var seen = {};
      var vw = window.innerWidth || 1;
      var vh = window.innerHeight || 1;
      var nodes = Array.from(document.querySelectorAll(
        'a, button, [role="button"], input[type="submit"], input[type="button"], [onclick], ins.adsbygoogle, iframe, [data-mock-ad="true"], [data-staging-test-ad="true"]'
      ));
      for (var i = 0; i < nodes.length && out.length < 18; i++) {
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
                   el.hasAttribute('data-mock-ad') || el.hasAttribute('data-staging-test-ad');
        var kind = isAd ? 'AD' : (tag === 'a' ? 'LINK' : 'BTN');
        var rawLabel = (el.innerText || el.value || el.getAttribute('aria-label') || '').trim().replace(/\s+/g, ' ');
        var label = rawLabel.slice(0, 24) || (el.id ? '#' + el.id : tag);
        var cx = Math.min(98, Math.max(2, Math.round(((r.left + r.width / 2) / vw) * 100)));
        var cy = Math.min(98, Math.max(2, Math.round(((r.top + r.height / 2) / vh) * 100)));
        var sel = isAd && tag === 'iframe'
          ? ('xy:' + cx + ',' + cy)
          : (el.id ? '#' + CSS.escape(el.id)
             : (tag === 'a' && href && href.length <= 70 ? 'a[href="' + href.replace(/"/g, '\\"') + '"]'
             : (rawLabel.length > 0 && rawLabel.length <= 36 ? 'TEXT:' + rawLabel.slice(0, 36) : 'xy:' + cx + ',' + cy)));
        if (seen[label + '|' + sel]) continue;
        seen[label + '|' + sel] = true;
        out.push({ label: label, kind: kind, selector: sel });
      }
      return JSON.stringify(out);
    })();
""".trimIndent()

private fun resolveBuilderSafeUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.equals("local://safe_qa_page.html", ignoreCase = true) ||
        trimmed == SecurityGuards.SAFE_SANDBOX_ASSET_URL
    ) {
        return SecurityGuards.SAFE_SANDBOX_ASSET_URL
    }
    val res = SecurityGuards.validateTargetUrl(trimmed)
    return if (res.isValid) res.normalizedUrl else null
}

private val RECORDER_JS_SCRIPT = """
    (function() {
      if (window.__tabpulseRecorderActive) return 'ALREADY_ACTIVE';
      window.__tabpulseRecorderActive = true;
      window.__tpLastScrollY = Math.round(window.scrollY || window.pageYOffset || 0);
      window.__tpScrollTimer = null;
      window.__tpLastClickTs = 0;

      function computeCss(el) {
        if (!el || el.nodeType !== 1) return '';
        if (el.id) return '#' + CSS.escape(el.id);
        var parts = [];
        var cur = el;
        while (cur && cur.nodeType === 1 && cur.tagName.toLowerCase() !== 'html') {
          var seg = cur.tagName.toLowerCase();
          if (cur.id) { seg = '#' + CSS.escape(cur.id); parts.unshift(seg); break; }
          var sib = cur, nth = 1;
          while ((sib = sib.previousElementSibling) != null) {
            if (sib.tagName === cur.tagName) nth++;
          }
          if (nth > 1) seg += ':nth-of-type(' + nth + ')';
          parts.unshift(seg);
          cur = cur.parentElement;
        }
        return parts.join(' > ');
      }

      function computeXPath(el) {
        if (!el || el.nodeType !== 1) return '';
        if (el.id) return '//*[@id="' + el.id + '"]';
        var paths = [];
        for (; el && el.nodeType === 1; el = el.parentNode) {
          var index = 0;
          for (var sibling = el.previousSibling; sibling; sibling = sibling.previousSibling) {
            if (sibling.nodeType === 1 && sibling.nodeName === el.nodeName) index++;
          }
          var tag = el.nodeName.toLowerCase();
          var suffix = index > 0 ? '[' + (index + 1) + ']' : '';
          paths.unshift(tag + suffix);
        }
        return paths.length ? '/' + paths.join('/') : '';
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
        }, 420);
      };

      window.__tpClickListener = function(e) {
        if (!window.__tabpulseRecorderActive) return;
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
        if (enforceBlock) {
          e.preventDefault();
          e.stopPropagation();
        } else {
          var prevOut = el.style.outline;
          el.style.outline = '2px solid #22d3ee';
          setTimeout(function() { el.style.outline = prevOut || ''; }, 450);
        }

        var payload = JSON.stringify({
          kind: 'CLICK',
          elementId: el.id || '',
          cssSelector: computeCss(el),
          xpath: computeXPath(el),
          textContent: (el.innerText || el.textContent || el.value || el.getAttribute('aria-label') || '').trim().slice(0, 60),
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

private val DISABLE_RECORDER_JS_SCRIPT = """
    (function() {
      window.__tabpulseRecorderActive = false;
      if (window.__tpScrollTimer) { clearTimeout(window.__tpScrollTimer); window.__tpScrollTimer = null; }
      if (window.__tpScrollListener) { window.removeEventListener('scroll', window.__tpScrollListener); }
      if (window.__tpClickListener) { document.removeEventListener('click', window.__tpClickListener, true); }
      return 'RECORDER_UNBOUND';
    })();
""".trimIndent()
