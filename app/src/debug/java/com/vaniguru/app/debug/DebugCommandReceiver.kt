package com.vaniguru.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.vaniguru.app.VaniGuruApplication
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.VoiceOrchestrator
import com.vaniguru.app.session.ClearReason
import com.vaniguru.app.session.MicOutcome
import com.vaniguru.app.util.KeyValueArgs
import com.vaniguru.app.engine.stt.SherpaModels
import com.vaniguru.app.engine.stt.SherpaOnnxSttEngine
import com.vaniguru.app.engine.stt.SherpaTranscriber
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * CONTRACT FILE — owned by the foundation. Debug builds only (docs/KRD.md §8.5).
 *
 *   adb shell am broadcast -n com.vaniguru.app/.debug.DebugCommandReceiver \
 *       --es cmd inject --es arg "Class 9 Science, Ohm's law samjhao."
 *
 * onReceive runs on the main thread, which is where VoiceController expects to be called.
 */
class DebugCommandReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? VaniGuruApplication ?: return
        val controller = app.container.voiceController
        val cmd = intent.getStringExtra("cmd").orEmpty()
        val arg = intent.getStringExtra("arg").orEmpty()
        // An injected utterance may be a viva name (PM ruling V-11: never in a log line): its length only.
        if (cmd == "inject") Log.d(TAG, "DEBUG cmd=$cmd chars=${arg.length}") else Log.d(TAG, "DEBUG cmd=$cmd arg=\"$arg\"")

        try {
            when (cmd) {
                "inject" -> controller.injectTranscript(arg)
                "mic" -> controller.onMicPressed()
                "mic_release" -> controller.onMicReleased()
                "viva" -> controller.startViva()
                "slow" -> controller.toggleSlowSpeech()
                "repeat" -> controller.repeatLast()
                "mode" -> controller.setMode(AppMode.valueOf(arg.uppercase()))
                "lang" -> setLanguage(app, AppLanguage.valueOf(arg.trim().trim('\'', '"').uppercase()))
                // docs/REVAMP_SPEC.md §00.10.4: the viva intake, as the card's taps.
                "viva_pick" -> controller.chooseVivaOption(arg.trim().trim('\'', '"'))
                "viva_cancel" -> controller.cancelViva()
                "tts_voices" -> logVoices(app)
                "llm_reload" -> reloadModel(app, arg)
                "noise" -> controller.simulateNoiseError()
                "trim" -> controller.onTrimMemory()
                "perm_denied" -> controller.onMicPermissionDenied()
                "transcribe" -> transcribeFile(app, arg)
                "sherpa" -> sherpaFile(app, arg, intent.getStringExtra("lang"))
                "prompt" -> runPromptFile(app, arg)
                "session" -> startSession(app, arg)
                "new_session" -> app.container.sessionManager.newSession(source = "debug")
                "end_session" -> app.container.sessionManager.end(ClearReason.DEBUG)
                "chain" -> (controller as? VoiceOrchestrator)?.dumpChain()
                "bg_timeout" -> setBackgroundTimeout(app, arg)
                "output" -> setOutput(app, arg)
                "voiceless" -> setVoiceless(app, arg)
                // docs/VOICE_PLAN.md: switch a speed change off/on for an A/B run (RAM only).
                "flag" -> setFlag(arg)
                "flags" -> Log.d(TAG, "SMOKE flags ${com.vaniguru.app.domain.VoiceFlags.describe()}")
                "profile" -> setProfile(app, arg)
                "mem" -> logMemory(app)
                "endpoint" -> endpointFile(app, arg, intent.getStringExtra("ms"))
                "tts_file" -> ttsFile(app, arg, intent.getStringExtra("out").orEmpty(), intent.getStringExtra("lang"))
                // docs/LESSON_SPEC.md: start a lesson (words or a chapter option id) and its buttons.
                "lesson" -> controller.startLesson(arg.trim().trim('\'', '"').ifEmpty { null })
                "lesson_action" -> controller.lessonAction(
                    com.vaniguru.app.domain.lesson.LessonAction.valueOf(arg.trim().trim('\'', '"').uppercase()),
                )
                else -> Log.w(TAG, "DEBUG unknown cmd=$cmd")
            }
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "DEBUG bad arg for cmd=$cmd: $arg")
        }
    }

    /**
     * Runs a WAV file (16 kHz mono 16-bit, readable by the app) through the model's audio
     * encoder and feeds the transcript in as if it had been spoken. Lets the smoke test cover
     * real speech recognition without a microphone.
     */
    private fun transcribeFile(app: VaniGuruApplication, path: String) {
        val container = app.container
        container.appScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { File(path).readBytes() } }
                .mapCatching { wav -> container.llmEngine.transcribe(wav, "Hindi or Hinglish").getOrThrow() }
            result.onSuccess { text ->
                Log.d(TAG, "SMOKE stt.transcript text=\"$text\"")
                container.voiceController.injectTranscript(text)
            }.onFailure { error ->
                Log.w(TAG, "SMOKE stt.transcript.failed ${error.javaClass.simpleName}: ${error.message}")
            }
        }
    }

    /**
     * Prompt tuning aid: sends the text of a file readable by the app to the model as it stands
     * and logs the raw reply as `PROMPT out="…"`. Nothing is shown or spoken. The argument is
     * `<path>` or `<path>|<maxTokens>`.
     */
    private fun runPromptFile(app: VaniGuruApplication, arg: String) {
        val container = app.container
        val path = arg.substringBefore('|')
        val maxTokens = arg.substringAfter('|', "").toIntOrNull() ?: DEFAULT_PROMPT_TOKENS
        container.appScope.launch {
            val startedAt = System.nanoTime()
            val result = withContext(Dispatchers.IO) { runCatching { File(path).readText() } }
                .mapCatching { prompt ->
                    val reply = StringBuilder()
                    container.llmEngine.generateStream(prompt, maxTokens).collect { reply.append(it) }
                    reply.toString()
                }
            val ms = (System.nanoTime() - startedAt) / 1_000_000
            result.onSuccess { text ->
                Log.d(TAG, "PROMPT ms=$ms out=\"${text.replace('\n', '⏎')}\"")
            }.onFailure { error ->
                Log.w(TAG, "PROMPT failed ${error.javaClass.simpleName}: ${error.message}")
            }
        }
    }

    /**
     * Runs a 16 kHz mono 16-bit WAV file through the real Sherpa-ONNX path (Silero VAD +
     * IndicConformer, docs/KRD.md §12), logs `SMOKE stt.sherpa text="…"` and injects the
     * transcript. Optional extra `--es lang TAMIL` picks the model; default HINDI.
     */
    private fun sherpaFile(app: VaniGuruApplication, path: String, lang: String?) {
        val container = app.container
        val language = runCatching { AppLanguage.valueOf((lang ?: "HINDI").uppercase()) }.getOrDefault(AppLanguage.HINDI)
        container.appScope.launch {
            val pcm = withContext(Dispatchers.IO) { runCatching { wavToPcm(File(path).readBytes()) } }.getOrNull()
            if (pcm == null) {
                Log.w(TAG, "SMOKE stt.sherpa.failed unreadable $path")
                return@launch
            }
            val transcriber = SherpaTranscriber(SherpaModels(SherpaOnnxSttEngine.root(app)), container.logger)
            try {
                transcriber.transcribe(pcm, language)
                    .onSuccess { text ->
                        Log.d(TAG, "SMOKE stt.sherpa text=\"$text\"")
                        if (text.isNotBlank()) container.voiceController.injectTranscript(text)
                    }
                    .onFailure { Log.w(TAG, "SMOKE stt.sherpa.failed ${it.javaClass.simpleName}: ${it.message}") }
            } finally {
                transcriber.close()
            }
        }
    }

    // --- Guest sessions (docs/REVAMP_SPEC.md §0.8.5). Options travel as key=value in `arg`. ---

    /**
     * `session "lang=HINGLISH role=STUDENT"`: completes the start flow in RAM, as if L and R were
     * tapped (the mic as it is), from any route, and enters Main with the first greeting. Logs
     * `SMOKE session.start … source=debug`. Nothing is written.
     */
    private fun startSession(app: VaniGuruApplication, arg: String) {
        val options = KeyValueArgs.parse(arg)
        val language = AppLanguage.valueOf((options["lang"] ?: "HINGLISH").uppercase())
        val role = AppMode.valueOf((options["role"] ?: "STUDENT").uppercase())
        val container = app.container
        val mic = if (container.micGranted()) MicOutcome.GRANTED else MicOutcome.DENIED
        container.sessionManager.start(language, role, mic, source = "debug")
    }

    /** `bg_timeout <ms>|default`: the background timeout, in RAM only (debug builds). */
    private fun setBackgroundTimeout(app: VaniGuruApplication, arg: String) {
        val value = arg.trim().trim('\'', '"')
        val ms = if (value.equals("default", ignoreCase = true)) null else value.toLongOrNull()
            ?: throw IllegalArgumentException("bg_timeout=$arg")
        app.container.sessionManager.setDebugTimeout(ms)
    }

    /** `output text|voice`: the Settings "Jawab kaise" choice (§5.7), for this session like a tap. */
    private fun setOutput(app: VaniGuruApplication, arg: String) {
        val textOnly = when (arg.trim().trim('\'', '"').lowercase()) {
            "text" -> true
            "voice" -> false
            else -> throw IllegalArgumentException("output=$arg")
        }
        app.container.sessionManager.changeOutputMode(textOnly)
    }

    /**
     * `voiceless TAMIL,HINDI` (or `voiceless none`): treats those languages as having no TTS voice,
     * so the O-9 fallback can be shown on an emulator that has every voice. Not persisted.
     */
    private fun setVoiceless(app: VaniGuruApplication, arg: String) {
        val names = arg.trim().trim('\'', '"').split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() && it != "NONE" }
        app.container.outputModes.debugVoiceless = names.map { AppLanguage.valueOf(it) }.toSet()
        Log.d(TAG, "SMOKE output.voiceless langs=${names.joinToString(",").ifEmpty { "none" }}")
    }

    /**
     * `lang <CODE>` (any of the 14): the session's language, as the Settings list would set it,
     * plus `lang.selected … source=debug`.
     */
    private fun setLanguage(app: VaniGuruApplication, language: AppLanguage) {
        val container = app.container
        if (container.sessionManager.current.value != null) {
            container.sessionManager.changeLanguage(language)
        } else {
            container.voiceController.setLanguage(language)
        }
        Log.d(TAG, "SMOKE lang.selected lang=${language.name} ${container.describeLanguage(language)} source=debug")
    }

    /**
     * `llm_reload audio=false|true` (docs/REVAMP_SPEC.md §00.9, E3): writes or removes the
     * `models/audio` flag and ends the process, so the next launch loads the model that way.
     * Debug builds only; the session ends with the process, as any process death does.
     */
    private fun reloadModel(app: VaniGuruApplication, arg: String) {
        val audio = KeyValueArgs.parse(arg)["audio"]?.lowercase() != "false"
        val flag = File(File(app.filesDir, com.vaniguru.app.engine.llm.LlmEngineFactory.MODELS_DIR_NAME), com.vaniguru.app.engine.llm.LlmEngineFactory.AUDIO_FILE)
        if (audio) flag.delete() else flag.writeText("off")
        Log.d(TAG, "SMOKE llm.reload audio=$audio (restart the app)")
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    /** `tts_voices`: `lang.voice lang=<CODE> installed=<true|false>` for every language (§00.10.4). */
    private fun logVoices(app: VaniGuruApplication) {
        val progress = app.container.ttsProgress
        for (language in com.vaniguru.app.domain.Languages.ORDER) {
            Log.d(TAG, "SMOKE lang.voice lang=${language.name} installed=${progress.hasVoice(language)}")
        }
    }

    /**
     * `endpoint <wav> [--es ms 800]` (VOICE_PLAN A3 slow-speaker check): runs a 16 kHz WAV through
     * the capture endpointer with the real Silero VAD in 50 ms frames, as the microphone would
     * deliver it, and logs `stt.endpoint_sim end_ms= last_speech_ms= truncated=<0|1>`. Truncated
     * means the endpoint fired before the last speech in the clip.
     */
    private fun endpointFile(app: VaniGuruApplication, path: String, msExtra: String?) {
        val container = app.container
        val endMs = msExtra?.toLongOrNull() ?: com.vaniguru.app.engine.stt.VadEndpointer.END_SILENCE_MS
        container.appScope.launch(Dispatchers.Default) {
            val pcm = withContext(Dispatchers.IO) { runCatching { wavToPcm(File(path).readBytes()) } }.getOrNull()
            if (pcm == null) {
                Log.w(TAG, "SMOKE stt.endpoint_sim.failed unreadable $path")
                return@launch
            }
            val transcriber = SherpaTranscriber(SherpaModels(SherpaOnnxSttEngine.root(app)), container.logger)
            try {
                val probe = transcriber.vadProbe() ?: run {
                    Log.w(TAG, "SMOKE stt.endpoint_sim.failed no VAD")
                    return@launch
                }
                // The last speech window, from a separate pass with the same model.
                var lastSpeech = -1L
                val window = FloatArray(com.vaniguru.app.engine.stt.VadEndpointer.WINDOW)
                probe.reset()
                var i = 0
                while (i + window.size <= pcm.size) {
                    for (j in window.indices) window[j] = pcm[i + j] / 32768f
                    if (probe.probability(window) >= com.vaniguru.app.engine.stt.VadEndpointer.SPEECH_PROB) {
                        lastSpeech = (i + window.size) * 1000L / 16_000
                    }
                    i += window.size
                }
                val endpointer = com.vaniguru.app.engine.stt.VadEndpointer(probe, endMs).also { it.reset() }
                val frame = 800
                var offset = 0
                var endAt = -1L
                while (offset < pcm.size) {
                    val n = minOf(frame, pcm.size - offset)
                    if (endpointer.accept(pcm.copyOfRange(offset, offset + n), n)) {
                        endAt = (offset + n) * 1000L / 16_000
                        break
                    }
                    offset += n
                }
                val truncated = endAt in 0 until lastSpeech
                Log.d(TAG, "SMOKE stt.endpoint_sim end_ms=$endAt last_speech_ms=$lastSpeech truncated=${if (truncated) 1 else 0} wait_ms=$endMs file=${File(path).name}")
            } finally {
                transcriber.close()
            }
        }
    }

    /**
     * `tts_file "<piece 1>||<piece 2>||…" --es out <dir> [--es lang hi-IN]` (PM rule V-3, owner veto
     * of A1): synthesises each piece as its own utterance with the phone's TTS, exactly as the app
     * queues them, into `<dir>/piece-<i>.wav`, and logs `SMOKE tts.file n=<pieces>` when done.
     * The host joins them into one clip. Nothing is spoken aloud.
     */
    private fun ttsFile(app: VaniGuruApplication, arg: String, outDir: String, lang: String?) {
        val pieces = arg.split("||").map { it.trim() }.filter { it.isNotEmpty() }
        val dir = File(outDir.ifEmpty { File(app.filesDir, "debug/tts").path }).apply { mkdirs() }
        var tts: android.speech.tts.TextToSpeech? = null
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        tts = android.speech.tts.TextToSpeech(app) { status ->
            val engine = tts ?: return@TextToSpeech
            if (status != android.speech.tts.TextToSpeech.SUCCESS) {
                Log.w(TAG, "SMOKE tts.file.failed init=$status")
                return@TextToSpeech
            }
            engine.language = java.util.Locale.forLanguageTag(lang ?: "hi-IN")
            engine.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) {
                    if (done.incrementAndGet() == pieces.size) {
                        Log.d(TAG, "SMOKE tts.file n=${pieces.size} dir=${dir.path}")
                        engine.shutdown()
                    }
                }
                @Deprecated("old API") override fun onError(id: String?) {
                    Log.w(TAG, "SMOKE tts.file.failed id=$id")
                }
            })
            pieces.forEachIndexed { i, piece ->
                engine.synthesizeToFile(piece, null, File(dir, "piece-$i.wav"), "piece-$i")
            }
        }
    }

    /** `flag <name> on|off` (names in VoiceFlags.set). */
    private fun setFlag(arg: String) {
        val parts = arg.trim().trim('\'', '"').split(Regex("\\s+"))
        val name = parts.getOrNull(0).orEmpty()
        val on = parts.getOrNull(1)?.lowercase() in setOf("on", "1", "true")
        if (!com.vaniguru.app.domain.VoiceFlags.set(name, on)) throw IllegalArgumentException("flag=$arg")
        Log.d(TAG, "SMOKE flags ${com.vaniguru.app.domain.VoiceFlags.describe()}")
    }

    /**
     * `profile lowram|default` (PM ruling V-7): writes or removes `models/profile` and ends the
     * process, so the next launch loads the model that way. Debug builds only.
     */
    private fun setProfile(app: VaniGuruApplication, arg: String) {
        val low = arg.trim().trim('\'', '"').lowercase() == "lowram"
        val dir = File(app.filesDir, com.vaniguru.app.engine.llm.LlmEngineFactory.MODELS_DIR_NAME)
        val flag = File(dir, com.vaniguru.app.engine.llm.LlmEngineFactory.PROFILE_FILE)
        if (low) flag.writeText("lowram") else flag.delete()
        Log.d(TAG, "SMOKE profile lowram=$low (restart the app)")
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    /** `mem`: `mem.pss kb= java_kb= native_kb= graphics_kb= threads=` (VOICE_PLAN D2, C4 soak). */
    private fun logMemory(app: VaniGuruApplication) {
        val info = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(info)
        val stats = info.memoryStats
        val threads = File("/proc/self/task").list()?.size ?: -1
        val fds = File("/proc/self/fd").list()?.size ?: -1
        Log.d(
            TAG,
            "SMOKE mem.pss kb=${info.totalPss} java_kb=${stats["summary.java-heap"]} native_kb=${stats["summary.native-heap"]} " +
                "graphics_kb=${stats["summary.graphics"]} threads=$threads fds=$fds",
        )
    }

    /** The PCM samples of a canonical 44-byte-header WAV (what afconvert writes). */
    private fun wavToPcm(bytes: ByteArray): ShortArray {
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = (bytes[offset + 4].toInt() and 0xff) or ((bytes[offset + 5].toInt() and 0xff) shl 8) or
                ((bytes[offset + 6].toInt() and 0xff) shl 16) or ((bytes[offset + 7].toInt() and 0xff) shl 24)
            if (id == "data") {
                val start = offset + 8
                val end = minOf(bytes.size, start + size)
                return ShortArray((end - start) / 2) { i ->
                    ((bytes[start + 2 * i].toInt() and 0xff) or (bytes[start + 2 * i + 1].toInt() shl 8)).toShort()
                }
            }
            offset += 8 + size + (size and 1)
        }
        error("no data chunk")
    }

    private companion object {
        const val DEFAULT_PROMPT_TOKENS = 128
        const val TAG = "VaniGuru"
    }
}
