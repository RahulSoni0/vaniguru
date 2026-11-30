package com.vaniguru.app.domain

import com.vaniguru.app.domain.SourceTagParser.Source
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceTagParserTest {

    private fun run(vararg fragments: String): Pair<Source?, String> {
        val parser = SourceTagParser()
        val out = StringBuilder()
        fragments.forEach { out.append(parser.accept(it)) }
        out.append(parser.finish())
        return parser.source to out.toString()
    }

    @Test fun ncertTagIsStripped() = assertEquals(Source.NCERT to "Sound ek wave hai.", run("[NCERT] Sound ek wave hai."))

    @Test fun khudTagIsStripped() = assertEquals(Source.KHUD to "France ki rajdhani Paris hai.", run("[KHUD] France ki rajdhani Paris hai."))

    @Test fun tagSplitAcrossFragments() =
        assertEquals(Source.NCERT to "Sound ek wave hai.", run("[NC", "ER", "T]", " Sound", " ek wave hai."))

    @Test fun leadingSpaceAndLowerCase() = assertEquals(Source.KHUD to "Paris.", run("  [khud] ", "Paris."))

    @Test fun untaggedPassesThrough() = assertEquals(Source.UNTAGGED to "Paris hai.", run("Paris", " hai."))

    @Test fun unknownBracketPassesThrough() = assertEquals(Source.UNTAGGED to "[1] pehla point", run("[1] pehla point"))

    @Test fun unterminatedLongBracketGivesUp() =
        assertEquals(Source.UNTAGGED to "[yeh bahut lamba text hai", run("[yeh bahut ", "lamba text hai"))

    @Test fun emptyReply() = assertEquals(Source.UNTAGGED to "", run())

    @Test fun tagOnly() = assertEquals(Source.NCERT to "", run("[NCERT]"))

    @Test fun nothingIsReleasedBeforeTheTagResolves() {
        val parser = SourceTagParser()
        assertEquals("", parser.accept("[NCE"))
        assertEquals(null, parser.source)
        assertEquals("Haan", parser.accept("RT] Haan"))
        assertEquals(" ji", parser.accept(" ji"))
    }

    @Test fun labelBeforeTag() = assertEquals(Source.NCERT to "Pitch.", run("Tag: [NCERT] Pitch."))

    @Test fun bareWordWithColon() = assertEquals(Source.KHUD to "Paris hai.", run("KHUD: Paris hai."))

    @Test fun bareWordSplit() = assertEquals(Source.NCERT to "Sound.", run("NC", "ERT:", " Sound."))

    @Test fun parenthesisForm() = assertEquals(Source.KHUD to "Paris.", run("(KHUD) Paris."))

    @Test fun ordinaryWordStartingLikeATagPassesThrough() = assertEquals(Source.UNTAGGED to "Khushi se.", run("Khu", "shi se."))

    @Test fun tagRepeatedMidAnswerIsRemoved() =
        assertEquals(Source.UNTAGGED to "Pehla vakya. Doosra vakya.", run("Pehla vakya.", " [NC", "ERT] Doosra vakya."))

    @Test fun ordinaryBracketMidAnswerStays() = assertEquals(Source.NCERT to "V [volt] hota hai.", run("[NCERT] V ", "[volt] hota hai."))
}
