package com.example.data

import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

data class WebViewClickOutcome(
    val clicked: Boolean,
    val blockedAd: Boolean = false,
    val notFound: Boolean = false,
    val detail: String
)

/**
 * Reliable WebView click helper:
 * 1. Resolves XPath, CSS selectors, or human-readable button/link text.
 * 2. Scrolls the target element synchronously into viewport center.
 * 3. Dispatches real Android MotionEvent (ACTION_DOWN -> ACTION_UP) on the WebView when attached
 *    with valid bounds, so userActivation, SPA handlers, links, and iframes respond like a real tap.
 * 4. Dispatches DOM pointer/mouse/click fallback if needed (or when headless/0-sized in unit tests).
 */
object WebViewClickExecutor {

    fun parseXyPercent(rawSelector: String): Pair<Float, Float>? {
        val clean = rawSelector.trim()
        if (!clean.startsWith("xy:", ignoreCase = true)) return null
        val parts = clean.substring(3).split(",")
        if (parts.size != 2) return null
        val x = parts[0].trim().removeSuffix("%").toFloatOrNull() ?: return null
        val y = parts[1].trim().removeSuffix("%").toFloatOrNull() ?: return null
        if (!x.isFinite() || !y.isFinite()) return null
        return x.coerceIn(1f, 99f) to y.coerceIn(1f, 99f)
    }

