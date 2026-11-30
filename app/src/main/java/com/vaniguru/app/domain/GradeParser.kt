package com.vaniguru.app.domain

import com.vaniguru.app.data.ncert.QueryNormalizer

/**
 * The class number named in free speech: "class 9", "9th", "kaksha nau", "नौवीं कक्षा"
 * (docs/REVAMP_SPEC.md §3.2 C, R21). A public face of the content pack's own grade detector, so
 * the orchestrator, the onboarding class step and the pack agree on what a class mention is.
 *
 * Returns a class the pack covers (6 to 12), or null.
 */
object GradeParser {
    fun parse(text: String): Int? =
        if (text.isBlank()) null else QueryNormalizer.normalize(text).gradeHint
}
