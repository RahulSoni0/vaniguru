package com.vaniguru.app

import android.app.Application
import android.content.ComponentCallbacks2
import com.vaniguru.app.di.AppContainer
import com.vaniguru.app.util.smoke
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * CONTRACT FILE — owned by the foundation.
 *
 * Application already implements ComponentCallbacks2, so onTrimMemory() below is the
 * low-memory hook the KRD asks for.
 *
 * Every process start is a clean start (docs/REVAMP_SPEC.md §0.4, §0.5): all session state lived
 * in RAM, so `session.clear reason=cold_start` is logged once, and the learner data an older build
 * kept (`learner.db`, the profile prefs) is deleted on IO.
 */
class VaniGuruApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.logger.smoke("session.clear reason=cold_start turns=0")
        container.appScope.launch(Dispatchers.IO) { container.legacyDataWiper.wipe() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Only when the app is in the background (BACKGROUND and above). The RUNNING_* levels arrive
        // while the learner is using the app: a phone holding a 2.6 GB model sends them constantly
        // (measured on a Galaxy S9+, Android 10, several per minute), and reacting to them cancelled
        // every answer before its first word. In the foreground the system frees memory by killing
        // other apps; cancelling our generation would not free the model anyway. The session chain
        // is kept either way: only the session rules end a conversation (§0.4).
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            container.onTrimMemory()
        }
    }
}
