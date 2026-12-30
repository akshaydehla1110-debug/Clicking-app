package com.example.data.local

import com.example.model.AutomationActionType
import com.example.model.AutomationProfile
import com.example.model.AutomationRunRecord
import com.example.model.AutomationStep
import com.example.model.AutomationStepCodec
import com.example.model.CloudDeviceUi
import com.example.model.DeviceAssignmentUi
import com.example.model.ProfileCategory
import com.example.model.RepeatMode
import com.example.model.SelectorType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class AutomationRepository(private val dao: AutomationDao) {

    val profiles: Flow<List<AutomationProfile>> = dao.observeProfiles().map { rows ->
        rows.map { it.toDomain() }
    }

    val runs: Flow<List<AutomationRunRecord>> = dao.observeRuns().map { rows ->
        rows.map { it.toDomain() }
    }

    val cloudDevices: Flow<List<CloudDeviceUi>> = dao.observeCloudDevices().map { rows ->
        rows.map { it.toDomain() }
    }

    val deviceAssignments: Flow<List<DeviceAssignmentUi>> = dao.observeDeviceAssignments().map { rows ->
        rows.map { it.toDomain() }
    }

    suspend fun ensureBuiltInProfiles() {
        val existingIds = dao.getAllProfileIds().toSet()
        val missing = defaultBuiltInProfiles().filter { it.id !in existingIds }
        if (missing.isNotEmpty()) {
            dao.upsertProfiles(missing.map { it.toEntity() })
        }
    }

    suspend fun saveProfile(profile: AutomationProfile) {
        dao.upsertProfile(profile.copy(updatedAtMs = System.currentTimeMillis()).toEntity())
    }

    suspend fun deleteCustomProfile(profileId: String) {
        dao.deleteCustomProfile(profileId)
    }

    suspend fun recordRun(run: AutomationRunRecord) {
        dao.insertRun(run.toEntity())
    }

    suspend fun deleteRun(runId: String) {
        dao.deleteRun(runId)
    }

    suspend fun clearRuns() {
        dao.clearRuns()
    }

    suspend fun replaceCloudDevices(devices: List<CloudDeviceUi>) {
        dao.clearCloudDevices()
        if (devices.isNotEmpty()) {
            dao.upsertCloudDevices(devices.map { it.toEntity() })
        }
    }

    suspend fun replaceDeviceAssignments(assignments: List<DeviceAssignmentUi>) {
        dao.clearDeviceAssignments()
        if (assignments.isNotEmpty()) {
            dao.upsertDeviceAssignments(assignments.map { it.toEntity() })
        }
    }

    suspend fun saveDeviceAssignment(assignment: DeviceAssignmentUi) {
        dao.upsertDeviceAssignment(assignment.toEntity())
    }

    companion object {
        fun defaultBuiltInProfiles(): List<AutomationProfile> = listOf(
            AutomationProfile(
                id = "preset-homepage-qa",
                name = "Homepage QA",
                category = ProfileCategory.HOMEPAGE,
                targetUrl = "local://safe_qa_page.html",
                repeatMode = RepeatMode.ONCE,
                repeatCount = 1,
                cooldownSeconds = 4,
                maxSessionDurationSeconds = 90,
                retryAttempts = 1,
                captureScreenshot = true,
                isBuiltIn = true,
                steps = listOf(
                    AutomationStep(
                        actionType = AutomationActionType.OPEN_PAGE,
                        label = "Open Homepage",
                        url = "local://safe_qa_page.html",
                        timeoutSeconds = 15,
                        waitUntilLoaded = true,
                        delayMs = 800L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.WAIT_FOR_ELEMENT,
                        label = "Wait for Hero Header",
                        selectorType = SelectorType.CSS,
                        selectorValue = ".hero h1",
                        timeoutSeconds = 10,
                        delayMs = 500L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.SCROLL_DOWN,
                        label = "Scroll to Mid Section",
                        scrollDistancePx = 420,
                        scrollSpeedMs = 450,
                        delayMs = 900L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.SCREENSHOT,
                        label = "Capture Homepage Snapshot",
                        screenshotLabel = "homepage_qa",
                        delayMs = 400L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.CLOSE_SESSION,
                        label = "Close WebView Session",
                        delayMs = 300L
                    )
                )
            ),
            AutomationProfile(
                id = "preset-login-qa",
                name = "Login Page QA",
                category = ProfileCategory.LOGIN,
                targetUrl = "https://example.com",
                repeatMode = RepeatMode.ONCE,
                repeatCount = 1,
                cooldownSeconds = 5,
                maxSessionDurationSeconds = 90,
                retryAttempts = 1,
                captureScreenshot = true,
                isBuiltIn = true,
                steps = listOf(
                    AutomationStep(
                        actionType = AutomationActionType.OPEN_PAGE,
                        label = "Open Login / Auth Page",
                        url = "https://example.com",
                        timeoutSeconds = 15,
                        waitUntilLoaded = true,
                        delayMs = 700L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.WAIT_FOR_ELEMENT,
                        label = "Verify Form/Main Container",
                        selectorType = SelectorType.CSS,
                        selectorValue = "main, form, body div",
                        timeoutSeconds = 10,
                        delayMs = 600L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.CLICK_ELEMENT,
                        label = "Click Primary Action",
                        selectorType = SelectorType.CSS,
                        selectorValue = "button[type='submit'], a",
                        timeoutSeconds = 8,
                        confirmClick = true,
                        delayMs = 900L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.SCREENSHOT,
                        label = "Capture Post-Action View",
                        screenshotLabel = "login_qa",
                        delayMs = 400L
                    )
                )
            ),
            AutomationProfile(
                id = "preset-navigation-qa",
                name = "Navigation QA",
                category = ProfileCategory.NAVIGATION,
                targetUrl = "https://example.com",
                repeatMode = RepeatMode.COUNT,
                repeatCount = 2,
                cooldownSeconds = 4,
                maxSessionDurationSeconds = 90,
                retryAttempts = 1,
                captureScreenshot = true,
                isBuiltIn = true,
                steps = listOf(
                    AutomationStep(
                        actionType = AutomationActionType.OPEN_PAGE,
                        label = "Open Root Page",
                        url = "https://example.com",
                        timeoutSeconds = 15,
                        waitUntilLoaded = true,
                        delayMs = 700L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.CLICK_ELEMENT,
                        label = "Click First Nav Link",
                        selectorType = SelectorType.CSS,
                        selectorValue = "a",
                        timeoutSeconds = 10,
                        confirmClick = false,
                        delayMs = 1000L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.GO_BACK,
                        label = "Navigate Back",
                        delayMs = 700L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.RELOAD_PAGE,
                        label = "Verify Clean Reload",
                        timeoutSeconds = 15,
                        delayMs = 600L
                    )
                )
            ),
            AutomationProfile(
                id = "preset-form-qa",
                name = "Form Testing",
                category = ProfileCategory.FORM,
                targetUrl = "local://safe_qa_page.html",
                repeatMode = RepeatMode.ONCE,
                repeatCount = 1,
                cooldownSeconds = 4,
                maxSessionDurationSeconds = 90,
                retryAttempts = 1,
                captureScreenshot = true,
                isBuiltIn = true,
                steps = listOf(
                    AutomationStep(
                        actionType = AutomationActionType.OPEN_PAGE,
                        label = "Open Form / Interactive Fixture",
                        url = "local://safe_qa_page.html",
                        timeoutSeconds = 12,
                        waitUntilLoaded = true,
                        delayMs = 600L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.WAIT_FOR_ELEMENT,
                        label = "Wait for Layout Button",
                        selectorType = SelectorType.ID,
                        selectorValue = "inspect-1",
                        timeoutSeconds = 8,
                        delayMs = 400L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.CLICK_ELEMENT,
                        label = "Trigger Fixture Action",
                        selectorType = SelectorType.ID,
                        selectorValue = "inspect-1",
                        timeoutSeconds = 8,
                        confirmClick = false,
                        delayMs = 700L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.CLICK_ELEMENT,
                        label = "Verify Second Control",
                        selectorType = SelectorType.ID,
                        selectorValue = "inspect-2",
                        timeoutSeconds = 8,
                        confirmClick = false,
                        delayMs = 600L
                    )
                )
            ),
            AutomationProfile(
                id = "preset-scroll-qa",
                name = "Scroll Testing",
                category = ProfileCategory.SCROLL,
                targetUrl = "local://safe_qa_page.html",
                repeatMode = RepeatMode.COUNT,
                repeatCount = 2,
                cooldownSeconds = 3,
                maxSessionDurationSeconds = 90,
                retryAttempts = 1,
                captureScreenshot = true,
                isBuiltIn = true,
                steps = listOf(
                    AutomationStep(
                        actionType = AutomationActionType.OPEN_PAGE,
                        label = "Open Page for Scroll Check",
                        url = "local://safe_qa_page.html",
                        timeoutSeconds = 12,
                        waitUntilLoaded = true,
                        delayMs = 600L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.SCROLL_DOWN,
                        label = "Scroll Down 450px",
                        scrollDistancePx = 450,
                        scrollSpeedMs = 500,
                        delayMs = 900L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.WAIT,
                        label = "Dwell on Lower Section",
                        delayMs = 1200L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.SCROLL_UP,
                        label = "Scroll Back Up",
                        scrollDistancePx = 450,
                        scrollSpeedMs = 450,
                        delayMs = 700L
                    )
                )
            ),
            AutomationProfile(
                id = "preset-custom-qa",
                name = "Custom Testing",
                category = ProfileCategory.CUSTOM,
                targetUrl = "local://safe_qa_page.html",
                repeatMode = RepeatMode.ONCE,
                repeatCount = 1,
                cooldownSeconds = 5,
                maxSessionDurationSeconds = 120,
                retryAttempts = 1,
                captureScreenshot = true,
                isBuiltIn = true,
                steps = listOf(
                    AutomationStep(
                        actionType = AutomationActionType.OPEN_PAGE,
                        label = "Open Custom QA URL",
                        url = "local://safe_qa_page.html",
                        timeoutSeconds = 15,
                        waitUntilLoaded = true,
                        delayMs = 800L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.WAIT,
                        label = "Stabilize Render",
                        delayMs = 1000L
                    )
                )
            ),
            AutomationProfile(
                id = "preset-ad-click-qa",
                name = "Ad Click & Placement QA",
                category = ProfileCategory.AD_QA,
                targetUrl = "local://safe_qa_page.html",
                repeatMode = RepeatMode.ONCE,
                repeatCount = 1,
                cooldownSeconds = 4,
                maxSessionDurationSeconds = 90,
                retryAttempts = 1,
                captureScreenshot = true,
                isBuiltIn = true,
                steps = listOf(
                    AutomationStep(
                        actionType = AutomationActionType.OPEN_PAGE,
                        label = "Open Authorized QA / Ad Sandbox Page",
                        url = "local://safe_qa_page.html",
                        timeoutSeconds = 15,
                        waitUntilLoaded = true,
                        delayMs = 700L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.SCAN_ADS,
                        label = "Scan Visible Ad Slots",
                        timeoutSeconds = 10,
                        delayMs = 600L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.SCROLL_DOWN,
                        label = "Scroll to Ad Placement #1",
                        scrollDistancePx = 360,
                        scrollSpeedMs = 450,
                        delayMs = 700L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.TEST_AD_SLOT,
                        label = "Detect & Click All Sandbox Ads",
                        selectorType = SelectorType.CSS,
                        selectorValue = "ALL",
                        timeoutSeconds = 12,
                        confirmClick = false,
                        delayMs = 800L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.SCREENSHOT,
                        label = "Capture Ad Test Proof",
                        screenshotLabel = "ad_qa_proof",
                        delayMs = 400L
                    ),
                    AutomationStep(
                        actionType = AutomationActionType.CLOSE_SESSION,
                        label = "Close WebView Session",
                        delayMs = 300L
                    )
                )
            )
        )
    }
}

