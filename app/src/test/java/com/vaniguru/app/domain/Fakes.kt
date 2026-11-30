package com.vaniguru.app.domain

import com.vaniguru.app.engine.llm.LlmEngine
import com.vaniguru.app.engine.llm.LlmPromptProtocol
import com.vaniguru.app.engine.stt.SttEngine
import com.vaniguru.app.engine.stt.SttError
import com.vaniguru.app.engine.stt.SttEvent
import com.vaniguru.app.engine.tts.SpokenChunk
import com.vaniguru.app.engine.tts.TtsEngine
import com.vaniguru.app.engine.tts.TtsProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/** Scriptable recogniser: the test pushes events; a listening session ends on the first terminal one. */
class FakeSttEngine : SttEngine {
    override val engineLabel: String = "FakeStt"

    val level = MutableStateFlow(0f)
    override val levelDb: StateFlow<Float> = level

    private val events = Channel<SttEvent>(Channel.UNLIMITED)

    var listenCount = 0
    var stopListeningCount = 0
    var closeCount = 0
    var lastLanguage: AppLanguage? = null

    /** True while a collector is inside [listen]. */
    var listening = false
        private set

    /** Delivered when [stopListening] is called during a session. */
    var eventOnStop: SttEvent = SttEvent.Error(SttError.NO_SPEECH)

    fun emit(event: SttEvent) {
        events.trySend(event)
    }

    override fun listen(language: AppLanguage): Flow<SttEvent> = flow {
        listenCount++
        lastLanguage = language
        listening = true
        try {
            for (event in events) {
                emit(event)
                if (event !is SttEvent.Partial) break
            }
        } finally {
            listening = false
        }
    }

    override fun stopListening() {
        stopListeningCount++
        if (listening) events.trySend(eventOnStop)
    }

    override fun close() {
        closeCount++
    }
}

/** The generative tasks of [PromptBuilder], as the fake LLM tells them apart. */
enum class PromptKind {
    DOUBT,
    SOCRATIC_FEEDBACK,
    GROUNDED_ANSWER,
    GENERAL_ANSWER,
    JUDGE_FOLLOW_UP,
    JUDGE_VIVA,
    VIVA_QUESTIONS,
    TEACHER_ANALOGY,
    KEYWORD_REWRITE,
    KEY_POINT_JUDGE,
    LESSON_SEGMENT,
}

/**
 * Which builder of [PromptBuilder] wrote [prompt], read off the instruction each one opens with.
 * PromptBuilderTest pins that every builder is recognised.
 */
fun promptKindOf(prompt: String): PromptKind = when {
    prompt.contains("three to six English keywords") -> PromptKind.KEYWORD_REWRITE
    prompt.contains("You grade a student's spoken answer") -> PromptKind.KEY_POINT_JUDGE
    prompt.contains("patient NCERT teacher") -> PromptKind.LESSON_SEGMENT
    prompt.contains("You are taking an oral viva") -> PromptKind.JUDGE_VIVA
    prompt.contains("[NAYA]") -> PromptKind.JUDGE_FOLLOW_UP
    prompt.contains("Prepare an oral viva") -> PromptKind.VIVA_QUESTIONS
    prompt.contains("co-pilot for school teachers") -> PromptKind.TEACHER_ANALOGY
    prompt.contains("outside the offline textbook pack") -> PromptKind.GENERAL_ANSWER
    prompt.contains("Use 40 to 70 words") -> PromptKind.GROUNDED_ANSWER
    prompt.contains("You asked the learner:") -> PromptKind.SOCRATIC_FEEDBACK
    else -> PromptKind.DOUBT
}

/**
 * Scriptable LLM. By default it behaves like the offline RAG engine: it is not generative and
 * it streams the grounded block of the prompt word by word. Set [script] to stream something
 * else for every prompt, or [replies] to answer each kind of prompt with its own fragments.
 */
class FakeLlmEngine : LlmEngine {
    override var engineLabel: String = "Offline RAG"

    /** True makes this a real model for the orchestrator; false is the offline fallback. */
    override var isGenerative: Boolean = false

    override var supportsAudio: Boolean = false

    /** Behave like a loaded Gemma: generative, with the LiteRT-LM label. */
    fun becomeGenerative() {
        isGenerative = true
        engineLabel = "LiteRT-LM"
    }

    /** The engine retired its model after a failure: the offline fallback from now on. */
    fun retireModel() {
        isGenerative = false
        supportsAudio = false
        engineLabel = "Offline RAG"
    }

    var initResult: Result<Unit> = Result.success(Unit)
    var initFailure: Throwable? = null
    var initializeCount = 0

    /** When set, [initialize] suspends until it completes: a model that is still loading. */
    var initGate: CompletableDeferred<Unit>? = null

