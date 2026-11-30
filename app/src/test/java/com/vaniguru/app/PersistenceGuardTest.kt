package com.vaniguru.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stops a later change from quietly bringing back learner storage or the removed profile theme
 * (docs/REVAMP_SPEC.md §0.5, §0.8.7, acceptance 3 and 16). A source scan of `app/src/main`.
 */
class PersistenceGuardTest {

    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private val sources: Map<File, String> by lazy {
        main.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
            .associateWith { it.readText() }
    }

    private fun filesContaining(text: String) = sources.filterValues { it.contains(text) }.keys.map { it.name }.sorted()

    @Test
    fun `exactly one Room database is built, the curriculum`() {
        val builders = sources.values.sumOf { Regex("""Room\.databaseBuilder\(""").findAll(it).count() }
        assertEquals(1, builders)
        assertEquals(listOf("CurriculumDatabase.kt"), filesContaining("Room.databaseBuilder("))
    }

    @Test
    fun `shared preferences are opened only by DevicePrefs`() {
        assertEquals(listOf("DevicePrefs.kt"), filesContaining("getSharedPreferences("))
    }

    @Test
    fun `DevicePrefs writes only mic_asked`() {
        val text = sources.entries.single { it.key.name == "DevicePrefs.kt" }.value
        val puts = Regex("""\.put(Boolean|String|Int|Long|Float|StringSet)\(([^,]+),""").findAll(text).map { it.groupValues[2].trim() }.toList()
        assertEquals(listOf("KEY_MIC_ASKED"), puts)
        assertTrue(text.contains("const val KEY_MIC_ASKED = \"mic_asked\""))
    }

    @Test
    fun `no learner database or profile store is left`() {
        for (name in listOf("LearnerDatabase", "LearnerMemoryRepository", "ProfileSession", "AppPrefs", "WhoIsItScreen", "ProgressScreen")) {
            assertEquals(name, emptyList<String>(), sources.filterValues { Regex("""\b$name\b""").containsMatchIn(it) }.keys.map { it.name })
        }
    }

    @Test
    fun `nothing of the avatar, picker, progress or erase theme is shown or spoken`() {
        val banned = listOf(
            "tota", "titli", "khargosh", "mehmaan", "kaun padh raha hai", "meri pragati", "profile badlein", "sab mitao",
            "naya jodein", "nishaan",
        )
        for ((file, text) in sources) {
            // The curated Pythagoras and linear-equation lessons use "nishaan" for a mark.
            val words = if (file.name == "NcertSeedData.kt") banned - "nishaan" else banned
            for (word in words) {
                assertTrue("${file.name} contains \"$word\"", !Regex("""\b${Regex.escape(word)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(text))
            }
        }
    }
}
