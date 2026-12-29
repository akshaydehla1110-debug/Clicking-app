package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.DeviceAssignmentSelector
import com.example.data.local.AutomationRepository
import com.example.data.local.TabPulseDatabase
import com.example.model.AutomationProfile
import com.example.model.CloudDeviceUi
import com.example.model.DeviceAssignmentUi
import com.example.model.ProfileCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DeviceAssignmentUnitTest {

    @Test
    fun extractManufacturerMapsMajorAndroidBrands() {
        assertEquals("Xiaomi/Redmi", DeviceAssignmentSelector.extractManufacturer("Redmi Note 13 Pro"))
        assertEquals("Samsung", DeviceAssignmentSelector.extractManufacturer("Galaxy S24"))
        assertEquals("Google", DeviceAssignmentSelector.extractManufacturer("Pixel 8"))
        assertEquals("Vivo", DeviceAssignmentSelector.extractManufacturer("Vivo V30"))
        assertEquals("Oppo", DeviceAssignmentSelector.extractManufacturer("Oppo Reno 11"))
        assertEquals("OnePlus", DeviceAssignmentSelector.extractManufacturer("OnePlus 12"))
    }

    @Test
    fun sequentialSelectionPrefersDistinctManufacturersAndExcludesBusy() {
        var inventory = listOf(
            CloudDeviceUi("Redmi Note 13", "Xiaomi/Redmi", "14"),
            CloudDeviceUi("Galaxy S24", "Samsung", "14"),
            CloudDeviceUi("Galaxy A54", "Samsung", "13"),
            CloudDeviceUi("Pixel 8", "Google", "14"),
            CloudDeviceUi("Vivo V30", "Vivo", "14"),
            CloudDeviceUi("Oppo Reno 11", "Oppo", "14")
        )
        val assignments = mutableListOf<DeviceAssignmentUi>()

        val pickedOems = mutableListOf<String>()
        for (i in 1..5) {
            val outcome = DeviceAssignmentSelector.selectNext(
                devices = inventory,
                assignments = assignments,
                automationIdBeingAssigned = "auto-$i"
            )
            val chosen = outcome.selectedDevice
            assertNotNull("Expected device for automation $i", chosen)
            pickedOems.add(chosen!!.manufacturer)

            // Mark busy & used in cycle just like backend engine does
            inventory = inventory.map {
                if (it.deviceName == chosen.deviceName) it.copy(inCycleUsed = true, usageCount = it.usageCount + 1) else it
            }
            assignments.add(
                0,
                DeviceAssignmentUi(
                    id = "assign-$i",
                    automationId = "auto-$i",
                    automationName = "Automation $i",
                    deviceName = chosen.deviceName,
                    manufacturer = chosen.manufacturer,
                    osVersion = chosen.platformVersion,
                    status = "ASSIGNED"
                )
            )
        }

        // All 5 automations receive 5 distinct OEMs (Galaxy A54 skipped while Pixel/Vivo/Oppo unused)
        assertEquals(5, pickedOems.toSet().size)
        assertTrue(pickedOems.containsAll(listOf("Xiaomi/Redmi", "Samsung", "Google", "Vivo", "Oppo")))
    }

    @Test
    fun neverAssignsBusyDeviceUntilSessionEnds() {
        val inventory = listOf(
            CloudDeviceUi("Redmi Note 13", "Xiaomi/Redmi", "14", inCycleUsed = true, usageCount = 1),
            CloudDeviceUi("Galaxy S24", "Samsung", "14", inCycleUsed = true, usageCount = 1),
            CloudDeviceUi("Pixel 8", "Google", "14", isAvailable = false, apiStatus = "busy")
        )
        val activeLocks = listOf(
            DeviceAssignmentUi("1", "a1", "Auto 1", "Redmi Note 13", "Xiaomi/Redmi", "14", status = "RUNNING", endedAt = null),
            DeviceAssignmentUi("2", "a2", "Auto 2", "Galaxy S24", "Samsung", "14", status = "ASSIGNED", endedAt = null)
        )

        // All devices either actively locked or busy on API -> returns null
        val blocked = DeviceAssignmentSelector.selectNext(inventory, activeLocks, automationIdBeingAssigned = "a3")
        assertNull(blocked.selectedDevice)

        // End a1 session -> Redmi becomes eligible for next cycle while Galaxy S24 stays locked
        val updatedLocks = activeLocks.map {
            if (it.automationId == "a1") it.copy(status = "COMPLETED", endedAt = "2026-12-29T00:00:00") else it
        }
        val afterEnd = DeviceAssignmentSelector.selectNext(inventory, updatedLocks, automationIdBeingAssigned = "a3")
        assertNotNull(afterEnd.selectedDevice)
        assertEquals("Redmi Note 13", afterEnd.selectedDevice?.deviceName)
        assertTrue(afterEnd.cycledNewRound)
    }

    @Test
    fun roomPersistsAssignedDevicesAndHistory() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, TabPulseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = AutomationRepository(db.automationDao())
            val profile = AutomationProfile(
                id = "custom-1",
                name = "Checkout QA",
                category = ProfileCategory.FORM,
                targetUrl = "https://example.com",
                assignedDeviceName = "Pixel 8",
                assignedManufacturer = "Google",
                assignedDeviceOs = "14",
                assignedProvider = "LambdaTest Real Cloud",
                deviceAssignmentStatus = "ASSIGNED"
            )
            repo.saveProfile(profile)
            repo.replaceCloudDevices(
                listOf(CloudDeviceUi("Pixel 8", "Google", "14", inCycleUsed = true, usageCount = 1))
            )
            repo.saveDeviceAssignment(
                DeviceAssignmentUi(
                    id = "hist-1",
                    automationId = "custom-1",
                    automationName = "Checkout QA",
                    deviceName = "Pixel 8",
                    manufacturer = "Google",
                    osVersion = "14",
                    status = "ASSIGNED"
                )
            )

            val savedProfiles = repo.profiles.first()
            val savedDevices = repo.cloudDevices.first()
            val savedHistory = repo.deviceAssignments.first()

            assertEquals("Pixel 8", savedProfiles.first().assignedDeviceName)
            assertEquals("LambdaTest Real Cloud", savedProfiles.first().assignedProvider)
            assertEquals(1, savedDevices.size)
            assertEquals("Google", savedHistory.first().manufacturer)
        } finally {
            db.close()
        }
    }
}
