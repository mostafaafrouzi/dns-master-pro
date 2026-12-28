package com.afrouzi.dnsmaster.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.afrouzi.dnsmaster.data.DefaultDnsServers
import com.afrouzi.dnsmaster.data.servicetest.CheckService
import com.afrouzi.dnsmaster.data.servicetest.HostRecording
import com.afrouzi.dnsmaster.model.DnsItem
import com.afrouzi.dnsmaster.model.VpnConnectionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "dns_master_prefs")

class DnsRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    companion object {
        private val KEY_SELECTED_DNS_ID = stringPreferencesKey("selected_dns_id")
        private val KEY_CUSTOM_SERVERS = stringPreferencesKey("custom_dns_servers_json")
        private val KEY_FAVORITES = stringSetPreferencesKey("favorite_dns_ids")
        private val KEY_LANGUAGE = stringPreferencesKey("app_language") // "fa" or "en"
        private val KEY_THEME = stringPreferencesKey("app_theme") // "system", "dark", "light"
        private val KEY_AUTO_CONNECT_BOOT = booleanPreferencesKey("auto_connect_boot")
        private val KEY_DOH_ENABLED = booleanPreferencesKey("doh_enabled")
        private val KEY_DOH_PLAIN_FALLBACK = booleanPreferencesKey("doh_plain_fallback")
        private val KEY_RECORDED_SERVICES = stringPreferencesKey("recorded_services_json")
        private val KEY_LOCAL_CACHE_ENABLED = booleanPreferencesKey("local_cache_enabled")
        private val KEY_AUTO_DISCONNECT_MINUTES = intPreferencesKey("auto_disconnect_minutes")
        private val KEY_SPLIT_TUNNEL_MODE = stringPreferencesKey("split_tunnel_mode")
        private val KEY_SPLIT_TUNNEL_PACKAGES = stringSetPreferencesKey("split_tunnel_packages")
        private val KEY_PROMPTED_BATTERY = booleanPreferencesKey("prompted_battery_exemption")

        private val DEFAULT_FAVORITES =
            setOf("cloudflare", "google", "shecan", "403online", "adguard_default", "radar_game")

        fun getDefaultSystemLanguage(): String {
            val lang = java.util.Locale.getDefault().language.lowercase()
            return if (lang.startsWith("fa") || lang.startsWith("prs") || lang.startsWith("pes")) "fa" else "en"
        }

        @Volatile
        private var INSTANCE: DnsRepository? = null

