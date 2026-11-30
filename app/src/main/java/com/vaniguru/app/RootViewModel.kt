package com.vaniguru.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.VoiceController
import com.vaniguru.app.session.ClearReason
import com.vaniguru.app.session.SessionManager
import com.vaniguru.app.ui.onboarding.OnboardingResult
import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The app's screens (docs/REVAMP_SPEC.md §0.8.2). Navigation is this value plus `AnimatedContent`. */
sealed interface AppRoute {
    val name: String

    data object Onboarding : AppRoute { override val name = "Onboarding" }
    data object Main : AppRoute { override val name = "Main" }
}

/** One run of the start flow; a new [runId] gives the next run a fresh view model. */
data class OnboardingEntry(val runId: Int)

/**
 * The root of the app (docs/REVAMP_SPEC.md §0.3, §0.4): which screen shows, and the moves between
 * them. Every launch starts on the start flow, because nothing is remembered; completing it starts
 * a session through [SessionManager], and every session end goes back to it.
 *
 * `controller.prepare()` runs on every launch, so the model load hides behind the start flow.
 */
class RootViewModel(
    private val controller: VoiceController,
    private val session: SessionManager,
    private val logger: VgLogger,
) : ViewModel() {

    private val _route = MutableStateFlow<AppRoute>(AppRoute.Onboarding)
    val route: StateFlow<AppRoute> = _route.asStateFlow()

    private val _onboarding = MutableStateFlow(OnboardingEntry(runId = 0))
    val onboarding: StateFlow<OnboardingEntry> = _onboarding.asStateFlow()

    /** The live session: the top bar on Main. */
    val current = session.current

    private var committing = false

    init {
        controller.prepare()
        logger.smoke("route name=${AppRoute.Onboarding.name}")
        viewModelScope.launch {
            session.changes.collect { change ->
                when (change) {
                    is SessionManager.Change.Started -> setRoute(AppRoute.Main)
                    is SessionManager.Change.Ended -> startOnboarding()
                }
            }
        }
    }

    /** The start flow is done: a session starts and Main opens with the first greeting. */
    fun onOnboardingCommitted(result: OnboardingResult) {
        if (committing) return
        committing = true
        session.start(result.language, result.role, result.mic)
    }

    /** "Naya session" on Main or in Settings. */
    fun onNewSession() = session.newSession()

    /** Back out of Main (the second back, or the first with no answer on screen) or out of L. */
    fun onLeave() = session.end(ClearReason.BACK)

    // --- Settings (docs/REVAMP_SPEC.md §0.7): for this session only ----------------------------

    fun onSettingsLanguage(language: AppLanguage) = session.changeLanguage(language)

    fun onSettingsRole(role: AppMode) = session.changeRole(role)

    fun onSettingsSlowSpeech(on: Boolean) = session.changeSlowSpeech(on)

    /** Dock or card "Dheere". */
    fun onSlowSpeechToggled() = session.toggleSlowSpeech()

    /** "Jawab kaise": true for "Sirf Text" (§5.7). */
    fun onSettingsOutputMode(textOnly: Boolean) = session.changeOutputMode(textOnly)

    private fun startOnboarding() {
        committing = false
        _onboarding.value = OnboardingEntry(runId = _onboarding.value.runId + 1)
        setRoute(AppRoute.Onboarding)
    }

    private fun setRoute(route: AppRoute) {
        if (_route.value == route) return
        _route.value = route
        logger.smoke("route name=${route.name}")
    }

    companion object {
        fun factory(container: com.vaniguru.app.di.AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(RootViewModel::class.java)) {
                        "Unknown ViewModel class: ${modelClass.name}"
                    }
                    @Suppress("UNCHECKED_CAST")
                    return RootViewModel(
                        controller = container.voiceController,
                        session = container.sessionManager,
                        logger = container.logger,
                    ) as T
                }
            }
    }
}
