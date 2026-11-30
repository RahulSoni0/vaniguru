package com.vaniguru.app.data.device

import com.vaniguru.app.util.RecordingVgLogger
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nothing about a learner persists (docs/REVAMP_SPEC.md §0.5): the cold-start wipe. */
class LegacyDataWiperTest {

    private val logger = RecordingVgLogger()
    private val root: File = Files.createTempDirectory("vg-wipe").toFile()
    private val databases = File(root, "databases").apply { mkdirs() }
    private val files = File(root, "files").apply { mkdirs() }
    private val store = InMemorySharedPreferences()
    private val prefs = DevicePrefs(store)

    /** Mirrors `Context.deleteDatabase`: the file and its -wal, -shm and -journal companions. */
    private fun wiper() = LegacyDataWiper(
        databaseExists = { File(databases, LegacyDataWiper.LEARNER_DB).exists() },
        deleteDatabase = {
            listOf("", "-wal", "-shm", "-journal").map { File(databases, LegacyDataWiper.LEARNER_DB + it).delete() }.any { it }
        },
        removePrefs = { prefs.removeAllExcept() },
        logger = logger,
    )

    private fun smoke() = logger.lines.filter { "SMOKE" in it }.map { it.substringAfter("SMOKE ") }

    @Test
    fun `an upgraded phone loses learner db and every pref but mic_asked`() {
        for (suffix in listOf("", "-wal", "-shm")) File(databases, "learner.db$suffix").writeText("x")
        File(databases, "vaniguru_curriculum.db").writeText("topics")
        File(files, "models").mkdirs()
        File(files, "models/gemma.litertlm").writeText("weights")
        File(files, "ncert").mkdirs()
        File(files, "ncert/ncert_pack.db").writeText("pack")
        for (key in listOf(
            "onboarding_done", "active_profile_id", "last_profile_id", "profile_count", "last_language",
            "day_index", "last_wall_date", "last_increment_elapsed", "last_boot_count", "debug_skip_picker",
            "no_voice_notice",
        )) store.values[key] = "old"
        store.values[DevicePrefs.KEY_MIC_ASKED] = true

        val result = wiper().wipe()

        assertTrue(result.learnerDbDeleted)
        assertEquals(11, result.prefsRemoved)
        assertFalse(File(databases, "learner.db").exists())
        assertFalse(File(databases, "learner.db-wal").exists())
        assertEquals(setOf(DevicePrefs.KEY_MIC_ASKED), store.values.keys)
        assertTrue(prefs.micAsked)
        assertTrue("legacy.wipe learner_db=deleted prefs_removed=11" in smoke())
        // Content is never touched.
        assertTrue(File(databases, "vaniguru_curriculum.db").exists())
        assertEquals("weights", File(files, "models/gemma.litertlm").readText())
        assertEquals("pack", File(files, "ncert/ncert_pack.db").readText())
    }

    @Test
    fun `a clean phone reports absent and nothing removed, and the wipe is idempotent`() {
        store.values[DevicePrefs.KEY_MIC_ASKED] = true
        val first = wiper().wipe()
        val second = wiper().wipe()
        assertEquals(LegacyDataWiper.Result(false, 0), first)
        assertEquals(first, second)
        assertEquals(2, smoke().count { it == "legacy.wipe learner_db=absent prefs_removed=0" })
        assertTrue(prefs.micAsked)
    }

    @Test
    fun `a failing pref store does not stop the start`() {
        val result = LegacyDataWiper({ false }, { false }, { error("disk") }, logger).wipe()
        assertEquals(0, result.prefsRemoved)
        assertTrue("legacy.wipe learner_db=absent prefs_removed=0" in smoke())
    }

    @Test
    fun `DevicePrefs keeps exactly one key`() {
        assertFalse(prefs.micAsked)
        prefs.setMicAsked()
        prefs.setMicAsked()
        assertTrue(prefs.micAsked)
        assertEquals(setOf("mic_asked"), prefs.keys())
        assertEquals(0, prefs.removeAllExcept())
    }
}
