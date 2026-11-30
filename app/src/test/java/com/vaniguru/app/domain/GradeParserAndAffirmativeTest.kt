package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * GradeParser (docs/REVAMP_SPEC.md §0.3): with no class step, a class named in the question is the
 * only grade retrieval uses. (The affirmative half went with the return offer.)
 */
class GradeParserAndAffirmativeTest {

    @Test
    fun `GradeParser reads the class however it is said`() {
        assertEquals(9, GradeParser.parse("class 9"))
        assertEquals(9, GradeParser.parse("9th ka sound samjhao"))
        assertEquals(9, GradeParser.parse("kaksha nau"))
        assertEquals(10, GradeParser.parse("Class 10 Science, Ohm's law"))
    }

    @Test
    fun `GradeParser finds nothing in a question that names no class`() {
        assertNull(GradeParser.parse("Ohm's law samjhao"))
        assertNull(GradeParser.parse(""))
        assertNull(GradeParser.parse("   "))
    }
}
