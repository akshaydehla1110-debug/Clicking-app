package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface QaLedgerDao {

    @Query("SELECT * FROM qa_ledger_events WHERE ledger = 'TEST' ORDER BY timestampMs DESC LIMIT 200")
    fun observeTestLedger(): Flow<List<QaLedgerEventEntity>>

    @Query("SELECT * FROM qa_ledger_events WHERE ledger = 'PRODUCTION' ORDER BY timestampMs DESC LIMIT 200")
    fun observeProductionLedger(): Flow<List<QaLedgerEventEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: QaLedgerEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(events: List<QaLedgerEventEntity>)

    @Query("DELETE FROM qa_ledger_events WHERE ledger = 'TEST'")
    suspend fun clearTestLedger()
}
