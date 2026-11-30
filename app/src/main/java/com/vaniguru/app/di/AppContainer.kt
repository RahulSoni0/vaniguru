package com.vaniguru.app.di

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.vaniguru.app.data.db.CurriculumDatabase
import com.vaniguru.app.data.device.DevicePrefs
import com.vaniguru.app.data.device.LegacyDataWiper
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.data.db.RoomCurriculumRepository
import com.vaniguru.app.data.ncert.NcertPackStore
import com.vaniguru.app.domain.ChapterCatalog
import com.vaniguru.app.domain.CurriculumRepository
import com.vaniguru.app.domain.KnowledgeRepository
import com.vaniguru.app.domain.VoiceController
import com.vaniguru.app.domain.VoiceOrchestrator
import com.vaniguru.app.engine.audio.AudioCaptureManager
import com.vaniguru.app.engine.llm.LlmEngine
import com.vaniguru.app.engine.llm.LlmEngineFactory
import com.vaniguru.app.engine.stt.SttEngine
import com.vaniguru.app.engine.stt.SttEngineFactory
import com.vaniguru.app.engine.tts.AndroidTtsEngine
import com.vaniguru.app.engine.tts.SwitchableTtsEngine
import com.vaniguru.app.engine.tts.TtsEngine
import com.vaniguru.app.engine.tts.TtsProgress
import com.vaniguru.app.session.OutputModes
import com.vaniguru.app.session.SessionManager
import com.vaniguru.app.util.AndroidVgLogger
import com.vaniguru.app.util.VgLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * CONTRACT FILE — owned by the foundation.
 *
 * Manual service locator (docs/KRD.md §8.2). Everything is lazy so nothing heavy runs in
 * Application.onCreate(), and nothing here touches the network.
 */
class AppContainer(context: Context) {
    private val appContext: Context = context.applicationContext

    val logger: VgLogger = AndroidVgLogger

    /** Main-immediate: SpeechRecognizer and TextToSpeech callbacks expect the main thread. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val database: CurriculumDatabase by lazy { CurriculumDatabase.build(appContext) }

    val curriculum: CurriculumRepository by lazy { RoomCurriculumRepository(database) }

    val audioCapture: AudioCaptureManager by lazy { AudioCaptureManager(appContext, logger) }

    /** NCERT class 6-12 pack at files/ncert/ncert_pack.db; reports unavailable when absent. */
    private val packStore: NcertPackStore by lazy { NcertPackStore(appContext, logger) }

    val knowledge: KnowledgeRepository get() = packStore

    /** The pack's chapters, for the viva intake (docs/REVAMP_SPEC.md §00.4.4). */
    val chapterCatalog: ChapterCatalog get() = packStore

    val llmEngine: LlmEngine by lazy { LlmEngineFactory.create(appContext, logger) }

    /** Takes the LLM so speech can be transcribed by the model's audio encoder when it has one. */
    val sttEngine: SttEngine by lazy {
        SttEngineFactory.create(appContext, audioCapture, llmEngine, logger)
    }

    /** The platform voice, wrapped for text-only mode (docs/REVAMP_SPEC.md §5.7). */
    val switchableTts: SwitchableTtsEngine by lazy {
        SwitchableTtsEngine(AndroidTtsEngine(appContext, logger))
    }

    val ttsEngine: TtsEngine get() = switchableTts

    /** Which sentence is being spoken, and which voices exist (docs/REVAMP_SPEC.md §7.1). */
    val ttsProgress: TtsProgress get() = switchableTts

    /** SharedPreferences `vaniguru_prefs` with one key, `mic_asked` (docs/REVAMP_SPEC.md §0.5). */
    val devicePrefs: DevicePrefs by lazy { DevicePrefs.create(appContext) }

    /** Deletes what an older build kept about learners; run on IO at every cold start (§0.5). */
    val legacyDataWiper: LegacyDataWiper by lazy {
        LegacyDataWiper(
            databaseExists = { appContext.getDatabasePath(LegacyDataWiper.LEARNER_DB).exists() },
            deleteDatabase = { appContext.deleteDatabase(LegacyDataWiper.LEARNER_DB) },
            removePrefs = { devicePrefs.removeAllExcept() },
            logger = logger,
        )
    }