private fun AutomationProfileEntity.toDomain(): AutomationProfile = AutomationProfile(
    id = id,
    name = name,
    category = runCatching { ProfileCategory.valueOf(category) }.getOrDefault(ProfileCategory.CUSTOM),
    targetUrl = targetUrl,
    repeatMode = runCatching { RepeatMode.valueOf(repeatMode) }.getOrDefault(RepeatMode.ONCE),
    repeatCount = repeatCount,
    cooldownSeconds = cooldownSeconds,
    maxSessionDurationSeconds = maxSessionDurationSeconds,
    retryAttempts = retryAttempts,
    captureScreenshot = captureScreenshot,
    steps = AutomationStepCodec.fromJson(stepsJson),
    updatedAtMs = updatedAtMs,
    isBuiltIn = isBuiltIn,
    assignedDeviceName = assignedDeviceName,
    assignedManufacturer = assignedManufacturer,
    assignedDeviceOs = assignedDeviceOs,
    assignedProvider = assignedProvider,
    deviceAssignmentStatus = deviceAssignmentStatus
)

private fun AutomationProfile.toEntity(): AutomationProfileEntity = AutomationProfileEntity(
    id = id,
    name = name,
    category = category.name,
    targetUrl = targetUrl,
    repeatMode = repeatMode.name,
    repeatCount = repeatCount,
    cooldownSeconds = cooldownSeconds,
    maxSessionDurationSeconds = maxSessionDurationSeconds,
    retryAttempts = retryAttempts,
    captureScreenshot = captureScreenshot,
    stepsJson = AutomationStepCodec.toJson(steps),
    updatedAtMs = updatedAtMs,
    isBuiltIn = isBuiltIn,
    assignedDeviceName = assignedDeviceName,
    assignedManufacturer = assignedManufacturer,
    assignedDeviceOs = assignedDeviceOs,
    assignedProvider = assignedProvider,
    deviceAssignmentStatus = deviceAssignmentStatus
)

