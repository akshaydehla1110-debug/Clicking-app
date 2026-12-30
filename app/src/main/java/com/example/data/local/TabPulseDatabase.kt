package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProxyEntity::class,
        QaLedgerEventEntity::class,
        ProxyHealthLogEntity::class,
        AutomationProfileEntity::class,
        AutomationRunEntity::class,
        CloudDeviceEntity::class,
        DeviceAssignmentEntity::class,
        VpnProfileEntity::class,
        VpnServerEntity::class,
        VpnHistoryEventEntity::class
    ],
    version = 6,
    exportSchema = false
)
abstract class TabPulseDatabase : RoomDatabase() {
    abstract fun proxyDao(): ProxyDao
    abstract fun qaLedgerDao(): QaLedgerDao
    abstract fun automationDao(): AutomationDao
    abstract fun vpnDao(): VpnDao

    companion object {
        @Volatile
        private var INSTANCE: TabPulseDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS qa_ledger_events (
                        id TEXT NOT NULL PRIMARY KEY,
                        ledger TEXT NOT NULL,
                        eventType TEXT NOT NULL,
                        creativeId TEXT NOT NULL,
                        deviceProfile TEXT NOT NULL,
                        stagingOrigin TEXT NOT NULL,
                        expected INTEGER NOT NULL,
                        received INTEGER NOT NULL,
                        billable INTEGER NOT NULL,
                        groundTruth TEXT,
                        predictedLabel TEXT,
                        notes TEXT NOT NULL,
                        timestampMs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE proxies ADD COLUMN country TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE proxies ADD COLUMN anonymity TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxies ADD COLUMN avgLatencyMs INTEGER")
                db.execSQL("ALTER TABLE proxies ADD COLUMN successCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE proxies ADD COLUMN failureCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS proxy_health_logs (
                        id TEXT NOT NULL PRIMARY KEY,
                        proxyId TEXT NOT NULL,
                        endpoint TEXT NOT NULL,
                        status TEXT NOT NULL,
                        latencyMs INTEGER,
                        errorDetail TEXT,
                        checkedAtLabel TEXT NOT NULL,
                        checkedAtMs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS automation_profiles (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        category TEXT NOT NULL,
                        targetUrl TEXT NOT NULL,
                        repeatMode TEXT NOT NULL,
                        repeatCount INTEGER NOT NULL,
                        cooldownSeconds INTEGER NOT NULL,
                        maxSessionDurationSeconds INTEGER NOT NULL,
                        retryAttempts INTEGER NOT NULL,
                        captureScreenshot INTEGER NOT NULL,
                        stepsJson TEXT NOT NULL,
                        updatedAtMs INTEGER NOT NULL,
                        isBuiltIn INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS automation_runs (
                        id TEXT NOT NULL PRIMARY KEY,
                        profileId TEXT NOT NULL,
                        profileName TEXT NOT NULL,
                        sessionNumber INTEGER NOT NULL,
                        targetUrl TEXT NOT NULL,
                        status TEXT NOT NULL,
                        stepsExecuted INTEGER NOT NULL,
                        totalSteps INTEGER NOT NULL,
                        durationSeconds REAL NOT NULL,
                        errorMessage TEXT,
                        screenshotPath TEXT,
                        startedAtMs INTEGER NOT NULL,
                        finishedAtMs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE automation_profiles ADD COLUMN assignedDeviceName TEXT")
                db.execSQL("ALTER TABLE automation_profiles ADD COLUMN assignedManufacturer TEXT")
                db.execSQL("ALTER TABLE automation_profiles ADD COLUMN assignedDeviceOs TEXT")
                db.execSQL("ALTER TABLE automation_profiles ADD COLUMN assignedProvider TEXT NOT NULL DEFAULT 'LambdaTest Real Cloud'")
                db.execSQL("ALTER TABLE automation_profiles ADD COLUMN deviceAssignmentStatus TEXT NOT NULL DEFAULT 'UNASSIGNED'")

                db.execSQL("ALTER TABLE automation_runs ADD COLUMN deviceModel TEXT")
                db.execSQL("ALTER TABLE automation_runs ADD COLUMN manufacturer TEXT")
                db.execSQL("ALTER TABLE automation_runs ADD COLUMN provider TEXT")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS cloud_devices (
                        deviceName TEXT NOT NULL PRIMARY KEY,
                        manufacturer TEXT NOT NULL,
                        platformVersion TEXT NOT NULL,
                        provider TEXT NOT NULL,
                        isAvailable INTEGER NOT NULL,
                        apiStatus TEXT NOT NULL,
                        isBusy INTEGER NOT NULL,
                        inCycleUsed INTEGER NOT NULL,
                        usageCount INTEGER NOT NULL,
                        cycleRound INTEGER NOT NULL,
                        lastAssignedAt TEXT,
                        lastSyncedAt TEXT NOT NULL,
                        assignedAutomationId TEXT,
                        assignedAutomationName TEXT
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS device_assignments (
                        id TEXT NOT NULL PRIMARY KEY,
                        automationId TEXT NOT NULL,
                        automationName TEXT NOT NULL,
                        deviceName TEXT NOT NULL,
                        manufacturer TEXT NOT NULL,
                        osVersion TEXT NOT NULL,
                        provider TEXT NOT NULL,
                        status TEXT NOT NULL,
                        sessionId TEXT,
                        cycleNumber INTEGER NOT NULL,
                        notes TEXT NOT NULL,
                        assignedAt TEXT NOT NULL,
                        endedAt TEXT
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS vpn_profiles (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        providerType TEXT NOT NULL,
                        providerName TEXT NOT NULL,
                        protocol TEXT NOT NULL,
                        preferredCountryCode TEXT,
                        preferredTier TEXT NOT NULL,
                        selectedServerId TEXT,
                        autoSelectBestServer INTEGER NOT NULL,
                        apiBaseUrl TEXT NOT NULL,
                        endpointHost TEXT NOT NULL,
                        endpointPort INTEGER NOT NULL,
                        tunnelAddressCidr TEXT NOT NULL,
                        dnsServers TEXT NOT NULL,
                        mtu INTEGER NOT NULL,
                        encryptedCredentialsBlob TEXT NOT NULL,
                        updatedAtMs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS vpn_servers (
                        id TEXT NOT NULL PRIMARY KEY,
                        hostname TEXT NOT NULL,
                        provider TEXT NOT NULL,
                        countryCode TEXT NOT NULL,
                        countryName TEXT NOT NULL,
                        city TEXT NOT NULL,
                        region TEXT NOT NULL,
                        ipv4 TEXT NOT NULL,
                        port INTEGER NOT NULL,
                        protocol TEXT NOT NULL,
                        tier TEXT NOT NULL,
                        isAvailable INTEGER NOT NULL,
                        latencyMs INTEGER,
                        reliabilityScore REAL NOT NULL,
                        publicKey TEXT NOT NULL,
                        lastCheckedAtMs INTEGER
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS vpn_history_events (
                        id TEXT NOT NULL PRIMARY KEY,
                        eventType TEXT NOT NULL,
                        status TEXT NOT NULL,
                        serverName TEXT NOT NULL,
                        countryCode TEXT NOT NULL,
                        publicIp TEXT NOT NULL,
                        details TEXT NOT NULL,
                        timestampMs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): TabPulseDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    TabPulseDatabase::class.java,
                    "tabpulse_qa.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
