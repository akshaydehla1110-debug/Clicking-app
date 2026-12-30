package com.example.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class AutomationActionType(
    val label: String,
    val shortCode: String,
    val description: String
) {
    OPEN_PAGE("Open Page", "OPEN", "Load target URL and wait for page readiness"),
    WAIT("Wait", "WAIT", "Pause execution for configured milliseconds or seconds"),
    SCROLL_DOWN("Scroll Down", "SCRL↓", "Scroll down smoothly by distance and speed"),
    SCROLL_UP("Scroll Up", "SCRL↑", "Scroll up smoothly by distance and speed"),
    CLICK_ELEMENT("Click Element", "CLICK", "Click element by CSS selector, ID, or XPath"),
    GO_BACK("Go Back", "BACK", "Navigate back to previous page in WebView"),
    RELOAD_PAGE("Reload Page", "RELOAD", "Reload the active test page"),
    CLOSE_SESSION("Close Session", "CLOSE", "Close the active WebView session safely"),
    WAIT_FOR_ELEMENT("Wait For Element", "WAIT_EL", "Wait until target element becomes visible"),
    SCREENSHOT("Screenshot", "SNAP", "Capture screenshot of the current QA page"),
    SCAN_ADS("Scan Page Ads", "AD_SCAN", "Detect visible ad slots, coordinates, selectors & links"),
    TEST_AD_SLOT("Test Ad Click", "AD_TEST", "Click-test authorized sandbox/staging ad slot or safely verify live slot")
}

enum class SelectorType(val label: String) {
    CSS("CSS Selector"),
    ID("Element ID"),
    XPATH("XPath")
}

enum class RepeatMode(val label: String) {
    ONCE("Repeat Once"),
    COUNT("Repeat N Times"),
    CONTINUOUS("Repeat Until STOP")
}

enum class EngineRunState(val label: String) {
    IDLE("IDLE"),
    RUNNING("RUNNING"),
    PAUSED("PAUSED"),
    COOLDOWN("COOLDOWN"),
    STOPPING("STOPPING"),
    COMPLETED("COMPLETED"),
    ERROR("ERROR")
}

enum class ProfileCategory(val label: String) {
    HOMEPAGE("Homepage QA"),
    LOGIN("Login Page QA"),
    NAVIGATION("Navigation QA"),
    FORM("Form Testing"),
    SCROLL("Scroll Testing"),
    AD_QA("Ad Placement QA"),
    CUSTOM("Custom Testing")
}

data class AutomationStep(
    val id: String = UUID.randomUUID().toString(),
    val actionType: AutomationActionType,
    val label: String = actionType.label,
    val url: String = "",
    val timeoutSeconds: Int = 15,
    val waitUntilLoaded: Boolean = true,
    val delayMs: Long = 800L,
    val scrollDistancePx: Int = 520,
    val scrollTargetY: Int = 0,
    val scrollSpeedMs: Int = 450,
    val selectorType: SelectorType = SelectorType.CSS,
    val selectorValue: String = "",
    val confirmClick: Boolean = false,
    val screenshotLabel: String = "qa_step"
)

data class RecordedActionEvent(
    val actionType: AutomationActionType,
    val selectorType: SelectorType = SelectorType.CSS,
    val selectorValue: String = "",
    val elementText: String = "",
    val scrollDistancePx: Int = 0,
    val scrollFromY: Int = 0,
    val scrollToY: Int = 0,
    val url: String = "",
    val delayMs: Long = 800L,
    val isBlockedAd: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

data class MultiTabQueueSlotUi(
    val slotNumber: Int,
    val profileId: String,
    val profileName: String,
    val targetUrl: String,
    val stepsCount: Int,
    val assignedTabId: Int? = null,
    val assignedProxy: String? = null,
    val status: String = "QUEUED",
    val currentStepIndex: Int = 0,
    val lastNote: String = ""
)

data class MultiTabQueueStatusUi(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val loopContinuously: Boolean = true,
    val currentSlotIndex: Int = 0,
    val currentCycleNumber: Int = 0,
    val currentTabId: Int? = null,
    val currentActionLabel: String = "Idle",
    val slots: List<MultiTabQueueSlotUi> = emptyList(),
    val lastError: String? = null
)

data class AutomationProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val category: ProfileCategory = ProfileCategory.CUSTOM,
    val targetUrl: String = "local://safe_qa_page.html",
    val repeatMode: RepeatMode = RepeatMode.ONCE,
    val repeatCount: Int = 2,
    val cooldownSeconds: Int = 4,
    val maxSessionDurationSeconds: Int = 90,
    val retryAttempts: Int = 1,
    val captureScreenshot: Boolean = true,
    val steps: List<AutomationStep> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val isBuiltIn: Boolean = false,
    val assignedDeviceName: String? = null,
    val assignedManufacturer: String? = null,
    val assignedDeviceOs: String? = null,
    val assignedProvider: String = "LambdaTest Real Cloud",
    val deviceAssignmentStatus: String = "UNASSIGNED"
)

data class AutomationRunRecord(
    val id: String = UUID.randomUUID().toString(),
    val profileId: String,
    val profileName: String,
    val sessionNumber: Int,
    val targetUrl: String,
    val status: String,
    val stepsExecuted: Int,
    val totalSteps: Int,
    val durationSeconds: Double,
    val errorMessage: String? = null,
    val screenshotPath: String? = null,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val deviceModel: String? = null,
    val manufacturer: String? = null,
    val provider: String? = null
)

