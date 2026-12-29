package com.example.data

import com.example.model.AgentSessionUi
import com.example.model.AgentStatusUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Talks ONLY to the user's TabPulse QA FastAPI backend (/api/agent/...).
 * LambdaTest and proxy credentials never exist on the Android device or in this APK.
 */
object AutonomousAgentApiClient {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    data class ApiResult<T>(
        val ok: Boolean,
        val message: String,
        val data: T? = null
    )

    private fun cleanBase(url: String): String = url.trim().trimEnd('/')

    suspend fun fetchStatus(baseUrl: String): ApiResult<AgentStatusUi> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            return@withContext ApiResult(false, "Backend URL must start with http:// or https://")
        }
        try {
            val req = Request.Builder().url("$base/api/agent/status").get().build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, "Agent status HTTP ${resp.code}")
                val j = JSONObject(raw)
                ApiResult(true, "OK", parseStatus(j))
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Unable to reach agent backend")
        }
    }

    suspend fun fetchSessions(baseUrl: String): ApiResult<List<AgentSessionUi>> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            return@withContext ApiResult(false, "Invalid backend URL")
        }
        try {
            val req = Request.Builder().url("$base/api/agent/sessions?limit=25").get().build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, "Agent sessions HTTP ${resp.code}")
                val arr = JSONObject(raw).optJSONArray("sessions") ?: return@withContext ApiResult(true, "OK", emptyList())
                val out = buildList {
                    for (i in 0 until arr.length()) {
                        val r = arr.getJSONObject(i)
                        add(
                            AgentSessionUi(
                                id = r.optString("id"),
                                loopIndex = r.optInt("loop_index", 0),
                                deviceModel = r.optString("device_model", "Android"),
                                osVersion = r.optString("os_version", ""),
                                proxyLabel = r.optString("proxy_label", "Direct"),
                                status = r.optString("status", "unknown"),
                                durationSeconds = r.optDouble("duration_seconds", 0.0),
                                sectionsInspected = r.optInt("sections_inspected", 0),
                                brokenLinks = r.optInt("broken_links_found", 0),
                                adPlacements = r.optInt("ad_placements_detected", 0),
                                jsErrors = r.optInt("js_errors", 0)
                            )
                        )
                    }
                }
                ApiResult(true, "OK", out)
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Unable to fetch sessions")
        }
    }

    suspend fun postAction(
        baseUrl: String,
        actionPath: String,
        payload: JSONObject? = null
    ): ApiResult<AgentStatusUi> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            return@withContext ApiResult(false, "Backend URL must start with http:// or https://")
        }
        try {
            val body = (payload?.toString() ?: "{}").toRequestBody(JSON_MEDIA)
            val req = Request.Builder().url("$base/api/agent/$actionPath").post(body).build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val j = runCatching { JSONObject(raw) }.getOrNull()
                if (!resp.isSuccessful) {
                    val detail = j?.optString("detail").takeUnless { it.isNullOrBlank() } ?: "HTTP ${resp.code}"
                    return@withContext ApiResult(false, detail)
                }
                val parsed = if (j != null && j.has("state")) parseStatus(j) else null
                ApiResult(true, "Agent action '$actionPath' completed.", parsed)
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Agent request failed")
        }
    }

    private fun parseStatus(j: JSONObject): AgentStatusUi {
        val counts = j.optJSONObject("proxy_health_counts")
        val unhealthy = (counts?.optInt("unhealthy", 0) ?: 0) +
            (counts?.optInt("unavailable", 0) ?: 0) +
            (counts?.optInt("timeout", 0) ?: 0)
        return AgentStatusUi(
            enabled = j.optBoolean("enabled", true),
            state = j.optString("state", "IDLE"),
            paused = j.optBoolean("paused", false),
            configured = j.optBoolean("configured", false),
            browserStatus = j.optString("browser_status", "IDLE"),
            currentDevice = j.optString("current_device").takeIf { it.isNotBlank() && it != "null" },
            currentProxy = j.optString("current_proxy").takeIf { it.isNotBlank() && it != "null" },
            completedLoops = j.optInt("completed_loops", 0),
            targetLoops = j.optInt("target_loops", 0),
            sessionsUsed = j.optInt("sessions_used", 0),
            maxSessions = j.optInt("max_sessions", 5),
            remainingBudget = j.optInt("remaining_session_budget", 0),
            eligibleDeviceCount = j.optInt("eligible_device_count", 0),
            healthyProxies = counts?.optInt("healthy", 0) ?: 0,
            failedProxies = unhealthy,
            expiredProxies = counts?.optInt("auth_expired", 0) ?: 0,
            lastError = j.optString("last_error").takeIf { it.isNotBlank() && it != "null" }
        )
    }
}