private fun AutomationRunEntity.toDomain(): AutomationRunRecord = AutomationRunRecord(
    id = id,
    profileId = profileId,
    profileName = profileName,
    sessionNumber = sessionNumber,
    targetUrl = targetUrl,
    status = status,
    stepsExecuted = stepsExecuted,
    totalSteps = totalSteps,
    durationSeconds = durationSeconds,
    errorMessage = errorMessage,
    screenshotPath = screenshotPath,
    startedAtMs = startedAtMs,
    finishedAtMs = finishedAtMs,
    deviceModel = deviceModel,
    manufacturer = manufacturer,
    provider = provider
)

private fun AutomationRunRecord.toEntity(): AutomationRunEntity = AutomationRunEntity(
    id = id,
    profileId = profileId,
    profileName = profileName,
    sessionNumber = sessionNumber,
    targetUrl = targetUrl,
    status = status,
    stepsExecuted = stepsExecuted,
    totalSteps = totalSteps,
    durationSeconds = durationSeconds,
    errorMessage = errorMessage,
    screenshotPath = screenshotPath,
    startedAtMs = startedAtMs,
    finishedAtMs = finishedAtMs,
    deviceModel = deviceModel,
    manufacturer = manufacturer,
    provider = provider
)

private fun CloudDeviceEntity.toDomain(): CloudDeviceUi = CloudDeviceUi(
    deviceName = deviceName,
    manufacturer = manufacturer,
    platformVersion = platformVersion,
    provider = provider,
    isAvailable = isAvailable,
    apiStatus = apiStatus,
    isBusy = isBusy,
    inCycleUsed = inCycleUsed,
    usageCount = usageCount,
    cycleRound = cycleRound,
    lastAssignedAt = lastAssignedAt,
    lastSyncedAt = lastSyncedAt,
    assignedAutomationId = assignedAutomationId,
    assignedAutomationName = assignedAutomationName
)

