package com.example.data

import com.example.model.AutomationProfile
import com.example.model.CloudDeviceUi
import com.example.model.CloudWorkflowStatusUi
import com.example.model.DeviceAssignmentUi
import com.example.model.LtReportUi
import com.example.model.LtStatusUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Talks ONLY to the user's TabPulse QA FastAPI backend (/api/lambdatest/...).
 * LT_USERNAME and LT_ACCESS_KEY never exist on the Android device or in this APK.
 */
object LambdaTestApiClient {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    data class ApiResult<T>(
        val ok: Boolean,
        val data: T? = null,
        val message: String = ""
    )

    private fun normalizeBaseUrl(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        val check = SecurityGuards.validateTargetUrl(trimmed)
        if (!check.isValid || check.normalizedUrl == null) return null
        return check.normalizedUrl.trimEnd('/')
    }

    suspend fun pingHealth(baseUrl: String): ApiResult<String> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
            ?: return@withContext ApiResult(false, message = "Enter a valid http:// or https:// backend URL.")
        val startMs = System.currentTimeMillis()
        try {
            val req = Request.Builder().url("$base/api/health").get().build()
            client.newCall(req).execute().use { resp ->
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (!resp.isSuccessful) {
                    return@withContext ApiResult(false, message = "Backend returned HTTP ${resp.code} (${elapsed}ms)")
                }
                ApiResult(true, data = base, message = "LIVE · FastAPI healthy at $base (${elapsed}ms)")
            }
        } catch (e: Exception) {
            ApiResult(false, message = "Offline: ${e.message?.take(70) ?: "Cannot reach $base"}")
        }
    }

    suspend fun testConnection(baseUrl: String): ApiResult<LtStatusUi> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
            ?: return@withContext ApiResult(false, message = "Enter a valid backend http:// or https:// URL.")
        try {
            val req = Request.Builder()
                .url("$base/api/lambdatest/test-connection")
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext ApiResult(false, message = "Backend returned HTTP ${resp.code}.")
                }
                val json = JSONObject(body)
                val msg = json.optString("message", "Connection test completed.")
                val ok = json.optBoolean("authenticated", false)
                val quota = json.optJSONObject("quota")
                ApiResult(
                    ok = ok,
                    data = LtStatusUi(
                        configured = json.optBoolean("configured", false),
                        region = json.optString("region", "us"),
                        eligibleDeviceCount = json.optInt("eligible_android_devices", 0),
                        quotaRunning = if (quota != null && !quota.isNull("running")) quota.optInt("running") else null,
                        quotaMax = if (quota != null && !quota.isNull("max_concurrency")) quota.optInt("max_concurrency") else null
                    ),
                    message = msg
                )
            }
        } catch (e: Exception) {
            ApiResult(false, message = "Backend unreachable: ${e.message?.take(80) ?: "network error"}")
        }
    }

    suspend fun fetchStatus(baseUrl: String): ApiResult<LtStatusUi> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
            ?: return@withContext ApiResult(false, message = "Invalid backend URL.")
        try {
            val req = Request.Builder().url("$base/api/lambdatest/status").get().build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, message = "HTTP ${resp.code}")
                val j = JSONObject(body)
                ApiResult(
                    ok = true,
                    data = LtStatusUi(
                        state = j.optString("state", "IDLE"),
                        configured = j.optBoolean("configured", false),
                        region = j.optString("region", "us"),
                        currentDevice = j.optString("current_device").takeIf { it.isNotBlank() && it != "null" },
                        cycleCount = j.optInt("cycle_count", 0),
                        maxCycles = j.optInt("max_cycles", 3),
                        sessionsUsed = j.optInt("sessions_used", 0),
                        sessionLimit = j.optInt("session_limit", 5),
                        remainingSeconds = j.optInt("remaining_seconds", 0),
                        eligibleDeviceCount = j.optInt("eligible_device_count", 0),
                        quotaRunning = if (!j.isNull("quota_running")) j.optInt("quota_running") else null,
                        quotaMax = if (!j.isNull("quota_max")) j.optInt("quota_max") else null,
                        lastError = j.optString("last_error").takeIf { it.isNotBlank() && it != "null" }
                    )
                )
            }
        } catch (e: Exception) {
            ApiResult(false, message = e.message?.take(80) ?: "network error")
        }
    }

    suspend fun fetchReports(baseUrl: String): ApiResult<List<LtReportUi>> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
            ?: return@withContext ApiResult(false, message = "Invalid backend URL.")
        try {
            val req = Request.Builder().url("$base/api/lambdatest/reports?limit=50").get().build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, message = "HTTP ${resp.code}")
                val arr = JSONObject(body).optJSONArray("reports")
                val list = mutableListOf<LtReportUi>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val r = arr.getJSONObject(i)
                        list.add(
                            LtReportUi(
                                id = r.optString("id"),
                                websiteUrl = r.optString("website_url"),
                                deviceModel = r.optString("device_model"),
                                osVersion = r.optString("os_version"),
                                browserVersion = r.optString("browser_version"),
                                adPlacementsDetected = r.optInt("ad_placements_detected"),
                                lazyAdsDetected = r.optInt("lazy_ads_detected"),
                                testAdLoads = r.optInt("test_ad_loads"),
                                testImpressionEvents = r.optInt("test_impression_events"),
                                adLoadingFailures = r.optInt("ad_loading_failures"),
                                adRefreshVerified = r.optBoolean("ad_refresh_verified"),
                                pageSectionsInspected = r.optInt("page_sections_inspected"),
                                jsErrors = r.optInt("js_errors"),
                                sessionDurationSeconds = r.optDouble("session_duration_seconds", 0.0),
                                status = r.optString("status", "unknown"),
                                createdAt = r.optString("created_at")
                            )
                        )
                    }
                }
                ApiResult(true, data = list)
            }
        } catch (e: Exception) {
            ApiResult(false, message = e.message?.take(80) ?: "network error")
        }
    }

    suspend fun postControl(baseUrl: String, action: String, payload: JSONObject? = null): ApiResult<String> =
        withContext(Dispatchers.IO) {
            val base = normalizeBaseUrl(baseUrl)
                ?: return@withContext ApiResult(false, message = "Invalid backend URL.")
            try {
                val body = (payload?.toString() ?: "{}").toRequestBody(JSON_MEDIA)
                val req = Request.Builder()
                    .url("$base/api/lambdatest/$action")
                    .post(body)
                    .build()
                client.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                        return@withContext ApiResult(
                            false,
                            message = detail?.takeIf { it.isNotBlank() } ?: "Backend HTTP ${resp.code}"
                        )
                    }
                    ApiResult(true, message = "LambdaTest $action sent.")
                }
            } catch (e: Exception) {
                ApiResult(false, message = "Backend unreachable: ${e.message?.take(80) ?: "network error"}")
            }
        }

    suspend fun fetchDeviceInventory(baseUrl: String): ApiResult<List<CloudDeviceUi>> =
        deviceInventoryRequest(baseUrl, refresh = false)

    suspend fun refreshDeviceInventory(baseUrl: String): ApiResult<List<CloudDeviceUi>> =
        deviceInventoryRequest(baseUrl, refresh = true)

    private suspend fun deviceInventoryRequest(baseUrl: String, refresh: Boolean): ApiResult<List<CloudDeviceUi>> =
        withContext(Dispatchers.IO) {
            val base = normalizeBaseUrl(baseUrl)
                ?: return@withContext ApiResult(false, message = "Invalid backend URL.")
            try {
                val req = Request.Builder()
                    .url(if (refresh) "$base/api/lambdatest/devices/refresh" else "$base/api/lambdatest/devices/inventory")
                    .apply { if (refresh) post("{}".toRequestBody(JSON_MEDIA)) else get() }
                    .build()
                client.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@withContext ApiResult(false, message = "Backend HTTP ${resp.code}")
                    }
                    val json = JSONObject(text)
                    val devices = parseCloudDevices(json.optJSONArray("devices"))
                    val ok = if (json.has("ok")) json.optBoolean("ok", true) else true
                    val msg = json.optString("message").takeIf { it.isNotBlank() }
                        ?: "Loaded ${devices.size} real LambdaTest device(s)."
                    ApiResult(ok = ok, data = devices, message = msg)
                }
            } catch (e: Exception) {
                ApiResult(false, message = "Backend unreachable: ${e.message?.take(80) ?: "network error"}")
            }
        }

    suspend fun assignDeviceForAutomation(
        baseUrl: String,
        automationId: String,
        automationName: String,
        excludeDevices: List<String> = emptyList()
    ): ApiResult<DeviceAssignmentUi> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
            ?: return@withContext ApiResult(false, message = "Invalid backend URL.")
        try {
            val payload = JSONObject().apply {
                put("automation_id", automationId)
                put("automation_name", automationName)
                put("exclude_devices", JSONArray(excludeDevices))
            }
            val req = Request.Builder()
                .url("$base/api/lambdatest/devices/assign")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                    return@withContext ApiResult(false, message = detail?.ifBlank { "HTTP ${resp.code}" } ?: "HTTP ${resp.code}")
                }
                val json = JSONObject(text)
                val ok = json.optBoolean("ok", false)
                val msg = json.optString("message", "Device assignment completed.")
                val assignObj = json.optJSONObject("assignment")
                val parsed = assignObj?.let { parseAssignment(it) }
                ApiResult(ok = ok && parsed != null, data = parsed, message = msg)
            }
        } catch (e: Exception) {
            ApiResult(false, message = "Backend unreachable: ${e.message?.take(80) ?: "network error"}")
        }
    }

    suspend fun releaseDeviceAssignment(
        baseUrl: String,
        automationId: String,
        status: String = "RELEASED",
        notes: String = "Released by TabPulse QA."
    ): ApiResult<String> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
            ?: return@withContext ApiResult(false, message = "Invalid backend URL.")
        try {
            val payload = JSONObject().apply {
                put("automation_id", automationId)
                put("status", status)
                put("notes", notes)
            }
            val req = Request.Builder()
                .url("$base/api/lambdatest/devices/release")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, message = "HTTP ${resp.code}")
                val msg = runCatching { JSONObject(text).optString("message") }.getOrNull().orEmpty()
                ApiResult(true, message = msg.ifBlank { "Device released." })
            }
        } catch (e: Exception) {
            ApiResult(false, message = e.message?.take(80) ?: "network error")
        }
    }

    suspend fun fetchDeviceAssignments(baseUrl: String): ApiResult<List<DeviceAssignmentUi>> =
        withContext(Dispatchers.IO) {
            val base = normalizeBaseUrl(baseUrl)
                ?: return@withContext ApiResult(false, message = "Invalid backend URL.")
            try {
                val req = Request.Builder().url("$base/api/lambdatest/devices/assignments?limit=120").get().build()
                client.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@withContext ApiResult(false, message = "HTTP ${resp.code}")
                    val arr = JSONObject(text).optJSONArray("assignments")
                    val list = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                arr.optJSONObject(i)?.let { add(parseAssignment(it)) }
                            }
                        }
                    }
                    ApiResult(true, data = list)
                }
            } catch (e: Exception) {
                ApiResult(false, message = e.message?.take(80) ?: "network error")
            }
        }

    suspend fun runCloudAutomationWorkflow(
        baseUrl: String,
        profile: AutomationProfile,
        blockThirdPartyAds: Boolean
    ): ApiResult<CloudWorkflowStatusUi> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
            ?: return@withContext ApiResult(false, message = "Invalid backend URL.")
        try {
            val stepsArr = JSONArray().apply {
                profile.steps.forEach { s ->
                    put(
                        JSONObject().apply {
                            put("id", s.id)
                            put("action_type", s.actionType.name)
                            put("label", s.label)
                            put("url", s.url)
                            put("timeout_seconds", s.timeoutSeconds)
                            put("wait_until_loaded", s.waitUntilLoaded)
                            put("delay_ms", s.delayMs.toInt())
                            put("scroll_distance_px", s.scrollDistancePx)
                            put("scroll_speed_ms", s.scrollSpeedMs)
                            put("selector_type", s.selectorType.name)
                            put("selector_value", s.selectorValue)
                        }
                    )
                }
            }
            val payload = JSONObject().apply {
                put("automation_id", profile.id)
                put("automation_name", profile.name)
                put("website_url", profile.targetUrl)
                put("repeat_mode", profile.repeatMode.name)
                put("repeat_count", profile.repeatCount)
                put("cooldown_seconds", profile.cooldownSeconds)
                put("max_session_duration_seconds", profile.maxSessionDurationSeconds)
                put("block_third_party_ads", blockThirdPartyAds)
                put("preferred_device_name", profile.assignedDeviceName.orEmpty())
                put("steps", stepsArr)
            }
            val req = Request.Builder()
                .url("$base/api/lambdatest/automations/run")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                    return@withContext ApiResult(false, message = detail?.ifBlank { "HTTP ${resp.code}" } ?: "HTTP ${resp.code}")
                }
                val parsed = parseCloudWorkflowStatus(JSONObject(text))
                ApiResult(true, data = parsed, message = "Started cloud QA on ${parsed.assignedDevice ?: "LambdaTest device"}.")
            }
        } catch (e: Exception) {
            ApiResult(false, message = "Backend unreachable: ${e.message?.take(80) ?: "network error"}")
        }
    }

    suspend fun controlCloudAutomationWorkflow(
        baseUrl: String,
        action: String
    ): ApiResult<CloudWorkflowStatusUi> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
            ?: return@withContext ApiResult(false, message = "Invalid backend URL.")
        try {
            val req = Request.Builder()
                .url("$base/api/lambdatest/automations/$action")
                .apply { if (action == "status") get() else post("{}".toRequestBody(JSON_MEDIA)) }
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, message = "HTTP ${resp.code}")
                val parsed = parseCloudWorkflowStatus(JSONObject(text))
                ApiResult(true, data = parsed, message = "Cloud automation $action ok.")
            }
        } catch (e: Exception) {
            ApiResult(false, message = e.message?.take(80) ?: "network error")
        }
    }

    private fun parseCloudDevices(arr: JSONArray?): List<CloudDeviceUi> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                add(
                    CloudDeviceUi(
                        deviceName = d.optString("device_name"),
                        manufacturer = d.optString("manufacturer"),
                        platformVersion = d.optString("platform_version", "13"),
                        provider = d.optString("provider", "LambdaTest Real Cloud"),
                        isAvailable = d.optBoolean("is_available", true),
                        apiStatus = d.optString("api_status", "available"),
                        isBusy = d.optBoolean("is_busy", false),
                        inCycleUsed = d.optBoolean("in_cycle_used", false),
                        usageCount = d.optInt("usage_count", 0),
                        cycleRound = d.optInt("cycle_round", 1),
                        lastAssignedAt = d.optString("last_assigned_at").takeIf { it.isNotBlank() && it != "null" },
                        lastSyncedAt = d.optString("last_synced_at"),
                        assignedAutomationId = d.optString("assigned_automation_id").takeIf { it.isNotBlank() && it != "null" },
                        assignedAutomationName = d.optString("assigned_automation_name").takeIf { it.isNotBlank() && it != "null" }
                    )
                )
            }
        }
    }

    private fun parseAssignment(a: JSONObject): DeviceAssignmentUi = DeviceAssignmentUi(
        id = a.optString("id"),
        automationId = a.optString("automation_id"),
        automationName = a.optString("automation_name"),
        deviceName = a.optString("device_name"),
        manufacturer = a.optString("manufacturer"),
        osVersion = a.optString("os_version", "13"),
        provider = a.optString("provider", "LambdaTest Real Cloud"),
        status = a.optString("status", "ASSIGNED"),
        sessionId = a.optString("session_id").takeIf { it.isNotBlank() && it != "null" },
        cycleNumber = a.optInt("cycle_number", 1),
        notes = a.optString("notes"),
        assignedAt = a.optString("assigned_at"),
        endedAt = a.optString("ended_at").takeIf { it.isNotBlank() && it != "null" }
    )

    private fun parseCloudWorkflowStatus(j: JSONObject): CloudWorkflowStatusUi {
        val logArr = j.optJSONArray("logs")
        val logList = buildList {
            if (logArr != null) {
                for (i in 0 until logArr.length()) {
                    val l = logArr.optJSONObject(i) ?: continue
                    add("[${l.optString("timestamp")}] [${l.optString("level")}] ${l.optString("message")}")
                }
            }
        }
        return CloudWorkflowStatusUi(
            state = j.optString("state", "IDLE"),
            configured = j.optBoolean("configured", false),
            automationId = j.optString("automation_id").takeIf { it.isNotBlank() && it != "null" },
            automationName = j.optString("automation_name").takeIf { it.isNotBlank() && it != "null" },
            assignedDevice = j.optString("assigned_device").takeIf { it.isNotBlank() && it != "null" },
            assignedManufacturer = j.optString("assigned_manufacturer").takeIf { it.isNotBlank() && it != "null" },
            assignedOsVersion = j.optString("assigned_os_version").takeIf { it.isNotBlank() && it != "null" },
            provider = j.optString("provider", "LambdaTest Real Cloud"),
            sessionId = j.optString("session_id").takeIf { it.isNotBlank() && it != "null" },
            currentSessionNumber = j.optInt("current_session_number", 0),
            completedSessions = j.optInt("completed_sessions", 0),
            failedSessions = j.optInt("failed_sessions", 0),
            currentStepIndex = j.optInt("current_step_index", 0),
            totalSteps = j.optInt("total_steps", 0),
            currentAction = j.optString("current_action", "Idle"),
            currentUrl = j.optString("current_url").takeIf { it.isNotBlank() && it != "null" },
            recoveryCount = j.optInt("recovery_count", 0),
            lastError = j.optString("last_error").takeIf { it.isNotBlank() && it != "null" },
            logs = logList
        )
    }
}
