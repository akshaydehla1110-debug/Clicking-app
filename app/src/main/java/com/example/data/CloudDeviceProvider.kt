package com.example.data

import com.example.model.AutomationProfile
import com.example.model.CloudDeviceUi
import com.example.model.CloudWorkflowStatusUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class CloudProviderType(
    val id: String,
    val displayName: String,
    val requiredCredentials: String,
    val backendIntegrated: Boolean
) {
    LAMBDATEST(
        id = "lambdatest",
        displayName = "LambdaTest Real Cloud",
        requiredCredentials = "LT_USERNAME, LT_ACCESS_KEY",
        backendIntegrated = true
    ),
    BROWSERSTACK(
        id = "browserstack",
        displayName = "BrowserStack App Automate",
        requiredCredentials = "BROWSERSTACK_USERNAME, BROWSERSTACK_ACCESS_KEY",
        backendIntegrated = false
    ),
    SAUCE_LABS(
        id = "saucelabs",
        displayName = "Sauce Labs Real Device Cloud",
        requiredCredentials = "SAUCE_USERNAME, SAUCE_ACCESS_KEY",
        backendIntegrated = false
    ),
    FIREBASE_TEST_LAB(
        id = "firebase_test_lab",
        displayName = "Firebase Test Lab",
        requiredCredentials = "GOOGLE_APPLICATION_CREDENTIALS, GCP_PROJECT_ID",
        backendIntegrated = false
    )
}

data class CloudProviderHealth(
    val provider: CloudProviderType,
    val ready: Boolean,
    val statusLabel: String,
    val detail: String
)

/**
 * Unified cloud device provider interface so TabPulse QA can switch cleanly across real-device
 * cloud vendors without fabricating fake devices when a provider's API credentials are absent.
 */
interface CloudDeviceProviderClient {
    val providerType: CloudProviderType
    suspend fun checkHealth(baseUrl: String): CloudProviderHealth
    suspend fun listAvailableAndroidDevices(baseUrl: String, refresh: Boolean): LambdaTestApiClient.ApiResult<List<CloudDeviceUi>>
    suspend fun startSession(
        baseUrl: String,
        profile: AutomationProfile,
        blockThirdPartyAds: Boolean
    ): LambdaTestApiClient.ApiResult<CloudWorkflowStatusUi>

    suspend fun controlSession(baseUrl: String, action: String): LambdaTestApiClient.ApiResult<CloudWorkflowStatusUi>
}

class LambdaTestCloudProvider : CloudDeviceProviderClient {
    override val providerType: CloudProviderType = CloudProviderType.LAMBDATEST

    override suspend fun checkHealth(baseUrl: String): CloudProviderHealth {
        val res = LambdaTestApiClient.testConnection(baseUrl)
        return CloudProviderHealth(
            provider = providerType,
            ready = res.ok,
            statusLabel = if (res.ok) "READY" else "NEEDS CONFIG",
            detail = res.message
        )
    }

    override suspend fun listAvailableAndroidDevices(
        baseUrl: String,
        refresh: Boolean
    ): LambdaTestApiClient.ApiResult<List<CloudDeviceUi>> {
        return if (refresh) {
            LambdaTestApiClient.refreshDeviceInventory(baseUrl)
        } else {
            LambdaTestApiClient.fetchDeviceInventory(baseUrl)
        }
    }

    override suspend fun startSession(
        baseUrl: String,
        profile: AutomationProfile,
        blockThirdPartyAds: Boolean
    ): LambdaTestApiClient.ApiResult<CloudWorkflowStatusUi> {
        return LambdaTestApiClient.runCloudAutomationWorkflow(baseUrl, profile, blockThirdPartyAds)
    }

    override suspend fun controlSession(
        baseUrl: String,
        action: String
    ): LambdaTestApiClient.ApiResult<CloudWorkflowStatusUi> {
        return LambdaTestApiClient.controlCloudAutomationWorkflow(baseUrl, action)
    }
}

/**
 * Typed REST adapter for external cloud device providers (/api/cloud-providers/{id}/...) on the
 * FastAPI backend. Reports exact credential/endpoint dependencies cleanly if unavailable.
 */
