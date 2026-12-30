package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AutomationDao {

    @Query("SELECT * FROM automation_profiles ORDER BY isBuiltIn DESC, updatedAtMs DESC")
    fun observeProfiles(): Flow<List<AutomationProfileEntity>>

    @Query("SELECT COUNT(*) FROM automation_profiles")
    suspend fun profileCount(): Int

    @Query("SELECT id FROM automation_profiles")
    suspend fun getAllProfileIds(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: AutomationProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfiles(profiles: List<AutomationProfileEntity>)

    @Query("DELETE FROM automation_profiles WHERE id = :profileId AND isBuiltIn = 0")
    suspend fun deleteCustomProfile(profileId: String)

    @Query("SELECT * FROM automation_runs ORDER BY startedAtMs DESC LIMIT 100")
    fun observeRuns(): Flow<List<AutomationRunEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRun(run: AutomationRunEntity)

    @Query("DELETE FROM automation_runs WHERE id = :runId")
    suspend fun deleteRun(runId: String)

    @Query("DELETE FROM automation_runs")
    suspend fun clearRuns()

    @Query("SELECT * FROM cloud_devices ORDER BY isAvailable DESC, isBusy ASC, inCycleUsed ASC, usageCount ASC, manufacturer ASC")
    fun observeCloudDevices(): Flow<List<CloudDeviceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCloudDevices(devices: List<CloudDeviceEntity>)

    @Query("DELETE FROM cloud_devices")
    suspend fun clearCloudDevices()

    @Query("SELECT * FROM device_assignments ORDER BY assignedAt DESC LIMIT 150")
    fun observeDeviceAssignments(): Flow<List<DeviceAssignmentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDeviceAssignments(assignments: List<DeviceAssignmentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDeviceAssignment(assignment: DeviceAssignmentEntity)

    @Query("DELETE FROM device_assignments")
    suspend fun clearDeviceAssignments()
}
