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
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale
import kotlin.random.Random

data class AppSettings(
    val characters: List<CharacterSlot>,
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

/** Persists character instances, relay settings, and UI language across app launches. */
class AppSettingsRepository(
    private val store: SettingsKeyValueStore,
    private val defaultRelayConfig: RelayConfig,
    private val availablePets: List<PetCatalogEntry>,
    systemLocaleProvider: () -> Locale = Locale::getDefault,
    private val nextInstanceIdSeed: () -> Int = { Random.nextInt() },
) {
    private val _settings = MutableStateFlow(loadInitialSettings(systemLocaleProvider))
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    @Synchronized
    fun addCharacter(configPath: String, harnessTool: String? = null): CharacterSlot? {
        val characters = _settings.value.characters
        if (characters.size >= MAX_CHARACTERS) return null
        val entry = findPet(configPath) ?: return null
        if (!entry.modelAvailable) return null
        val character = createCharacter(entry, harnessTool, characters)
        updateCharacters(characters + character)
        return character
    }

    @Synchronized
    fun removeCharacter(instanceId: String) {
        updateCharacters(_settings.value.characters.filterNot { it.instanceId == instanceId })
    }

    @Synchronized
    fun setCharacterHarnessTool(instanceId: String, toolId: String) {
        val normalized = normalizeToolId(toolId)
        if (normalized.isEmpty()) return
        updateCharacter(instanceId) { it.copy(harnessTool = normalized) }
    }

    @Synchronized
    fun updateCharacterPose(instanceId: String, pose: CharacterPose) {
        if (!pose.isFinite()) return
        updateCharacter(instanceId) { it.copy(pose = pose) }
    }

    private fun updateCharacter(
        instanceId: String,
        transform: (CharacterSlot) -> CharacterSlot,
    ) {
        updateCharacters(
            _settings.value.characters.map { if (it.instanceId == instanceId) transform(it) else it },
        )
    }

    private fun updateCharacters(characters: List<CharacterSlot>) {
        val current = _settings.value
        if (characters == current.characters) return
        saveCharacters(characters)
        _settings.value = current.copy(characters = characters)
    }

    @Synchronized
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

    @Synchronized
    fun setRelayEnabled(enabled: Boolean) {
        if (_settings.value.relayEnabled == enabled) return
        store.putBoolean(KEY_RELAY_ENABLED, enabled)
        _settings.value = _settings.value.copy(relayEnabled = enabled)
    }

    @Synchronized
    fun setLanguage(language: AppLanguage) {
        if (_settings.value.language == language) return
        store.putString(KEY_APP_LANGUAGE, language.tag)
        _settings.value = _settings.value.copy(language = language)
    }

    private fun loadInitialSettings(systemLocaleProvider: () -> Locale): AppSettings {
        val savedCharacters =
            try {
                store.getString(KEY_CHARACTERS, null)
            } catch (_: ClassCastException) {
                // A stored value of the wrong preference type still counts as an existing key.
                ""
            }
        val characters = savedCharacters?.let(::decodeCharacters) ?: migrateCharacters()
        val savedUrl = store.getString(KEY_RELAY_SERVER_URL, null)?.trim()
        val resolvedUrl =
            if (savedUrl != null && RelayAddressParser.isValidWsUrl(savedUrl)) {
                savedUrl
            } else {
                defaultRelayConfig.serverUrl
            }
        val savedLang = store.getString(KEY_APP_LANGUAGE, null)
        return AppSettings(
            characters = characters,
            relayServerUrl = resolvedUrl,
            relayEnabled = store.getBoolean(KEY_RELAY_ENABLED, defaultRelayConfig.enabled),
            language = AppLanguage.fromTagOrNull(savedLang)
                ?: AppLanguage.resolveDefault(systemLocaleProvider()),
        )
    }

    private fun migrateCharacters(): List<CharacterSlot> {
        val selected = store.getString(KEY_SELECTED_PET_CONFIG_PATH, null)?.let(::findPet)
        val default = findPet(PetProfileCatalog.DEFAULT_PET_CONFIG_PATH)
        val entry = selected
            ?: default?.takeIf { legacyHarnessTool(it) != null }
            ?: availablePets.firstOrNull { legacyHarnessTool(it) != null }
            ?: default
        val characters = listOfNotNull(entry?.let { createCharacter(it, legacyHarnessTool(it), emptyList()) })
        saveCharacters(characters)
        return characters
    }

    private fun legacyHarnessTool(entry: PetCatalogEntry): String? =
        store.getString(harnessToolKeyForPet(entry.configPath), null)

    private fun findPet(configPath: String): PetCatalogEntry? {
        val normalized = PetProfileCatalog.normalizeConfigPath(configPath)
        return availablePets.firstOrNull { it.configPath.equals(normalized, ignoreCase = true) }
    }

    private fun createCharacter(
        entry: PetCatalogEntry,
        harnessTool: String?,
        characters: List<CharacterSlot>,
    ): CharacterSlot {
        var seed = nextInstanceIdSeed()
        var instanceId: String
        do {
            val suffix = Integer.toHexString(seed++).padStart(8, '0')
            instanceId = "${entry.profile.id}-$suffix"
        } while (characters.any { it.instanceId == instanceId })

        return CharacterSlot(
            instanceId = instanceId,
            configPath = entry.configPath,
            harnessTool = normalizeToolId(harnessTool.orEmpty()).ifEmpty {
                normalizeToolId(entry.profile.defaultHarnessTool)
            },
        )
    }

    private fun decodeCharacters(raw: String): List<CharacterSlot> {
        val array =
            try {
                JSONArray(raw)
            } catch (_: JSONException) {
                return emptyList()
            }
        val characters = mutableListOf<CharacterSlot>()
        val seenIds = mutableSetOf<String>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val character = decodeCharacter(item) ?: continue
            if (!seenIds.add(character.instanceId)) continue
            characters.add(character)
            if (characters.size == MAX_CHARACTERS) break
        }
        return characters.toList()
    }

    private fun decodeCharacter(item: JSONObject): CharacterSlot? {
        val configPath = item.opt("configPath") as? String ?: return null
        val instanceId = item.opt("instanceId") as? String ?: return null
        // Earlier builds listed chatgpt.json as a second DeepSeek profile.
        val legacyDeepseek = instanceId.startsWith("deepseek-") &&
            PetProfileCatalog.normalizeConfigPath(configPath).equals("pets/chatgpt.json", ignoreCase = true)
        val entry = findPet(if (legacyDeepseek) PetProfileCatalog.DEFAULT_PET_CONFIG_PATH else configPath) ?: return null
        val prefix = "${entry.profile.id}-"
        if (!instanceId.startsWith(prefix) || !ID_SUFFIX.matches(instanceId.removePrefix(prefix))) return null
        val harnessTool = item.opt("harnessTool") as? String ?: return null
        val pose =
            if (item.isNull("pose")) {
                null
            } else {
                val position = item.optJSONObject("pose") ?: return null
                CharacterPose(
                    x = (position.opt("x") as? Number)?.toFloat() ?: return null,
                    y = (position.opt("y") as? Number)?.toFloat() ?: return null,
                    z = (position.opt("z") as? Number)?.toFloat() ?: return null,
                    yawDegrees = (position.opt("yawDegrees") as? Number)?.toFloat() ?: return null,
                ).takeIf { it.isFinite() } ?: return null
            }
        return CharacterSlot(instanceId, entry.configPath, normalizeToolId(harnessTool), pose)
    }

    private fun saveCharacters(characters: List<CharacterSlot>) {
        val array = JSONArray()
        for (character in characters) {
            val pose = character.pose?.let {
                JSONObject()
                    .put("x", it.x.toDouble())
                    .put("y", it.y.toDouble())
                    .put("z", it.z.toDouble())
                    .put("yawDegrees", it.yawDegrees.toDouble())
            }
            array.put(
                JSONObject()
                    .put("instanceId", character.instanceId)
                    .put("configPath", character.configPath)
                    .put("harnessTool", character.harnessTool)
                    .put("pose", pose ?: JSONObject.NULL),
            )
        }
        store.putString(KEY_CHARACTERS, array.toString())
    }

    companion object {
        const val KEY_CHARACTERS: String = "characters_v2"
        const val KEY_SELECTED_PET_CONFIG_PATH: String = "selected_pet_config_path"
        const val KEY_PET_HARNESS_TOOL_PREFIX: String = "selected_harness_tool::"
        const val KEY_RELAY_SERVER_URL: String = "relay_server_url"
        const val KEY_RELAY_ENABLED: String = "relay_enabled"
        const val KEY_APP_LANGUAGE: String = "app_language"

        private val ID_SUFFIX = Regex("[0-9a-f]{8}")

        fun harnessToolKeyForPet(configPath: String): String =
            KEY_PET_HARNESS_TOOL_PREFIX +
                PetProfileCatalog.normalizeConfigPath(configPath).lowercase(Locale.ROOT)
    }
}