    suspend fun performReliableClick(
        webView: WebView,
        rawSelector: String,
        allowAdElements: Boolean,
        isStagingFixture: Boolean = false
    ): WebViewClickOutcome {
        val cleanSel = rawSelector.trim()
        if (cleanSel.isEmpty()) {
            return WebViewClickOutcome(clicked = false, notFound = true, detail = "Empty selector")
        }

        val pinCoords = parseXyPercent(cleanSel)
        if (pinCoords != null) {
            return performPinCoordinateClick(
                webView = webView,
                xPct = pinCoords.first,
                yPct = pinCoords.second,
                allowAdElements = allowAdElements || isStagingFixture
            )
        }

        val escSel = JSONObject.quote(cleanSel)
        val allowAdsFlag = if (allowAdElements || isStagingFixture) "true" else "false"

        val locateScript = """
            (function() {
              var q = $escSel;
              var allowAds = $allowAdsFlag;
              var el = null;

              function isVisible(node) {
                if (!node || node.nodeType !== 1) return false;
                var cs = window.getComputedStyle(node);
                if (!cs || cs.display === 'none' || cs.visibility === 'hidden' || parseFloat(cs.opacity || '1') === 0) return false;
                var r = node.getBoundingClientRect();
                return r.width > 1 && r.height > 1;
              }

              if (q.indexOf('TEXT:') === 0) {
                q = q.slice(5).trim();
              }

              // 1. XPath
              if (q.indexOf('//') === 0 || q.indexOf('(//') === 0) {
                try {
                  el = document.evaluate(q, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue;
                } catch(e) {}
              }

              // 2. CSS Selector
              if (!el) {
                try {
                  var all = Array.from(document.querySelectorAll(q));
                  el = all.find(isVisible) || all[0] || null;
                } catch(e) {}
              }

              // 3. Text / aria-label / href / title / alt fallback
              if (!el) {
                var needle = q.toLowerCase().trim();
                var pool = Array.from(document.querySelectorAll(
                  'a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], [onclick], summary, .btn, .button'
                ));
                var visiblePool = pool.filter(isVisible);
                var searchPool = visiblePool.length ? visiblePool : pool;

                el = searchPool.find(function(c) {
                  var t = (c.innerText || c.value || c.getAttribute('aria-label') || c.getAttribute('title') || '').trim().toLowerCase();
                  return t === needle;
                }) || searchPool.find(function(c) {
                  var t = (c.innerText || c.value || c.getAttribute('aria-label') || c.getAttribute('title') || c.getAttribute('href') || '').trim().toLowerCase();
                  return needle.length > 0 && t.indexOf(needle) !== -1;
                });

                // Also check generic clickable leaf elements by visible text
                if (!el && needle.length > 0) {
                  var leaves = Array.from(document.querySelectorAll('span, div, p, h2, h3, li')).filter(isVisible);
                  el = leaves.find(function(c) {
                    var t = (c.innerText || '').trim().toLowerCase();
                    return t === needle || (t.length <= 80 && t.indexOf(needle) !== -1);
                  }) || null;
                }
              }

              if (!el) {
                return JSON.stringify({ status: 'NOT_FOUND' });
              }

              var clickable = el.closest('a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], summary, [onclick]') || el;
              if (clickable && isVisible(clickable)) {
                el = clickable;
              }

              var href = el.getAttribute('href') || (el.closest('a') ? el.closest('a').getAttribute('href') : '') || '';
              var cls = ((el.className || '') + ' ' + (el.id || '')).toLowerCase();
              var isAd = cls.indexOf('adsbygoogle') !== -1 || cls.indexOf('adsterra') !== -1 ||
                href.indexOf('doubleclick') !== -1 || href.indexOf('googlesyndication') !== -1 ||
                href.indexOf('googleadservices') !== -1 || href.indexOf('adsterra') !== -1 ||
                el.hasAttribute('data-ad-client') || el.hasAttribute('data-ad-slot') ||
                el.hasAttribute('data-mock-ad') || el.hasAttribute('data-staging-test-ad');

              if (isAd && !allowAds) {
                return JSON.stringify({ status: 'BLOCKED_AD', href: href });
              }

              try {
                el.scrollIntoView({ behavior: 'auto', block: 'center', inline: 'center' });
              } catch(e) {
                el.scrollIntoView(true);
              }

              // Brief visual highlight so user can see the target
              try {
                var prevOutline = el.style.outline;
                el.style.outline = '2px solid #22d3ee';
                setTimeout(function() { el.style.outline = prevOutline || ''; }, 700);
              } catch(e) {}

              var rect = el.getBoundingClientRect();
              var cx = rect.left + rect.width / 2;
              var cy = rect.top + rect.height / 2;
              var tag = (el.tagName || 'el').toLowerCase();
              var txt = (el.innerText || el.value || el.getAttribute('aria-label') || '').trim().replace(/\s+/g, ' ').slice(0, 36);

              return JSON.stringify({
                status: 'READY',
                tag: tag,
                text: txt,
                cx: cx,
                cy: cy,
                vw: window.innerWidth || 1,
                vh: window.innerHeight || 1,
                isIframe: tag === 'iframe'
              });
            })();
        """.trimIndent()

        val locateRaw = evalJs(webView, locateScript)
        val obj = runCatching { JSONObject(locateRaw) }.getOrNull()
        val status = obj?.optString("status", "NOT_FOUND") ?: "NOT_FOUND"

        if (status == "BLOCKED_AD") {
            val href = obj?.optString("href").orEmpty()
            return WebViewClickOutcome(
                clicked = false,
                blockedAd = true,
                detail = "Blocked ad click on '$cleanSel' ($href)"
            )
        }
        if (status != "READY") {
            return WebViewClickOutcome(
                clicked = false,
                notFound = true,
                detail = "Element not found for '$cleanSel'"
            )
        }

        delay(120L)

        val tag = obj?.optString("tag", "el").orEmpty()
        val labelTxt = obj?.optString("text", "").orEmpty()
        val isIframe = obj?.optBoolean("isIframe", false) ?: false

        // Re-measure element center after scroll settle + dispatch real Android touch event
        val recheckScript = """
            (function() {
              var q = $escSel;
              if (q.indexOf('TEXT:') === 0) q = q.slice(5).trim();
              var el = null;
              if (q.indexOf('//') === 0 || q.indexOf('(//') === 0) {
                try { el = document.evaluate(q, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue; } catch(e) {}
              }
              if (!el) {
                try {
                  var all = Array.from(document.querySelectorAll(q));
                  el = all.find(function(n){ var r = n.getBoundingClientRect(); return r.width > 1 && r.height > 1; }) || all[0] || null;
                } catch(e) {}
              }
              if (!el) {
                var needle = q.toLowerCase().trim();
                var pool = Array.from(document.querySelectorAll('a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], [onclick], summary, .btn, .button, span, div'));
                el = pool.find(function(c) {
                  var t = (c.innerText || c.value || c.getAttribute('aria-label') || '').trim().toLowerCase();
                  return t === needle || (needle.length > 0 && t.indexOf(needle) !== -1);
                }) || null;
              }
              if (!el) return JSON.stringify({ ok: false });
              var clickable = el.closest('a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], summary, [onclick]') || el;
              if (clickable) el = clickable;
              var r = el.getBoundingClientRect();
              return JSON.stringify({
                ok: true,
                cx: r.left + r.width / 2,
                cy: r.top + r.height / 2,
                vw: window.innerWidth || 1,
                vh: window.innerHeight || 1
              });
            })();
        """.trimIndent()

        val recheckObj = runCatching { JSONObject(evalJs(webView, recheckScript)) }.getOrNull()
        val cx = (recheckObj?.optDouble("cx", obj?.optDouble("cx", 0.0) ?: 0.0) ?: 0.0).toFloat()
        val cy = (recheckObj?.optDouble("cy", obj?.optDouble("cy", 0.0) ?: 0.0) ?: 0.0).toFloat()
        val vw = (recheckObj?.optDouble("vw", obj?.optDouble("vw", 1.0) ?: 1.0) ?: 1.0).toFloat().coerceAtLeast(1f)
        val vh = (recheckObj?.optDouble("vh", obj?.optDouble("vh", 1.0) ?: 1.0) ?: 1.0).toFloat().coerceAtLeast(1f)

        val didNativeTouch = withContext(Dispatchers.Main) {
            if (webView.width > 10 && webView.height > 10) {
                val tapX = ((cx / vw) * webView.width.toFloat()).coerceIn(6f, (webView.width - 6).toFloat())
                val tapY = ((cy / vh) * webView.height.toFloat()).coerceIn(6f, (webView.height - 6).toFloat())
                val downTime = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, tapX, tapY, 0)
                val up = MotionEvent.obtain(downTime, downTime + 45L, MotionEvent.ACTION_UP, tapX, tapY, 0)
                runCatching {
                    webView.dispatchTouchEvent(down)
                    webView.dispatchTouchEvent(up)
                }
                down.recycle()
                up.recycle()
                true
            } else {
                false
            }
        }

