package com.vaniguru.app.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceChunkerTest {

    /** Everything a chunker makes of [text] when it arrives in one piece. */
    private fun split(text: String, chunker: SentenceChunker = SentenceChunker()): List<String> =
        chunker.append(text) + chunker.flush()

    /** Everything a chunker makes of [tokens] arriving one at a time, as from an LLM stream. */
    private fun stream(tokens: List<String>, chunker: SentenceChunker = SentenceChunker()): List<String> =
        tokens.flatMap { chunker.append(it) } + chunker.flush()

    // ---- boundaries: . ? ! and the danda ----------------------------------------------------

    @Test
    fun `splits on full stop, question mark, exclamation mark and danda`() {
        val chunker = SentenceChunker()

        val completed = chunker.append("Yeh pehla vakya hai. Kya samjhe? Shabash! यह ठीक है। Aage badho")

        assertEquals(
            listOf("Yeh pehla vakya hai.", "Kya samjhe?", "Shabash!", "यह ठीक है।"),
            completed,
        )
        assertEquals(listOf("Aage badho"), chunker.flush())
    }

    @Test
    fun `danda after a space and double danda both end a sentence`() {
        assertEquals(
            listOf("ओम का नियम सरल है ।", "श्लोक समाप्त॥", "अब आगे"),
            split("ओम का नियम सरल है । श्लोक समाप्त॥ अब आगे"),
        )
    }

    @Test
    fun `a boundary only counts once whitespace follows`() {
        val chunker = SentenceChunker()

        assertEquals(emptyList<String>(), chunker.append("Current badhta hai."))
        assertEquals(listOf("Current badhta hai."), chunker.append(" "))
        assertEquals(emptyList<String>(), chunker.flush())
    }

    @Test
    fun `a newline is whitespace enough to end a sentence`() {
        assertEquals(
            listOf("Pehli line.", "Doosri line."),
            SentenceChunker().append("Pehli line.\nDoosri line.\n"),
        )
    }

    @Test
    fun `a run of terminators stays with its sentence`() {
        assertEquals(
            listOf("Sach mein?!", "Haan...", "Theek hai."),
            split("Sach mein?! Haan... Theek hai."),
        )
    }

    @Test
    fun `closing quotes and brackets stay with their sentence`() {
        assertEquals(
            listOf("Teacher ne poocha \"kya hua?\"", "Bachche chup the (sab ke sab.)", "Phir ghanti baji."),
            split("Teacher ne poocha \"kya hua?\" Bachche chup the (sab ke sab.) Phir ghanti baji."),
        )
    }

    // ---- decimals and formulas --------------------------------------------------------------

    @Test
    fun `a decimal point is not a boundary`() {
        assertEquals(
            listOf("Resistance 3.5 ohm hai.", "Current 2.25 ampere hai."),
            split("Resistance 3.5 ohm hai. Current 2.25 ampere hai."),
        )
    }

    @Test
    fun `a number that ends a sentence is a boundary`() {
        assertEquals(
            listOf("Voltage 12 volt hai aur current 3.", "Toh resistance 4 ohm."),
            split("Voltage 12 volt hai aur current 3. Toh resistance 4 ohm."),
        )
    }

    @Test
    fun `Hinglish explanation splits after the formula V = I × R`() {
        val text = "Ohm's Law kehta hai ki voltage, current aur resistance ka rishta V = I × R. " +
            "Paani ke pipe ko socho—voltage pressure hai, current bahav, aur resistance rukawat."

        assertEquals(
            listOf(
                "Ohm's Law kehta hai ki voltage, current aur resistance ka rishta V = I × R.",
                "Paani ke pipe ko socho—voltage pressure hai, current bahav, aur resistance rukawat.",
            ),
            split(text),
        )
    }

    @Test
    fun `a formula in the middle of a sentence is never split`() {
        val text = "Ohm's Law kehta hai ki voltage, current aur resistance ka rishta V = I × R hota hai. " +
            "Agar V = 7.5 volt aur R = 2.5 ohm ho toh I = 3 ampere."

        assertEquals(
            listOf(
                "Ohm's Law kehta hai ki voltage, current aur resistance ka rishta V = I × R hota hai.",
                "Agar V = 7.5 volt aur R = 2.5 ohm ho toh I = 3 ampere.",
            ),
            split(text),
        )
    }

    @Test
    fun `a dot inside a formula is not a boundary`() {
        assertEquals(
            listOf("Power P = V.I hota hai aur force F = m . a hota hai.", "Samjhe?"),
            split("Power P = V.I hota hai aur force F = m . a hota hai. Samjhe?"),
        )
    }

    // ---- abbreviations, list markers, initials ----------------------------------------------

    @Test
    fun `a common abbreviation is not a boundary`() {
        assertEquals(
            listOf(
                "Dr. Raman ne Raman effect khoja.",
                "Acids, e.g. nimbu ka ras, khatte hote hain.",
                "Ek pen Rs. 10 ka hai.",
                "Prof. Rao vs. Mr. Das ka match hua.",
            ),
            split(
                "Dr. Raman ne Raman effect khoja. Acids, e.g. nimbu ka ras, khatte hote hain. " +
                    "Ek pen Rs. 10 ka hai. Prof. Rao vs. Mr. Das ka match hua.",
            ),
        )
    }

    @Test
    fun `a word that merely ends like an abbreviation still ends its sentence`() {
        assertEquals(
            listOf("Yeh sabse best.", "Usne bahut kuch.", "Ab problems."),
            split("Yeh sabse best. Usne bahut kuch. Ab problems."),
        )
    }

    @Test
    fun `a list marker stays with its point`() {
        assertEquals(
            listOf("1. Battery lagao.", "2. Switch dabao.", "a. Bulb jalega."),
            split("1. Battery lagao. 2. Switch dabao. a. Bulb jalega."),
        )
    }

    @Test
    fun `initials do not break a name apart`() {
        assertEquals(
            listOf("A. P. J. Abdul Kalam scientist the.", "Unhone rocket banaye."),
            split("A. P. J. Abdul Kalam scientist the. Unhone rocket banaye."),
        )
    }

    @Test
    fun `a single letter symbol can end a sentence`() {
        assertEquals(
            listOf("Voltage ka symbol hai V.", "Current ka symbol hai I."),
            split("Voltage ka symbol hai V. Current ka symbol hai I."),
        )
    }

    // ---- streaming --------------------------------------------------------------------------

    @Test
    fun `a boundary split across tokens is found when the next token arrives`() {
        val chunker = SentenceChunker()

        assertEquals(emptyList<String>(), chunker.append("Ohm's"))
        assertEquals(emptyList<String>(), chunker.append(" Law"))
        assertEquals(emptyList<String>(), chunker.append(" kehta"))
        assertEquals(emptyList<String>(), chunker.append(" hai"))
        assertEquals(emptyList<String>(), chunker.append("."))
        assertEquals(listOf("Ohm's Law kehta hai."), chunker.append(" Paani"))
        assertEquals(emptyList<String>(), chunker.append(" ko"))
        assertEquals(emptyList<String>(), chunker.append(" socho"))
        assertEquals(emptyList<String>(), chunker.append("."))
        assertEquals(listOf("Paani ko socho."), chunker.flush())
    }

    @Test
    fun `a decimal split across tokens is kept whole`() {
        val chunker = SentenceChunker()

        assertEquals(emptyList<String>(), chunker.append("Value"))
        assertEquals(emptyList<String>(), chunker.append(" 3"))
        assertEquals(emptyList<String>(), chunker.append("."))
        assertEquals(emptyList<String>(), chunker.append("5"))
        assertEquals(emptyList<String>(), chunker.append(" hai"))
        assertEquals(emptyList<String>(), chunker.append("."))
        assertEquals(listOf("Value 3.5 hai."), chunker.append(" "))
        assertEquals(emptyList<String>(), chunker.flush())
    }

    @Test
    fun `the formula sentence streams out the moment the next word arrives`() {
        val chunker = SentenceChunker()
        val emitted = ArrayList<List<String>>()

        for (token in listOf("Rishta", " V", " =", " I", " ×", " R", ".", " Paani", " ka", " pipe")) {
            emitted.add(chunker.append(token))
        }

        assertEquals(listOf("Rishta V = I × R."), emitted.flatten())
        assertEquals(7, emitted.indexOfFirst { it.isNotEmpty() })
        assertEquals(listOf("Paani ka pipe"), chunker.flush())
    }

    @Test
    fun `words with a trailing space emit each sentence immediately`() {
        // The shape OfflineRagFallbackEngine produces: one word per emission, each followed by a space.
        val chunker = SentenceChunker()

        assertEquals(emptyList<String>(), chunker.append("Paudhe "))
        assertEquals(emptyList<String>(), chunker.append("khana "))
        assertEquals(emptyList<String>(), chunker.append("banate "))
        assertEquals(listOf("Paudhe khana banate hain."), chunker.append("hain. "))
        assertEquals(listOf("Kaise?"), chunker.append("Kaise? "))
        assertEquals(emptyList<String>(), chunker.flush())
    }

    @Test
    fun `one token can complete several sentences`() {
        assertEquals(
            listOf("Haan.", "Bilkul sahi!", "Aur batao?"),
            SentenceChunker().append("Haan. Bilkul sahi! Aur batao? Phir"),
        )
    }

    @Test
    fun `feeding one character at a time gives the same sentences as feeding it whole`() {
        val text = "Ohm's Law kehta hai ki rishta V = I × R hota hai. Dr. Ohm ne yeh 1827 mein bataya! " +
            "Agar V = 7.5 volt ho, e.g. ek chhoti battery, toh kya hoga? यह सरल है। " +
            "1. Resistance badhao. 2. Current ghatega. Force F = m . a alag cheez hai... samjhe"

        val whole = split(text)

        assertEquals(whole, stream(text.map { it.toString() }))
        assertEquals(
            listOf(
                "Ohm's Law kehta hai ki rishta V = I × R hota hai.",
                "Dr. Ohm ne yeh 1827 mein bataya!",
                "Agar V = 7.5 volt ho, e.g. ek chhoti battery, toh kya hoga?",
                "यह सरल है।",
                "1. Resistance badhao.",
                "2. Current ghatega.",
                "Force F = m . a alag cheez hai...",
                "samjhe",
            ),
            whole,
        )
    }

    // ---- flush and clear --------------------------------------------------------------------

    @Test
    fun `flush returns trailing text without a terminator`() {
        val chunker = SentenceChunker()

        assertEquals(listOf("Pehla vakya."), chunker.append("Pehla vakya. Adhoora vakya jo"))
        assertEquals(emptyList<String>(), chunker.append(" abhi chal raha"))
        assertEquals(listOf("Adhoora vakya jo abhi chal raha"), chunker.flush())
    }

    @Test
    fun `flush empties the buffer`() {
        val chunker = SentenceChunker()
        chunker.append("Bas itna hi")

        assertEquals(listOf("Bas itna hi"), chunker.flush())
        assertEquals(emptyList<String>(), chunker.flush())
        assertEquals(listOf("Naya vakya."), chunker.append("Naya vakya. "))
    }

    @Test
    fun `flush on an untouched chunker returns nothing`() {
        assertEquals(emptyList<String>(), SentenceChunker().flush())
    }

    @Test
    fun `flush treats end of input as the boundary for an abbreviation too`() {
        assertEquals(listOf("Fal, sabzi, etc."), split("Fal, sabzi, etc."))
    }

    @Test
    fun `clear drops buffered text`() {
        val chunker = SentenceChunker()
        chunker.append("Yeh vakya beech mein hi")

        chunker.clear()

        assertEquals(emptyList<String>(), chunker.flush())
        assertEquals(listOf("Nayi shuruaat."), chunker.append("Nayi shuruaat. "))
    }

    // ---- never empty, never punctuation-only ------------------------------------------------

    @Test
    fun `empty and blank input produce nothing`() {
        val chunker = SentenceChunker()

        assertEquals(emptyList<String>(), chunker.append(""))
        assertEquals(emptyList<String>(), chunker.append("   "))
        assertEquals(emptyList<String>(), chunker.append("\n\t "))
        assertEquals(emptyList<String>(), chunker.flush())
    }

    @Test
    fun `punctuation-only fragments are dropped`() {
        assertEquals(emptyList<String>(), split("... ?! । . "))
        assertEquals(listOf("Haan."), split("Haan. . . ! "))
        assertEquals(listOf("Theek hai."), split("?! Theek hai. \"...\""))
    }

    @Test
    fun `chunks are trimmed and inner whitespace is collapsed`() {
        assertEquals(
            listOf("Pehli line doosri line.", "Teesri line"),
            split("   Pehli line\n\n   doosri\tline.   \n Teesri   line  "),
        )
    }

    // ---- length limit -----------------------------------------------------------------------

    @Test
    fun `the default limit is far below the TextToSpeech maximum input length`() {
        // TextToSpeech.getMaxSpeechInputLength() is 4000 on every supported API level.
        assertTrue(SentenceChunker.DEFAULT_MAX_CHUNK_LENGTH < 4000)
    }

    @Test
    fun `text without any boundary is cut at spaces under the limit`() {
        val words = List(120) { "shabd$it" }
        val chunker = SentenceChunker(maxChunkLength = 40)

        val chunks = stream(words.map { "$it " }, chunker)

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 40 })
        assertEquals(words, chunks.flatMap { it.split(' ') })
    }

    @Test
    fun `an over-long stream is emitted before any boundary arrives`() {
        val chunker = SentenceChunker(maxChunkLength = 40)

        val emitted = List(12) { chunker.append("shabd$it ") }.flatten()

        assertTrue(emitted.isNotEmpty())
        assertTrue(emitted.all { it.length <= 40 })
    }

    @Test
    fun `an over-long sentence prefers to break after a comma`() {
        val chunker = SentenceChunker(maxChunkLength = 40)

        assertEquals(
            listOf("Voltage pressure jaisa hai,", "current paani ka bahav hai."),
            split("Voltage pressure jaisa hai, current paani ka bahav hai.", chunker),
        )
    }

    @Test
    fun `a single word longer than the limit is hard cut without losing characters`() {
        val word = "a".repeat(100)

        val chunks = split(word, SentenceChunker(maxChunkLength = 16))

        assertTrue(chunks.all { it.length <= 16 })
        assertEquals(word, chunks.joinToString(""))
    }

    @Test
    fun `a hard cut never separates a surrogate pair`() {
        val pair = "𝐀" // U+1D400, one code point stored as two chars
        val text = "a".repeat(15) + pair + "a".repeat(15)

        val chunks = split(text, SentenceChunker(maxChunkLength = 16))

        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.none { it.last().isHighSurrogate() || it.first().isLowSurrogate() })
    }

    @Test
    fun `every chunk of a long paragraph respects the default limit`() {
        val sentence = "Photosynthesis mein paudhe suraj ki roshni, paani aur hawa se apna khana banate hain"
        val paragraph = List(80) { sentence }.joinToString(", ") + "."

        val chunks = split(paragraph)

        assertTrue(paragraph.length > 4000)
        assertTrue(chunks.all { it.isNotBlank() && it.length <= SentenceChunker.DEFAULT_MAX_CHUNK_LENGTH })
        assertEquals(paragraph, chunks.joinToString(" "))
    }

    @Test
    fun `a limit below the minimum is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            SentenceChunker(maxChunkLength = SentenceChunker.MIN_CHUNK_LENGTH - 1)
        }
    }
}
