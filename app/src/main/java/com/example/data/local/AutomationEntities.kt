package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "automation_profiles")
data class AutomationProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val category: String,
    val targetUrl: String,
    val repeatMode: String,
    val repeatCount: Int,
    val cooldownSeconds: Int,
    val maxSessionDurationSeconds: Int,
    val retryAttempts: Int,
    val captureScreenshot: Boolean,
    val stepsJson: String,
    val updatedAtMs: Long,
    val isBuiltIn: Boolean,
    val assignedDeviceName: String? = null,
    val assignedManufacturer: String? = null,
    val assignedDeviceOs: String? = null,
    val assignedProvider: String = "LambdaTest Real Cloud",
    val deviceAssignmentStatus: String = "UNASSIGNED"
)

@Entity(tableName = "automation_runs")
data class AutomationRunEntity(
    @PrimaryKey val id: String,
    val profileId: String,
    val profileName: String,
    val sessionNumber: Int,
    val targetUrl: String,
    val status: String,
    val stepsExecuted: Int,
    val totalSteps: Int,
    val durationSeconds: Double,
    val errorMessage: String?,
    val screenshotPath: String?,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val deviceModel: String? = null,
    val manufacturer: String? = null,
    val provider: String? = null
)

@Entity(tableName = "cloud_devices")
data class CloudDeviceEntity(
    @PrimaryKey val deviceName: String,
    val manufacturer: String,
    val platformVersion: String,
    val provider: String,
    val isAvailable: Boolean,
    val apiStatus: String,
    val isBusy: Boolean,
    val inCycleUsed: Boolean,
    val usageCount: Int,
    val cycleRound: Int,
    val lastAssignedAt: String?,
    val lastSyncedAt: String,
    val assignedAutomationId: String?,
    val assignedAutomationName: String?
)

@Entity(tableName = "device_assignments")
data class DeviceAssignmentEntity(
    @PrimaryKey val id: String,
    val automationId: String,
    val automationName: String,
    val deviceName: String,
    val manufacturer: String,
    val osVersion: String,
    val provider: String,
    val status: String,
    val sessionId: String?,
    val cycleNumber: Int,
    val notes: String,
    val assignedAt: String,
    val endedAt: String?
)
