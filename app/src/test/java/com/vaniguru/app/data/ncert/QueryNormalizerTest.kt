package com.vaniguru.app.data.ncert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryNormalizerTest {

    private fun normalize(text: String) = QueryNormalizer.normalize(text)

    /** Primary word of every term, in order. */
    private fun words(text: String): List<String> = normalize(text).terms.map { it.primary }

    /** Every alternative of every term: `[[money, currency], [bank]]`. */
    private fun alternatives(text: String): List<List<String>> = normalize(text).terms.map { it.words }

    // ---- cleaning -------------------------------------------------------------------------

    @Test
    fun `clean lower-cases and strips punctuation`() {
        assertEquals("class 9 science ohms law samjhao", QueryNormalizer.clean("Class 9 Science, Ohm's law samjhao."))
        assertEquals("v i r", QueryNormalizer.clean("V = I × R"))
        assertEquals("photo synthesis", QueryNormalizer.clean("  photo-synthesis?!  "))
        assertEquals("", QueryNormalizer.clean(" \"'*-:() "))
        assertEquals(emptyList<String>(), QueryNormalizer.tokenize("...!!!"))
    }

    @Test
    fun `clean folds devanagari spelling variants`() {
        // Danda removed, nukta dropped, chandrabindu → anusvara, Devanagari digits → ASCII.
        assertEquals("ऊर्जा क्या है", QueryNormalizer.clean("ऊर्जा क्या है।"))
        assertEquals("जमीन", QueryNormalizer.clean("ज़मीन"))
        assertEquals(QueryNormalizer.clean("पत्तियां"), QueryNormalizer.clean("पत्तियाँ"))
        assertEquals("कक्षा 9", QueryNormalizer.clean("कक्षा ९"))
        // Precomposed and decomposed nukta letters agree.
        assertEquals(QueryNormalizer.clean("क़ानून"), QueryNormalizer.clean("क़ानून"))
    }

    // ---- stop-words -----------------------------------------------------------------------

    @Test
    fun `hinglish filler and request words are dropped`() {
        assertEquals(listOf("voltage"), words("voltage kya hota hai?"))
        assertEquals(listOf("velocity"), words("mujhe velocity ke baare mein samjhao na please"))
        assertEquals(listOf("mitochondria"), words("yeh mitochondria kise kehte hain, batao"))
        assertEquals(emptyList<String>(), words("tum kaise ho"))
        assertEquals(emptyList<String>(), words("Yeh formula samjhao"))
        assertEquals(emptyList<String>(), words("Chapter 4 ka viva lo"))
        assertEquals(emptyList<String>(), words("mujhe samajh nahi aa raha, phir se batao"))
    }

    @Test
    fun `english question words are dropped and technical words kept`() {
        assertEquals(listOf("speed", "sound", "air"), words("What is the speed of sound in air?"))
        assertEquals(listOf("photosynthesis"), words("Explain photosynthesis in simple words, please."))
        assertEquals(listOf("mitochondria", "chloroplast"), words("Tell me about mitochondria and the chloroplast"))
        assertEquals(listOf("osmosis"), words("What does osmosis mean?"))
        assertEquals(listOf("lever"), words("How does a lever work?"))
    }

    @Test
    fun `devanagari filler words are dropped`() {
        assertEquals(emptyList<String>(), words("यह क्या होता है, समझाओ"))
        assertEquals(listOf("कबीर", "दोहे"), words("कबीर के दोहे समझाइए"))
    }

    @Test
    fun `words that are filler in one sentence stay content in another`() {
        // "work" and "mean" are school terms unless the sentence shows otherwise.
        assertEquals(listOf("work", "energy", "power"), words("work, energy and power"))
        assertEquals(listOf("work"), words("how much work is done"))
        assertEquals(listOf("mean", "median", "mode"), words("mean median mode kaise nikalte hain"))
        assertEquals(listOf("standard", "form"), words("standard form kya hota hai"))
    }

    @Test
    fun `the setting of a requested example is not searched for`() {
        assertEquals(listOf("photosynthesis"), words("Photosynthesis ko gaon ke example se kaise samjhau?"))
        assertEquals(listOf("friction"), words("friction kitchen ke udaharan se samjhao"))
        assertEquals(listOf("inertia"), words("give an example from daily life for inertia"))
        // Without the word "example" a village is a village.
        assertEquals(listOf("village"), alternatives("gaon kya hota hai").map { it.first() })
    }

    @Test
    fun `single letters short words and small numbers are dropped but years are kept`() {
        assertEquals(emptyList<String>(), words("v i r 10 42"))
        assertEquals(listOf("revolt", "1857"), words("1857 ka vidroh kyon hua"))
        assertEquals(listOf("1947", "partition"), words("1947 mein bantwara kyon hua"))
        assertEquals(listOf("h2o"), words("H2O ka matlab"))
    }

    @Test
    fun `duplicates are kept once and the number of terms is capped`() {
        assertEquals(listOf("newton"), words("newton Newton NEWTON"))
        val long = (1..40).joinToString(" ") { "shabd${'a' + (it % 26)}x$it" }
        assertEquals(QueryNormalizer.MAX_TERMS, normalize(long).terms.size)
    }

    @Test
    fun `a glossary term is never lost to the stop-word list`() {
        // Structural guarantee: the glossary is consulted first...
        for (key in Glossary.keys) {
            if (' ' in key || !QueryNormalizer.isStopWord(key)) continue
            assertTrue("\"$key\" is a stop-word and a glossary key but was dropped", words(key).isNotEmpty())
        }
        // ...so phrases built from filler words keep their meaning.
        assertEquals(listOf("north", "pole"), words("uttari dhruv kahan hai"))
        assertEquals(listOf("income", "tax"), words("aay kar kya hota hai"))
        assertEquals(listOf("variable"), words("char rashi kya hai"))
        assertEquals(listOf("simple", "machine"), words("saral machine ke prakar"))
        assertEquals(listOf("potential", "difference"), words("vibhav antar kya hota hai"))
        // And the same filler words alone are still dropped.
        assertEquals(emptyList<String>(), words("uttar kar do char saral antar"))
    }

    // ---- grade hint -----------------------------------------------------------------------

    @Test
    fun `class number is detected in english hinglish and devanagari`() {
        val nine = listOf(
            "class 9 science sound", "Class 9th sound", "9th class sound", "9th sound", "class nine sound",
            "kaksha 9 sound", "kaksha nau sound", "nauvi kaksha sound", "nauvi sound", "grade 9 sound",
            "std 9 sound", "class IX sound", "कक्षा 9 sound", "कक्षा ९ sound", "कक्षा नौ sound",
            "नौवीं कक्षा sound", "9वीं sound", "9vi class sound",
        )
        for (text in nine) {
            val query = normalize(text)
            assertEquals(text, 9, query.gradeHint)
            assertEquals(text, listOf("sound"), query.terms.map { it.primary })
        }
        assertEquals(6, normalize("class 6 maths").gradeHint)
        assertEquals(7, normalize("saatvi kaksha").gradeHint)
        assertEquals(8, normalize("kaksha aath").gradeHint)
        assertEquals(10, normalize("dasvi kaksha ganit").gradeHint)
        assertEquals(10, normalize("class 10").gradeHint)
        assertEquals(11, normalize("gyarahvi class physics").gradeHint)
        assertEquals(12, normalize("12th physics").gradeHint)
        assertEquals(12, normalize("बारहवीं कक्षा").gradeHint)
    }

    @Test
    fun `classes outside the pack give no hint but their words are still consumed`() {
        val query = normalize("class 5 evs paudhe")
        assertNull(query.gradeHint)
        assertEquals(listOf("evs", "plant"), query.terms.map { it.primary })
        assertNull(normalize("class 13 sound").gradeHint)
    }

    @Test
    fun `numbers that are not a class are left alone`() {
        // "das" and "nau" are words; "third" is not a class; "3rd" is an ordinal of something else.
        assertNull(normalize("das log nau kaam").gradeHint)
        assertNull(normalize("sound kya hai").gradeHint)
        val law = normalize("newton's 3rd law")
        assertNull(law.gradeHint)
        assertEquals(listOf("newtons", "third", "law"), law.terms.map { it.primary })
        // A later class number still counts when an earlier ordinal did not.
        assertEquals(9, normalize("3rd law of motion class 9").gradeHint)
    }

    @Test
    fun `the first class mentioned wins`() {
        assertEquals(9, normalize("class 9 aur class 10 ka antar").gradeHint)
    }

    // ---- glossary -------------------------------------------------------------------------

    @Test
    fun `the glossary has several hundred entries and no mistakes in its table`() {
        assertEquals(emptyList<String>(), Glossary.dataProblems)
        assertTrue("entries: ${Glossary.size}", Glossary.size >= 500)
        assertTrue("keys: ${Glossary.keys.size}", Glossary.keys.size >= 2000)
        assertTrue("devanagari keys", Glossary.keys.count { key -> key.any { it in 'ऀ'..'ॿ' } } >= 600)
    }

    @Test
    fun `krd examples translate`() {
        assertEquals(listOf("photosynthesis"), words("prakash sanshleshan"))
        assertEquals(listOf("force"), words("bal"))
        assertEquals(listOf("energy"), words("urja"))
        assertEquals(listOf("motion"), words("gati"))
        assertEquals(listOf("triangle"), words("tribhuj"))
        assertEquals(listOf("constitution"), words("samvidhan"))
        assertEquals(listOf(listOf("money", "currency")), alternatives("mudra"))
    }

    @Test
    fun `every subject has hinglish vocabulary`() {
        // physics
        assertEquals(listOf("gravitation"), words("gurutvakarshan kya hai"))
        assertEquals(listOf("friction"), words("gharshan"))
        assertEquals(listOf("reflection", "light"), words("prakash ka paravartan"))
        assertEquals(listOf("electric", "current"), words("vidyut dhara"))
        // chemistry
        assertEquals(listOf("chemical", "reaction"), words("rasayanik abhikriya"))
        assertEquals(listOf("acid", "base"), words("amal aur kshar"))
        assertEquals(listOf("periodic", "table"), words("aavart sarni"))
        assertEquals(listOf("evaporation"), words("vashpikaran"))
        // biology
        assertEquals(listOf("cell"), words("koshika"))
        assertEquals(listOf("digestive", "system"), words("pachan tantra"))
        assertEquals(listOf("heart"), words("hriday"))
        assertEquals(listOf("food", "chain"), words("khadya shrinkhala"))
        // mathematics
        assertEquals(listOf("quadratic", "equation"), words("dwighat samikaran"))
        assertEquals(listOf("simple", "interest"), words("sadharan byaj"))
        assertEquals(listOf("area"), words("kshetrafal"))
        assertEquals(listOf("probability"), words("prayikta"))
        // history
        assertEquals(listOf("french", "revolution"), words("francisi kranti"))
        assertEquals(listOf("indus", "valley", "civilisation"), words("sindhu ghati sabhyata"))
        assertEquals(listOf("freedom"), words("swatantrata"))
        // geography
        assertEquals(listOf("climate"), words("jalvayu"))
        assertEquals(listOf("earthquake"), words("bhukamp kyon aata hai"))
        assertEquals(listOf("water", "cycle"), words("jal chakra samjhao"))
        // civics
        assertEquals(listOf("democracy"), words("loktantra"))
        assertEquals(listOf("fundamental", "right"), words("maulik adhikar"))
        assertEquals(listOf("prime", "minister"), words("pradhan mantri"))
        // economics
        assertEquals(listOf("poverty"), words("garibi"))
        assertEquals(listOf("unemployment"), words("berozgari"))
        assertEquals(listOf("globalisation"), words("vaishvikaran"))
    }

    @Test
    fun `devanagari questions translate`() {
        assertEquals(listOf("photosynthesis"), words("प्रकाश संश्लेषण क्या है?"))
        assertEquals(listOf("energy", "conservation"), words("ऊर्जा और संरक्षण"))
        assertEquals(listOf("chemical", "reaction"), words("रासायनिक अभिक्रिया क्या होती है"))
        assertEquals(listOf("constitution", "india"), words("भारत का संविधान"))
        assertEquals(listOf("triangle", "area"), words("त्रिभुज का क्षेत्रफल कैसे निकालते हैं"))
        assertEquals(listOf("democracy"), words("लोकतंत्र क्या है"))
        assertEquals(listOf("earthquake"), words("भूकंप क्यों आता है"))
        val query = normalize("कक्षा 10 विज्ञान में अम्ल और क्षार")
        assertEquals(10, query.gradeHint)
        assertEquals(listOf("science"), query.subjectHints)
        assertEquals(listOf("acid", "base"), query.terms.map { it.primary })
    }

    @Test
    fun `multi-word entries match only as the whole phrase`() {
        assertEquals(listOf("water", "cycle"), words("jal chakra"))
        // The same words apart are translated one by one, not as the phrase.
        assertEquals(listOf("water"), words("jal kya hai"))
        assertEquals(listOf("law", "motion"), words("gati ke niyam"))
        assertEquals(listOf("motion", "law"), words("gati aur niyam"))
        // The longest phrase wins over its parts.
        assertEquals(listOf("speed", "sound"), words("dhwani ki chaal"))
        assertEquals(listOf("sound"), words("dhwani"))
        assertEquals(listOf("food", "chain"), words("khadya shrinkhala"))
        assertEquals(listOf("solar", "eclipse"), words("surya grahan"))
        assertEquals(listOf("sun", "eclipse"), words("surya aur grahan"))
    }

    @Test
    fun `spelling variants and hindi plurals find the same entry`() {
        // Long vowels, sh/s, w/v.
        assertEquals(listOf("photosynthesis"), words("prakaash sanshleshan"))
        assertEquals(listOf("photosynthesis"), words("prakash sansleshan"))
        assertEquals(listOf("gravitation"), words("gurutwakarshan"))
        assertEquals(listOf("constitution"), words("sanvidhaan"))
        // Plural and oblique endings.
        assertEquals(listOf("plant"), words("paudhon"))
        assertEquals(listOf("triangle"), words("tribhujon"))
        assertEquals(listOf("river"), words("nadiyon"))
        assertEquals(listOf("cell"), words("कोशिकाओं"))
        assertEquals(listOf("triangle"), words("त्रिभुजों"))
    }

    @Test
    fun `short hinglish keys are matched exactly so english words survive`() {
        // "taap" is heat; "tap" is a tap. "bal" is force; "ball" is a ball.
        assertEquals(listOf("tap"), words("tap"))
        assertEquals(listOf("ball"), words("ball"))
        assertEquals(listOf("mango"), words("mango"))
        // English words that look like inflected Hinglish stay themselves.
        assertEquals(listOf("motion"), words("motion"))
        assertEquals(listOf("carbon"), words("carbon"))
        assertEquals(listOf("force"), words("force"))
        assertEquals(listOf("nation"), words("nation"))
        // Two loose steps at once must not turn English into Hindi ("masa" + plural, "vritt" + e).
        assertEquals(listOf("mason"), words("mason"))
        assertEquals(listOf("written"), words("written"))
        assertEquals(listOf("equation"), words("write the equation"))
    }

    @Test
    fun `english technical words already in the question are kept beside translations`() {
        assertEquals(listOf("plant", "respiration"), words("paudhon mein respiration kaise hota hai"))
        assertEquals(listOf("cricket", "ball", "momentum"), words("cricket ki ball ka momentum"))
        assertEquals(listOf("ashoka"), words("Ashoka kaun tha"))
    }

    // ---- links ----------------------------------------------------------------------------

    @Test
    fun `links record how neighbouring terms were spoken`() {
        fun links(text: String) = normalize(text).terms.map { it.link }
        assertEquals(listOf(TermLink.NONE, TermLink.ADJACENT), links("rasayanik abhikriya"))
        assertEquals(listOf(TermLink.NONE, TermLink.ADJACENT), links("french revolution"))
        assertEquals(listOf(TermLink.NONE, TermLink.OF), links("gati ke niyam"))
        assertEquals(listOf(TermLink.NONE, TermLink.OF), links("speed of sound"))
        assertEquals(listOf(TermLink.NONE, TermLink.GENITIVE), links("sound ki speed"))
        assertEquals(listOf(TermLink.NONE, TermLink.GENITIVE), links("ध्वनि की आवृत्ति"))
        assertEquals(listOf(TermLink.NONE, TermLink.NONE), links("force aur pressure"))
        assertEquals(listOf(TermLink.NONE, TermLink.NONE), links("force kya hai aur pressure"))
        // "newton ka teesra niyam": newton —ka→ third, third + law side by side.
        assertEquals(listOf(TermLink.NONE, TermLink.GENITIVE, TermLink.ADJACENT), links("newton ka teesra niyam"))
    }

    // ---- subjects -------------------------------------------------------------------------

    @Test
    fun `subject names become hints not search terms`() {
        val query = normalize("class 9 science sound ki speed kya hoti hai")
        assertEquals(9, query.gradeHint)
        assertEquals(listOf("science"), query.subjectHints)
        assertEquals(listOf("sound", "speed"), query.terms.map { it.primary })
        assertEquals("sound speed", query.display)
        assertTrue(query.searchable)

        assertEquals(listOf("mathematics"), normalize("dasvi kaksha ganit dwighat samikaran").subjectHints)
        assertEquals(listOf("history"), normalize("itihas mein ashoka").subjectHints)
        assertEquals(listOf("social science"), normalize("samajik vigyan loktantra").subjectHints)
        assertEquals(listOf("civics"), normalize("nagrik shastra chunav").subjectHints)
        assertEquals(listOf("chemistry"), normalize("rasayan vigyan amal").subjectHints)
    }

    @Test
    fun `a subject name is searched when it is all the question has`() {
        assertEquals(listOf("history"), words("itihas kya hai"))
        assertEquals(listOf("science"), words("Science kya hai?"))
        assertEquals(listOf("social", "science"), words("samajik vigyan"))
        assertEquals(listOf("mathematics"), words("class 8 ganit"))
    }

    @Test
    fun `subject hints map onto the subject column of the pack`() {
        assertTrue(SubjectHints.matches(listOf("science"), "Science"))
        assertTrue(SubjectHints.matches(listOf("science"), "Physics"))
        assertFalse(SubjectHints.matches(listOf("science"), "Social Science"))
        assertFalse(SubjectHints.matches(listOf("science"), "Home Science"))
        assertTrue(SubjectHints.matches(listOf("history"), "Social Science"))
        assertTrue(SubjectHints.matches(listOf("history"), "History"))
        assertFalse(SubjectHints.matches(listOf("history"), "Mathematics"))
        assertTrue(SubjectHints.matches(listOf("civics"), "Political Science"))
        assertTrue(SubjectHints.matches(listOf("mathematics", "history"), " mathematics "))
        assertFalse(SubjectHints.matches(emptyList(), "Science"))
        // Every hint the normalizer can produce is known to the mapping.
        for (hint in listOf("itihas", "bhugol", "ganit", "vigyan", "arthashastra", "manovigyan", "grih vigyan")) {
            val produced = normalize(hint).subjectHints.single()
            assertTrue(hint, produced in SubjectHints.names)
        }
    }

    // ---- scope ----------------------------------------------------------------------------

    @Test
    fun `questions about today are live information`() {
        val live = listOf(
            "aaj ka cricket score kya hai", "Aaj ka cricket score kya hai?", "aaj mausam kaisa hai",
            "aaj ki news batao", "abhi time kya hua hai", "kitne baje hain", "aaj kaun sa din hai",
            "kal barish hogi kya", "cricket match kaun jeeta", "aaj tareekh kya hai",
            "what is the weather today", "आज का स्कोर क्या है", "आज मौसम कैसा है",
        )
        for (text in live) {
            val query = normalize(text)
            assertEquals(text, QueryScope.LIVE_INFORMATION, query.scope)
            assertFalse(text, query.searchable)
        }
    }

    @Test
    fun `mentioning today in passing is still a textbook question`() {
        val curriculum = listOf(
            "aaj mujhe photosynthesis samjhao", "aaj kal pradushan kyon badh raha hai",
            "abhi gravity samjhao", "cricket ki ball ka momentum", "barish kaise hoti hai",
            "mausam aur jalvayu mein antar", "time aur distance ka graph", "kal hamne acid padha tha",
        )
        for (text in curriculum) {
            val query = normalize(text)
            assertEquals(text, QueryScope.CURRICULUM, query.scope)
            assertTrue(text, query.searchable)
        }
    }

    @Test
    fun `questions about the assistant are small talk`() {
        val smallTalk = listOf(
            "tumhara naam kya hai", "aapka favourite colour kya hai", "what is your name",
            "mera favourite hero kaun hai", "ek joke sunao", "तुम्हारा नाम क्या है",
        )
        for (text in smallTalk) {
            assertEquals(text, QueryScope.SMALL_TALK, normalize(text).scope)
            assertFalse(text, normalize(text).searchable)
        }
        // A school term from the glossary, or a plain "your" in a real question, is not small talk.
        assertEquals(QueryScope.CURRICULUM, normalize("tumhare hisab se prakash sanshleshan kya hai").scope)
        assertEquals(QueryScope.CURRICULUM, normalize("how does your heart pump blood").scope)
    }

    @Test
    fun `chit-chat made of filler words has nothing to search`() {
        for (text in listOf("tum kaise ho", "kya haal hai", "namaste", "theek hai", "haan", "", "   ", "?!")) {
            val query = normalize(text)
            assertTrue(text, query.terms.isEmpty())
            assertFalse(text, query.searchable)
        }
    }

    @Test
    fun `squash agrees across common roman spellings`() {
        assertEquals(Glossary.squash("prakash"), Glossary.squash("prakaash"))
        assertEquals(Glossary.squash("sanshleshan"), Glossary.squash("sansleshan"))
        assertEquals(Glossary.squash("gurutvakarshan"), Glossary.squash("gurutwakarshan"))
        assertEquals(Glossary.squash("patthar"), Glossary.squash("pathar"))
        assertEquals("ऊर्जा", Glossary.squash("ऊर्जा"))
    }
}