        fun getInstance(context: Context): DnsRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DnsRepository(context.applicationContext).also { INSTANCE = it }
            }
        }

        // Global live runtime state for VPN
        val connectionState = MutableStateFlow(VpnConnectionState.DISCONNECTED)
        val connectedDns = MutableStateFlow<DnsItem?>(null)
        val connectedStartTime = MutableStateFlow(0L)
        val activePingMs = MutableStateFlow<Long?>(null)
        val currentLanguage = MutableStateFlow(getDefaultSystemLanguage())
        val autoDisconnectRemainingSeconds = MutableStateFlow<Long?>(null)
        val cacheHitsCount = MutableStateFlow(0L)
        val isDohActive = MutableStateFlow(false)
        /** DoH is switched on, but the connected server does not offer it. */
        val isDohUnavailable = MutableStateFlow(false)
        /** The connected server offers DoH, but it cannot be reached, for example because the network blocks it. */
        val isDohFailing = MutableStateFlow(false)
        /** Non-null while the DNS queries of a single app are being recorded. */
        val hostRecording = MutableStateFlow<HostRecording?>(null)
    }

    val dohEnabledFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_DOH_ENABLED] ?: false
    }

    /** Whether queries may be sent unencrypted when DoH fails. */
    val dohPlainFallbackFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_DOH_PLAIN_FALLBACK] ?: false
    }

    val recordedServicesFlow: Flow<List<CheckService>> = context.dataStore.data.map { prefs ->
        decodeServices(prefs[KEY_RECORDED_SERVICES])
    }

    private fun decodeServices(raw: String?): List<CheckService> = try {
        raw?.let { json.decodeFromString<List<CheckService>>(it) } ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    suspend fun saveRecordedService(service: CheckService) {
        context.dataStore.edit { prefs ->
            val others = decodeServices(prefs[KEY_RECORDED_SERVICES]).filter { it.id != service.id }
            prefs[KEY_RECORDED_SERVICES] = json.encodeToString(listOf(service) + others)
        }
    }

    suspend fun deleteRecordedService(id: String) {
        context.dataStore.edit { prefs ->
            prefs[KEY_RECORDED_SERVICES] =
                json.encodeToString(decodeServices(prefs[KEY_RECORDED_SERVICES]).filter { it.id != id })
        }
    }

    suspend fun setDohPlainFallback(allowed: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_DOH_PLAIN_FALLBACK] = allowed
        }
    }

    val localCacheEnabledFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_LOCAL_CACHE_ENABLED] ?: true
    }

    val autoDisconnectMinutesFlow: Flow<Int> = context.dataStore.data.map { prefs ->
        prefs[KEY_AUTO_DISCONNECT_MINUTES] ?: 0
    }

    val splitTunnelModeFlow: Flow<com.afrouzi.dnsmaster.model.SplitTunnelMode> = context.dataStore.data.map { prefs ->
        val raw = prefs[KEY_SPLIT_TUNNEL_MODE] ?: "ALL_APPS"
        try {
            com.afrouzi.dnsmaster.model.SplitTunnelMode.valueOf(raw)
        } catch (e: Exception) {
            com.afrouzi.dnsmaster.model.SplitTunnelMode.ALL_APPS
        }
    }

    val splitTunnelPackagesFlow: Flow<Set<String>> = context.dataStore.data.map { prefs ->
        prefs[KEY_SPLIT_TUNNEL_PACKAGES] ?: emptySet()
    }

    val promptedBatteryFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_PROMPTED_BATTERY] ?: false
    }

    val selectedDnsIdFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_SELECTED_DNS_ID]?.let { DefaultDnsServers.currentId(it) } ?: DefaultDnsServers.list.first().id
    }

    val customDnsListFlow: Flow<List<DnsItem>> = context.dataStore.data.map { prefs ->
        val rawJson = prefs[KEY_CUSTOM_SERVERS] ?: "[]"
        try {
            json.decodeFromString<List<DnsItem>>(rawJson)
        } catch (e: Exception) {
            emptyList()
        }
    }

    val favoritesFlow: Flow<Set<String>> = context.dataStore.data.map { prefs ->
        (prefs[KEY_FAVORITES] ?: DEFAULT_FAVORITES)
            .map { DefaultDnsServers.currentId(it) }.toSet()
    }

    val languageFlow: Flow<String> = context.dataStore.data.map { prefs ->
        val lang = prefs[KEY_LANGUAGE] ?: getDefaultSystemLanguage()
        currentLanguage.value = lang
        lang
    }

    val themeFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_THEME] ?: "dark"
    }

    val autoConnectBootFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_AUTO_CONNECT_BOOT] ?: false
    }

    suspend fun setSelectedDnsId(id: String) {
        context.dataStore.edit { prefs ->
            prefs[KEY_SELECTED_DNS_ID] = id
        }
    }

    suspend fun addCustomDns(item: DnsItem) {
        context.dataStore.edit { prefs ->
            val currentJson = prefs[KEY_CUSTOM_SERVERS] ?: "[]"
            val currentList = try {
                json.decodeFromString<List<DnsItem>>(currentJson).toMutableList()
            } catch (e: Exception) {
                mutableListOf()
            }
            currentList.removeAll { it.id == item.id }
            currentList.add(0, item)
            prefs[KEY_CUSTOM_SERVERS] = json.encodeToString(currentList)
        }
    }

    suspend fun deleteCustomDns(id: String) {
        context.dataStore.edit { prefs ->
            val currentJson = prefs[KEY_CUSTOM_SERVERS] ?: "[]"
            val currentList = try {
                json.decodeFromString<List<DnsItem>>(currentJson).toMutableList()
            } catch (e: Exception) {
                mutableListOf()
            }
            currentList.removeAll { it.id == id }
            prefs[KEY_CUSTOM_SERVERS] = json.encodeToString(currentList)
        }
    }

    suspend fun toggleFavorite(id: String) {
        context.dataStore.edit { prefs ->
            val current = (prefs[KEY_FAVORITES] ?: DEFAULT_FAVORITES).toMutableSet()
            if (current.contains(id)) {
                current.remove(id)
            } else {
                current.add(id)
            }
            prefs[KEY_FAVORITES] = current
        }
    }

    suspend fun setLanguage(lang: String) {
        currentLanguage.value = lang
        context.dataStore.edit { prefs ->
            prefs[KEY_LANGUAGE] = lang
        }
    }

    suspend fun setTheme(theme: String) {
        context.dataStore.edit { prefs ->
            prefs[KEY_THEME] = theme
        }
    }

    suspend fun setAutoConnectBoot(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_AUTO_CONNECT_BOOT] = enabled
        }
    }

    suspend fun setDohEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_DOH_ENABLED] = enabled
        }
    }

    suspend fun setLocalCacheEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_LOCAL_CACHE_ENABLED] = enabled
        }
    }

    suspend fun setAutoDisconnectMinutes(minutes: Int) {
        context.dataStore.edit { prefs ->
            prefs[KEY_AUTO_DISCONNECT_MINUTES] = minutes
        }
    }

    suspend fun setSplitTunnelMode(mode: com.afrouzi.dnsmaster.model.SplitTunnelMode) {
        context.dataStore.edit { prefs ->
            prefs[KEY_SPLIT_TUNNEL_MODE] = mode.name
        }
    }

    suspend fun setSplitTunnelPackages(packages: Set<String>) {
        context.dataStore.edit { prefs ->
            prefs[KEY_SPLIT_TUNNEL_PACKAGES] = packages
        }
    }

    suspend fun setPromptedBatteryExemption(prompted: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_PROMPTED_BATTERY] = prompted
        }
    }

    suspend fun getDnsById(id: String, customList: List<DnsItem>): DnsItem? {
        return customList.find { it.id == id } ?: DefaultDnsServers.list.find { it.id == DefaultDnsServers.currentId(id) }
    }
}
