package com.example.data

import com.example.model.AiBrowserStatusUi
import com.example.model.AiIntegrationUi
import com.example.model.AiMemoryUi
import com.example.model.AiStepUi
import com.example.model.AiTaskUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Talks ONLY to the TabPulse QA FastAPI Central AI Brain endpoints (/api/ai/... and /ws/events).
 * Gemini and LambdaTest credentials live exclusively on the backend — never on the Android device.
 */
object AiBrainApiClient {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    data class ApiResult<T>(
        val ok: Boolean,
        val message: String,
        val data: T? = null
    )

    data class AiHistoryPayload(
        val tasks: List<AiTaskUi>,
        val memories: List<AiMemoryUi>
    )

    private fun cleanBase(url: String): String = url.trim().trimEnd('/')

    private fun isValidBase(base: String): Boolean =
        base.startsWith("http://") || base.startsWith("https://")

    suspend fun sendCommand(
        baseUrl: String,
        command: String,
        confirm: Boolean = false,
        taskId: String? = null,
        useGemini: Boolean = true
    ): ApiResult<AiTaskUi> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return@withContext ApiResult(false, "Backend URL must start with http:// or https://")
        try {
            val bodyJson = JSONObject().apply {
                put("command", command)
                put("confirm", confirm)
                if (!taskId.isNullOrBlank()) put("task_id", taskId)
                put("use_gemini", useGemini)
                put("async_mode", false)
            }
            val req = Request.Builder()
                .url("$base/api/ai/command")
                .post(bodyJson.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val j = runCatching { JSONObject(raw) }.getOrNull()
                if (!resp.isSuccessful) {
                    val detail = j?.optString("detail").takeUnless { it.isNullOrBlank() } ?: "AI HTTP ${resp.code}"
                    return@withContext ApiResult(false, detail)
                }
                val taskJson = j?.optJSONObject("task")
                    ?: return@withContext ApiResult(false, "Missing task payload from AI backend")
                val task = parseTask(taskJson)
                ApiResult(true, task.summary.ifBlank { "AI task ${task.status}" }, task)
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Unable to reach AI Brain backend")
        }
    }

