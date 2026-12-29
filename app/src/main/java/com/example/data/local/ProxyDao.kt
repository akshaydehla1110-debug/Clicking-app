package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProxyDao {

    @Query("SELECT * FROM proxies ORDER BY CASE WHEN status = 'WORKING' THEN 0 WHEN status = 'UNTESTED' THEN 1 WHEN status = 'CHECKING' THEN 2 ELSE 3 END, COALESCE(latencyMs, 999999) ASC, createdAtMs DESC")
    fun observeAll(): Flow<List<ProxyEntity>>

    @Query("SELECT * FROM proxies WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProxyEntity?

    @Query("SELECT * FROM proxy_health_logs ORDER BY checkedAtMs DESC LIMIT 150")
    fun observeHealthLogs(): Flow<List<ProxyHealthLogEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: ProxyEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<ProxyEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHealthLog(log: ProxyHealthLogEntity)

    @Update
    suspend fun update(entity: ProxyEntity)

    @Query(
        """
        UPDATE proxies
        SET status = :status,
            latencyMs = :latencyMs,
            avgLatencyMs = :avgLatencyMs,
            successCount = :successCount,
            failureCount = :failureCount,
            lastCheckedAt = :lastCheckedAt,
            errorDetail = :errorDetail
        WHERE id = :id
        """
    )
    suspend fun updateCheckStats(
        id: String,
        status: String,
        latencyMs: Long?,
        avgLatencyMs: Long?,
        successCount: Int,
        failureCount: Int,
        lastCheckedAt: String?,
        errorDetail: String?
    )

    @Query("UPDATE proxies SET status = :status, errorDetail = NULL")
    suspend fun markAllStatus(status: String)

    @Query("UPDATE proxies SET lastUsedAtMs = :usedAtMs WHERE id = :id")
    suspend fun markUsed(id: String, usedAtMs: Long)

    @Query("DELETE FROM proxy_health_logs WHERE proxyId = :proxyId")
    suspend fun deleteLogsForProxy(proxyId: String)

    @Query("DELETE FROM proxy_health_logs")
    suspend fun clearHealthLogs()

    @Query("DELETE FROM proxies WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM proxies")
    suspend fun deleteAll()
}
