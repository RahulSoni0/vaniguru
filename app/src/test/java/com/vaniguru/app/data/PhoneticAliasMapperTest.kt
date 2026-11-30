package com.vaniguru.app.data

import com.vaniguru.app.data.db.NcertSeedData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneticAliasMapperTest {

    // ---- normalize ----

    @Test
    fun `normalize lower-cases strips punctuation and collapses spaces`() {
        assertEquals("ohms law", PhoneticAliasMapper.normalize("  Ohm's   LAW!! "))
        assertEquals(
            "class 9 science ohms law samjhao",
            PhoneticAliasMapper.normalize("Class 9 Science, Ohm's law samjhao."),
        )
        assertEquals("photo synthesis", PhoneticAliasMapper.normalize("photo-synthesis"))
        assertEquals("v i r", PhoneticAliasMapper.normalize("V = I × R"))
        assertEquals("sin cos tan", PhoneticAliasMapper.normalize("sin/cos/tan"))
    }

    @Test
    fun `normalize drops apostrophes without splitting the word`() {
        assertEquals("ohms", PhoneticAliasMapper.normalize("Ohm's"))
        assertEquals("ohms", PhoneticAliasMapper.normalize("Ohm’s"))
        assertEquals("newtons laws", PhoneticAliasMapper.normalize("Newton's Laws"))
    }

    @Test
    fun `normalize returns empty for blank or punctuation-only input`() {
        assertEquals("", PhoneticAliasMapper.normalize(""))
        assertEquals("", PhoneticAliasMapper.normalize("   \t\n "))
        assertEquals("", PhoneticAliasMapper.normalize("?!... --- \"'\""))
    }

    @Test
    fun `normalize keeps Devanagari and Tamil vowel signs`() {
        assertEquals("ओम का नियम", PhoneticAliasMapper.normalize("ओम का नियम।"))
        assertEquals("प्रकाश संश्लेषण", PhoneticAliasMapper.normalize("  प्रकाश   संश्लेषण? "))
        assertEquals("ஒளிச்சேர்க்கை", PhoneticAliasMapper.normalize("ஒளிச்சேர்க்கை!"))
    }

    @Test
    fun `normalize is idempotent`() {
        val samples = listOf("Ohm's LAW!!", "V = I × R", "ओम का नियम।", "a  b\tc", "जड़त्व")
        for (sample in samples) {
            val once = PhoneticAliasMapper.normalize(sample)
            assertEquals(once, PhoneticAliasMapper.normalize(once))
        }
    }

    // ---- every alias the KRD lists ----

    @Test
    fun `KRD aliases for Ohm's Law resolve`() {
        for (phrase in listOf("ohms lo", "om law", "oms law", "v equal to ir")) {
            assertEquals(phrase, "ohms_law", PhoneticAliasMapper.resolveTopicId(phrase))
        }
    }

    @Test
    fun `KRD aliases for Photosynthesis resolve`() {
        for (phrase in listOf("photo synthesis", "prakash sanshleshan", "paudhe khana")) {
            assertEquals(phrase, "photosynthesis", PhoneticAliasMapper.resolveTopicId(phrase))
        }
    }

    @Test
    fun `KRD aliases for Trigonometry resolve`() {
        for (phrase in listOf("trikonmiti", "trignometry", "sin cos")) {
            assertEquals(phrase, "trigonometry", PhoneticAliasMapper.resolveTopicId(phrase))
        }
    }

    @Test
    fun `KRD aliases for Pythagoras resolve`() {
        for (phrase in listOf("pythagoras theorum", "paithagoras")) {
            assertEquals(phrase, "pythagoras_theorem", PhoneticAliasMapper.resolveTopicId(phrase))
        }
    }

    // ---- aliases inside real utterances ----

    @Test
    fun `aliases resolve inside a spoken sentence with punctuation and mixed case`() {
        val cases = mapOf(
            "Class 9 Science, Ohm's law samjhao." to "ohms_law",
            "Sir, OHMS LO kya hota hai?" to "ohms_law",
            "V = I × R ka matlab batao" to "ohms_law",
            "Photosynthesis ko gaon ke example se kaise samjhau?" to "photosynthesis",
            "Paudhe apna khana kaise banate hain?" to "photosynthesis",
            "Mujhe Paithagoras wala sawal samjhao" to "pythagoras_theorem",
            "sin cos tan yaad nahi hota" to "trigonometry",
            "Fractions and decimals padhao" to "fractions_decimals",
            "Acid aur base mein kya fark hai?" to "acids_bases_salts",
            "Newton ka teesra niyam batao" to "newtons_laws",
            "Linear equation kaise hal karein?" to "linear_equations",
            "Light ka chapter samjhao" to "light_reflection_refraction",
            "Refraction kya hota hai?" to "light_reflection_refraction",
            "Khana kaise pachta hai?" to "digestive_system",
            "Quadratic equation ke roots nikalo" to "quadratic_equations",
            "Cell ka nucleus kya karta hai?" to "cell_structure",
        )
        for ((utterance, expected) in cases) {
            assertEquals(utterance, expected, PhoneticAliasMapper.resolveTopicId(utterance))
        }
    }

    @Test
    fun `Devanagari and Tamil transcripts resolve`() {
        val cases = mapOf(
            "ओम का नियम समझाओ" to "ohms_law",
            "प्रकाश संश्लेषण क्या है?" to "photosynthesis",
            "पाइथागोरस प्रमेय बताओ" to "pythagoras_theorem",
            "त्रिकोणमिति समझाओ" to "trigonometry",
            "भिन्न क्या होता है" to "fractions_decimals",
            "अम्ल और क्षार" to "acids_bases_salts",
            "न्यूटन के नियम" to "newtons_laws",
            "रैखिक समीकरण हल करो" to "linear_equations",
            "प्रकाश का परावर्तन" to "light_reflection_refraction",
            "पाचन तंत्र समझाओ" to "digestive_system",
            "द्विघात समीकरण" to "quadratic_equations",
            "कोशिका क्या है" to "cell_structure",
            "ஒளிச்சேர்க்கை என்றால் என்ன?" to "photosynthesis",
        )
        for ((utterance, expected) in cases) {
            assertEquals(utterance, expected, PhoneticAliasMapper.resolveTopicId(utterance))
        }
    }

    @Test
    fun `the longest alias wins when several match`() {
        // "prakash" + "paravartan" must not be hijacked by a shorter alias of another topic.
        assertEquals(
            "light_reflection_refraction",
            PhoneticAliasMapper.resolveTopicId("prakash ka paravartan samjhao"),
        )
        assertEquals("quadratic_equations", PhoneticAliasMapper.resolveTopicId("quadratic equation"))
        assertEquals("linear_equations", PhoneticAliasMapper.resolveTopicId("linear equation"))
    }

    // ---- false positives ----

    @Test
    fun `an alias inside an unrelated word does not match`() {
        val unrelated = listOf(
            "I am taking a flight to Delhi", // light
            "lightning strike hua", // light
            "what a delightful day", // light
            "that was excellent", // cell
            "cancel kar do", // cell
            "the lake was placid", // acid
            "do not decimate it", // decimal
            "homes are expensive", // "homes law" needs both words
            "my lawyer called", // law
            "celluloid film", // cell
        )
        for (text in unrelated) {
            assertNull(text, PhoneticAliasMapper.resolveTopicId(text))
        }
    }

    @Test
    fun `answers fallbacks and small talk do not resolve to a topic`() {
        val nonTopics = listOf(
            "",
            "   ",
            "?!",
            "Kam hoga",
            "aadha ho jayega",
            "Mera jawab number 1",
            "Mera jawab number 2",
            "Mera jawab number 3",
            "Aaj ka cricket score kya hai?",
            "Yeh formula samjhao",
            "Chapter 4 ka viva lo",
            "Viva quiz",
            "Namaste, aap kaise hain?",
        )
        for (text in nonTopics) {
            assertNull(text, PhoneticAliasMapper.resolveTopicId(text))
        }
    }

    // ---- table invariants ----

    @Test
    fun `every topic of the pack has aliases and every alias points at a real topic`() {
        val aliasedTopics = PhoneticAliasMapper.aliases.values.toSet()
        assertEquals(NcertSeedData.topicIds.toSet(), aliasedTopics)
        for (topicId in NcertSeedData.topicIds) {
            val count = PhoneticAliasMapper.aliases.count { it.value == topicId }
            assertTrue("$topicId has only $count aliases", count >= 5)
        }
    }

    @Test
    fun `every alias is stored normalised and resolves to its own topic`() {
        for ((alias, topicId) in PhoneticAliasMapper.aliases) {
            assertEquals("alias \"$alias\" is not normalised", alias, PhoneticAliasMapper.normalize(alias))
            assertEquals("alias \"$alias\"", topicId, PhoneticAliasMapper.resolveTopicId(alias))
        }
    }

    @Test
    fun `every topic resolves from its own id and title`() {
        for (topic in NcertSeedData.topics) {
            assertEquals(topic.id, topic.id, PhoneticAliasMapper.resolveTopicId(topic.id))
            assertEquals(topic.title, topic.id, PhoneticAliasMapper.resolveTopicId(topic.title))
        }
    }
}
