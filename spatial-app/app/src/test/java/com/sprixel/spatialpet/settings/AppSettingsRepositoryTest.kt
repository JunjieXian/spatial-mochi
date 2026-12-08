package com.sprixel.spatialpet.settings

import com.sprixel.spatialpet.pet.config.PetCatalogEntry
import com.sprixel.spatialpet.pet.config.PetProfileConfig
import com.sprixel.spatialpet.pet.network.RelayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class AppSettingsRepositoryTest {
    private class InMemorySettingsStore : SettingsKeyValueStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()

        override fun getString(key: String, defaultValue: String?): String? =
            strings[key] ?: defaultValue

        override fun putString(key: String, value: String) {
            strings[key] = value
        }

        override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            booleans[key] ?: defaultValue

        override fun putBoolean(key: String, value: Boolean) {
            booleans[key] = value
        }
    }

    private val sampleCatalog =
        listOf(
            PetCatalogEntry(
                configPath = "pets/deepseek.json",
                profile =
                    PetProfileConfig(
                        id = "deepseek",
                        name = "Deepseek",
                        glbPath = "models/deepseek_pet_toon.glb",
                        defaultAnimation = "Idle",
                        defaultHarnessTool = "dsh",
                    ),
            ),
            PetCatalogEntry(
                configPath = "pets/other.json",
                profile =
                    PetProfileConfig(
                        id = "other",
                        name = "Other",
                        glbPath = "models/other.glb",
                        defaultAnimation = "Idle",
                        defaultHarnessTool = "codex",
                    ),
            ),
        )

    @Test
    fun appLanguage_parsesTagsAndResolvesSystemDefaults() {
        assertEquals(AppLanguage.ZH_CN, AppLanguage.fromTagOrNull("zh"))
        assertEquals(AppLanguage.ZH_CN, AppLanguage.fromTagOrNull("zh-CN"))
        assertEquals(AppLanguage.ZH_CN, AppLanguage.fromTagOrNull("zh_Hans_CN"))
        assertEquals(AppLanguage.EN_US, AppLanguage.fromTagOrNull("en"))
        assertEquals(AppLanguage.EN_US, AppLanguage.fromTagOrNull("en-US"))
        assertNull(AppLanguage.fromTagOrNull("fr"))
        assertNull(AppLanguage.fromTagOrNull("   "))

        assertEquals(AppLanguage.ZH_CN, AppLanguage.resolveDefault(Locale.SIMPLIFIED_CHINESE))
        assertEquals(AppLanguage.EN_US, AppLanguage.resolveDefault(Locale.US))
        assertEquals(AppLanguage.EN_US, AppLanguage.resolveDefault(Locale.JAPANESE))
    }

    @Test
    fun repository_fallsBackOnInvalidPersistedValuesAndPersistsUpdates() {
        val store = InMemorySettingsStore().apply {
            putString(AppSettingsRepository.KEY_SELECTED_PET_CONFIG_PATH, "pets/missing.json")
            putString(AppSettingsRepository.KEY_RELAY_SERVER_URL, "http://not-ws:8765")
            putBoolean(AppSettingsRepository.KEY_RELAY_ENABLED, false)
            putString(AppSettingsRepository.KEY_APP_LANGUAGE, "unknown-tag")
        }

        val repo =
            AppSettingsRepository(
                store = store,
                defaultRelayConfig = RelayConfig(serverUrl = "ws://10.0.2.2:8765/ws", enabled = true),
                availablePets = sampleCatalog,
                systemLocaleProvider = { Locale.SIMPLIFIED_CHINESE },
            )

        assertEquals("pets/deepseek.json", repo.settings.value.selectedPetConfigPath)
        assertEquals("ws://10.0.2.2:8765/ws", repo.settings.value.relayServerUrl)
        assertFalse(repo.settings.value.relayEnabled)
        assertEquals(AppLanguage.ZH_CN, repo.settings.value.language)

        repo.selectPet("pets/other.json")
        repo.updateRelayConnection("ws://192.168.1.42:8765/ws", enabled = true)
        repo.setLanguage(AppLanguage.EN_US)

        val reloaded =
            AppSettingsRepository(
                store = store,
                defaultRelayConfig = RelayConfig(),
                availablePets = sampleCatalog,
                systemLocaleProvider = { Locale.SIMPLIFIED_CHINESE },
            )
        assertEquals("pets/other.json", reloaded.settings.value.selectedPetConfigPath)
        assertEquals("ws://192.168.1.42:8765/ws", reloaded.settings.value.relayServerUrl)
        assertTrue(reloaded.settings.value.relayEnabled)
        assertEquals(AppLanguage.EN_US, reloaded.settings.value.language)
    }

    @Test
    fun repository_resolvesDefaultHarnessToolAndPersistsPerPetOverrides() {
        val store = InMemorySettingsStore()
        val repo =
            AppSettingsRepository(
                store = store,
                defaultRelayConfig = RelayConfig(),
                availablePets = sampleCatalog,
                systemLocaleProvider = { Locale.US },
            )

        assertEquals("pets/deepseek.json", repo.settings.value.selectedPetConfigPath)
        assertEquals("dsh", repo.settings.value.selectedHarnessTool)
        assertEquals(
            mapOf("pets/deepseek.json" to "dsh", "pets/other.json" to "codex"),
            repo.settings.value.petHarnessTools,
        )

        repo.selectHarnessTool("Antigravity")
        assertEquals("antigravity", repo.settings.value.selectedHarnessTool)

        // Blank tool selection is ignored.
        repo.selectHarnessTool("   ")
        assertEquals("antigravity", repo.settings.value.selectedHarnessTool)

        // Switching pets loads the new pet's default tool, then persists its own override.
        repo.selectPet("pets/other.json")
        assertEquals("codex", repo.settings.value.selectedHarnessTool)
        repo.selectHarnessTool("claude code")
        assertEquals("claude-code", repo.settings.value.selectedHarnessTool)

        // Switching back preserves Deepseek's Antigravity override.
        repo.selectPet("pets/deepseek.json")
        assertEquals("antigravity", repo.settings.value.selectedHarnessTool)

        val reloaded =
            AppSettingsRepository(
                store = store,
                defaultRelayConfig = RelayConfig(),
                availablePets = sampleCatalog,
                systemLocaleProvider = { Locale.US },
            )
        assertEquals("pets/deepseek.json", reloaded.settings.value.selectedPetConfigPath)
        assertEquals("antigravity", reloaded.settings.value.selectedHarnessTool)
        assertEquals(
            mapOf("pets/deepseek.json" to "antigravity", "pets/other.json" to "claude-code"),
            reloaded.settings.value.petHarnessTools,
        )
    }

    @Test
    fun repository_updatesInactivePetHarnessToolWithoutAffectingActivePet() {
        val store = InMemorySettingsStore()
        val repo =
            AppSettingsRepository(
                store = store,
                defaultRelayConfig = RelayConfig(),
                availablePets = sampleCatalog,
                systemLocaleProvider = { Locale.US },
            )

        assertEquals("pets/deepseek.json", repo.settings.value.selectedPetConfigPath)
        assertEquals("dsh", repo.settings.value.selectedHarnessTool)

        // Configuring an inactive pet persists its tool binding without changing the active pet's binding.
        repo.selectHarnessToolForPet("pets/other.json", "claude code")
        assertEquals("dsh", repo.settings.value.selectedHarnessTool)
        assertEquals("claude-code", repo.settings.value.petHarnessTools["pets/other.json"])

        // Unknown pet path is safely ignored.
        repo.selectHarnessToolForPet("pets/nonexistent.json", "codex")
        assertFalse(repo.settings.value.petHarnessTools.containsKey("pets/nonexistent.json"))

        // Reloading from store and switching to the second pet picks up the saved binding.
        val reloaded =
            AppSettingsRepository(
                store = store,
                defaultRelayConfig = RelayConfig(),
                availablePets = sampleCatalog,
                systemLocaleProvider = { Locale.US },
            )
        assertEquals("dsh", reloaded.settings.value.selectedHarnessTool)
        assertEquals("claude-code", reloaded.settings.value.petHarnessTools["pets/other.json"])

        reloaded.selectPet("pets/other.json")
        assertEquals("claude-code", reloaded.settings.value.selectedHarnessTool)
    }

    @Test
    fun englishAndChineseStringResourcesDeclareIdenticalKeys() {
        val enEntries = parseStringResources(findResFile("values/strings.xml"))
        val zhEntries = parseStringResources(findResFile("values-zh/strings.xml"))
        assertTrue(enEntries.isNotEmpty())
        assertEquals(enEntries.keys, zhEntries.keys)
    }

    @Test
    fun settingsStrings_doNotExposeConfigFilePaths() {
        val enEntries = parseStringResources(findResFile("values/strings.xml"))
        val zhEntries = parseStringResources(findResFile("values-zh/strings.xml"))
        for ((localeLabel, entries) in listOf("en" to enEntries, "zh" to zhEntries)) {
            for ((key, value) in entries) {
                if (!key.startsWith("settings_")) continue
                assertFalse(
                    "$localeLabel string '$key' must not reference assets/pets: $value",
                    value.contains("assets/pets", ignoreCase = true),
                )
                assertFalse(
                    "$localeLabel string '$key' must not reference .json files: $value",
                    value.contains(".json", ignoreCase = true),
                )
            }
        }
    }

    private fun findResFile(relative: String): File =
        listOf(File("src/main/res/$relative"), File("app/src/main/res/$relative"))
            .first { it.isFile }

    private fun parseStringResources(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val entries = linkedMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue
            if (!name.isNullOrBlank()) {
                entries[name] = node.textContent.orEmpty()
            }
        }
        return entries
    }
}