data class CloudDeviceUi(
    val deviceName: String,
    val manufacturer: String,
    val platformVersion: String,
    val provider: String = "LambdaTest Real Cloud",
    val isAvailable: Boolean = true,
    val apiStatus: String = "available",
    val isBusy: Boolean = false,
    val inCycleUsed: Boolean = false,
    val usageCount: Int = 0,
    val cycleRound: Int = 1,
    val lastAssignedAt: String? = null,
    val lastSyncedAt: String = "",
    val assignedAutomationId: String? = null,
    val assignedAutomationName: String? = null
)

data class DeviceAssignmentUi(
    val id: String,
    val automationId: String,
    val automationName: String,
    val deviceName: String,
    val manufacturer: String,
    val osVersion: String,
    val provider: String = "LambdaTest Real Cloud",
    val status: String,
    val sessionId: String? = null,
    val cycleNumber: Int = 1,
    val notes: String = "",
    val assignedAt: String = "",
    val endedAt: String? = null
)

data class CloudWorkflowStatusUi(
    val state: String = "IDLE",
    val configured: Boolean = false,
    val automationId: String? = null,
    val automationName: String? = null,
    val assignedDevice: String? = null,
    val assignedManufacturer: String? = null,
    val assignedOsVersion: String? = null,
    val provider: String = "LambdaTest Real Cloud",
    val sessionId: String? = null,
    val currentSessionNumber: Int = 0,
    val completedSessions: Int = 0,
    val failedSessions: Int = 0,
    val currentStepIndex: Int = 0,
    val totalSteps: Int = 0,
    val currentAction: String = "Idle",
    val currentUrl: String? = null,
    val recoveryCount: Int = 0,
    val lastError: String? = null,
    val logs: List<String> = emptyList()
)

data class InspectedElementInfo(
    val tagName: String = "",
    val elementId: String = "",
    val cssSelector: String = "",
    val xpath: String = "",
    val textContent: String = "",
    val isVisible: Boolean = false,
    val isBlockedAdElement: Boolean = false,
    val capturedAtMs: Long = System.currentTimeMillis()
)

data class PendingClickConfirmation(
    val id: String = UUID.randomUUID().toString(),
    val stepIndex: Int,
    val selectorLabel: String,
    val targetUrl: String
)

data class AutomationEngineStatus(
    val runState: EngineRunState = EngineRunState.IDLE,
    val isWebViewSessionOpen: Boolean = false,
    val currentSessionNumber: Int = 0,
    val targetSessionsLabel: String = "1",
    val currentStepIndex: Int = 0,
    val totalSteps: Int = 0,
    val currentActionLabel: String = "Idle",
    val currentUrl: String = "",
    val sessionDurationSeconds: Int = 0,
    val maxSessionDurationSeconds: Int = 90,
    val cooldownRemainingSeconds: Int = 0,
    val completedSessions: Int = 0,
    val failedSessions: Int = 0,
    val lastError: String? = null,
    val latestScreenshotPath: String? = null
)

object AutomationStepCodec {
    fun toJson(steps: List<AutomationStep>): String {
        val arr = JSONArray()
        steps.forEach { step ->
            val obj = JSONObject().apply {
                put("id", step.id)
                put("actionType", step.actionType.name)
                put("label", step.label)
                put("url", step.url)
                put("timeoutSeconds", step.timeoutSeconds)
                put("waitUntilLoaded", step.waitUntilLoaded)
                put("delayMs", step.delayMs)
                put("scrollDistancePx", step.scrollDistancePx)
                put("scrollTargetY", step.scrollTargetY)
                put("scrollSpeedMs", step.scrollSpeedMs)
                put("selectorType", step.selectorType.name)
                put("selectorValue", step.selectorValue)
                put("confirmClick", step.confirmClick)
                put("screenshotLabel", step.screenshotLabel)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    fun fromJson(raw: String): List<AutomationStep> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val action = runCatching {
                        AutomationActionType.valueOf(obj.optString("actionType", "WAIT"))
                    }.getOrDefault(AutomationActionType.WAIT)
                    val selectorType = runCatching {
                        SelectorType.valueOf(obj.optString("selectorType", "CSS"))
                    }.getOrDefault(SelectorType.CSS)
                    add(
                        AutomationStep(
                            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                            actionType = action,
                            label = obj.optString("label").ifBlank { action.label },
                            url = obj.optString("url", ""),
                            timeoutSeconds = obj.optInt("timeoutSeconds", 15).coerceIn(2, 120),
                            waitUntilLoaded = obj.optBoolean("waitUntilLoaded", true),
                            delayMs = obj.optLong("delayMs", 800L).coerceIn(0L, 60_000L),
                            scrollDistancePx = obj.optInt("scrollDistancePx", 520).coerceIn(20, 15000),
                            scrollTargetY = obj.optInt("scrollTargetY", 0).coerceIn(0, 50000),
                            scrollSpeedMs = obj.optInt("scrollSpeedMs", 450).coerceIn(100, 3000),
                            selectorType = selectorType,
                            selectorValue = obj.optString("selectorValue", ""),
                            confirmClick = obj.optBoolean("confirmClick", false),
                            screenshotLabel = obj.optString("screenshotLabel", "qa_step")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