        // If native touch was unavailable (or non-iframe element didn't navigate), ensure DOM click handler also fires cleanly
        if (!didNativeTouch || !isIframe) {
            delay(60L)
            val domClickScript = """
                (function() {
                  var q = $escSel;
                  if (q.indexOf('TEXT:') === 0) q = q.slice(5).trim();
                  var el = null;
                  if (q.indexOf('//') === 0 || q.indexOf('(//') === 0) {
                    try { el = document.evaluate(q, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue; } catch(e) {}
                  }
                  if (!el) {
                    try {
                      var all = Array.from(document.querySelectorAll(q));
                      el = all.find(function(n){ var r = n.getBoundingClientRect(); return r.width > 1 && r.height > 1; }) || all[0] || null;
                    } catch(e) {}
                  }
                  if (!el) {
                    var needle = q.toLowerCase().trim();
                    var pool = Array.from(document.querySelectorAll('a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], [onclick], summary, .btn, .button, span, div'));
                    el = pool.find(function(c) {
                      var t = (c.innerText || c.value || c.getAttribute('aria-label') || '').trim().toLowerCase();
                      return t === needle || (needle.length > 0 && t.indexOf(needle) !== -1);
                    }) || null;
                  }
                  if (!el) return 'NONE';
                  var clickable = el.closest('a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], summary, [onclick]') || el;
                  if (clickable) el = clickable;
                  // Skip extra DOM .click() if native touch already triggered an anchor navigation
                  var href = el.getAttribute('href') || '';
                  var didNative = ${if (didNativeTouch) "true" else "false"};
                  if (didNative && el.tagName === 'A' && href && href.charAt(0) !== '#') {
                    return 'NATIVE_NAV';
                  }
                  try { el.focus(); } catch(e) {}
                  try {
                    el.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true, view: window }));
                    el.dispatchEvent(new MouseEvent('mouseup', { bubbles: true, cancelable: true, view: window }));
                    el.click();
                  } catch(e) {
                    if (el.click) el.click();
                  }
                  return 'DOM_CLICK';
                })();
            """.trimIndent()
            evalJs(webView, domClickScript)
        }

