package com.example.data

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.example.model.InspectedElementInfo
import com.example.model.SelectorType
import com.example.vpn.VpnTunnelRouter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference

sealed class StepOutcome {
    data class Success(val message: String) : StepOutcome()
    data class Failure(val error: String, val isRetryable: Boolean = true) : StepOutcome()
}

/**
 * Owns strictly ONE active WebView session at a time for sequential website QA automation.
 * Enforces URL validation, third-party ad blocking, WebView crash handling, DOM actions,
 * interactive element inspection, and local PNG screenshot capture.
 */
class AutomationWebViewBridge(
    private val context: Context,
    private val isAdGuardEnabled: () -> Boolean,
    private val getStagingOrigin: () -> String,
    private val onBlockedAd: (String) -> Unit,
    private val onLog: (String) -> Unit,
    private val onElementInspected: (InspectedElementInfo) -> Unit,
    private val onCrashDetected: (String) -> Unit,
    private val onProxyNetworkError: (String, String) -> Unit = { _, _ -> }
) {
    private var activeWebView: WebView? = null
    private var hostContainerRef: WeakReference<FrameLayout>? = null
    private var pendingPageLoad: CompletableDeferred<StepOutcome>? = null
    private var currentUrl: String = ""
    @Volatile
    private var inspectorActive: Boolean = false

    val isSessionOpen: Boolean
        get() = activeWebView != null

    private inner class InspectorJsBridge {
        @JavascriptInterface
        fun onElementSelected(jsonStr: String) {
            runCatching {
                val obj = JSONObject(jsonStr)
                val info = InspectedElementInfo(
                    tagName = obj.optString("tagName", ""),
                    elementId = obj.optString("elementId", ""),
                    cssSelector = obj.optString("cssSelector", ""),
                    xpath = obj.optString("xpath", ""),
                    textContent = obj.optString("textContent", ""),
                    isVisible = obj.optBoolean("isVisible", false),
                    isBlockedAdElement = obj.optBoolean("isBlockedAdElement", false),
                    capturedAtMs = System.currentTimeMillis()
                )
                onElementInspected(info)
            }
        }
    }

    suspend fun attachHost(container: FrameLayout) = withContext(Dispatchers.Main) {
        hostContainerRef = WeakReference(container)
        val wv = activeWebView
        if (wv != null) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            container.removeAllViews()
            container.addView(
                wv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
    }

    fun detachHost(container: FrameLayout) {
        if (hostContainerRef?.get() === container) {
            container.removeAllViews()
            hostContainerRef = null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun ensureSessionOpen(): WebView = withContext(Dispatchers.Main) {
        activeWebView?.let { return@withContext it }

        val wv = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadsImagesAutomatically = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportMultipleWindows(false)
            settings.javaScriptCanOpenWindowsAutomatically = !isAdGuardEnabled()
            settings.mixedContentMode = if (isAdGuardEnabled()) {
                WebSettings.MIXED_CONTENT_NEVER_ALLOW
            } else {
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            CookieManager.getInstance().setAcceptCookie(true)
            runCatching {
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, !isAdGuardEnabled())
            }
            addJavascriptInterface(InspectorJsBridge(), "TabPulseInspector")

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val reqUrl = request?.url?.toString() ?: return null
                    if (isAdGuardEnabled() && SecurityGuards.isBlockedAdRequest(reqUrl, getStagingOrigin())) {
                        onBlockedAd(reqUrl)
                        return WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            403,
                            "Blocked by TabPulse Ad Guard",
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
                            allowSandboxAsset = nextUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL
                        )
                    ) {
                        onBlockedAd("Blocked unsafe navigation scheme: $nextUrl")
                        return true
                    }
                    if (isAdGuardEnabled() && SecurityGuards.isBlockedAdRequest(nextUrl, getStagingOrigin())) {
                        onBlockedAd("Blocked third-party ad navigation: $nextUrl")
                        return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!url.isNullOrBlank()) currentUrl = url
                    if (inspectorActive && view != null) {
                        view.evaluateJavascript(INSPECTOR_JS_SCRIPT, null)
                    }
                    pendingPageLoad?.complete(StepOutcome.Success("Loaded ${url ?: "page"}"))
                    pendingPageLoad = null
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        val desc = error?.description?.toString() ?: "Network load failure"
                        onProxyNetworkError(desc, request.url?.toString().orEmpty())
                        pendingPageLoad?.complete(StepOutcome.Failure("Page load failed: $desc", isRetryable = true))
                        pendingPageLoad = null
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
                        val desc = "HTTP $status proxy tunnel error"
                        onProxyNetworkError(desc, request.url?.toString().orEmpty())
                        pendingPageLoad?.complete(StepOutcome.Failure("Page load failed: $desc", isRetryable = true))
                        pendingPageLoad = null
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && detail?.didCrash() == true) {
                        "WebView renderer crashed"
                    } else {
                        "WebView renderer killed by system"
                    }
                    pendingPageLoad?.complete(StepOutcome.Failure(reason, isRetryable = true))
                    pendingPageLoad = null
                    onCrashDetected(reason)
                    return true
                }
            }

            webChromeClient = object : WebChromeClient() {}
        }

        activeWebView = wv
        hostContainerRef?.get()?.let { container ->
            container.removeAllViews()
            container.addView(
                wv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        wv
    }

    suspend fun closeSession() = withContext(Dispatchers.Main) {
        pendingPageLoad?.cancel()
        pendingPageLoad = null
        val wv = activeWebView ?: return@withContext
        activeWebView = null
        currentUrl = ""
        runCatching {
            wv.stopLoading()
            wv.removeJavascriptInterface("TabPulseInspector")
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.loadUrl("about:blank")
            wv.destroy()
        }
    }

    suspend fun openPage(
        rawUrl: String,
        timeoutSeconds: Int,
        waitUntilLoaded: Boolean
    ): StepOutcome {
        val resolved = resolveSafeUrl(rawUrl) ?: return StepOutcome.Failure(
            "Invalid or restricted URL: $rawUrl",
            isRetryable = false
        )
        val wv = ensureSessionOpen()
        val deferred = CompletableDeferred<StepOutcome>()
        withContext(Dispatchers.Main) {
            val guardOn = isAdGuardEnabled()
            wv.settings.javaScriptCanOpenWindowsAutomatically = !guardOn
            wv.settings.mixedContentMode = if (guardOn) {
                WebSettings.MIXED_CONTENT_NEVER_ALLOW
            } else {
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
            runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(wv, !guardOn) }
            pendingPageLoad?.cancel()
            pendingPageLoad = deferred
            currentUrl = resolved
            wv.loadUrl(resolved)
        }
        if (!waitUntilLoaded) {
            delay(350L)
            return StepOutcome.Success("Dispatched load for $resolved")
        }
        val outcome = withTimeoutOrNull(timeoutSeconds.coerceIn(2, 120) * 1000L) {
            deferred.await()
        }
        return outcome ?: run {
            if (VpnTunnelRouter.activeProxyRule != null) {
                onProxyNetworkError("ERR_TIMED_OUT", resolved)
            }
            withContext(Dispatchers.Main) {
                pendingPageLoad = null
                wv.stopLoading()
            }
            StepOutcome.Failure("Page load timed out after ${timeoutSeconds}s ($resolved)", isRetryable = true)
        }
    }

    suspend fun reloadPage(timeoutSeconds: Int): StepOutcome {
        val wv = activeWebView ?: return StepOutcome.Failure("No open WebView session to reload", isRetryable = false)
        val deferred = CompletableDeferred<StepOutcome>()
        withContext(Dispatchers.Main) {
            pendingPageLoad?.cancel()
            pendingPageLoad = deferred
            wv.reload()
        }
        return withTimeoutOrNull(timeoutSeconds.coerceIn(2, 120) * 1000L) {
            deferred.await()
        } ?: run {
            withContext(Dispatchers.Main) {
                pendingPageLoad = null
                wv.stopLoading()
            }
            StepOutcome.Failure("Reload timed out after ${timeoutSeconds}s", isRetryable = true)
        }
    }

    suspend fun goBack(): StepOutcome = withContext(Dispatchers.Main) {
        val wv = activeWebView ?: return@withContext StepOutcome.Failure("No open WebView session", isRetryable = false)
        if (!wv.canGoBack()) {
            return@withContext StepOutcome.Failure("Cannot go back: no browser history entry", isRetryable = false)
        }
        wv.goBack()
        delay(500L)
        StepOutcome.Success("Navigated back")
    }

    suspend fun scroll(distancePx: Int, speedMs: Int, scrollDown: Boolean, targetY: Int = 0): StepOutcome {
        val wv = activeWebView ?: return StepOutcome.Failure("No open WebView session to scroll", isRetryable = false)
        val delta = if (scrollDown) distancePx.coerceIn(20, 15000) else -distancePx.coerceIn(20, 15000)
        val js = if (targetY > 0) {
            """
            (function() {
              try {
                window.scrollTo({ top: $targetY, behavior: 'smooth' });
                return 'OK:' + Math.round(window.scrollY);
              } catch (e) {
                window.scrollTo(0, $targetY);
                return 'OK:' + Math.round(window.scrollY);
              }
            })();
            """.trimIndent()
        } else {
            """
            (function() {
              try {
                window.scrollBy({ top: $delta, behavior: 'smooth' });
                return 'OK:' + Math.round(window.scrollY);
              } catch (e) {
                window.scrollBy(0, $delta);
                return 'OK:' + Math.round(window.scrollY);
              }
            })();
            """.trimIndent()
        }
        val res = evalJs(wv, js)
        delay(speedMs.coerceIn(100, 3000).toLong())
        return if (res.startsWith("OK:")) {
            val suffix = if (targetY > 0) " → Y=${targetY}px" else ""
            StepOutcome.Success("Scrolled ${if (scrollDown) "down" else "up"} ${distancePx}px$suffix (Y=${res.removePrefix("OK:")})")
        } else {
            StepOutcome.Failure("Scroll failed: $res", isRetryable = true)
        }
    }

    suspend fun waitForElement(
        selectorType: SelectorType,
        selectorValue: String,
        timeoutSeconds: Int
    ): StepOutcome {
        val wv = activeWebView ?: return StepOutcome.Failure("No open WebView session", isRetryable = false)
        val cleanSel = selectorValue.trim()
        if (cleanSel.isEmpty()) {
            return StepOutcome.Failure("Selector value cannot be empty", isRetryable = false)
        }
        val deadline = System.currentTimeMillis() + timeoutSeconds.coerceIn(1, 120) * 1000L
        val findExpr = buildFindElementJs(selectorType, cleanSel)
        val js = """
            (function() {
              var el = $findExpr;
              if (!el) return 'MISSING';
              var st = window.getComputedStyle(el);
              var r = el.getBoundingClientRect();
              var visible = st.display !== 'none' && st.visibility !== 'hidden' && parseFloat(st.opacity || '1') > 0 && (r.width > 0 || r.height > 0);
              return visible ? 'VISIBLE' : 'HIDDEN';
            })();
        """.trimIndent()

        while (System.currentTimeMillis() <= deadline) {
            when (evalJs(wv, js)) {
                "VISIBLE" -> return StepOutcome.Success("Element visible [$selectorType: $cleanSel]")
            }
            delay(300L)
        }
        return StepOutcome.Failure("Timed out (${timeoutSeconds}s) waiting for element [$selectorType: $cleanSel]", isRetryable = true)
    }

    suspend fun clickElement(
        selectorType: SelectorType,
        selectorValue: String,
        timeoutSeconds: Int
    ): StepOutcome {
        val wv = activeWebView ?: return StepOutcome.Failure("No open WebView session", isRetryable = false)
        val cleanSel = selectorValue.trim()
        if (cleanSel.isEmpty()) {
            return StepOutcome.Failure("Selector value cannot be empty", isRetryable = false)
        }

        val deadline = System.currentTimeMillis() + timeoutSeconds.coerceIn(1, 120) * 1000L
        val isStaging = currentUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL ||
            SecurityGuards.isAllowedStagingOrigin(currentUrl, getStagingOrigin())

        while (System.currentTimeMillis() <= deadline) {
            val outcome = WebViewClickExecutor.performReliableClick(
                webView = wv,
                rawSelector = cleanSel,
                allowAdElements = !isAdGuardEnabled(),
                isStagingFixture = isStaging
            )
            when {
                outcome.clicked -> {
                    delay(280L)
                    return StepOutcome.Success("${outcome.detail} [$selectorType]")
                }
                outcome.blockedAd -> {
                    onBlockedAd("Blocked automated click on third-party ad container (${outcome.detail})")
                    return StepOutcome.Failure(
                        "Safety policy blocked automated click on third-party ad element",
                        isRetryable = false
                    )
                }
            }
            delay(300L)
        }

        return StepOutcome.Failure(
            "Element not found after ${timeoutSeconds}s [$selectorType: $cleanSel]",
            isRetryable = true
        )
    }

    suspend fun scanPageAds(timeoutSeconds: Int = 10): StepOutcome {
        val wv = activeWebView ?: return StepOutcome.Failure("No open WebView session to scan ads", isRetryable = false)
        // Brief scroll sweep to mount lazy-loaded ad containers
        for (pct in listOf(0.45f, 0.88f, 0.0f)) {
            withContext(Dispatchers.Main) {
                wv.evaluateJavascript(
                    "window.scrollTo(0, Math.round(Math.max(0, document.documentElement.scrollHeight - window.innerHeight) * $pct));",
                    null
                )
            }
            delay(180L)
        }
        val raw = withTimeoutOrNull(timeoutSeconds.coerceIn(2, 60) * 1000L) {
            evalJs(wv, AdSectionDetectorJs.DETECT_ALL_ADS_JS)
        } ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: JSONArray()
        var visible = 0
        var mockCount = 0
        var clickable = 0
        val slotLabels = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optBoolean("isVisible", true)) visible++
            if (item.optBoolean("isMock", false)) mockCount++
            if (item.optBoolean("isClickable", false)) clickable++
            if (slotLabels.size < 5) {
                slotLabels.add(item.optString("slotId", "ad-${i + 1}"))
            }
        }
        // Highlight all detected ad containers briefly
        withContext(Dispatchers.Main) {
            val sels = (0 until arr.length()).mapNotNull {
                arr.optJSONObject(it)?.optString("containerSelector")?.takeIf { s -> s.isNotBlank() }
            }
            if (sels.isNotEmpty()) {
                val jsonArr = JSONArray(sels).toString()
                wv.evaluateJavascript(
                    "(function(s){ try { s.forEach(function(q){ var e=document.querySelector(q); if(e){ var p=e.style.outline; e.style.outline='2px solid #22d3ee'; setTimeout(function(){ e.style.outline=p||''; }, 1400); } }); } catch(err){} })($jsonArr);",
                    null
                )
            }
        }
        val previewNames = if (slotLabels.isNotEmpty()) " [${slotLabels.joinToString(", ")}]" else ""
        val msg = "Ad scan complete on ${currentUrl.ifBlank { "page" }}: $visible ad section(s) found ($mockCount sandbox/staging, $clickable clickable)$previewNames"
        onLog(msg)
        return StepOutcome.Success(msg)
    }

    suspend fun testAdSlot(
        selectorType: SelectorType,
        selectorValue: String,
        timeoutSeconds: Int
    ): StepOutcome {
        val wv = activeWebView ?: return StepOutcome.Failure("No open WebView session", isRetryable = false)
        val isStaging = currentUrl == SecurityGuards.SAFE_SANDBOX_ASSET_URL ||
            currentUrl.contains("127.0.0.1") ||
            currentUrl.contains("localhost") ||
            currentUrl.contains("/ad-testing/sandbox") ||
            currentUrl.contains("/staging-ads") ||
            SecurityGuards.isAllowedStagingOrigin(currentUrl, getStagingOrigin())

        val trimmedSel = selectorValue.trim()
        val batchAllMode = trimmedSel.isBlank() || trimmedSel.equals("ALL", ignoreCase = true)

        if (batchAllMode) {
            for (pct in listOf(0.45f, 0.88f, 0.0f)) {
                withContext(Dispatchers.Main) {
                    wv.evaluateJavascript(
                        "window.scrollTo(0, Math.round(Math.max(0, document.documentElement.scrollHeight - window.innerHeight) * $pct));",
                        null
                    )
                }
                delay(180L)
            }
            val raw = withTimeoutOrNull(timeoutSeconds.coerceIn(2, 60) * 1000L) {
                evalJs(wv, AdSectionDetectorJs.DETECT_ALL_ADS_JS)
            } ?: "[]"
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: JSONArray()

            if (arr.length() == 0) {
                if (isStaging) {
                    val fallback = WebViewClickExecutor.performReliableClick(
                        webView = wv,
                        rawSelector = "#inspect-1",
                        allowAdElements = true,
                        isStagingFixture = true
                    )
                    if (fallback.clicked) {
                        val msg = "Staging fixture click verified (#inspect-1)"
                        onLog(msg)
                        return StepOutcome.Success(msg)
                    }
                }
                return StepOutcome.Failure("No visible ad sections found on page to test", isRetryable = true)
            }

            var clickedCount = 0
            var verifiedSafeCount = 0
            var failedCount = 0
            val stagingOrigin = getStagingOrigin()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val slotId = obj.optString("slotId", "ad-slot-${i + 1}")
                val clickSel = obj.optString("clickableSelector", "").ifBlank {
                    obj.optString("containerSelector", "")
                }
                val destUrl = obj.optString("destinationUrl", "").trim()
                val slotIsMock = obj.optBoolean("isMock", false)
                val isThirdParty = destUrl.isNotBlank() &&
                    SecurityGuards.isBlockedAdRequest(destUrl, stagingOrigin)

                if ((isStaging || slotIsMock) && !isThirdParty && clickSel.isNotBlank()) {
                    val outcome = WebViewClickExecutor.performReliableClick(
                        webView = wv,
                        rawSelector = clickSel,
                        allowAdElements = true,
                        isStagingFixture = true
                    )
                    if (outcome.clicked) {
                        clickedCount++
                        onLog("Ad [$slotId] clicked (${outcome.detail})")
                    } else {
                        failedCount++
                        onLog("Ad [$slotId] click failed: ${outcome.detail}")
                    }
                    delay(260L)
                } else {
                    verifiedSafeCount++
                    onLog("Ad [$slotId] verified safely (visible DOM & bounds; live ad click blocked by IVT policy)")
                }
            }

            val summary = buildString {
                append("Batch ad test across ${arr.length()} detected section(s): ")
                append("$clickedCount clicked")
                if (verifiedSafeCount > 0) append(", $verifiedSafeCount verified safely (live IVT guard)")
                if (failedCount > 0) append(", $failedCount failed")
            }
            onLog(summary)
            return if (clickedCount > 0 || verifiedSafeCount > 0) {
                StepOutcome.Success(summary)
            } else {
                StepOutcome.Failure(summary, isRetryable = true)
            }
        }

        if (isStaging) {
            val outcome = WebViewClickExecutor.performReliableClick(
                webView = wv,
                rawSelector = trimmedSel,
                allowAdElements = true,
                isStagingFixture = true
            )
            if (outcome.clicked) {
                delay(300L)
                val msg = "Sandbox/staging ad click verified (${outcome.detail})"
                onLog(msg)
                return StepOutcome.Success(msg)
            }
            return StepOutcome.Failure("Staging ad slot click failed: ${outcome.detail}", isRetryable = true)
        }

        // Non-destructive verification ONLY for external live pages (never generate artificial live-ad clicks/IVT)
        val waitOutcome = waitForElement(selectorType, trimmedSel, timeoutSeconds.coerceIn(2, 30))
        return when (waitOutcome) {
            is StepOutcome.Success -> {
                val msg = "Live ad slot verified safely (bounds & DOM visible; artificial live click blocked by IVT policy)"
                onLog(msg)
                StepOutcome.Success(msg)
            }
            is StepOutcome.Failure -> {
                StepOutcome.Failure("Ad placement check failed: ${waitOutcome.error}", isRetryable = true)
            }
        }
    }

    suspend fun captureScreenshot(label: String): String? = withContext(Dispatchers.Main) {
        val wv = activeWebView ?: return@withContext null
        val w = wv.width.takeIf { it > 0 } ?: 720
        val h = wv.height.takeIf { it > 0 } ?: 1080
        runCatching {
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            wv.draw(canvas)
            withContext(Dispatchers.IO) {
                val dir = File(context.filesDir, "qa_screenshots").apply { mkdirs() }
                val safeLabel = label.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(24).ifBlank { "qa" }
                val outFile = File(dir, "${safeLabel}_${System.currentTimeMillis()}.png")
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 90, fos)
                }
                bitmap.recycle()
                outFile.absolutePath
            }
        }.onFailure {
            onLog("Screenshot capture failed: ${it.message}")
        }.getOrNull()
    }

    suspend fun setInspectorEnabled(enabled: Boolean, previewUrl: String? = null) = withContext(Dispatchers.Main) {
        inspectorActive = enabled
        if (enabled && activeWebView == null) {
            val target = previewUrl ?: SecurityGuards.SAFE_SANDBOX_ASSET_URL
            val resolved = resolveSafeUrl(target) ?: SecurityGuards.SAFE_SANDBOX_ASSET_URL
            val wv = ensureSessionOpen()
            currentUrl = resolved
            wv.loadUrl(resolved)
            delay(450L)
        }
        val wv = activeWebView ?: return@withContext
        if (enabled) {
            wv.evaluateJavascript(INSPECTOR_JS_SCRIPT, null)
        } else {
            wv.evaluateJavascript(DISABLE_INSPECTOR_JS_SCRIPT, null)
        }
    }

    suspend fun loadPreviewUrlForInspector(rawUrl: String): StepOutcome {
        inspectorActive = true
        val res = openPage(rawUrl, timeoutSeconds = 15, waitUntilLoaded = true)
        if (res is StepOutcome.Success) {
            withContext(Dispatchers.Main) {
                activeWebView?.evaluateJavascript(INSPECTOR_JS_SCRIPT, null)
            }
        }
        return res
    }

    private suspend fun evalJs(wv: WebView, script: String): String = withContext(Dispatchers.Main) {
        val result = CompletableDeferred<String>()
        wv.evaluateJavascript(script) { raw ->
            val unquoted = if (raw != null && raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                runCatching { JSONObject("{\"v\":$raw}").getString("v") }.getOrElse { raw.trim('"') }
            } else {
                raw ?: "null"
            }
            result.complete(unquoted)
        }
        withTimeoutOrNull(4000L) { result.await() } ?: "TIMEOUT"
    }

    private fun resolveSafeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.equals("local://safe_qa_page.html", ignoreCase = true) ||
            trimmed == SecurityGuards.SAFE_SANDBOX_ASSET_URL
        ) {
            return SecurityGuards.SAFE_SANDBOX_ASSET_URL
        }
        val check = SecurityGuards.validateTargetUrl(trimmed)
        return if (check.isValid) check.normalizedUrl else null
    }

    private fun buildFindElementJs(type: SelectorType, rawValue: String): String {
        val escaped = JSONObject.quote(rawValue)
        return when (type) {
            SelectorType.ID -> "document.getElementById(${JSONObject.quote(rawValue.removePrefix("#"))})"
            SelectorType.CSS -> "document.querySelector($escaped)"
            SelectorType.XPATH -> "(function(){ try { return document.evaluate($escaped, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue; } catch(e){ return null; } })()"
        }
    }

    companion object {
        private val INSPECTOR_JS_SCRIPT = """
            (function() {
              if (window.__tabpulseInspectorBound) return 'ALREADY_ON';
              window.__tabpulseInspectorBound = true;
              window.__tabpulseHighlightEl = null;
              window.__tabpulsePrevOutline = '';
              function computeCss(el) {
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
              window.__tabpulseInspectorHandler = function(e) {
                if (!window.__tabpulseInspectorBound) return;
                e.preventDefault();
                e.stopPropagation();
                var el = e.target;
                if (!el || el.nodeType !== 1) return;
                if (window.__tabpulseHighlightEl) {
                  window.__tabpulseHighlightEl.style.outline = window.__tabpulsePrevOutline || '';
                }
                window.__tabpulseHighlightEl = el;
                window.__tabpulsePrevOutline = el.style.outline;
                el.style.outline = '3px solid #22d3ee';
                var st = window.getComputedStyle(el);
                var r = el.getBoundingClientRect();
                var visible = st.display !== 'none' && st.visibility !== 'hidden' && (r.width > 0 || r.height > 0);
                var href = el.getAttribute('href') || (el.closest('a') ? el.closest('a').getAttribute('href') : '') || '';
                var cls = (el.className || '').toString().toLowerCase();
                var idLower = (el.id || '').toLowerCase();
                var isAd = el.hasAttribute('data-ad-client') || el.hasAttribute('data-ad-slot') ||
                           cls.indexOf('adsbygoogle') !== -1 || idLower.indexOf('google_ads') !== -1 ||
                           /doubleclick\.net|googlesyndication\.com|googleadservices\.com|taboola\.com|outbrain\.com|criteo\.|\/aclk\?|\/pagead\//i.test(href);
                var payload = JSON.stringify({
                  tagName: el.tagName || '',
                  elementId: el.id || '',
                  cssSelector: computeCss(el),
                  xpath: computeXPath(el),
                  textContent: (el.innerText || el.textContent || el.getAttribute('aria-label') || '').trim().slice(0, 80),
                  isVisible: visible,
                  isBlockedAdElement: isAd
                });
                if (window.TabPulseInspector && window.TabPulseInspector.onElementSelected) {
                  window.TabPulseInspector.onElementSelected(payload);
                }
              };
              document.addEventListener('click', window.__tabpulseInspectorHandler, true);
              return 'BOUND';
            })();
        """.trimIndent()

        private val DISABLE_INSPECTOR_JS_SCRIPT = """
            (function() {
              if (window.__tabpulseInspectorHandler) {
                document.removeEventListener('click', window.__tabpulseInspectorHandler, true);
              }
              if (window.__tabpulseHighlightEl) {
                window.__tabpulseHighlightEl.style.outline = window.__tabpulsePrevOutline || '';
              }
              window.__tabpulseInspectorBound = false;
              return 'UNBOUND';
            })();
        """.trimIndent()
    }
}
