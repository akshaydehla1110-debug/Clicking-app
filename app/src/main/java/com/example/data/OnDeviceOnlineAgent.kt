package com.example.data

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Real on-device online QA inspector so the Agent runs live on Android
 * even when no remote FastAPI/LambdaTest server is connected.
 * Does NOT click ads or fabricate traffic — performs read-only HTTP & HTML structure checks.
 */
object OnDeviceOnlineAgent {

    private val directClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    data class InspectionOutcome(
        val ok: Boolean,
        val statusCode: Int,
        val durationSeconds: Double,
        val sectionsInspected: Int,
        val brokenLinks: Int,
        val adPlacements: Int,
        val jsErrors: Int,
        val summary: String
    )

    fun deviceLabel(): String = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim().ifEmpty { "Android Device" }
    fun osVersionLabel(): String = Build.VERSION.RELEASE ?: "Android"

    suspend fun inspectLiveUrl(rawUrl: String): InspectionOutcome = withContext(Dispatchers.IO) {
        val validation = SecurityGuards.validateTargetUrl(rawUrl)
        if (!validation.isValid || validation.normalizedUrl == null) {
            return@withContext InspectionOutcome(
                ok = false,
                statusCode = 0,
                durationSeconds = 0.0,
                sectionsInspected = 0,
                brokenLinks = 0,
                adPlacements = 0,
                jsErrors = 1,
                summary = validation.errorMessage ?: "Invalid target URL"
            )
        }

        val target = validation.normalizedUrl
        val startNanos = System.nanoTime()
        val hasActiveRelay = com.example.vpn.VpnTunnelRouter.activeJavaProxy != null &&
            !com.example.vpn.VpnTunnelRouter.isWebViewFallbackDirect
        val primaryClient = if (hasActiveRelay) {
            com.example.vpn.VpnTunnelRouter.buildOkHttpClient(useActiveTunnel = true, timeoutSeconds = 8L)
        } else {
            directClient
        }

        try {
            return@withContext executeInspection(primaryClient, target, startNanos)
        } catch (primaryEx: Exception) {
            if (hasActiveRelay) {
                // Retry transparently over direct client so Agent continues running even if a public relay stalls
                runCatching {
                    return@withContext executeInspection(directClient, target, startNanos)
                }
            }
            val durationSec = ((System.nanoTime() - startNanos) / 1_000_000_000.0)
            val roundedSec = Math.round(durationSec * 10.0) / 10.0
            InspectionOutcome(
                ok = false,
                statusCode = 0,
                durationSeconds = roundedSec.coerceAtLeast(0.1),
                sectionsInspected = 0,
                brokenLinks = 1,
                adPlacements = 0,
                jsErrors = 1,
                summary = SecurityGuards.maskProxyCredentials(primaryEx.message?.take(80) ?: "Network error")
            )
        }
    }

    private fun executeInspection(
        httpClient: OkHttpClient,
        target: String,
        startNanos: Long
    ): InspectionOutcome {
        val req = Request.Builder()
            .url(target)
            .header("User-Agent", "TabPulseQA-OnlineAgent/1.0")
            .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8")
            .build()

        return httpClient.newCall(req).execute().use { resp ->
            val html = resp.body?.string()?.take(200_000).orEmpty()
            val sections = Regex("""<(section|article|main|header|footer|nav)\b""", RegexOption.IGNORE_CASE)
                .findAll(html)
                .count()
                .coerceAtLeast(if (html.isNotBlank()) 1 else 0)

            val adRegex = Regex(
                """(adsbygoogle|googletag|ad[-_]?slot|ad[-_]?container|data-ad[-_]?client|data-ad[-_]?slot)""",
                RegexOption.IGNORE_CASE
            )
            val adPlacements = adRegex.findAll(html).count()

            val hrefRegex = Regex("""href\s*=\s*["'](https?://[^"'#\s]+)["']""", RegexOption.IGNORE_CASE)
            val candidateLinks = hrefRegex.findAll(html)
                .map { it.groupValues[1] }
                .distinct()
                .filter { link ->
                    SecurityGuards.validateTargetUrl(link).isValid &&
                        !SecurityGuards.isBlockedAdRequest(link)
                }
                .take(4)
                .toList()

            var broken = 0
            for (link in candidateLinks) {
                val linkOk = runCatching {
                    val headReq = Request.Builder()
                        .url(link)
                        .head()
                        .header("User-Agent", "TabPulseQA-OnlineAgent/1.0")
                        .build()
                    httpClient.newCall(headReq).execute().use { it.code < 400 }
                }.getOrDefault(false)
                if (!linkOk) broken++
            }

            val durationSec = ((System.nanoTime() - startNanos) / 1_000_000_000.0)
            val roundedSec = Math.round(durationSec * 10.0) / 10.0
            val jsErrs = if (resp.code >= 400) 1 else 0
            val ok = resp.code in 200..399

            InspectionOutcome(
                ok = ok,
                statusCode = resp.code,
                durationSeconds = roundedSec.coerceAtLeast(0.1),
                sectionsInspected = sections,
                brokenLinks = broken,
                adPlacements = adPlacements,
                jsErrors = jsErrs,
                summary = "HTTP ${resp.code} · $sections sections · $adPlacements ad slots · $broken broken links"
            )
        }
    }
}