    private val controllerLazy = lazy<VoiceController> {
        val controller = VoiceOrchestrator(
            stt = sttEngine,
            llm = llmEngine,
            tts = ttsEngine,
            curriculum = curriculum,
            knowledge = knowledge,
            scope = appScope,
            logger = logger,
            logAnswers = com.vaniguru.app.BuildConfig.DEBUG,
            logTranscripts = com.vaniguru.app.BuildConfig.DEBUG,
            chapters = chapterCatalog,
            autoListen = true,
            audioStarts = ttsProgress.spokenChunk,
            thermalStatus = ::thermalStatus,
        )
        outputModes.start(controller.state, appScope)
        controller
    }

    val voiceController: VoiceController by controllerLazy

    /** True while RECORD_AUDIO is granted (a one-time grant can expire in the background, R4). */
    fun micGranted(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** `PowerManager.getCurrentThermalStatus()` (API 29+), for `device.thermal` (docs/REVAMP_SPEC.md §00.9). */
    private fun thermalStatus(): Int? = runCatching {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return null
        (appContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).currentThermalStatus
    }.getOrNull()

    /**
     * `lang.selected` fields (§00.10.3): the TTS tag when an offline voice is installed, and the
     * speech path tried first.
     */
    fun describeLanguage(language: AppLanguage): String {
        val tts = if (ttsProgress.hasVoice(language)) language.ttsTags.first() else "none"
        val stt = com.vaniguru.app.domain.Languages.sttPath(
            language,
            sherpaInstalled = speechModelReady(language),
            modelHearsAudio = runCatching { llmEngine.supportsAudio }.getOrDefault(false),
        ).marker
        return "tts=$tts stt=$stt"
    }

    /** True when a Sherpa speech model for [language] is installed (the Settings status row, §4.3). */
    fun speechModelReady(language: com.vaniguru.app.domain.AppLanguage): Boolean =
        runCatching {
            com.vaniguru.app.engine.stt.SherpaModels(com.vaniguru.app.engine.stt.SherpaOnnxSttEngine.root(appContext))
                .supports(language)
        }.getOrDefault(false)

    /** The "no voice" notices shown in this session: RAM only, forgotten when it ends (§0.4). */
    private val noticesShown = mutableSetOf<AppLanguage>()

    /** Text-only, the no-voice fallback and Dobara-while-muted (docs/REVAMP_SPEC.md §5.7, O-9). */
    val outputModes: OutputModes by lazy {
        OutputModes(
            setMuted = { switchableTts.muted = it },
            speakOnce = { switchableTts.speakNextOnce() },
            hasVoice = { switchableTts.hasVoice(it) },
            noticeShown = { it in noticesShown },
            markNoticeShown = { noticesShown += it },
            logger = logger,
            forgetNotices = { noticesShown.clear() },
        )
    }

    /** True when media volume is 0, so speech would be inaudible (the §5.7 volume notice). */
    fun mediaVolumeZero(): Boolean = runCatching {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0
    }.getOrDefault(false)

    /** Guest sessions: start, "Naya session", the end rules and the 5-minute background rule (§0.4). */
    val sessionManager: SessionManager by lazy {
        SessionManager(
            controller = voiceController,
            logger = logger,
            scope = appScope,
            micGranted = ::micGranted,
            output = outputModes,
            answeredTurns = { (voiceController as? VoiceOrchestrator)?.answeredTurns ?: 0 },
            clock = { android.os.SystemClock.elapsedRealtime() },
            isDebugBuild = com.vaniguru.app.BuildConfig.DEBUG,
            describeLanguage = ::describeLanguage,
        )
    }

    /** Back on Main while thinking or speaking: the turn stops and nothing listens (§0.4). */
    fun stopTurn() {
        (voiceController as? VoiceOrchestrator)?.stopTurn()
    }

    /** Forwarded from Application.onTrimMemory(). A no-op until the controller exists. */
    fun onTrimMemory() {
        if (controllerLazy.isInitialized()) {
            voiceController.onTrimMemory()
        }
    }
}
