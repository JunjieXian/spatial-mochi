package com.sprixel.spatialpet.settings

import android.content.Context
import android.content.SharedPreferences
import com.sprixel.spatialpet.pet.config.PetCatalogEntry
import com.sprixel.spatialpet.pet.config.PetProfileCatalog
import com.sprixel.spatialpet.pet.network.RelayAddressParser
import com.sprixel.spatialpet.pet.network.RelayConfig
import com.sprixel.spatialpet.pet.network.normalizeToolId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class AppSettings(
    val selectedPetConfigPath: String,
    val selectedHarnessTool: String,
    val petHarnessTools: Map<String, String> = emptyMap(),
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
        val nextTool = resolveEffectiveHarnessTool(resolved)
        _settings.value =
            _settings.value.copy(
                selectedPetConfigPath = resolved,
                selectedHarnessTool = nextTool,
                petHarnessTools = buildPetHarnessToolsMap(resolved, nextTool),
            )
    }

    fun selectHarnessTool(toolId: String) {
        selectHarnessToolForPet(_settings.value.selectedPetConfigPath, toolId)
    }

    fun selectHarnessToolForPet(
        configPath: String,
        toolId: String,
    ) {
        val normalizedTool = normalizeToolId(toolId)
        if (normalizedTool.isEmpty()) return
        val normalizedPath = PetProfileCatalog.normalizeConfigPath(configPath)
        if (normalizedPath.isEmpty()) return
        val resolvedPath =
            if (availablePets.isEmpty()) {
                normalizedPath
            } else {
                availablePets
                    .firstOrNull { it.configPath.equals(normalizedPath, ignoreCase = true) }
                    ?.configPath
                    ?: return
            }
        val current = _settings.value
        val isActivePet = current.selectedPetConfigPath.equals(resolvedPath, ignoreCase = true)
        if (current.petHarnessTools[resolvedPath] == normalizedTool &&
            (!isActivePet || current.selectedHarnessTool == normalizedTool)
        ) {
            return
        }
        store.putString(harnessToolKeyForPet(resolvedPath), normalizedTool)
        val updatedMap = current.petHarnessTools.toMutableMap().apply { put(resolvedPath, normalizedTool) }
        _settings.value =
            current.copy(
                selectedHarnessTool = if (isActivePet) normalizedTool else current.selectedHarnessTool,
                petHarnessTools = updatedMap,
            )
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

        val resolvedHarnessTool = resolveEffectiveHarnessTool(resolvedPet)
        val petTools = buildPetHarnessToolsMap(resolvedPet, resolvedHarnessTool)

        return AppSettings(
            selectedPetConfigPath = resolvedPet,
            selectedHarnessTool = resolvedHarnessTool,
            petHarnessTools = petTools,
            relayServerUrl = resolvedUrl,
            relayEnabled = resolvedEnabled,
            language = resolvedLanguage,
        )
    }

    private fun resolveEffectiveHarnessTool(configPath: String): String {
        val normalizedPath = PetProfileCatalog.normalizeConfigPath(configPath)
        if (normalizedPath.isNotEmpty()) {
            val savedTool = store.getString(harnessToolKeyForPet(normalizedPath), null)
            val normalizedSaved = normalizeToolId(savedTool.orEmpty())
            if (normalizedSaved.isNotEmpty()) return normalizedSaved
        }
        val profileDefault =
            availablePets
                .firstOrNull { it.configPath.equals(normalizedPath, ignoreCase = true) }
                ?.profile
                ?.defaultHarnessTool
        return normalizeToolId(profileDefault.orEmpty())
    }

    private fun buildPetHarnessToolsMap(
        activePetConfigPath: String,
        activeTool: String,
    ): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for (entry in availablePets) {
            val path = PetProfileCatalog.normalizeConfigPath(entry.configPath)
            if (path.isNotEmpty()) {
                result[path] = resolveEffectiveHarnessTool(path)
            }
        }
        val normalizedActive = PetProfileCatalog.normalizeConfigPath(activePetConfigPath)
        if (normalizedActive.isNotEmpty()) {
            result[normalizedActive] = activeTool
        }
        return result
    }

    companion object {
        const val KEY_SELECTED_PET_CONFIG_PATH: String = "selected_pet_config_path"
        const val KEY_PET_HARNESS_TOOL_PREFIX: String = "selected_harness_tool::"
        const val KEY_RELAY_SERVER_URL: String = "relay_server_url"
        const val KEY_RELAY_ENABLED: String = "relay_enabled"
        const val KEY_APP_LANGUAGE: String = "app_language"

        fun harnessToolKeyForPet(configPath: String): String =
            KEY_PET_HARNESS_TOOL_PREFIX +
                PetProfileCatalog.normalizeConfigPath(configPath).lowercase(Locale.ROOT)
    }
}
