package com.example.data

import com.example.model.CloudDeviceUi
import com.example.model.DeviceAssignmentUi

/**
 * Pure deterministic selector mirroring the backend DeviceAssignmentEngine rules.
 * Operates exclusively on real cloud devices synced from LambdaTest API (never fabricates fake devices).
 */
object DeviceAssignmentSelector {

    private val ACTIVE_STATUSES = setOf("ASSIGNED", "RUNNING", "PAUSED")

    data class SelectionOutcome(
        val selectedDevice: CloudDeviceUi? = null,
        val cycledNewRound: Boolean = false,
        val message: String = ""
    )

    fun extractManufacturer(deviceName: String): String {
        val raw = deviceName.trim()
        val lower = raw.lowercase()
        if (lower.isEmpty()) return "Unknown"

        return when {
            listOf("redmi", "xiaomi", "poco").any { it in lower } || lower.startsWith("mi ") -> "Xiaomi/Redmi"
            listOf("samsung", "galaxy", "sm-").any { it in lower } -> "Samsung"
            listOf("pixel", "google").any { it in lower } -> "Google"
            listOf("vivo", "iqoo").any { it in lower } || lower.startsWith("v2") -> "Vivo"
            listOf("oppo", "reno", "find x", "find n", "cph").any { it in lower } -> "Oppo"
            "oneplus" in lower || "one plus" in lower -> "OnePlus"
            "realme" in lower || lower.startsWith("rmx") -> "Realme"
            listOf("moto", "motorola", "razr").any { it in lower } -> "Motorola"
            "nothing" in lower -> "Nothing"
            listOf("asus", "rog phone", "zenfone").any { it in lower } -> "Asus"
            listOf("sony", "xperia").any { it in lower } -> "Sony"
            listOf("nokia", "hmd").any { it in lower } -> "Nokia/HMD"
            "honor" in lower -> "Honor"
            "huawei" in lower -> "Huawei"
            lower.startsWith("lg ") || "lg-" in lower -> "LG"
            else -> raw.split(" ").firstOrNull()?.take(24) ?: "Android"
        }
    }

    fun selectNext(
        devices: List<CloudDeviceUi>,
        assignments: List<DeviceAssignmentUi>,
        automationIdBeingAssigned: String? = null,
        excludeDevices: Set<String> = emptySet()
    ): SelectionOutcome {
        if (devices.isEmpty()) {
            return SelectionOutcome(
                selectedDevice = null,
                message = "No real LambdaTest cloud Android devices synced yet."
            )
        }

        val activeLocks = assignments.filter {
            it.status in ACTIVE_STATUSES &&
                it.endedAt == null &&
                it.automationId != automationIdBeingAssigned
        }
        val lockedDeviceNames = activeLocks.map { it.deviceName }.toSet()
        val activeManufacturers = activeLocks.map { it.manufacturer.ifBlank { extractManufacturer(it.deviceName) } }.toSet()

        val eligible = devices.filter { dev ->
            dev.isAvailable &&
                !dev.isBusy &&
                dev.apiStatus.lowercase() !in setOf("busy", "offline") &&
                dev.deviceName !in lockedDeviceNames &&
                dev.deviceName !in excludeDevices
        }

        if (eligible.isEmpty()) {
            return SelectionOutcome(
                selectedDevice = null,
                message = "All synced real cloud Android devices are currently busy or unavailable."
            )
        }

        val unusedEligible = eligible.filter { !it.inCycleUsed }
        val cycledNewRound = unusedEligible.isEmpty()
        val pool = if (!cycledNewRound) unusedEligible else eligible

        val usedCycleManufacturers = if (!cycledNewRound) {
            devices.filter { it.inCycleUsed }
                .map { it.manufacturer.ifBlank { extractManufacturer(it.deviceName) } }
                .toSet()
        } else {
            val lastOem = assignments.firstOrNull()?.let {
                it.manufacturer.ifBlank { extractManufacturer(it.deviceName) }
            }
            if (lastOem != null) setOf(lastOem) else emptySet()
        }

        val chosen = pool.minWithOrNull(
            compareBy<CloudDeviceUi>(
                {
                    val oem = it.manufacturer.ifBlank { extractManufacturer(it.deviceName) }
                    if (oem in activeManufacturers) 1 else 0
                },
                {
                    val oem = it.manufacturer.ifBlank { extractManufacturer(it.deviceName) }
                    if (oem in usedCycleManufacturers) 1 else 0
                },
                { it.usageCount },
                { it.lastAssignedAt.orEmpty() },
                { it.deviceName.lowercase() }
            )
        )

        return if (chosen != null) {
            val oem = chosen.manufacturer.ifBlank { extractManufacturer(chosen.deviceName) }
            SelectionOutcome(
                selectedDevice = chosen.copy(manufacturer = oem),
                cycledNewRound = cycledNewRound,
                message = "Selected ${chosen.deviceName} [$oem · Android ${chosen.platformVersion}] (${chosen.provider})."
            )
        } else {
            SelectionOutcome(selectedDevice = null, message = "No eligible real cloud device found.")
        }
    }
}