    /** Fragments to emit instead of the grounded block, whatever the prompt. */
    var script: List<String>? = null

    /** Fragments to emit for one kind of prompt. [script] wins when both are set. */
    val replies = mutableMapOf<PromptKind, List<String>>()

    /** Called at the start of every generation, before the first fragment. */
    var onGenerate: (PromptKind) -> Unit = {}
    var tokenDelayMs = 10L

    /** Throw [failure] instead of emitting the fragment with this index. */
    var failAtToken: Int? = null
    var failure: Throwable = IllegalStateException("llm exploded")

    val prompts = mutableListOf<String>()

    /** The kind of every prompt in [prompts], in the same order. */
    val promptKinds = mutableListOf<PromptKind>()
    val maxTokensSeen = mutableListOf<Int>()
    var emittedTokens = 0
    var completedStreams = 0
    var cancelledStreams = 0
    var cancelCount = 0
    var trimCount = 0
    var closeCount = 0

    override suspend fun initialize(): Result<Unit> {
        initializeCount++
        initGate?.await()
        initFailure?.let { throw it }
        return initResult
    }

    /** Answer prompts of [kind] with [text], one word per fragment, the way a model streams. */
    fun reply(kind: PromptKind, text: String) {
        replies[kind] = wordFragments(text)
    }

    /** The last prompt of [kind] that was sent, or null. */
    fun lastPrompt(kind: PromptKind): String? =
        prompts.withIndex().lastOrNull { promptKinds[it.index] == kind }?.value

    fun count(kind: PromptKind): Int = promptKinds.count { it == kind }

    override fun generateStream(prompt: String, maxTokens: Int): Flow<String> = flow {
        val kind = promptKindOf(prompt)
        prompts += prompt
        promptKinds += kind
        maxTokensSeen += maxTokens
        onGenerate(kind)
        val fragments = script
            ?: replies[kind]
            ?: wordFragments(LlmPromptProtocol.extractGrounded(prompt).orEmpty())
        try {
            fragments.forEachIndexed { index, fragment ->
                if (failAtToken == index) throw failure
                delay(tokenDelayMs)
                emit(fragment)
                emittedTokens++
            }
            completedStreams++
        } catch (c: CancellationException) {
            cancelledStreams++
            throw c
        }
    }

    override fun cancelCurrentGeneration() {
        cancelCount++
    }

    override fun onTrimMemory() {
        trimCount++
    }

    override fun close() {
        closeCount++
    }

    private fun wordFragments(text: String): List<String> =
        text.split(' ').filter { it.isNotEmpty() }.map { "$it " }
}

/**
 * Stands in for the NCERT pack: [on] registers the passages a query containing a fragment
 * finds. Ready by default, with [stats] saying so.
 */
class FakeKnowledgeRepository(
    var stats: KnowledgeStats = KnowledgeStats(available = true, books = 2, chapters = 24, chunks = 480),
) : KnowledgeRepository {
    var statsFailure: Throwable? = null
    var searchFailure: Throwable? = null
    var statsCount = 0

    /** Every search in order. */
    val queries = mutableListOf<String>()
    val gradeHints = mutableListOf<Int?>()
    val limits = mutableListOf<Int>()

    private val lookup = mutableListOf<Pair<String, List<Passage>>>()

    /** A query containing [fragment] (lower-case) finds [passages], best first. */
    fun on(fragment: String, vararg passages: Passage) {
        lookup += fragment.lowercase() to passages.toList()
    }

    override suspend fun stats(): KnowledgeStats {
        statsCount++
        statsFailure?.let { throw it }
        return stats
    }

    override suspend fun search(query: String, gradeHint: Int?, limit: Int): List<Passage> {
        queries += query
        gradeHints += gradeHint
        limits += limit
        searchFailure?.let { throw it }
        val text = query.lowercase()
        return lookup.firstOrNull { (fragment, _) -> text.contains(fragment) }?.second.orEmpty().take(limit)
    }

    companion object {
        val SOUND_PITCH = Passage(
            text = "The pitch of a sound depends on its frequency. A sound of higher frequency has a " +
                "higher pitch. Objects that vibrate faster produce sounds of higher pitch. " +
                "The loudness of a sound depends on its amplitude.",
            grade = 9,
            subject = "Science",
            book = "Science",
            chapter = 11,
            chapterTitle = "Sound",
            language = "en",
            score = 9.4,
        )

        val SOUND_MEDIUM = Passage(
            text = "Sound needs a material medium to travel. It cannot travel through vacuum. " +
                "Sound travels fastest in solids and slowest in gases.",
            grade = 9,
            subject = "Science",
            book = "Science",
            chapter = 11,
            chapterTitle = "Sound",
            language = "en",
            score = 7.1,
        )

        val SOUND_CLASS_8 = Passage(
            text = "Sound is produced by vibrating objects. In human beings the sound is produced " +
                "by the voice box or the larynx.",
            grade = 8,
            subject = "Science",
            book = "Science",
            chapter = 10,
            chapterTitle = "Sound",
            language = "en",
            score = 5.3,
        )

        val CONSTITUTION = Passage(
            text = "The Constitution of India came into effect on 26 January 1950. " +
                "It lays down the framework of the government. It guarantees fundamental rights.",
            grade = 8,
            subject = "Social Science",
            book = "Social and Political Life",
            chapter = 1,
            chapterTitle = "The Indian Constitution",
            language = "en",
            score = 6.0,
        )

        /** The citations [Passage.citation] builds for the passages above. */
        const val SOUND_9_CITATION = "NCERT Class 9 Science · Ch 11 Sound"
        const val SOUND_8_CITATION = "NCERT Class 8 Science · Ch 10 Sound"
        const val CONSTITUTION_CITATION = "NCERT Class 8 Social Science · Ch 1 The Indian Constitution"
    }
}