        val summary = "Clicked <$tag${if (labelTxt.isNotBlank()) " ($labelTxt)" else ""}> for '$cleanSel'"
        return WebViewClickOutcome(clicked = true, detail = summary)
    }

    private suspend fun performPinCoordinateClick(
        webView: WebView,
        xPct: Float,
        yPct: Float,
        allowAdElements: Boolean
    ): WebViewClickOutcome {
        val inspectScript = """
            (function() {
              var vw = window.innerWidth || 1;
              var vh = window.innerHeight || 1;
              var px = (vw * ${xPct / 100f});
              var py = (vh * ${yPct / 100f});
              var el = document.elementFromPoint(px, py);
              if (!el) return JSON.stringify({ status: 'PIN_ONLY', tag: 'viewport', text: '', isIframe: true });
              var clickable = el.closest('a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], summary, [onclick]') || el;
              var href = clickable.getAttribute('href') || '';
              var cls = ((clickable.className || '') + ' ' + (clickable.id || '')).toLowerCase();
              var isAd = cls.indexOf('adsbygoogle') !== -1 || cls.indexOf('adsterra') !== -1 ||
                href.indexOf('doubleclick') !== -1 || href.indexOf('googlesyndication') !== -1 ||
                href.indexOf('googleadservices') !== -1 || href.indexOf('adsterra') !== -1 ||
                clickable.hasAttribute('data-ad-client') || clickable.hasAttribute('data-ad-slot') ||
                clickable.hasAttribute('data-mock-ad') || clickable.hasAttribute('data-staging-test-ad');
              if (isAd && ${if (allowAdElements) "false" else "true"}) {
                return JSON.stringify({ status: 'BLOCKED_AD', href: href });
              }
              try {
                var prevOutline = clickable.style.outline;
                clickable.style.outline = '2px solid #22d3ee';
                setTimeout(function() { clickable.style.outline = prevOutline || ''; }, 700);
              } catch(e) {}
              var tag = (clickable.tagName || 'el').toLowerCase();
              var txt = (clickable.innerText || clickable.value || clickable.getAttribute('aria-label') || '').trim().replace(/\s+/g, ' ').slice(0, 32);
              return JSON.stringify({
                status: 'READY',
                tag: tag,
                text: txt,
                isIframe: tag === 'iframe' || tag === 'canvas' || tag === 'object' || tag === 'embed'
              });
            })();
        """.trimIndent()

        val raw = evalJs(webView, inspectScript)
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        val status = obj?.optString("status", "PIN_ONLY") ?: "PIN_ONLY"
        if (status == "BLOCKED_AD") {
            return WebViewClickOutcome(
                clicked = false,
                blockedAd = true,
                detail = "Blocked ad click at pin (${xPct.toInt()}%, ${yPct.toInt()}%)"
            )
        }

        val tag = obj?.optString("tag", "viewport").orEmpty().ifBlank { "viewport" }
        val txt = obj?.optString("text", "").orEmpty()
        val isIframe = obj?.optBoolean("isIframe", true) ?: true

        val didNativeTouch = withContext(Dispatchers.Main) {
            if (webView.width > 10 && webView.height > 10) {
                val tapX = ((xPct / 100f) * webView.width.toFloat()).coerceIn(6f, (webView.width - 6).toFloat())
                val tapY = ((yPct / 100f) * webView.height.toFloat()).coerceIn(6f, (webView.height - 6).toFloat())
                val downTime = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, tapX, tapY, 0)
                val up = MotionEvent.obtain(downTime, downTime + 45L, MotionEvent.ACTION_UP, tapX, tapY, 0)
                runCatching {
                    webView.dispatchTouchEvent(down)
                    webView.dispatchTouchEvent(up)
                }
                down.recycle()
                up.recycle()
                true
            } else {
                false
            }
        }

        if (!didNativeTouch && !isIframe) {
            val domScript = """
                (function() {
                  var el = document.elementFromPoint(window.innerWidth * ${xPct / 100f}, window.innerHeight * ${yPct / 100f});
                  if (!el) return 'NONE';
                  var clickable = el.closest('a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], summary, [onclick]') || el;
                  try { clickable.click(); } catch(e) {}
                  return 'OK';
                })();
            """.trimIndent()
            evalJs(webView, domScript)
        }

        val hint = buildString {
            if (tag.isNotBlank() && tag != "viewport") append(" <$tag>")
            if (txt.isNotBlank()) append(" ($txt)")
        }
        return WebViewClickOutcome(
            clicked = true,
            detail = "Tapped visual pin (${xPct.toInt()}%, ${yPct.toInt()}%)$hint"
        )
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
        withTimeoutOrNull(3500L) { result.await() } ?: "null"
    }
}