    suspend fun fetchHistory(baseUrl: String): ApiResult<AiHistoryPayload> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return@withContext ApiResult(false, "Invalid backend URL")
        try {
            val req = Request.Builder().url("$base/api/ai/history?limit=20").get().build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, "History HTTP ${resp.code}")
                val j = JSONObject(raw)
                val tasks = parseTasksArray(j.optJSONArray("tasks"))
                val memories = parseMemoriesArray(j.optJSONArray("memories"))
                ApiResult(true, "OK", AiHistoryPayload(tasks, memories))
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Failed to load AI history")
        }
    }

    suspend fun fetchIntegrations(baseUrl: String): ApiResult<AiIntegrationUi> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return@withContext ApiResult(false, "Invalid backend URL")
        try {
            val req = Request.Builder().url("$base/api/ai/integrations").get().build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, "Integrations HTTP ${resp.code}")
                ApiResult(true, "OK", parseIntegrations(JSONObject(raw)))
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Failed to load AI integrations")
        }
    }

    suspend fun testIntegrations(baseUrl: String): ApiResult<AiIntegrationUi> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return@withContext ApiResult(false, "Backend URL must start with http:// or https://")
        try {
            val req = Request.Builder()
                .url("$base/api/ai/integrations/test")
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, "Integration test HTTP ${resp.code}")
                val parsed = parseIntegrations(JSONObject(raw))
                val msg = "Gemini=${parsed.aiStatus}, LambdaTest=${if (parsed.ltConnected) "CONNECTED" else "DISCONNECTED"}"
                ApiResult(true, msg, parsed)
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Integration check failed")
        }
    }

    suspend fun cancelTask(baseUrl: String, taskId: String): ApiResult<AiTaskUi> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return@withContext ApiResult(false, "Invalid backend URL")
        try {
            val req = Request.Builder()
                .url("$base/api/ai/tasks/$taskId/cancel")
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val j = runCatching { JSONObject(raw) }.getOrNull()
                if (!resp.isSuccessful) {
                    return@withContext ApiResult(false, j?.optString("detail").orEmpty().ifBlank { "Cancel HTTP ${resp.code}" })
                }
                val taskJson = j?.optJSONObject("task") ?: return@withContext ApiResult(true, "Cancelled")
                ApiResult(true, "Task cancelled", parseTask(taskJson))
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Cancel failed")
        }
    }

    suspend fun resumeTask(baseUrl: String, taskId: String, confirm: Boolean = true): ApiResult<AiTaskUi> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return@withContext ApiResult(false, "Invalid backend URL")
        try {
            val body = JSONObject().apply {
                put("confirm", confirm)
                put("use_gemini", true)
            }
            val req = Request.Builder()
                .url("$base/api/ai/tasks/$taskId/resume")
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val j = runCatching { JSONObject(raw) }.getOrNull()
                if (!resp.isSuccessful) {
                    return@withContext ApiResult(false, j?.optString("detail").orEmpty().ifBlank { "Resume HTTP ${resp.code}" })
                }
                val taskJson = j?.optJSONObject("task") ?: return@withContext ApiResult(true, "Resumed")
                ApiResult(true, "Task resumed", parseTask(taskJson))
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Resume failed")
        }
    }

    suspend fun clearMemory(baseUrl: String): ApiResult<Boolean> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return@withContext ApiResult(false, "Invalid backend URL")
        try {
            val req = Request.Builder().url("$base/api/ai/memory").delete().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext ApiResult(false, "Clear memory HTTP ${resp.code}")
                ApiResult(true, "Cleared AI memory", true)
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Clear memory failed")
        }
    }

    suspend fun fetchBrowserStatus(baseUrl: String): ApiResult<AiBrowserStatusUi> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return@withContext ApiResult(false, "Invalid backend URL")
        try {
            val req = Request.Builder().url("$base/api/ai/browser/status").get().build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, "Browser status HTTP ${resp.code}")
                ApiResult(true, "OK", parseBrowserStatus(JSONObject(raw)))
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Failed to load browser status")
        }
    }

    suspend fun controlBrowser(baseUrl: String, action: String): ApiResult<AiBrowserStatusUi> = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return@withContext ApiResult(false, "Invalid backend URL")
        val cleanAction = action.trim().lowercase()
        if (cleanAction !in setOf("pause", "resume", "close")) {
            return@withContext ApiResult(false, "Unsupported browser action: $action")
        }
        try {
            val req = Request.Builder()
                .url("$base/api/ai/browser/$cleanAction")
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext ApiResult(false, "Browser $cleanAction HTTP ${resp.code}")
                val j = JSONObject(raw)
                ApiResult(true, "Browser $cleanAction OK", parseBrowserStatus(j))
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Browser $cleanAction failed")
        }
    }

    fun openEventsWebSocket(
        baseUrl: String,
        onAiTaskUpdate: (AiTaskUi?, String) -> Unit,
        onBrowserAction: ((AiBrowserStatusUi, String) -> Unit)? = null
    ): WebSocket? {
        val base = cleanBase(baseUrl)
        if (!isValidBase(base)) return null
        val wsUrl = base.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/ws/events"
        val req = Request.Builder().url(wsUrl).build()
        return client.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val j = JSONObject(text)
                    val evType = j.optString("type")
                    if (evType == "ai_event") {
                        val tObj = j.optJSONObject("task")
                        val task = if (tObj != null) parseTask(tObj) else null
                        val detail = j.optString("detail", "")
                        onAiTaskUpdate(task, detail)
                    } else if (evType == "browser_action") {
                        val bStatus = AiBrowserStatusUi(
                            alive = j.optBoolean("browser_alive", false),
                            paused = j.optBoolean("paused", false),
                            currentUrl = j.optString("url", ""),
                            title = j.optString("title", ""),
                            lastScreenshotFile = j.optString("screenshot_file").takeUnless { it.isBlank() || it == "null" },
                            totalActions = 1
                        )
                        val line = "${j.optString("action", "Action")}: ${j.optString("detail", j.optString("url", ""))}"
                        onBrowserAction?.invoke(bStatus, line)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // Silent disconnect; polling & manual actions still operate cleanly
            }
        })
    }

    private fun parseBrowserStatus(j: JSONObject): AiBrowserStatusUi {
        return AiBrowserStatusUi(
            alive = j.optBoolean("alive", j.optBoolean("browser_alive", false)),
            paused = j.optBoolean("paused", false),
            currentUrl = j.optString("current_url", j.optString("url", "")),
            title = j.optString("title", ""),
            lastScreenshotFile = j.optString("last_screenshot_file").takeUnless { it.isBlank() || it == "null" },
            totalActions = j.optInt("total_actions", 0)
        )
    }

    private fun parseTasksArray(arr: JSONArray?): List<AiTaskUi> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(parseTask(it)) }
            }
        }
    }

    private fun parseMemoriesArray(arr: JSONArray?): List<AiMemoryUi> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { m ->
                    add(
                        AiMemoryUi(
                            id = m.optString("id"),
                            category = m.optString("category", "memory"),
                            summary = m.optString("summary", ""),
                            createdAt = m.optString("created_at", "")
                        )
                    )
                }
            }
        }
    }

    private fun parseTask(j: JSONObject): AiTaskUi {
        val planArr = j.optJSONArray("plan")
        val steps = buildList {
            if (planArr != null) {
                for (i in 0 until planArr.length()) {
                    val s = planArr.optJSONObject(i) ?: continue
                    add(
                        AiStepUi(
                            stepIndex = s.optInt("step_index", i + 1),
                            toolName = s.optString("tool_name", ""),
                            status = s.optString("status", "PENDING"),
                            rationale = s.optString("rationale", ""),
                            resultSummary = s.optString("result_summary", ""),
                            errorMessage = s.optString("error_message").takeUnless { it.isBlank() || it == "null" }
                        )
                    )
                }
            }
        }
        val pendingObj = j.optJSONObject("pending_confirmation")
        val reportObj = j.optJSONObject("report")
        val browserActions = buildList {
            val actionsArr = reportObj?.optJSONArray("client_browser_actions")
            if (actionsArr != null) {
                for (i in 0 until actionsArr.length()) {
                    val a = actionsArr.optJSONObject(i) ?: continue
                    add(
                        mapOf(
                            "action" to a.optString("action", ""),
                            "url" to a.optString("url", ""),
                            "selector" to a.optString("selector", ""),
                            "scroll_pct" to a.optInt("scroll_pct", 0).toString()
                        )
                    )
                }
            }
        }
        return AiTaskUi(
            id = j.optString("id"),
            command = j.optString("command", ""),
            normalizedIntent = j.optString("normalized_intent", ""),
            plannerMode = j.optString("planner_mode", "rule_fallback"),
            status = j.optString("status", "PENDING"),
            currentStepIndex = j.optInt("current_step_index", 0),
            totalSteps = j.optInt("total_steps", steps.size),
            currentTool = j.optString("current_tool", ""),
            progressPct = j.optInt("progress_pct", 0),
            plan = steps,
            pendingConfirmationTool = pendingObj?.optString("tool_name")?.takeUnless { it.isBlank() },
            pendingConfirmationReason = pendingObj?.optString("reason")?.takeUnless { it.isBlank() },
            summary = j.optString("summary", ""),
            errorMessage = j.optString("error_message").takeUnless { it.isBlank() || it == "null" },
            recoveryNote = j.optString("recovery_note").takeUnless { it.isBlank() || it == "null" },
            createdAt = j.optString("created_at", ""),
            clientBrowserActions = browserActions
        )
    }

    private fun parseIntegrations(j: JSONObject): AiIntegrationUi {
        val ai = j.optJSONObject("ai") ?: JSONObject()
        val lt = j.optJSONObject("lambdatest") ?: JSONObject()
        val px = j.optJSONObject("proxy_pool") ?: JSONObject()
        return AiIntegrationUi(
            aiProvider = ai.optString("provider", "gemini"),
            aiModel = ai.optString("model", "gemini-2.5-flash"),
            aiConfigured = ai.optBoolean("configured", false),
            aiConnected = ai.optBoolean("connected", false),
            aiStatus = ai.optString("status", "UNCHECKED"),
            aiMessage = ai.optString("message", "Not tested yet."),
            aiLatencyMs = if (ai.isNull("latency_ms")) null else ai.optInt("latency_ms"),
            ltConfigured = lt.optBoolean("configured", false),
            ltConnected = lt.optBoolean("connected", false),
            proxyTotal = px.optInt("total", 0),
            proxyWorking = px.optInt("working", 0)
        )
    }
}
