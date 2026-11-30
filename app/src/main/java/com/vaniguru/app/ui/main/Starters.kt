package com.vaniguru.app.ui.main

import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.SpokenStrings
import com.vaniguru.app.domain.fill

/** The leading subject icon of a starter chip (docs/REVAMP_SPEC.md §4.4, R9). */
enum class StarterIcon { SCIENCE, MATH, VIVA }

/** One starter chip: its text (also what a tap asks, and what long-press speaks) and its icon. */
data class StarterChip(val text: String, val icon: StarterIcon)

/**
 * Starter questions for the empty Main screen (docs/REVAMP_SPEC.md §4.4), in the session's own
 * language (§00.8 F12: every offered language has its chips, from [SpokenStrings]). Pure Kotlin.
 *
 * - Students: Ohm's law, how plants make food, and "Viva lo".
 * - Teachers: the village-example question, a viva for a class, and Ohm's law.
 *
 * No class is known any more (§0.3), so the chips are the same for everyone of a role.
 */
object Starters {

    /** The 3 chips for a role, in [language]. [grade] only names the teacher's viva chip. */
    fun chips(role: AppMode, grade: Int?, language: AppLanguage): List<StarterChip> {
        val s = SpokenStrings.of(language)
        return if (role == AppMode.TEACHER) {
            listOf(
                StarterChip(s.starterVillage, StarterIcon.SCIENCE),
                StarterChip(s.starterClassViva.fill("grade" to (grade ?: DEFAULT_TEACHER_GRADE)), StarterIcon.VIVA),
                StarterChip(s.starterOhm, StarterIcon.SCIENCE),
            )
        } else {
            listOf(
                StarterChip(s.starterOhm, StarterIcon.SCIENCE),
                StarterChip(s.starterPlants, StarterIcon.SCIENCE),
                StarterChip(s.starterViva, StarterIcon.VIVA),
            )
        }
    }

    /** Up to 3 starter texts for a role, in [language]. */
    fun forProfile(role: AppMode, grade: Int?, language: AppLanguage): List<String> =
        chips(role, grade, language).map { it.text }

    /** The first starter, read aloud in the first greeting (R9). */
    fun first(role: AppMode, grade: Int?, language: AppLanguage): String? =
        forProfile(role, grade, language).firstOrNull()

    private const val DEFAULT_TEACHER_GRADE = 9
}
