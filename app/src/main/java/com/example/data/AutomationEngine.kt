package com.example.data

import com.example.data.local.AutomationRepository
import com.example.model.AutomationActionType
import com.example.model.AutomationEngineStatus
import com.example.model.AutomationProfile
import com.example.model.AutomationRunRecord
import com.example.model.AutomationStep
import com.example.model.EngineRunState
import com.example.model.LogSeverity
import com.example.model.PendingClickConfirmation
import com.example.model.RepeatMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Sequential single-WebView QA automation runner:
 * 1. Start session (1 WebView only)
 * 2. Open configured website
 * 3. Execute steps in numbered order with configurable per-step delay & retries
 * 4. Capture optional screenshot
 * 5. Close current WebView cleanly
 * 6. Wait configured cooldown
 * 7. Repeat according to RepeatMode until completed or STOP pressed
 */
class AutomationEngine(
    private val scope: CoroutineScope,
    private val webViewBridge: AutomationWebViewBridge,
    private val repository: AutomationRepository,
    private val onLog: (LogSeverity, String, String) -> Unit
) {
    private val _status = MutableStateFlow(AutomationEngineStatus())
    val status: StateFlow<AutomationEngineStatus> = _status.asStateFlow()

    private val _pendingClickConfirmation = MutableStateFlow<PendingClickConfirmation?>(null)
    val pendingClickConfirmation: StateFlow<PendingClickConfirmation?> = _pendingClickConfirmation.asStateFlow()

    private var runnerJob: Job? = null
    private var timerJob: Job? = null
    private var activeProfile: AutomationProfile? = null
    private var clickConfirmDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var isPaused: Boolean = false

    @Volatile
    private var stopRequested: Boolean = false

    fun start(profile: AutomationProfile) {
        if (profile.steps.isEmpty()) {
            _status.update {
                it.copy(
                    runState = EngineRunState.ERROR,
                    lastError = "Add at least one action step before starting automation."
                )
            }
            onLog(LogSeverity.ERROR, "ENGINE", "Cannot start '${profile.name}': action sequence is empty.")
            return
        }

        stopRequested = false
        isPaused = false
        activeProfile = profile
        runnerJob?.cancel()
        timerJob?.cancel()

        val targetSessionsLabel = when (profile.repeatMode) {
            RepeatMode.ONCE -> "1"
            RepeatMode.COUNT -> profile.repeatCount.coerceIn(1, 99).toString()
            RepeatMode.CONTINUOUS -> "∞"
        }

        _status.value = AutomationEngineStatus(
            runState = EngineRunState.RUNNING,
            isWebViewSessionOpen = false,
            currentSessionNumber = 0,
            targetSessionsLabel = targetSessionsLabel,
            currentStepIndex = 0,
            totalSteps = profile.steps.size,
            currentActionLabel = "Initializing sequential engine...",
            currentUrl = profile.targetUrl,
            sessionDurationSeconds = 0,
            maxSessionDurationSeconds = profile.maxSessionDurationSeconds,
            cooldownRemainingSeconds = 0,
            completedSessions = 0,
            failedSessions = 0,
            lastError = null,
            latestScreenshotPath = _status.value.latestScreenshotPath
        )

        onLog(LogSeverity.CYCLE, "ENGINE", "Started profile '${profile.name}' ($targetSessionsLabel sessions).")

        runnerJob = scope.launch {
            try {
                var sessionNum = 0
                val maxSessions = when (profile.repeatMode) {
                    RepeatMode.ONCE -> 1
                    RepeatMode.COUNT -> profile.repeatCount.coerceIn(1, 99)
                    RepeatMode.CONTINUOUS -> Int.MAX_VALUE
                }

                while (isActive && !stopRequested && sessionNum < maxSessions) {
                    sessionNum++
                    val sessionStartMs = System.currentTimeMillis()
                    var stepsDone = 0
                    var sessionError: String? = null
                    var sessionStatus = "COMPLETED"
                    var sessionScreenshot: String? = null

                    _status.update {
                        it.copy(
                            runState = EngineRunState.RUNNING,
                            currentSessionNumber = sessionNum,
                            currentStepIndex = 0,
                            totalSteps = profile.steps.size,
                            currentActionLabel = "Starting Session #$sessionNum",
                            currentUrl = profile.targetUrl,
                            sessionDurationSeconds = 0,
                            cooldownRemainingSeconds = 0,
                            lastError = null
                        )
                    }

                    // Duration ticker for active session
                    timerJob?.cancel()
                    timerJob = launch {
                        while (isActive && !stopRequested) {
                            delay(1000L)
                            if (!isPaused) {
                                val elapsed = ((System.currentTimeMillis() - sessionStartMs) / 1000L).toInt()
                                _status.update { it.copy(sessionDurationSeconds = elapsed) }
                            }
                        }
                    }

                    try {
                        // Ensure single WebView opens at session start
                        webViewBridge.ensureSessionOpen()
                        _status.update { it.copy(isWebViewSessionOpen = true) }

                        // Execute OPEN_PAGE automatically if first step isn't OPEN_PAGE
                        val firstIsOpen = profile.steps.firstOrNull()?.actionType == AutomationActionType.OPEN_PAGE
                        if (!firstIsOpen) {
                            _status.update {
                                it.copy(currentActionLabel = "Opening configured URL: ${profile.targetUrl}")
                            }
                            val openRes = executeWithRetry(profile.retryAttempts) {
                                checkSessionTimeout(sessionStartMs, profile.maxSessionDurationSeconds)
                                webViewBridge.openPage(profile.targetUrl, timeoutSeconds = 15, waitUntilLoaded = true)
                            }
                            if (openRes is StepOutcome.Failure) {
                                throw IllegalStateException(openRes.error)
                            }
                        }

                        // Execute configured actions in sequence
                        for ((idx, step) in profile.steps.withIndex()) {
                            waitIfPaused()
                            if (stopRequested || !isActive) break
                            checkSessionTimeout(sessionStartMs, profile.maxSessionDurationSeconds)

                            val stepLabel = "#${idx + 1} · ${step.actionType.label}"
                            _status.update {
                                it.copy(
                                    currentStepIndex = idx + 1,
                                    currentActionLabel = stepLabel,
                                    currentUrl = if (step.actionType == AutomationActionType.OPEN_PAGE && step.url.isNotBlank()) {
                                        step.url
                                    } else {
                                        it.currentUrl
                                    }
                                )
                            }
                            onLog(LogSeverity.INFO, "STEP", "Session #$sessionNum $stepLabel")

                            val outcome = executeStep(
                                step = step,
                                stepNumber = idx + 1,
                                defaultUrl = profile.targetUrl,
                                retries = profile.retryAttempts,
                                sessionStartMs = sessionStartMs,
                                maxDurationSec = profile.maxSessionDurationSeconds
                            ) { shotPath ->
                                sessionScreenshot = shotPath
                                _status.update { it.copy(latestScreenshotPath = shotPath) }
                            }

                            if (outcome is StepOutcome.Failure) {
                                throw IllegalStateException(outcome.error)
                            }
                            stepsDone = idx + 1

                            if (step.actionType == AutomationActionType.CLOSE_SESSION) {
                                _status.update { it.copy(isWebViewSessionOpen = false) }
                            }

                            if (step.delayMs > 0 && step.actionType != AutomationActionType.WAIT) {
                                delayRespectingPause(step.delayMs)
                            }
                        }

                        // Optional end-of-session screenshot if WebView is still open
                        if (!stopRequested && profile.captureScreenshot && webViewBridge.isSessionOpen) {
                            val autoShot = webViewBridge.captureScreenshot("session_$sessionNum")
                            if (autoShot != null) {
                                sessionScreenshot = autoShot
                                _status.update { it.copy(latestScreenshotPath = autoShot) }
                            }
                        }
                    } catch (e: CancellationException) {
                        sessionStatus = "STOPPED"
                        sessionError = "Stopped by user"
                        throw e
                    } catch (e: SessionTimeoutException) {
                        sessionStatus = "TIMED_OUT"
                        sessionError = e.message
                        onLog(LogSeverity.ERROR, "TIMEOUT", "Session #$sessionNum: ${e.message}")
                    } catch (e: Exception) {
                        sessionStatus = if (stopRequested) "STOPPED" else "FAILED"
                        sessionError = e.message ?: "Automation error"
                        onLog(LogSeverity.ERROR, "ENGINE", "Session #$sessionNum error: $sessionError")
                    } finally {
                        timerJob?.cancel()
                        // Always close current WebView cleanly between sessions
                        webViewBridge.closeSession()
                        _status.update { it.copy(isWebViewSessionOpen = false) }

                        val finishedMs = System.currentTimeMillis()
                        val durationSec = ((finishedMs - sessionStartMs).coerceAtLeast(100L)) / 1000.0
                        val finalStatus = if (stopRequested && sessionStatus == "COMPLETED") "STOPPED" else sessionStatus

                        repository.recordRun(
                            AutomationRunRecord(
                                profileId = profile.id,
                                profileName = profile.name,
                                sessionNumber = sessionNum,
                                targetUrl = profile.targetUrl,
                                status = finalStatus,
                                stepsExecuted = stepsDone,
                                totalSteps = profile.steps.size,
                                durationSeconds = durationSec,
                                errorMessage = sessionError,
                                screenshotPath = sessionScreenshot,
                                startedAtMs = sessionStartMs,
                                finishedAtMs = finishedMs,
                                deviceModel = profile.assignedDeviceName,
                                manufacturer = profile.assignedManufacturer,
                                provider = profile.assignedProvider
                            )
                        )

                        _status.update {
                            it.copy(
                                completedSessions = if (finalStatus == "COMPLETED") it.completedSessions + 1 else it.completedSessions,
                                failedSessions = if (finalStatus == "FAILED" || finalStatus == "TIMED_OUT") it.failedSessions + 1 else it.failedSessions,
                                lastError = sessionError
                            )
                        }
                    }

                    if (stopRequested || !isActive || sessionNum >= maxSessions) break

                    // Cooldown countdown before next session
                    val cooldown = profile.cooldownSeconds.coerceIn(0, 120)
                    if (cooldown > 0) {
                        _status.update {
                            it.copy(
                                runState = EngineRunState.COOLDOWN,
                                currentActionLabel = "Cooldown before Session #${sessionNum + 1}",
                                cooldownRemainingSeconds = cooldown
                            )
                        }
                        for (rem in cooldown downTo 1) {
                            waitIfPaused()
                            if (stopRequested || !isActive) break
                            _status.update { it.copy(cooldownRemainingSeconds = rem) }
                            delay(1000L)
                        }
                        _status.update { it.copy(cooldownRemainingSeconds = 0) }
                    }
                }

                _status.update {
                    it.copy(
                        runState = if (stopRequested) EngineRunState.IDLE else EngineRunState.COMPLETED,
                        isWebViewSessionOpen = false,
                        currentActionLabel = if (stopRequested) "Stopped" else "Completed ($sessionNum sessions)"
                    )
                }
                onLog(
                    LogSeverity.INFO,
                    "ENGINE",
                    if (stopRequested) "Automation stopped cleanly." else "Completed $sessionNum sequential QA session(s)."
                )
            } catch (_: CancellationException) {
                webViewBridge.closeSession()
                _status.update {
                    it.copy(
                        runState = EngineRunState.IDLE,
                        isWebViewSessionOpen = false,
                        currentActionLabel = "Stopped"
                    )
                }
            }
        }
    }

    fun prepareQueueSession(totalSlots: Int, targetSessionsLabel: String) {
        stopRequested = false
        isPaused = false
        runnerJob?.cancel()
        timerJob?.cancel()
        _status.value = AutomationEngineStatus(
            runState = EngineRunState.RUNNING,
            isWebViewSessionOpen = false,
            currentSessionNumber = 0,
            targetSessionsLabel = targetSessionsLabel,
            currentStepIndex = 0,
            totalSteps = totalSlots,
            currentActionLabel = "Starting Multi-Tab Queue...",
            completedSessions = 0,
            failedSessions = 0,
            lastError = null,
            latestScreenshotPath = _status.value.latestScreenshotPath
        )
    }

    suspend fun runSinglePassForQueue(
        profile: AutomationProfile,
        sessionNum: Int,
        tabId: Int,
        onStepProgress: (stepIndex: Int, actionLabel: String) -> Unit
    ): String {
        if (profile.steps.isEmpty()) {
            onLog(LogSeverity.WARNING, "QUEUE", "Skipped '${profile.name}': no steps saved.")
            return "FAILED"
        }
        val sessionStartMs = System.currentTimeMillis()
        var stepsDone = 0
        var sessionError: String? = null
        var sessionStatus = "COMPLETED"
        var sessionScreenshot: String? = null

        _status.update {
            it.copy(
                runState = EngineRunState.RUNNING,
                currentSessionNumber = sessionNum,
                currentStepIndex = 0,
                totalSteps = profile.steps.size,
                currentActionLabel = "Tab #$tabId · ${profile.name}",
                currentUrl = profile.targetUrl,
                sessionDurationSeconds = 0,
                maxSessionDurationSeconds = profile.maxSessionDurationSeconds,
                cooldownRemainingSeconds = 0,
                lastError = null
            )
        }

        timerJob?.cancel()
        timerJob = scope.launch {
            while (isActive && !stopRequested) {
                delay(1000L)
                if (!isPaused) {
                    val elapsed = ((System.currentTimeMillis() - sessionStartMs) / 1000L).toInt()
                    _status.update { it.copy(sessionDurationSeconds = elapsed) }
                }
            }
        }

        try {
            webViewBridge.ensureSessionOpen()
            _status.update { it.copy(isWebViewSessionOpen = true) }

            val firstIsOpen = profile.steps.firstOrNull()?.actionType == AutomationActionType.OPEN_PAGE
            if (!firstIsOpen) {
                val openLabel = "Tab #$tabId · Opening ${profile.targetUrl}"
                onStepProgress(0, openLabel)
                _status.update { it.copy(currentActionLabel = openLabel) }
                val openRes = executeWithRetry(profile.retryAttempts) {
                    checkSessionTimeout(sessionStartMs, profile.maxSessionDurationSeconds)
                    webViewBridge.openPage(profile.targetUrl, timeoutSeconds = 15, waitUntilLoaded = true)
                }
                if (openRes is StepOutcome.Failure) {
                    throw IllegalStateException(openRes.error)
                }
            }

            for ((idx, step) in profile.steps.withIndex()) {
                waitIfPaused()
                if (stopRequested) {
                    sessionStatus = "STOPPED"
                    break
                }
                checkSessionTimeout(sessionStartMs, profile.maxSessionDurationSeconds)

                val stepLabel = "Tab #$tabId · #${idx + 1} ${step.label.ifBlank { step.actionType.label }}"
                onStepProgress(idx + 1, stepLabel)
                _status.update {
                    it.copy(
                        currentStepIndex = idx + 1,
                        currentActionLabel = stepLabel,
                        currentUrl = if (step.actionType == AutomationActionType.OPEN_PAGE && step.url.isNotBlank()) {
                            step.url
                        } else {
                            it.currentUrl
                        }
                    )
                }
                onLog(LogSeverity.INFO, "QUEUE_STEP", "Tab #$tabId (${profile.name}) · #${idx + 1} ${step.actionType.label}")

                val outcome = executeStep(
                    step = step,
                    stepNumber = idx + 1,
                    defaultUrl = profile.targetUrl,
                    retries = profile.retryAttempts,
                    sessionStartMs = sessionStartMs,
                    maxDurationSec = profile.maxSessionDurationSeconds
                ) { shotPath ->
                    sessionScreenshot = shotPath
                    _status.update { it.copy(latestScreenshotPath = shotPath) }
                }

                if (outcome is StepOutcome.Failure) {
                    throw IllegalStateException(outcome.error)
                }
                stepsDone = idx + 1

                if (step.actionType == AutomationActionType.CLOSE_SESSION) {
                    _status.update { it.copy(isWebViewSessionOpen = false) }
                }

                if (step.delayMs > 0 && step.actionType != AutomationActionType.WAIT) {
                    delayRespectingPause(step.delayMs)
                }
            }

            if (!stopRequested && profile.captureScreenshot && webViewBridge.isSessionOpen) {
                val autoShot = webViewBridge.captureScreenshot("tab${tabId}_${profile.name}")
                if (autoShot != null) {
                    sessionScreenshot = autoShot
                    _status.update { it.copy(latestScreenshotPath = autoShot) }
                }
            }
        } catch (e: CancellationException) {
            sessionStatus = "STOPPED"
            sessionError = "Stopped by user"
            throw e
        } catch (e: SessionTimeoutException) {
            sessionStatus = "TIMED_OUT"
            sessionError = e.message
            onLog(LogSeverity.ERROR, "QUEUE_TIMEOUT", "Tab #$tabId (${profile.name}): ${e.message}")
        } catch (e: Exception) {
            sessionStatus = if (stopRequested) "STOPPED" else "FAILED"
            sessionError = e.message ?: "Automation error"
            onLog(LogSeverity.ERROR, "QUEUE_ERR", "Tab #$tabId (${profile.name}): $sessionError")
        } finally {
            timerJob?.cancel()
            webViewBridge.closeSession()
            _status.update { it.copy(isWebViewSessionOpen = false) }

            val finishedMs = System.currentTimeMillis()
            val durationSec = ((finishedMs - sessionStartMs).coerceAtLeast(100L)) / 1000.0
            val finalStatus = if (stopRequested && sessionStatus == "COMPLETED") "STOPPED" else sessionStatus

            repository.recordRun(
                AutomationRunRecord(
                    profileId = profile.id,
                    profileName = "[Tab #$tabId] ${profile.name}",
                    sessionNumber = sessionNum,
                    targetUrl = profile.targetUrl,
                    status = finalStatus,
                    stepsExecuted = stepsDone,
                    totalSteps = profile.steps.size,
                    durationSeconds = durationSec,
                    errorMessage = sessionError,
                    screenshotPath = sessionScreenshot,
                    startedAtMs = sessionStartMs,
                    finishedAtMs = finishedMs,
                    deviceModel = profile.assignedDeviceName,
                    manufacturer = profile.assignedManufacturer,
                    provider = profile.assignedProvider
                )
            )

            _status.update {
                it.copy(
                    completedSessions = if (finalStatus == "COMPLETED") it.completedSessions + 1 else it.completedSessions,
                    failedSessions = if (finalStatus == "FAILED" || finalStatus == "TIMED_OUT") it.failedSessions + 1 else it.failedSessions,
                    lastError = sessionError
                )
            }
        }
        return sessionStatus
    }

    suspend fun cooldownBetweenQueueSlots(seconds: Int, nextLabel: String) {
        val cooldown = seconds.coerceIn(0, 60)
        if (cooldown <= 0 || stopRequested) return
        _status.update {
            it.copy(
                runState = EngineRunState.COOLDOWN,
                currentActionLabel = nextLabel,
                cooldownRemainingSeconds = cooldown
            )
        }
        for (rem in cooldown downTo 1) {
            waitIfPaused()
            if (stopRequested) break
            _status.update { it.copy(cooldownRemainingSeconds = rem) }
            delay(1000L)
        }
        _status.update { it.copy(cooldownRemainingSeconds = 0) }
    }

    fun finishQueueSession(stopped: Boolean, summary: String) {
        timerJob?.cancel()
        _status.update {
            it.copy(
                runState = if (stopped) EngineRunState.IDLE else EngineRunState.COMPLETED,
                isWebViewSessionOpen = false,
                cooldownRemainingSeconds = 0,
                currentActionLabel = summary
            )
        }
    }

    fun isQueueStopRequested(): Boolean = stopRequested

    fun pause() {
        if (_status.value.runState == EngineRunState.RUNNING || _status.value.runState == EngineRunState.COOLDOWN) {
            isPaused = true
            _status.update { it.copy(runState = EngineRunState.PAUSED, currentActionLabel = "Paused") }
            onLog(LogSeverity.WARNING, "ENGINE", "Automation paused.")
        }
    }

    fun resume() {
        if (_status.value.runState == EngineRunState.PAUSED) {
            isPaused = false
            _status.update {
                it.copy(
                    runState = if (it.cooldownRemainingSeconds > 0) EngineRunState.COOLDOWN else EngineRunState.RUNNING,
                    currentActionLabel = "Resumed"
                )
            }
            onLog(LogSeverity.INFO, "ENGINE", "Automation resumed.")
        }
    }

    fun stop() {
        stopRequested = true
        isPaused = false
        clickConfirmDeferred?.complete(false)
        _pendingClickConfirmation.value = null
        timerJob?.cancel()
        runnerJob?.cancel()
        scope.launch {
            webViewBridge.closeSession()
            _status.update {
                it.copy(
                    runState = EngineRunState.IDLE,
                    isWebViewSessionOpen = false,
                    cooldownRemainingSeconds = 0,
                    currentActionLabel = "Stopped"
                )
            }
        }
        onLog(LogSeverity.WARNING, "ENGINE", "Stop requested — closing WebView session.")
    }

    fun restart(profile: AutomationProfile) {
        stop()
        scope.launch {
            delay(200L)
            start(profile)
        }
    }

    fun resolveClickConfirmation(confirmed: Boolean) {
        _pendingClickConfirmation.value = null
        clickConfirmDeferred?.complete(confirmed)
        clickConfirmDeferred = null
    }

    fun handleWebViewCrash(reason: String) {
        onLog(LogSeverity.ERROR, "WEBVIEW", reason)
        _status.update { it.copy(lastError = reason) }
    }

    private suspend fun executeStep(
        step: AutomationStep,
        stepNumber: Int,
        defaultUrl: String,
        retries: Int,
        sessionStartMs: Long,
        maxDurationSec: Int,
        onScreenshot: (String) -> Unit
    ): StepOutcome {
        return when (step.actionType) {
            AutomationActionType.OPEN_PAGE -> executeWithRetry(retries) {
                checkSessionTimeout(sessionStartMs, maxDurationSec)
                val target = step.url.trim().ifBlank { defaultUrl }
                webViewBridge.openPage(target, step.timeoutSeconds, step.waitUntilLoaded)
            }

            AutomationActionType.WAIT -> {
                delayRespectingPause(step.delayMs.coerceAtLeast(100L))
                StepOutcome.Success("Waited ${step.delayMs}ms")
            }

            AutomationActionType.SCROLL_DOWN -> executeWithRetry(retries) {
                checkSessionTimeout(sessionStartMs, maxDurationSec)
                webViewBridge.scroll(step.scrollDistancePx, step.scrollSpeedMs, scrollDown = true, targetY = step.scrollTargetY)
            }

            AutomationActionType.SCROLL_UP -> executeWithRetry(retries) {
                checkSessionTimeout(sessionStartMs, maxDurationSec)
                webViewBridge.scroll(step.scrollDistancePx, step.scrollSpeedMs, scrollDown = false, targetY = step.scrollTargetY)
            }

            AutomationActionType.CLICK_ELEMENT -> {
                if (step.confirmClick) {
                    val deferred = CompletableDeferred<Boolean>()
                    clickConfirmDeferred = deferred
                    _pendingClickConfirmation.value = PendingClickConfirmation(
                        stepIndex = stepNumber,
                        selectorLabel = "${step.selectorType.label}: ${step.selectorValue}",
                        targetUrl = _status.value.currentUrl
                    )
                    val approved = deferred.await()
                    if (!approved) {
                        return StepOutcome.Failure("Click cancelled by user confirmation", isRetryable = false)
                    }
                }
                executeWithRetry(retries) {
                    checkSessionTimeout(sessionStartMs, maxDurationSec)
                    webViewBridge.clickElement(step.selectorType, step.selectorValue, step.timeoutSeconds)
                }
            }

            AutomationActionType.GO_BACK -> webViewBridge.goBack()

            AutomationActionType.RELOAD_PAGE -> executeWithRetry(retries) {
                checkSessionTimeout(sessionStartMs, maxDurationSec)
                webViewBridge.reloadPage(step.timeoutSeconds)
            }

            AutomationActionType.CLOSE_SESSION -> {
                webViewBridge.closeSession()
                StepOutcome.Success("WebView session closed safely")
            }

            AutomationActionType.WAIT_FOR_ELEMENT -> executeWithRetry(retries) {
                checkSessionTimeout(sessionStartMs, maxDurationSec)
                webViewBridge.waitForElement(step.selectorType, step.selectorValue, step.timeoutSeconds)
            }

            AutomationActionType.SCREENSHOT -> {
                val path = webViewBridge.captureScreenshot(step.screenshotLabel)
                if (path != null) {
                    onScreenshot(path)
                    StepOutcome.Success("Saved screenshot: ${path.substringAfterLast('/')}")
                } else {
                    StepOutcome.Failure("Screenshot failed (no active WebView)", isRetryable = false)
                }
            }

            AutomationActionType.SCAN_ADS -> executeWithRetry(retries) {
                checkSessionTimeout(sessionStartMs, maxDurationSec)
                webViewBridge.scanPageAds(step.timeoutSeconds)
            }

            AutomationActionType.TEST_AD_SLOT -> {
                if (step.confirmClick) {
                    val deferred = CompletableDeferred<Boolean>()
                    clickConfirmDeferred = deferred
                    _pendingClickConfirmation.value = PendingClickConfirmation(
                        stepIndex = stepNumber,
                        selectorLabel = "${step.selectorType.label}: ${step.selectorValue.ifBlank { "Auto Ad Slot" }}",
                        targetUrl = _status.value.currentUrl
                    )
                    val approved = deferred.await()
                    if (!approved) {
                        return StepOutcome.Failure("Ad test cancelled by user confirmation", isRetryable = false)
                    }
                }
                executeWithRetry(retries) {
                    checkSessionTimeout(sessionStartMs, maxDurationSec)
                    webViewBridge.testAdSlot(step.selectorType, step.selectorValue, step.timeoutSeconds)
                }
            }
        }
    }

    private suspend fun executeWithRetry(
        retryAttempts: Int,
        block: suspend () -> StepOutcome
    ): StepOutcome {
        val totalAttempts = (retryAttempts.coerceIn(0, 3)) + 1
        var lastOutcome: StepOutcome = StepOutcome.Failure("Unknown error", isRetryable = false)
        for (attempt in 1..totalAttempts) {
            if (stopRequested) return StepOutcome.Failure("Stopped", isRetryable = false)
            val outcome = block()
            if (outcome is StepOutcome.Success) return outcome
            if (outcome is StepOutcome.Failure) {
                lastOutcome = outcome
                if (!outcome.isRetryable) return outcome
                if (attempt < totalAttempts) {
                    onLog(LogSeverity.WARNING, "RETRY", "Attempt $attempt failed (${outcome.error}); retrying...")
                    delay(650L)
                }
            }
        }
        return lastOutcome
    }

    private suspend fun waitIfPaused() {
        while (isPaused && !stopRequested) {
            delay(250L)
        }
    }

    private suspend fun delayRespectingPause(totalMs: Long) {
        var remaining = totalMs.coerceAtLeast(0L)
        while (remaining > 0L && !stopRequested) {
            waitIfPaused()
            val chunk = minOf(remaining, 250L)
            delay(chunk)
            remaining -= chunk
        }
    }

    private fun checkSessionTimeout(sessionStartMs: Long, maxDurationSec: Int) {
        val elapsedSec = (System.currentTimeMillis() - sessionStartMs) / 1000L
        if (elapsedSec > maxDurationSec.coerceIn(15, 600)) {
            throw SessionTimeoutException("Session exceeded max duration of ${maxDurationSec}s")
        }
    }

    private class SessionTimeoutException(message: String) : RuntimeException(message)
}
