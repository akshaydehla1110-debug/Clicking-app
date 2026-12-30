package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface VpnDao {

    @Query("SELECT * FROM vpn_profiles ORDER BY updatedAtMs DESC")
    fun observeProfiles(): Flow<List<VpnProfileEntity>>

    @Query("SELECT COUNT(*) FROM vpn_profiles")
    suspend fun profileCount(): Int

    @Query("SELECT * FROM vpn_profiles WHERE id = :id LIMIT 1")
    suspend fun getProfileById(id: String): VpnProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: VpnProfileEntity)

    @Query("DELETE FROM vpn_profiles WHERE id = :id")
    suspend fun deleteProfile(id: String)

    @Query("SELECT * FROM vpn_servers ORDER BY isAvailable DESC, latencyMs ASC, countryName ASC")
    fun observeServers(): Flow<List<VpnServerEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertServers(servers: List<VpnServerEntity>)

    @Query("DELETE FROM vpn_servers WHERE provider = :provider")
    suspend fun deleteServersByProvider(provider: String)

    @Query("DELETE FROM vpn_servers")
    suspend fun clearServers()

    @Query("SELECT * FROM vpn_history_events ORDER BY timestampMs DESC LIMIT 150")
    fun observeHistory(): Flow<List<VpnHistoryEventEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistoryEvent(event: VpnHistoryEventEntity)

    @Query("DELETE FROM vpn_history_events")
    suspend fun clearHistory()
}