/**
 * Records everything handed to it. Speech "plays" for [speechMs] of virtual time, or until
 * [finishSpeaking] / [stop] when [speechMs] is negative.
 */
class FakeTtsEngine : TtsEngine, TtsProgress {
    private val speaking = MutableStateFlow(false)
    override val isSpeaking: StateFlow<Boolean> = speaking

    /** Progress (docs/REVAMP_SPEC.md §7.1): the test sets it with [emitChunk]. */
    private val chunk = MutableStateFlow<SpokenChunk?>(null)
    override val spokenChunk: StateFlow<SpokenChunk?> = chunk

    /** Languages with no installed voice, for [hasVoice]. */
    val voiceless = mutableSetOf<AppLanguage>()

    override fun hasVoice(language: AppLanguage): Boolean = language !in voiceless

    /** Report that the engine started speaking [text] as chunk [index] of the response. */
    fun emitChunk(index: Int, text: String) {
        chunk.value = SpokenChunk(index, text)
    }

    var initResult: Result<Unit> = Result.success(Unit)
    var initializeCount = 0

    /** Virtual duration of [awaitIdle]; negative means "until the test says so". */
    var speechMs = 200L

    /** Every call in order: "speak:<text>", "token:<fragment>", "flush", "stop", "chime". */
    val calls = mutableListOf<String>()
    val spoken = mutableListOf<String>()
    val tokens = mutableListOf<String>()
    val speeds = mutableListOf<Float>()
    val languages = mutableListOf<AppLanguage>()
    var flushCount = 0
    var stopCount = 0
    var chimeCount = 0
    var closeCount = 0

    var onStop: () -> Unit = {}
    var speakFailure: Throwable? = null

    /** Everything streamed through [appendToken], concatenated. */
    val streamedText: String get() = tokens.joinToString("")

    override suspend fun initialize(): Result<Unit> {
        initializeCount++
        return initResult
    }

    override fun setLanguage(language: AppLanguage) {
        languages += language
    }

    override fun setSpeed(rate: Float) {
        speeds += rate
    }

    override fun speak(text: String) {
        speakFailure?.let { throw it }
        calls += "speak:$text"
        spoken += text
        speaking.value = true
    }

    override fun appendToken(token: String) {
        calls += "token:$token"
        tokens += token
        speaking.value = true
    }

    override fun flush() {
        calls += "flush"
        flushCount++
    }

    override suspend fun awaitIdle() {
        if (!speaking.value) return
        if (speechMs < 0) {
            speaking.first { !it }
        } else {
            withTimeoutOrNull(speechMs) { speaking.first { !it } }
            speaking.value = false
        }
    }

    fun finishSpeaking() {
        speaking.value = false
    }

    override fun stop() {
        calls += "stop"
        stopCount++
        onStop()
        speaking.value = false
        chunk.value = null
    }

    override fun playListenChime() {
        calls += "chime"
        chimeCount++
    }

    override fun close() {
        closeCount++
    }
}

/** Three small topics and a keyword lookup standing in for alias map + FTS. */
class FakeCurriculumRepository : CurriculumRepository {
    val seeded = CompletableDeferred(Unit)
    var seedGate: CompletableDeferred<Unit>? = null
    var seedFailure: Throwable? = null
    var findFailure: Throwable? = null
    var randomTopicId: String = OHMS_LAW.id
    val queries = mutableListOf<String>()
    var randomCount = 0

    private val topics = listOf(OHMS_LAW, PHOTOSYNTHESIS, PYTHAGORAS)

    /** Lower-case fragments that resolve to a topic, the way an alias or a keyword hit would. */
    private val lookup = listOf(
        "ohm" to OHMS_LAW,
        "current" to OHMS_LAW,
        "resistance" to OHMS_LAW,
        "photosynthesis" to PHOTOSYNTHESIS,
        "paudhe" to PHOTOSYNTHESIS,
        "pythagoras" to PYTHAGORAS,
        "hypotenuse" to PYTHAGORAS,
        // An over-eager full-text match on a generic word.
        "formula" to OHMS_LAW,
    )

