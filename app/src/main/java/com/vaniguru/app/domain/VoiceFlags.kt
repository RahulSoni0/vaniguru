package com.vaniguru.app.domain

/**
 * Switches for the docs/VOICE_PLAN.md speed changes, so each can be turned off on a device with
 * `dbg flag <name> on|off` (debug builds) and measured against the old path. RAM only, never
 * persisted; a process restart brings back these defaults.
 *
 * Defaults follow the PM's rulings (PM_REVIEW V-2..V-7): A1, A2, A3, A6 and A7 are on once their
 * keep gates pass; A5 (answer cache) is off except for the English UI after its match gate;
 * the low-RAM profile is reachable only from `dbg profile lowram`.
 */
object VoiceFlags {
    /** A1: first spoken chunk at a clause or the 8-word cap. */
    @Volatile var firstChunk: Boolean = true

    /**
     * A2: fixed instruction as a prefilled preface, cloned per request. Off by default: on the
     * Galaxy S9+ GPU the clone is ~1 ms but the per-turn prefill on top of the preface took
     * 4.7-6.2 s, slower than prefilling the whole prompt (docs/SPEED_REPORT.md). Kept behind
     * `dbg flag a2 on` for other GPUs.
     */
    @Volatile var prefaceClone: Boolean = false

    /** A3: Silero VAD endpoint during capture (0.8 s; 1.2 s in viva and lessons). */
    @Volatile var vadEndpoint: Boolean = true

    /** A6: load the language's ASR model when the language is picked. */
    @Volatile var asrPreload: Boolean = true

    /** A7: the best sentences of the passage instead of its head. */
    @Volatile var smallPrefill: Boolean = true

    /** A5: precomputed answers (pack table `answer_cache`). Default: English UI only (V-4). */
    @Volatile var answerCache: Boolean = false

    /** A5 for the English UI, on after the 50 + 20 match gate passed (V-4). */
    @Volatile var answerCacheEnglish: Boolean = true

    /** B3 low-RAM profile (V-7): debug only. */
    @Volatile var lowRam: Boolean = false

    fun set(name: String, on: Boolean): Boolean {
        when (name) {
            "first_chunk", "a1" -> firstChunk = on
            "preface", "a2" -> prefaceClone = on
            "vad", "a3" -> vadEndpoint = on
            "asr_preload", "a6" -> asrPreload = on
            "small_prefill", "a7" -> smallPrefill = on
            "cache", "a5" -> answerCache = on
            "cache_en" -> answerCacheEnglish = on
            "lowram" -> lowRam = on
            else -> return false
        }
        return true
    }

    fun describe(): String =
        "a1=${on(firstChunk)} a2=${on(prefaceClone)} a3=${on(vadEndpoint)} a6=${on(asrPreload)} " +
            "a7=${on(smallPrefill)} a5=${on(answerCache)} a5_en=${on(answerCacheEnglish)} lowram=${on(lowRam)}"

    private fun on(value: Boolean) = if (value) 1 else 0

    /** Unit tests start from the defaults. */
    fun reset() {
        firstChunk = true
        prefaceClone = false
        vadEndpoint = true
        asrPreload = true
        smallPrefill = true
        answerCache = false
        answerCacheEnglish = true
        lowRam = false
    }
}
