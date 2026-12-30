package com.example.data

import com.example.model.AdTestReportUi
import com.example.model.AdTestStatus
import com.example.model.AdTestViewport
import com.example.model.DetectedAdUi
import com.example.vpn.VpnTunnelRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class AdTestingApiClient {

    suspend fun scanWebsite(
        baseUrl: String,
        targetUrl: String,
        viewport: AdTestViewport,
        proxyId: String?,
        authorizedOwner: Boolean
    ): Result<AdTestReportUi> = postReport(
        baseUrl = baseUrl,
        endpoint = "/api/ad-testing/scan",
        payload = JSONObject().apply {
            put("url", targetUrl)
            put("viewport", viewport.apiValue)
            if (!proxyId.isNullOrBlank()) put("proxy_id", proxyId)
            put("authorized_owner", authorizedOwner)
        }
    )

    suspend fun testAds(
        baseUrl: String,
        targetUrl: String,
        viewport: AdTestViewport,
        proxyId: String?,
        authorizedOwner: Boolean
    ): Result<AdTestReportUi> = postReport(
        baseUrl = baseUrl,
        endpoint = "/api/ad-testing/test",
        payload = JSONObject().apply {
            put("url", targetUrl)
            put("viewport", viewport.apiValue)
            if (!proxyId.isNullOrBlank()) put("proxy_id", proxyId)
            put("authorized_owner", authorizedOwner)
            put("allow_sandbox_clicks", true)
        }
    )

    suspend fun fetchHistory(baseUrl: String, limit: Int = 20): Result<List<AdTestReportUi>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = baseUrl.trim().trimEnd('/')
            val req = Request.Builder()
                .url("$cleanBase/api/ad-testing/history?limit=$limit")
                .get()
                .build()
            val client = VpnTunnelRouter.buildOkHttpClient(useActiveTunnel = false, timeoutSeconds = 15L)
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val raw = resp.body?.string() ?: "{}"
                val root = JSONObject(raw)
                val arr = root.optJSONArray("reports") ?: JSONArray()
                (0 until arr.length()).map { idx -> parseReport(cleanBase, arr.getJSONObject(idx)) }
            }
        }
    }

    private suspend fun postReport(
        baseUrl: String,
        endpoint: String,
        payload: JSONObject
    ): Result<AdTestReportUi> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = baseUrl.trim().trimEnd('/')
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("$cleanBase$endpoint")
                .post(body)
                .build()
            val client = VpnTunnelRouter.buildOkHttpClient(useActiveTunnel = true, timeoutSeconds = 60L)
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string() ?: "{}"
                if (!resp.isSuccessful) {
                    val detail = runCatching { JSONObject(raw).optString("detail") }.getOrNull()
                    error(detail?.takeIf { it.isNotBlank() } ?: "Backend HTTP ${resp.code}")
                }
                parseReport(cleanBase, JSONObject(raw))
            }
        }
    }

    private fun parseReport(cleanBase: String, json: JSONObject): AdTestReportUi {
        val vpStr = json.optString("viewport", "mobile")
        val viewport = if (vpStr.equals("desktop", ignoreCase = true)) AdTestViewport.DESKTOP else AdTestViewport.MOBILE
        val itemsArr = json.optJSONArray("items") ?: JSONArray()
        val items = (0 until itemsArr.length()).map { idx ->
            val obj = itemsArr.getJSONObject(idx)
            val rawShot = obj.optString("screenshot_url", "").takeIf { it.isNotBlank() && it != "null" }
            val absShot = rawShot?.let { if (it.startsWith("http")) it else "$cleanBase$it" }
            val stStr = obj.optString("status", "PENDING").uppercase()
            val status = when (stStr) {
                "PASSED" -> AdTestStatus.PASSED
                "FAILED" -> AdTestStatus.FAILED
                else -> AdTestStatus.PENDING
            }
            DetectedAdUi(
                id = obj.optString("id"),
                slotId = obj.optString("slot_id"),
                title = obj.optString("title"),
                imageUrl = obj.optString("image_url"),
                destinationUrl = obj.optString("destination_url"),
                clickableSelector = obj.optString("clickable_selector"),
                x = obj.optInt("x"),
                y = obj.optInt("y"),
                width = obj.optInt("width"),
                height = obj.optInt("height"),
                isVisible = obj.optBoolean("is_visible", true),
                isClickable = obj.optBoolean("is_clickable", false),
                isSandboxOrMock = obj.optBoolean("is_sandbox_or_mock", false),
                isThirdPartyAdNetwork = obj.optBoolean("is_third_party_ad_network", false),
                screenshotUrl = absShot,
                status = status,
                httpStatus = if (obj.isNull("http_status")) null else obj.optInt("http_status"),
                safetyMode = obj.optString("safety_mode", "PENDING_SCAN"),
                notes = obj.optString("notes", "")
            )
        }
        val rawFull = json.optString("full_screenshot_url", "").takeIf { it.isNotBlank() && it != "null" }
        return AdTestReportUi(
            runId = json.optString("run_id"),
            url = json.optString("url"),
            viewport = viewport,
            mode = json.optString("mode", "SCAN"),
            pageTitle = json.optString("page_title"),
            fullScreenshotUrl = rawFull?.let { if (it.startsWith("http")) it else "$cleanBase$it" },
            totalDetected = json.optInt("total_detected", items.size),
            passedCount = json.optInt("passed_count", items.count { it.status == AdTestStatus.PASSED }),
            failedCount = json.optInt("failed_count", items.count { it.status == AdTestStatus.FAILED }),
            pendingCount = json.optInt("pending_count", items.count { it.status == AdTestStatus.PENDING }),
            aiSummary = json.optString("ai_summary"),
            items = items,
            timestampMs = System.currentTimeMillis()
        )
    }
}