    override suspend fun awaitSeeded() {
        seedFailure?.let { throw it }
        (seedGate ?: seeded).await()
    }

    override suspend fun findTopic(query: String): Topic? {
        queries += query
        findFailure?.let { throw it }
        val text = query.lowercase().replace("'", "")
        return lookup.firstOrNull { (fragment, _) -> text.contains(fragment) }?.second
    }

    override suspend fun getTopic(id: String): Topic? = topics.firstOrNull { it.id == id }

    override suspend fun randomTopic(): Topic {
        randomCount++
        return topics.first { it.id == randomTopicId }
    }

    override suspend fun allTitles(): List<String> = topics.map { it.title }

    companion object {
        val OHMS_LAW = Topic(
            id = "ohms_law",
            grade = "9/10",
            subject = "Science",
            title = "Ohm's Law",
            keywords = "ohm ohms law voltage current resistance",
            hinglishExplanation = "Ohm's Law kehta hai ki voltage, current aur resistance ka rishta " +
                "V = I × R hota hai. Paani ke pipe ko socho. Voltage pressure hai, current bahav.",
            socraticQuestion = "Ab batao, agar resistance double ho jaye toh current badhega ya kam hoga?",
            socraticExpectedKeywords = listOf("kam", "decrease", "aadha", "half", "ghat"),
            socraticPraise = "Bilkul sahi! Current aadha ho jayega. Ek numerical example karein?",
            socraticCorrection = "Koi baat nahi. Resistance badhne par current kam hota hai.",
            vivaQuestions = listOf(
                VivaQuestion("Voltage ki unit kya hai?", listOf("volt"), "Volt"),
                VivaQuestion("Current ki unit kya hai?", listOf("ampere", "amp"), "Ampere"),
                VivaQuestion("Resistance ki unit kya hai?", listOf("ohm"), "Ohm."),
            ),
            teacherAnalogy = "Gaon ki nahar socho. Paani ka dabav voltage hai. " +
                "Bachchon se poochiye: nahar patli ho toh kya hoga? Aur dabav badhe toh?",
        )

        val PHOTOSYNTHESIS = Topic(
            id = "photosynthesis",
            grade = "7/10",
            subject = "Science",
            title = "Photosynthesis",
            keywords = "photosynthesis paudhe chlorophyll sunlight",
            hinglishExplanation = "Photosynthesis mein paudhe dhoop, paani aur carbon dioxide se " +
                "apna khana banate hain. Patte rasoi ki tarah kaam karte hain.",
            socraticQuestion = "Ab batao, paudhe khana banate waqt kaunsi gas chhodte hain?",
            socraticExpectedKeywords = listOf("oxygen", "o2"),
            socraticPraise = "Shabash! Paudhe oxygen chhodte hain.",
            socraticCorrection = "Thoda sochiye. Paudhe oxygen chhodte hain.",
            vivaQuestions = listOf(
                VivaQuestion("Patton ka hara rang kis se aata hai?", listOf("chlorophyll"), "Chlorophyll se"),
                VivaQuestion("Paudhe kaunsi gas lete hain?", listOf("carbon dioxide", "co2"), "Carbon dioxide"),
                VivaQuestion("Paudhe kaunsi gas chhodte hain?", listOf("oxygen"), "Oxygen"),
            ),
            teacherAnalogy = "Rasoi socho. Dhoop chulha hai, jadein paani laati hain aur patte khana " +
                "pakate hain. Bachchon se poochiye: chulha na ho toh? Aur paani na mile toh?",
        )

        val PYTHAGORAS = Topic(
            id = "pythagoras_theorem",
            grade = "7/10",
            subject = "Math",
            title = "Pythagoras Theorem",
            keywords = "pythagoras hypotenuse right triangle",
            hinglishExplanation = "Pythagoras Theorem kehta hai ki samkon tribhuj mein hypotenuse ka " +
                "varg baaki do bhujaon ke varg ke jod ke barabar hota hai.",
            socraticQuestion = "Ab batao, 3 aur 4 bhuja wale samkon tribhuj ka hypotenuse kitna hoga?",
            socraticExpectedKeywords = listOf("5", "paanch", "five"),
            socraticPraise = "Bahut badhiya! Hypotenuse 5 hoga.",
            socraticCorrection = "Koi baat nahi. 9 aur 16 ka jod 25 hai, toh hypotenuse 5 hoga.",
            vivaQuestions = emptyList(),
            teacherAnalogy = "Khet ke kone se seedhi lagane ka example dijiye.",
        )
    }
}