class BackendBridgeCloudProvider(
    override val providerType: CloudProviderType
) : CloudDeviceProviderClient {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    override suspend fun checkHealth(baseUrl: String): CloudProviderHealth = withContext(Dispatchers.IO) {
        val cleanBase = SecurityGuards.validateTargetUrl(baseUrl.trim().trimEnd('/')).normalizedUrl?.trimEnd('/')
            ?: return@withContext CloudProviderHealth(
                provider = providerType,
                ready = false,
                statusLabel = "INVALID URL",
                detail = "Configure FastAPI backend URL first."
            )
        runCatching {
            val req = Request.Builder()
                .url("$cleanBase/api/cloud-providers/${providerType.id}/status")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@runCatching CloudProviderHealth(
                        provider = providerType,
                        ready = false,
                        statusLabel = "ADAPTER READY",
                        detail = "${providerType.displayName} requires ${providerType.requiredCredentials} on your backend."
                    )
                }
                val json = JSONObject(resp.body?.string().orEmpty())
                val configured = json.optBoolean("configured", false)
                CloudProviderHealth(
                    provider = providerType,
                    ready = configured,
                    statusLabel = if (configured) "READY" else "NEEDS CREDENTIALS",
                    detail = json.optString("message").ifBlank {
                        "Set ${providerType.requiredCredentials} on backend."
                    }
                )
            }
        }.getOrElse {
            CloudProviderHealth(
                provider = providerType,
                ready = false,
                statusLabel = "OFFLINE",
                detail = "${providerType.displayName} adapter requires backend (${providerType.requiredCredentials})."
            )
        }
    }

    override suspend fun listAvailableAndroidDevices(
        baseUrl: String,
        refresh: Boolean
    ): LambdaTestApiClient.ApiResult<List<CloudDeviceUi>> = withContext(Dispatchers.IO) {
        val cleanBase = SecurityGuards.validateTargetUrl(baseUrl.trim().trimEnd('/')).normalizedUrl?.trimEnd('/')
            ?: return@withContext LambdaTestApiClient.ApiResult(false, message = "Invalid backend URL.")
        runCatching {
            val req = Request.Builder()
                .url("$cleanBase/api/cloud-providers/${providerType.id}/devices?refresh=$refresh")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@runCatching LambdaTestApiClient.ApiResult(
                        ok = false,
                        message = "${providerType.displayName} integration requires backend route & ${providerType.requiredCredentials}."
                    )
                }
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("devices") ?: JSONArray()
                val devices = buildList {
                    for (i in 0 until arr.length()) {
                        val d = arr.optJSONObject(i) ?: continue
                        add(
                            CloudDeviceUi(
                                deviceName = d.optString("device_name"),
                                manufacturer = d.optString("manufacturer"),
                                platformVersion = d.optString("platform_version", "14"),
                                provider = providerType.displayName,
                                isAvailable = d.optBoolean("is_available", true),
                                apiStatus = d.optString("api_status", "available"),
                                isBusy = d.optBoolean("is_busy", false)
                            )
                        )
                    }
                }
                LambdaTestApiClient.ApiResult(
                    ok = true,
                    data = devices,
                    message = "Synced ${devices.size} ${providerType.displayName} device(s)."
                )
            }
        }.getOrElse { exc ->
            LambdaTestApiClient.ApiResult(
                ok = false,
                message = "${providerType.displayName}: ${exc.message?.take(60) ?: "backend offline"} (needs ${providerType.requiredCredentials})."
            )
        }
    }

    override suspend fun startSession(
        baseUrl: String,
        profile: AutomationProfile,
        blockThirdPartyAds: Boolean
    ): LambdaTestApiClient.ApiResult<CloudWorkflowStatusUi> = withContext(Dispatchers.IO) {
        val cleanBase = SecurityGuards.validateTargetUrl(baseUrl.trim().trimEnd('/')).normalizedUrl?.trimEnd('/')
            ?: return@withContext LambdaTestApiClient.ApiResult(false, message = "Invalid backend URL.")
        runCatching {
            val payload = JSONObject().apply {
                put("automation_id", profile.id)
                put("automation_name", profile.name)
                put("website_url", profile.targetUrl)
                put("block_third_party_ads", blockThirdPartyAds)
            }
            val req = Request.Builder()
                .url("$cleanBase/api/cloud-providers/${providerType.id}/run")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@runCatching LambdaTestApiClient.ApiResult(
                        ok = false,
                        message = "${providerType.displayName} execution requires ${providerType.requiredCredentials} configured on backend."
                    )
                }
                val j = JSONObject(resp.body?.string().orEmpty())
                LambdaTestApiClient.ApiResult(
                    ok = true,
                    data = CloudWorkflowStatusUi(
                        state = j.optString("state", "RUNNING"),
                        configured = j.optBoolean("configured", true),
                        automationId = profile.id,
                        automationName = profile.name,
                        provider = providerType.displayName,
                        assignedDevice = j.optString("assigned_device").takeIf { it.isNotBlank() }
                    ),
                    message = "Started ${providerType.displayName} session."
                )
            }
        }.getOrElse {
            LambdaTestApiClient.ApiResult(
                ok = false,
                message = "${providerType.displayName} requires ${providerType.requiredCredentials} on backend."
            )
        }
    }

    override suspend fun controlSession(
        baseUrl: String,
        action: String
    ): LambdaTestApiClient.ApiResult<CloudWorkflowStatusUi> {
        return LambdaTestApiClient.ApiResult(
            ok = false,
            message = "${providerType.displayName} control requires ${providerType.requiredCredentials} on backend."
        )
    }
}

object CloudDeviceProviderRegistry {
    private val adapters: Map<CloudProviderType, CloudDeviceProviderClient> = mapOf(
        CloudProviderType.LAMBDATEST to LambdaTestCloudProvider(),
        CloudProviderType.BROWSERSTACK to BackendBridgeCloudProvider(CloudProviderType.BROWSERSTACK),
        CloudProviderType.SAUCE_LABS to BackendBridgeCloudProvider(CloudProviderType.SAUCE_LABS),
        CloudProviderType.FIREBASE_TEST_LAB to BackendBridgeCloudProvider(CloudProviderType.FIREBASE_TEST_LAB)
    )

    fun get(type: CloudProviderType): CloudDeviceProviderClient =
        adapters[type] ?: LambdaTestCloudProvider()
}
