package com.example.data.local

import kotlinx.coroutines.flow.Flow
import java.util.UUID

class QaLedgerRepository(private val dao: QaLedgerDao) {

    val testEvents: Flow<List<QaLedgerEventEntity>> = dao.observeTestLedger()
    val productionEvents: Flow<List<QaLedgerEventEntity>> = dao.observeProductionLedger()

    suspend fun recordTestEvent(
        eventType: String,
        creativeId: String,
        deviceProfile: String,
        stagingOrigin: String,
        expected: Boolean = true,
        received: Boolean = true,
        groundTruth: String? = null,
        predictedLabel: String? = null,
        notes: String = ""
    ) {
        // Hard invariant: TEST ledger events are NEVER billable and NEVER written to PRODUCTION.
        val entity = QaLedgerEventEntity(
            id = UUID.randomUUID().toString(),
            ledger = "TEST",
            eventType = eventType,
            creativeId = creativeId,
            deviceProfile = deviceProfile,
            stagingOrigin = stagingOrigin,
            expected = expected,
            received = received,
            billable = false,
            groundTruth = groundTruth,
            predictedLabel = predictedLabel,
            notes = notes,
            timestampMs = System.currentTimeMillis()
        )
        dao.insertEvent(entity)
    }

    suspend fun recordTestEventsBatch(events: List<QaLedgerEventEntity>) {
        // Enforce non-billable TEST ledger invariant on every row before persisting.
        val sanitized = events.map { it.copy(ledger = "TEST", billable = false) }
        dao.insertAll(sanitized)
    }

    suspend fun clearTestLedger() {
        dao.clearTestLedger()
    }
}
