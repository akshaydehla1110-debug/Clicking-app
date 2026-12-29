package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "tabpulse_qa_prefs")

data class StoredSettings(
    val targetUrl: String = "https://example.com",
    val dwellSeconds: Int = 60,
    val maxCycles: Int = 0,
    val safeTestMode: Boolean = true,
    val blockThirdPartyAds: Boolean = true,
    val autoSelectWorkingProxy: Boolean = true,
    val autoRotateProxyPerTab: Boolean = true,
    val proxySelectionStrategy: String = "BEST_QUALITY",
    val autoProxyProtocolFilter: String = "",
    val autoProxyCountryFilter: String = "",
    val autoFailoverOnError: Boolean = true,
    val darkTheme: Boolean = true,
    val proxyEndpointsRaw: String = "",
    val backendUrl: String = "http://10.0.2.2:8000",
    val agentAllowStagingTap: Boolean = false,
    val multiTabQueueIdsRaw: String = "",
    val multiTabQueueLoop: Boolean = true
)

class SettingsStore(private val context: Context) {

    private object Keys {
        val TARGET_URL = stringPreferencesKey("target_url")
        val DWELL_SECONDS = intPreferencesKey("dwell_seconds")
        val MAX_CYCLES = intPreferencesKey("max_cycles")
        val SAFE_TEST_MODE = booleanPreferencesKey("safe_test_mode")
        val BLOCK_ADS = booleanPreferencesKey("block_third_party_ads")
        val AUTO_SELECT_PROXY = booleanPreferencesKey("auto_select_working_proxy")
        val AUTO_ROTATE_PER_TAB = booleanPreferencesKey("auto_rotate_proxy_per_tab")
        val PROXY_SELECTION_STRATEGY = stringPreferencesKey("proxy_selection_strategy")
        val AUTO_PROXY_PROTOCOL = stringPreferencesKey("auto_proxy_protocol")
        val AUTO_PROXY_COUNTRY = stringPreferencesKey("auto_proxy_country")
        val AUTO_FAILOVER = booleanPreferencesKey("auto_proxy_failover")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val PROXY_ENDPOINTS_RAW = stringPreferencesKey("proxy_endpoints_raw")
        val BACKEND_URL = stringPreferencesKey("backend_url")
        val AGENT_STAGING_TAP = booleanPreferencesKey("agent_staging_tap")
        val MULTI_TAB_QUEUE_IDS = stringPreferencesKey("multi_tab_queue_ids")
        val MULTI_TAB_QUEUE_LOOP = booleanPreferencesKey("multi_tab_queue_loop")
    }

    val settingsFlow: Flow<StoredSettings> = context.dataStore.data.map { prefs ->
        StoredSettings(
            targetUrl = prefs[Keys.TARGET_URL] ?: "https://example.com",
            dwellSeconds = (prefs[Keys.DWELL_SECONDS] ?: 60).coerceIn(5, 300),
            maxCycles = (prefs[Keys.MAX_CYCLES] ?: 0).coerceIn(0, 999),
            safeTestMode = prefs[Keys.SAFE_TEST_MODE] ?: true,
            blockThirdPartyAds = prefs[Keys.BLOCK_ADS] ?: true,
            autoSelectWorkingProxy = prefs[Keys.AUTO_SELECT_PROXY] ?: true,
            autoRotateProxyPerTab = prefs[Keys.AUTO_ROTATE_PER_TAB] ?: true,
            proxySelectionStrategy = prefs[Keys.PROXY_SELECTION_STRATEGY] ?: "BEST_QUALITY",
            autoProxyProtocolFilter = prefs[Keys.AUTO_PROXY_PROTOCOL] ?: "",
            autoProxyCountryFilter = prefs[Keys.AUTO_PROXY_COUNTRY] ?: "",
            autoFailoverOnError = prefs[Keys.AUTO_FAILOVER] ?: true,
            darkTheme = prefs[Keys.DARK_THEME] ?: true,
            proxyEndpointsRaw = prefs[Keys.PROXY_ENDPOINTS_RAW] ?: "",
            backendUrl = prefs[Keys.BACKEND_URL] ?: "http://10.0.2.2:8000",
            agentAllowStagingTap = prefs[Keys.AGENT_STAGING_TAP] ?: false,
            multiTabQueueIdsRaw = prefs[Keys.MULTI_TAB_QUEUE_IDS] ?: "",
            multiTabQueueLoop = prefs[Keys.MULTI_TAB_QUEUE_LOOP] ?: true
        )
    }

    suspend fun saveTargetUrl(url: String) {
        context.dataStore.edit { it[Keys.TARGET_URL] = url }
    }

    suspend fun saveDwellSeconds(seconds: Int) {
        context.dataStore.edit { it[Keys.DWELL_SECONDS] = seconds.coerceIn(5, 300) }
    }

    suspend fun saveMaxCycles(maxCycles: Int) {
        context.dataStore.edit { it[Keys.MAX_CYCLES] = maxCycles.coerceIn(0, 999) }
    }

    suspend fun saveSafeTestMode(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SAFE_TEST_MODE] = enabled }
    }

    suspend fun saveBlockAds(enabled: Boolean) {
        context.dataStore.edit { it[Keys.BLOCK_ADS] = enabled }
    }

    suspend fun saveAutoSelectProxy(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_SELECT_PROXY] = enabled }
    }

    suspend fun saveProxySelectionStrategy(strategy: String) {
        context.dataStore.edit { it[Keys.PROXY_SELECTION_STRATEGY] = strategy }
    }

    suspend fun saveAutoProxyProtocol(protocol: String) {
        context.dataStore.edit { it[Keys.AUTO_PROXY_PROTOCOL] = protocol }
    }

    suspend fun saveAutoProxyCountry(country: String) {
        context.dataStore.edit { it[Keys.AUTO_PROXY_COUNTRY] = country }
    }

    suspend fun saveAutoFailover(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_FAILOVER] = enabled }
    }

    suspend fun saveDarkTheme(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun saveProxyList(serialized: String) {
        context.dataStore.edit { it[Keys.PROXY_ENDPOINTS_RAW] = serialized }
    }

    suspend fun saveBackendUrl(url: String) {
        context.dataStore.edit { it[Keys.BACKEND_URL] = url }
    }

    suspend fun saveAgentStagingTap(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AGENT_STAGING_TAP] = enabled }
    }

    suspend fun saveAutoRotatePerTab(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_ROTATE_PER_TAB] = enabled }
    }

    suspend fun saveMultiTabQueue(idsSerialized: String, loopContinuously: Boolean) {
        context.dataStore.edit {
            it[Keys.MULTI_TAB_QUEUE_IDS] = idsSerialized
            it[Keys.MULTI_TAB_QUEUE_LOOP] = loopContinuously
        }
    }
}
