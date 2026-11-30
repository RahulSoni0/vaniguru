package com.vaniguru.app.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class MetaSentenceFilterTest {
    private fun run(vararg fragments: String): String {
        val f = MetaSentenceFilter()
        return fragments.joinToString("") { f.accept(it) } + f.finish()
    }

    @Test fun metaSentenceDropped() = assertEquals(
        "France ki rajdhani Paris hai. Kya aapko pata hai?",
        run("France ki rajdhani Paris hai. Passage 2 mein ", "mention kiya gaya hai ki France fashion capital tha. Kya aapko pata hai?"),
    )

    @Test fun ordinaryAnswerUnchanged() =
        assertEquals("Sound ek wave hai. Yeh medium mein chalti hai.", run("Sound ek ", "wave hai. Yeh medium ", "mein chalti hai."))

    @Test fun hindiDanda() = assertEquals("ध्वनि एक तरंग है। ", run("ध्वनि एक तरंग है। पैसेज 1 के अनुसार यह सही है।"))

    @Test fun decimalIsNotABoundary() = assertEquals("Speed 3.5 m/s hai.", run("Speed 3.5 ", "m/s hai."))

    @Test fun nothingReleasedMidSentence() {
        val f = MetaSentenceFilter()
        assertEquals("", f.accept("Sound ek wave"))
        assertEquals("Sound ek wave hai. ", f.accept(" hai. Aur"))
    }

    @Test fun lastSentenceMetaDropped() = assertEquals("Paris. ", run("Paris. According to the passage, yes."))

    @Test fun sentencesAboutNcertAreDropped() = assertEquals(
        "Ek hafte mein 7 din hote hain. ",
        run("Ek hafte mein 7 din hote hain. Yeh information NCERT ke chapter mein nahi hai."),
    )
}