private fun CloudDeviceUi.toEntity(): CloudDeviceEntity = CloudDeviceEntity(
    deviceName = deviceName,
    manufacturer = manufacturer,
    platformVersion = platformVersion,
    provider = provider,
    isAvailable = isAvailable,
    apiStatus = apiStatus,
    isBusy = isBusy,
    inCycleUsed = inCycleUsed,
    usageCount = usageCount,
    cycleRound = cycleRound,
    lastAssignedAt = lastAssignedAt,
    lastSyncedAt = lastSyncedAt,
    assignedAutomationId = assignedAutomationId,
    assignedAutomationName = assignedAutomationName
)

private fun DeviceAssignmentEntity.toDomain(): DeviceAssignmentUi = DeviceAssignmentUi(
    id = id,
    automationId = automationId,
    automationName = automationName,
    deviceName = deviceName,
    manufacturer = manufacturer,
    osVersion = osVersion,
    provider = provider,
    status = status,
    sessionId = sessionId,
    cycleNumber = cycleNumber,
    notes = notes,
    assignedAt = assignedAt,
    endedAt = endedAt
)

private fun DeviceAssignmentUi.toEntity(): DeviceAssignmentEntity = DeviceAssignmentEntity(
    id = id,
    automationId = automationId,
    automationName = automationName,
    deviceName = deviceName,
    manufacturer = manufacturer,
    osVersion = osVersion,
    provider = provider,
    status = status,
    sessionId = sessionId,
    cycleNumber = cycleNumber,
    notes = notes,
    assignedAt = assignedAt,
    endedAt = endedAt
)
