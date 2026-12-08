package com.sprixel.spatialpet.settings

import android.content.Context
import android.content.SharedPreferences
import com.sprixel.spatialpet.pet.config.PetCatalogEntry
import com.sprixel.spatialpet.pet.config.PetProfileCatalog
import com.sprixel.spatialpet.pet.network.RelayAddressParser
import com.sprixel.spatialpet.pet.network.RelayConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class AppSettings(
    val selectedPetConfigPath: String,
    val relayServerUrl: String,
    val relayEnabled: Boolean,
    val language: AppLanguage,
)

interface SettingsKeyValueStore {
    fun getString(key: String, defaultValue: String?): String?

    fun putString(key: String, value: String)

    fun getBoolean(key: String, defaultValue: Boolean): Boolean

    fun putBoolean(key: String, value: Boolean)
}

class SharedPreferencesKeyValueStore(
    private val prefs: SharedPreferences,
) : SettingsKeyValueStore {
    override fun getString(key: String, defaultValue: String?): String? =
        prefs.getString(key, defaultValue)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        prefs.getBoolean(key, defaultValue)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    companion object {
        const val DEFAULT_PREFS_NAME: String = "spatialpet_settings"

        fun create(context: Context): SharedPreferencesKeyValueStore =
            SharedPreferencesKeyValueStore(
                context.getSharedPreferences(DEFAULT_PREFS_NAME, Context.MODE_PRIVATE),
            )
    }
}

/**
 * Persists and validates SpatialPet's user settings (active pet profile, relay endpoint, and UI
 * language) across app launches.
 */
class AppSettingsRepository(
    private val store: SettingsKeyValueStore,
    private val defaultRelayConfig: RelayConfig,
    private val defaultPetConfigPath: String = PetProfileCatalog.DEFAULT_PET_CONFIG_PATH,
    private val availablePets: List<PetCatalogEntry> = emptyList(),
    systemLocaleProvider: () -> Locale = Locale::getDefault,
) {
    private val _settings =
        MutableStateFlow(
            loadInitialSettings(systemLocaleProvider),
        )
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun selectPet(configPath: String) {
        val normalized = PetProfileCatalog.normalizeConfigPath(configPath)
        if (normalized.isEmpty()) return
        val resolved =
            if (availablePets.isEmpty()) {
                normalized
            } else {
                availablePets
                    .firstOrNull { it.configPath.equals(normalized, ignoreCase = true) }
                    ?.configPath
                    ?: return
            }
        if (_settings.value.selectedPetConfigPath == resolved) return
        store.putString(KEY_SELECTED_PET_CONFIG_PATH, resolved)
        _settings.value = _settings.value.copy(selectedPetConfigPath = resolved)
    }

    fun updateRelayConnection(
        serverUrl: String,
        enabled: Boolean = true,
    ) {
        val trimmedUrl = serverUrl.trim()
        if (!RelayAddressParser.isValidWsUrl(trimmedUrl)) return
        store.putString(KEY_RELAY_SERVER_URL, trimmedUrl)
        store.putBoolean(KEY_RELAY_ENABLED, enabled)
        _settings.value =
            _settings.value.copy(
                relayServerUrl = trimmedUrl,
                relayEnabled = enabled,
            )
    }

    fun setRelayEnabled(enabled: Boolean) {
        if (_settings.value.relayEnabled == enabled) return
        store.putBoolean(KEY_RELAY_ENABLED, enabled)
        _settings.value = _settings.value.copy(relayEnabled = enabled)
    }

    fun setLanguage(language: AppLanguage) {
        if (_settings.value.language == language) return
        store.putString(KEY_APP_LANGUAGE, language.tag)
        _settings.value = _settings.value.copy(language = language)
    }

    private fun loadInitialSettings(systemLocaleProvider: () -> Locale): AppSettings {
        val savedPet = store.getString(KEY_SELECTED_PET_CONFIG_PATH, null)
        val resolvedPet =
            PetProfileCatalog.resolveSelectedConfigPath(
                savedConfigPath = savedPet,
                catalog = availablePets,
                fallbackConfigPath = defaultPetConfigPath,
            )

        val savedUrl = store.getString(KEY_RELAY_SERVER_URL, null)?.trim()
        val resolvedUrl =
            if (savedUrl != null && RelayAddressParser.isValidWsUrl(savedUrl)) {
                savedUrl
            } else {
                defaultRelayConfig.serverUrl
            }

        val resolvedEnabled = store.getBoolean(KEY_RELAY_ENABLED, defaultRelayConfig.enabled)

        val savedLang = store.getString(KEY_APP_LANGUAGE, null)
        val resolvedLanguage =
            AppLanguage.fromTagOrNull(savedLang)
                ?: AppLanguage.resolveDefault(systemLocaleProvider())

        return AppSettings(
            selectedPetConfigPath = resolvedPet,
            relayServerUrl = resolvedUrl,
            relayEnabled = resolvedEnabled,
            language = resolvedLanguage,
        )
    }

    companion object {
        const val KEY_SELECTED_PET_CONFIG_PATH: String = "selected_pet_config_path"
        const val KEY_RELAY_SERVER_URL: String = "relay_server_url"
        const val KEY_RELAY_ENABLED: String = "relay_enabled"
        const val KEY_APP_LANGUAGE: String = "app_language"
    }
}
