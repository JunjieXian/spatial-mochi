package com.sprixel.spatialpet.settings

import com.sprixel.spatialpet.pet.config.PetCatalogEntry
import com.sprixel.spatialpet.pet.config.PetProfileCatalog
import com.sprixel.spatialpet.pet.config.PetProfileConfig
import com.sprixel.spatialpet.pet.network.RelayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class AppSettingsRepositoryTest {
    private class InMemorySettingsStore : SettingsKeyValueStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        var characterWrites = 0
            private set

        override fun getString(key: String, defaultValue: String?): String? =
            strings[key] ?: defaultValue

        override fun putString(key: String, value: String) {
            strings[key] = value
            if (key == AppSettingsRepository.KEY_CHARACTERS) characterWrites++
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
    fun oldDeepseekAliasSurvivesAndGptCanBeAddedWhenItsModelArrives() {
        val store = InMemorySettingsStore()
        val path = "pets/chatgpt.json"
        val legacy = savedCharacter(1).put("configPath", path).put("harnessTool", "claude-code")
        store.putString(AppSettingsRepository.KEY_CHARACTERS, JSONArray().put(legacy).toString())
        fun load(available: Boolean): AppSettingsRepository {
            val gpt = PetCatalogEntry(
                path,
                PetProfileConfig("chatgpt", "GPT", "models/chatgpt_pet_toon.glb",
                    defaultAnimation = "Idle", defaultHarnessTool = "codex"),
                modelAvailable = available,
            )
            return AppSettingsRepository(
                store = store,
                defaultRelayConfig = RelayConfig(serverUrl = "ws://10.0.2.2:8765/ws", enabled = true),
                availablePets = sampleCatalog + gpt,
            )
        }
        val before = load(false)
        val old = before.settings.value.characters.single()
        assertEquals("deepseek-00000001", old.instanceId)
        assertEquals("pets/deepseek.json", old.configPath)
        assertEquals("claude-code", old.harnessTool)
        assertNull(before.addCharacter(path))
        val added = checkNotNull(load(true).addCharacter(path))
        assertEquals("codex", added.harnessTool)
        assertTrue(added.instanceId.startsWith("chatgpt-"))
        assertEquals(listOf(old, added), load(true).settings.value.characters)
    }

    @Test
    fun firstLaunchPersistsOneDefaultDeepseek() {
        val store = InMemorySettingsStore()
        val character = repository(store).settings.value.characters.single()

        assertEquals("deepseek-00000001", character.instanceId)
        assertEquals(PetProfileCatalog.DEFAULT_PET_CONFIG_PATH, character.configPath)
        assertEquals("dsh", character.harnessTool)
        assertNull(character.pose)
        assertEquals(1, store.characterWrites)
        assertEquals(listOf(character), repository(store, nextSeed = { 2 }).settings.value.characters)
        assertEquals(1, store.characterWrites)
    }

    @Test
    fun migratesLegacySelectionAndHarnessOnce() {
        val store = InMemorySettingsStore().apply {
            putString(AppSettingsRepository.KEY_SELECTED_PET_CONFIG_PATH, "asset:///pets/OTHER.json")
            putString(AppSettingsRepository.harnessToolKeyForPet("pets/other.json"), "Claude Code")
            putString(AppSettingsRepository.harnessToolKeyForPet("pets/deepseek.json"), "codex")
        }
        val character = repository(store).settings.value.characters.single()

        assertEquals("other-00000001", character.instanceId)
        assertEquals("pets/other.json", character.configPath)
        assertEquals("claude-code", character.harnessTool)
        assertEquals(1, store.characterWrites)

        store.putString(AppSettingsRepository.KEY_SELECTED_PET_CONFIG_PATH, "pets/deepseek.json")
        assertEquals(listOf(character), repository(store).settings.value.characters)
        assertEquals(1, store.characterWrites)
    }

    @Test
    fun migratesLegacyHarnessWhenSelectionWasNeverSet() {
        val store = InMemorySettingsStore().apply {
            putString(AppSettingsRepository.harnessToolKeyForPet("pets/other.json"), "codex")
        }
        val character = repository(store).settings.value.characters.single()

        assertEquals("pets/other.json", character.configPath)
        assertEquals("codex", character.harnessTool)
        assertEquals(1, store.characterWrites)
    }

    @Test
    fun emptyListPersistsAndTakesPrecedenceOverLegacySettings() {
        val store = InMemorySettingsStore().apply {
            putString(AppSettingsRepository.KEY_SELECTED_PET_CONFIG_PATH, "pets/other.json")
        }
        val repo = repository(store)
        repo.removeCharacter(repo.settings.value.characters.single().instanceId)

        assertEquals("[]", store.getString(AppSettingsRepository.KEY_CHARACTERS, null))
        assertTrue(repository(store).settings.value.characters.isEmpty())
        assertEquals(2, store.characterWrites)
    }

    @Test
    fun addsUpToFourCharactersAndGeneratesUniqueIdsOnCollisions() {
        val store = InMemorySettingsStore()
        val repo = repository(store, nextSeed = { -1 })

        assertNull(repo.addCharacter("pets/missing.json"))
        repeat(MAX_CHARACTERS - 1) {
            assertNotNull(repo.addCharacter("asset:///pets/DeepSeek.json", "   "))
        }
        assertNull(repo.addCharacter("pets/deepseek.json"))

        val characters = repo.settings.value.characters
        val ids = characters.map { it.instanceId }
        assertEquals(MAX_CHARACTERS, ids.toSet().size)
        assertTrue(ids.all { it.matches(Regex("deepseek-[0-9a-f]{8}")) })
        assertEquals("deepseek-ffffffff", ids.first())
        assertTrue(characters.all { it.harnessTool == "dsh" })
        assertEquals(MAX_CHARACTERS, store.characterWrites)
    }

    @Test
    fun rebindsAndRemovesIndividualInstances() {
        val store = InMemorySettingsStore()
        val repo = repository(store)
        val first = repo.settings.value.characters.single()
        val second = checkNotNull(repo.addCharacter(first.configPath, "Codex CLI"))
        val third = checkNotNull(repo.addCharacter("pets/other.json"))
        assertEquals("codex", second.harnessTool)
        assertEquals("codex", third.harnessTool)

        repo.setCharacterHarnessTool(second.instanceId, "Claude Code")
        val rebound = second.copy(harnessTool = "claude-code")
        assertEquals(listOf(first, rebound, third), repo.settings.value.characters)
        repo.removeCharacter(first.instanceId)
        assertEquals(listOf(rebound, third), repository(store).settings.value.characters)

        val current = repo.settings.value
        val writes = store.characterWrites
        repo.removeCharacter(first.instanceId)
        repo.setCharacterHarnessTool(second.instanceId, "claude-code")
        repo.setCharacterHarnessTool(second.instanceId, "")
        repo.setCharacterHarnessTool(first.instanceId, "dsh")
        assertSame(current, repo.settings.value)
        assertEquals(writes, store.characterWrites)
    }

    @Test
    fun persistsChangedPoseAndIgnoresIdenticalInvalidOrRemovedPoseUpdates() {
        val store = InMemorySettingsStore()
        val repo = repository(store)
        val first = repo.settings.value.characters.single()
        val pose = CharacterPose(x = 0.1f, y = -0.02f, z = 0.3f, yawDegrees = -90f)

        repo.updateCharacterPose(first.instanceId, pose)
        assertEquals(first.copy(pose = pose), repository(store).settings.value.characters.single())

        val current = repo.settings.value
        repo.updateCharacterPose(first.instanceId, pose)
        repo.updateCharacterPose(first.instanceId, pose.copy(x = Float.NaN))
        assertSame(current, repo.settings.value)
        assertEquals(2, store.characterWrites)

        repo.removeCharacter(first.instanceId)
        repo.updateCharacterPose(first.instanceId, pose)
        assertTrue(repo.settings.value.characters.isEmpty())
        assertEquals(3, store.characterWrites)
    }

    @Test
    fun decodingDiscardsBadEntriesAndTruncatesAfterFourValidUniqueCharacters() {
        val store = InMemorySettingsStore()
        val first = savedCharacter(1)
        val corruptPose = JSONObject().put("x", "invalid")
        val data = JSONArray()
            .put("invalid entry")
            .put(savedCharacter(2).put("pose", corruptPose))
            .put(savedCharacter(3).put("configPath", "pets/missing.json"))
            .put(savedCharacter(4).put("harnessTool", 42))
            .put(savedCharacter(5).put("instanceId", "invalid-id"))
            .put(first)
            .put(savedCharacter(1).put("harnessTool", "codex"))
        for (seed in 2..7) data.put(savedCharacter(seed))
        store.putString(AppSettingsRepository.KEY_CHARACTERS, data.toString())

        val characters = repository(store).settings.value.characters
        assertEquals((1..4).map { "deepseek-0000000$it" }, characters.map { it.instanceId })
        assertTrue(characters.all { it.harnessTool == "dsh" && it.pose == null })
        assertEquals(1, store.characterWrites)
    }

    @Test
    fun corruptArrayDoesNotRestoreLegacyCharacter() {
        val store = InMemorySettingsStore().apply {
            putString(AppSettingsRepository.KEY_SELECTED_PET_CONFIG_PATH, "pets/other.json")
            putString(AppSettingsRepository.KEY_CHARACTERS, "not an array")
        }

        assertTrue(repository(store).settings.value.characters.isEmpty())
        assertEquals(1, store.characterWrites)
    }

    @Test
    fun relayAndLanguageStillFallBackAndPersistUpdates() {
        val store = InMemorySettingsStore().apply {
            putString(AppSettingsRepository.KEY_SELECTED_PET_CONFIG_PATH, "pets/missing.json")
            putString(AppSettingsRepository.KEY_RELAY_SERVER_URL, "http://not-ws:8765")
            putBoolean(AppSettingsRepository.KEY_RELAY_ENABLED, false)
            putString(AppSettingsRepository.KEY_APP_LANGUAGE, "unknown-tag")
        }
        val repo = repository(store)

        assertEquals(PetProfileCatalog.DEFAULT_PET_CONFIG_PATH, repo.settings.value.characters.single().configPath)
        assertEquals("ws://10.0.2.2:8765/ws", repo.settings.value.relayServerUrl)
        assertFalse(repo.settings.value.relayEnabled)
        assertEquals(AppLanguage.ZH_CN, repo.settings.value.language)

        repo.updateRelayConnection("ws://192.168.1.42:8765/ws", enabled = true)
        repo.setLanguage(AppLanguage.EN_US)

        val reloaded = repository(store).settings.value
        assertEquals("ws://192.168.1.42:8765/ws", reloaded.relayServerUrl)
        assertTrue(reloaded.relayEnabled)
        assertEquals(AppLanguage.EN_US, reloaded.language)
    }

    private fun repository(
        store: InMemorySettingsStore,
        nextSeed: () -> Int = { 1 },
    ): AppSettingsRepository =
        AppSettingsRepository(
            store = store,
            defaultRelayConfig = RelayConfig(serverUrl = "ws://10.0.2.2:8765/ws", enabled = true),
            availablePets = sampleCatalog,
            systemLocaleProvider = { Locale.SIMPLIFIED_CHINESE },
            nextInstanceIdSeed = nextSeed,
        )

    private fun savedCharacter(seed: Int): JSONObject =
        JSONObject()
            .put("instanceId", "deepseek-0000000$seed")
            .put("configPath", PetProfileCatalog.DEFAULT_PET_CONFIG_PATH)
            .put("harnessTool", "DeepSeek Harness")
            .put("pose", JSONObject.NULL)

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
