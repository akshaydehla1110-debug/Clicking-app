package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "qa_ledger_events")
data class QaLedgerEventEntity(
    @PrimaryKey val id: String,
    val ledger: String, // "TEST" or "PRODUCTION" — strictly isolated
    val eventType: String, // "TEST_IMPRESSION", "TEST_CLICK", "BOT_EVAL"
    val creativeId: String,
    val deviceProfile: String,
    val stagingOrigin: String,
    val expected: Boolean,
    val received: Boolean,
    val billable: Boolean, // Always false for TEST ledger events
    val groundTruth: String? = null, // "BOT" or "HUMAN" for synthetic eval
    val predictedLabel: String? = null, // "BOT" or "HUMAN"
    val notes: String = "",
    val timestampMs: Long
)
